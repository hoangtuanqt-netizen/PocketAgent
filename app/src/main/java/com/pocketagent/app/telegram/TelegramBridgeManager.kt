package com.pocketagent.app.telegram

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import com.pocketagent.app.accessibility.PocketAccessibilityService
import com.pocketagent.app.agent.AgentEngine
import com.pocketagent.app.data.db.AgentDbHelper
import com.pocketagent.app.data.prefs.AppSettings
import com.pocketagent.app.notifications.PocketNotificationListener
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class TelegramBridgeStatus(
    val isPolling: Boolean = false,
    val isConnected: Boolean = false,
    val statusLabel: String = "Đã tắt",
    val lastUnauthorizedChatId: Long? = null
)

class TelegramBridgeManager(
    private val context: Context,
    private val dbHelper: AgentDbHelper,
    private val settings: AppSettings,
    private val botClient: TelegramBotClient,
    private val agentEngine: AgentEngine
) {
    private val appContext = context.applicationContext

    private var pollingJob: Job? = null
    private var activeToken: String = ""

    private val _status = MutableStateFlow(TelegramBridgeStatus())
    val status: StateFlow<TelegramBridgeStatus> = _status.asStateFlow()

    @Synchronized
    fun syncWithSettings(scope: CoroutineScope) {
        val current = settings.current
        val token = current.telegramBotToken.trim()

        if (!current.telegramEnabled) {
            stop()
            return
        }

        if (token.isEmpty()) {
            stop(statusLabel = "Thiếu Bot Token")
            return
        }

        if (pollingJob?.isActive == true && activeToken == token) {
            return
        }

        pollingJob?.cancel()
        activeToken = token
        _status.update {
            it.copy(
                isPolling = true,
                isConnected = false,
                statusLabel = "Đang kết nối..."
            )
        }

        pollingJob = scope.launch(Dispatchers.IO) {
            runPollingLoop(token)
        }
    }

    @Synchronized
    fun stop(statusLabel: String = "Đã tắt") {
        pollingJob?.cancel()
        pollingJob = null
        activeToken = ""
        _status.update {
            it.copy(
                isPolling = false,
                isConnected = false,
                statusLabel = statusLabel
            )
        }
    }

    fun clearLastUnauthorizedChatId() {
        _status.update { it.copy(lastUnauthorizedChatId = null) }
    }

    private suspend fun runPollingLoop(token: String) {
        var backoffIndex = 0
        val backoffSchedule = longArrayOf(3_000L, 10_000L, 30_000L)

        while (currentCoroutineContext().isActive) {
            val currentSettings = settings.current
            if (!currentSettings.telegramEnabled || currentSettings.telegramBotToken.trim() != token) {
                break
            }

            val lastId = settings.getTelegramLastUpdateId()
            val offset = if (lastId > 0L) lastId + 1L else 0L

            val result = botClient.getUpdates(token = token, offset = offset, timeoutSec = 25)
            if (result.isSuccess) {
                backoffIndex = 0
                _status.update {
                    it.copy(
                        isPolling = true,
                        isConnected = true,
                        statusLabel = "Đã nối"
                    )
                }

                val updates = result.getOrDefault(emptyList())
                for (update in updates) {
                    if (update.updateId > settings.getTelegramLastUpdateId()) {
                        settings.setTelegramLastUpdateId(update.updateId)
                    }
                    val message = update.message ?: continue
                    val text = message.text?.trim().orEmpty()
                    if (text.isEmpty()) continue

                    handleIncomingMessage(
                        token = token,
                        chatId = message.chat.id,
                        text = text
                    )
                }
            } else {
                val waitMs = backoffSchedule[backoffIndex.coerceAtMost(backoffSchedule.lastIndex)]
                if (backoffIndex < backoffSchedule.lastIndex) backoffIndex++
                _status.update {
                    it.copy(
                        isPolling = true,
                        isConnected = false,
                        statusLabel = "Mất kết nối (thử lại sau ${waitMs / 1000}s)"
                    )
                }
                delay(waitMs)
            }
        }
    }

    private suspend fun handleIncomingMessage(
        token: String,
        chatId: Long,
        text: String
    ) {
        val allowedIds = settings.current.parsedAllowedChatIds()
        if (allowedIds.isEmpty() || !allowedIds.contains(chatId)) {
            _status.update { it.copy(lastUnauthorizedChatId = chatId) }
            return
        }

        val command = text.substringBefore(' ').substringBefore('@').lowercase(Locale.US)
        when (command) {
            "/status" -> {
                botClient.sendMessage(token, chatId, buildStatusReport())
                return
            }

            "/noti" -> {
                botClient.sendMessage(token, chatId, buildRecentNotificationsReport())
                return
            }

            "/stop" -> {
                agentEngine.stopCurrentRun()
                botClient.sendMessage(token, chatId, "Đã gửi lệnh dừng tác vụ đang chạy của PocketAgent.")
                return
            }

            "/new" -> {
                val created = dbHelper.createSession("Telegram Chat")
                settings.setTelegramSessionId(created.id)
                botClient.sendMessage(token, chatId, "Đã tạo phiên chat Telegram mới (#${created.id}).")
                return
            }
        }

        val sessionId = getOrCreateTelegramSessionId()
        try {
            val turnResult = coroutineScope {
                val typingJob = launch {
                    while (isActive) {
                        botClient.sendChatAction(token, chatId, "typing")
                        delay(4_000L)
                    }
                }
                try {
                    agentEngine.runPromptOnSession(sessionId = sessionId, rawText = text)
                } finally {
                    typingJob.cancel()
                }
            }
            val replyBody = when {
                !turnResult.errorMessage.isNullOrBlank() ->
                    "Lỗi xử lý: ${turnResult.errorMessage}"

                turnResult.replyText.isNotBlank() ->
                    turnResult.replyText

                else ->
                    "Đã hoàn tất tác vụ."
            }

            val finalMessage = if (turnResult.toolsExecuted.isNotEmpty()) {
                val summary = turnResult.toolsExecuted.distinct().joinToString(", ")
                "$replyBody\n\n[Tools: $summary]"
            } else {
                replyBody
            }

            botClient.sendMessage(token, chatId, finalMessage)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            botClient.sendMessage(token, chatId, "Lỗi khi chạy Agent: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    private fun getOrCreateTelegramSessionId(): Long {
        val savedId = settings.getTelegramSessionId()
        if (savedId > 0L) {
            val exists = dbHelper.getAllSessions().any { it.id == savedId }
            if (exists) return savedId
        }
        val created = dbHelper.createSession("Telegram Chat")
        settings.setTelegramSessionId(created.id)
        return created.id
    }

    private fun buildStatusReport(): String {
        val batteryIntent = appContext.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = batteryIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = batteryIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        val batteryPct = if (level >= 0 && scale > 0) (level * 100) / scale else -1

        val status = batteryIntent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val chargingLabel = when (status) {
            BatteryManager.BATTERY_STATUS_CHARGING -> "Đang sạc"
            BatteryManager.BATTERY_STATUS_FULL -> "Pin đầy"
            BatteryManager.BATTERY_STATUS_DISCHARGING -> "Đang dùng pin"
            else -> "Không sạc"
        }

        val am = appContext.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        am?.getMemoryInfo(memInfo)
        val availRamMb = memInfo.availMem / (1024 * 1024)
        val totalRamMb = memInfo.totalMem / (1024 * 1024)

        val a11yStatus = if (PocketAccessibilityService.isConnected.value) "Đã kết nối" else "Chưa cấp quyền"
        val screenControl = if (settings.current.screenControlEnabled) "Bật" else "Tắt"
        val notiStatus = if (PocketNotificationListener.isConnected.value) "Đã kết nối" else "Chưa cấp quyền"

        return buildString {
            appendLine("📱 Trạng thái PocketAgent")
            appendLine("• Pin: $batteryPct% ($chargingLabel)")
            appendLine("• RAM trống: $availRamMb MB / $totalRamMb MB")
            appendLine("• Trợ năng (Accessibility): $a11yStatus (Thao tác: $screenControl)")
            append("• Đọc thông báo: $notiStatus")
        }
    }

    private fun buildRecentNotificationsReport(): String {
        val items = dbHelper.getRecentNotifications(limit = 5)
        if (items.isEmpty()) {
            return "Chưa có thông báo nào được ghi nhận trong cơ sở dữ liệu."
        }
        val fmt = SimpleDateFormat("HH:mm dd/MM", Locale.getDefault())
        return buildString {
            appendLine("🔔 5 thông báo mới nhất:")
            items.forEachIndexed { idx, item ->
                val timeStr = fmt.format(Date(item.timestamp))
                val replyTag = if (item.canReply && PocketNotificationListener.hasReplyHandle(item.notifKey)) {
                    " [trả lời nhanh]"
                } else {
                    ""
                }
                append("${idx + 1}. #${item.id} [${item.appName}] ($timeStr)$replyTag\n")
                if (item.title.isNotEmpty()) append("   ${item.title}\n")
                if (item.text.isNotEmpty()) append("   ${item.text.take(200)}\n")
            }
        }.trimEnd()
    }
}
