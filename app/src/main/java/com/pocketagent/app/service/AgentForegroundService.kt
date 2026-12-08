package com.pocketagent.app.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import com.pocketagent.app.MainActivity
import com.pocketagent.app.PocketAgentApp
import com.pocketagent.app.R
import com.pocketagent.app.scheduler.TaskScheduler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

class AgentForegroundService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        createSilentChannel()
        startForegroundInternal(getString(R.string.notification_text_idle))

        val app = application as PocketAgentApp

        // Sync Telegram polling automatically whenever settings change, without duplicate loops
        serviceScope.launch {
            app.settings.state
                .map { it.telegramEnabled to it.telegramBotToken.trim() }
                .distinctUntilChanged()
                .collectLatest {
                    app.telegramBridgeManager.syncWithSettings(serviceScope)
                }
        }

        // Update persistent notification with live Agent + Telegram status
        serviceScope.launch {
            combine(
                app.agentEngine.uiState,
                app.telegramBridgeManager.status
            ) { agentState, tgStatus ->
                val baseText = when {
                    !agentState.activeToolStatus.isNullOrBlank() -> agentState.activeToolStatus
                    agentState.isRunning -> "PocketAgent đang xử lý yêu cầu..."
                    else -> getString(R.string.notification_text_idle)
                }
                if (tgStatus.isPolling) {
                    "$baseText • Telegram: ${tgStatus.statusLabel}"
                } else {
                    baseText
                }
            }.collectLatest { statusText ->
                updateNotification(statusText)
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val app = application as PocketAgentApp
        when (intent?.action) {
            ACTION_STOP -> {
                app.settings.setBackgroundServiceEnabled(false)
                app.telegramBridgeManager.stop()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }

            ACTION_SEND_MESSAGE -> {
                val message = intent.getStringExtra(EXTRA_MESSAGE).orEmpty()
                if (message.isNotBlank()) {
                    app.agentEngine.sendUserMessage(message, externalScope = serviceScope)
                }
            }

            ACTION_SYNC_TELEGRAM -> {
                app.telegramBridgeManager.syncWithSettings(serviceScope)
            }

            ACTION_RUN_SCHEDULED_TASK -> {
                val taskId = intent.getLongExtra(EXTRA_TASK_ID, -1L)
                val isManualTest = intent.getBooleanExtra(EXTRA_IS_MANUAL_TEST, false)
                if (taskId > 0L) {
                    serviceScope.launch {
                        executeScheduledTask(app, taskId, isManualTest)
                    }
                }
            }

            else -> {
                startForegroundInternal(getString(R.string.notification_text_idle))
                app.telegramBridgeManager.syncWithSettings(serviceScope)
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        val app = application as? PocketAgentApp
        app?.telegramBridgeManager?.stop()
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun startForegroundInternal(contentText: String) {
        val notification = buildNotification(contentText)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun updateNotification(contentText: String) {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        manager.notify(NOTIFICATION_ID, buildNotification(contentText))
    }

    private fun buildNotification(contentText: String): Notification {
        val openAppIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val contentPendingIntent = PendingIntent.getActivity(
            this,
            0,
            openAppIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        return Notification.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.notification_title))
            .setContentText(contentText)
            .setSmallIcon(R.drawable.ic_notification)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(contentPendingIntent)
            .build()
    }

    private fun createSilentChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.notification_channel_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = getString(R.string.notification_channel_desc)
            setSound(null, null)
            enableVibration(false)
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)

        val resultChannel = NotificationChannel(
            TASK_RESULT_CHANNEL_ID,
            "Kết quả Lịch tự động",
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            description = "Thông báo kết quả sau khi PocketAgent hoàn thành tác vụ hẹn giờ"
        }
        manager.createNotificationChannel(resultChannel)
    }

    private suspend fun executeScheduledTask(
        app: PocketAgentApp,
        taskId: Long,
        isManualTest: Boolean
    ) {
        val task = app.dbHelper.getScheduledTaskById(taskId) ?: return
        val sessionTitle = "[Lịch] ${task.name}"
        val session = app.dbHelper.getAllSessions().firstOrNull { it.title == sessionTitle }
            ?: app.dbHelper.createSession(sessionTitle)

        val turnResult = app.agentEngine.runPromptOnSession(
            sessionId = session.id,
            rawText = task.prompt
        )

        val now = System.currentTimeMillis()
        val resultSummary = when {
            !turnResult.errorMessage.isNullOrBlank() -> "Lỗi: ${turnResult.errorMessage}"
            turnResult.replyText.isNotBlank() -> turnResult.replyText
            else -> "Đã hoàn tất tác vụ."
        }

        app.taskScheduler.recordRunResult(task.id, now, resultSummary)
        postTaskResultNotification(task.id.toInt(), task.name, resultSummary)

        if (task.notifyTelegram) {
            val currentSettings = app.settings.current
            val token = currentSettings.telegramBotToken.trim()
            val primaryChatId = currentSettings.parsedAllowedChatIds().firstOrNull()
            if (token.isNotEmpty() && primaryChatId != null) {
                val report = "⏰ [Lịch tự động] ${task.name}\n\n$resultSummary"
                runCatching {
                    app.telegramBotClient.sendMessage(token, primaryChatId, report)
                }
            }
        }

        if (!isManualTest) {
            if (task.repeatType == TaskScheduler.REPEAT_ONCE) {
                app.taskScheduler.setTaskEnabled(task.id, false)
            } else {
                val refreshed = app.dbHelper.getScheduledTaskById(task.id)
                if (refreshed != null && refreshed.enabled) {
                    app.taskScheduler.scheduleTask(refreshed)
                }
            }
        }

        val keepRunning = app.settings.current.backgroundServiceEnabled || app.settings.current.telegramEnabled
        if (!keepRunning) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    private fun postTaskResultNotification(taskId: Int, taskName: String, summary: String) {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        val openAppIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pi = PendingIntent.getActivity(
            this,
            2000 + taskId,
            openAppIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val notif = Notification.Builder(this, TASK_RESULT_CHANNEL_ID)
            .setContentTitle("⏰ $taskName")
            .setContentText(summary.take(160))
            .setStyle(Notification.BigTextStyle().bigText(summary.take(600)))
            .setSmallIcon(R.drawable.ic_notification)
            .setAutoCancel(true)
            .setContentIntent(pi)
            .build()
        manager.notify(2000 + taskId, notif)
    }

    companion object {
        private const val CHANNEL_ID = "pocket_agent_standby"
        private const val TASK_RESULT_CHANNEL_ID = "pocket_agent_task_results"
        private const val NOTIFICATION_ID = 1001

        const val ACTION_START = "com.pocketagent.app.action.START"
        const val ACTION_STOP = "com.pocketagent.app.action.STOP"
        const val ACTION_SEND_MESSAGE = "com.pocketagent.app.action.SEND_MESSAGE"
        const val ACTION_SYNC_TELEGRAM = "com.pocketagent.app.action.SYNC_TELEGRAM"
        const val ACTION_RUN_SCHEDULED_TASK = "com.pocketagent.app.action.RUN_SCHEDULED_TASK"
        const val EXTRA_MESSAGE = "extra_message"
        const val EXTRA_TASK_ID = "extra_task_id"
        const val EXTRA_IS_MANUAL_TEST = "extra_is_manual_test"

        fun start(context: Context) {
            val intent = Intent(context, AgentForegroundService::class.java).apply {
                action = ACTION_START
            }
            context.startForegroundService(intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context, AgentForegroundService::class.java).apply {
                action = ACTION_STOP
            }
            context.startService(intent)
        }

        fun syncTelegram(context: Context) {
            val intent = Intent(context, AgentForegroundService::class.java).apply {
                action = ACTION_SYNC_TELEGRAM
            }
            context.startForegroundService(intent)
        }

        fun sendMessage(context: Context, message: String) {
            val intent = Intent(context, AgentForegroundService::class.java).apply {
                action = ACTION_SEND_MESSAGE
                putExtra(EXTRA_MESSAGE, message)
            }
            context.startForegroundService(intent)
        }

        fun runScheduledTask(context: Context, taskId: Long, isManualTest: Boolean = false) {
            val intent = Intent(context, AgentForegroundService::class.java).apply {
                action = ACTION_RUN_SCHEDULED_TASK
                putExtra(EXTRA_TASK_ID, taskId)
                putExtra(EXTRA_IS_MANUAL_TEST, isManualTest)
            }
            context.startForegroundService(intent)
        }
    }
}
