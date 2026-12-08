package com.pocketagent.app.notifications

import android.app.Notification
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.pocketagent.app.PocketAgentApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

class PocketNotificationListener : NotificationListenerService() {

    private val listenerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val recentSignatures = ConcurrentHashMap<String, Long>()

    override fun onListenerConnected() {
        super.onListenerConnected()
        instance = this
        _isConnected.value = true
    }

    override fun onListenerDisconnected() {
        if (instance === this) {
            instance = null
        }
        _isConnected.value = false
        super.onListenerDisconnected()
    }

    override fun onDestroy() {
        if (instance === this) {
            instance = null
        }
        _isConnected.value = false
        listenerScope.cancel()
        super.onDestroy()
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        val key = sbn?.key ?: return
        replyHandles.remove(key)
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null) return
        val pkg = sbn.packageName ?: return
        if (pkg == packageName) return

        val notification = sbn.notification ?: return
        val flags = notification.flags
        if ((flags and Notification.FLAG_ONGOING_EVENT) != 0 ||
            (flags and Notification.FLAG_FOREGROUND_SERVICE) != 0
        ) {
            return
        }

        val extras = notification.extras ?: return
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.trim().orEmpty()
        val normalText = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
        val text = if (bigText.isNotEmpty()) bigText else normalText

        if (title.isEmpty() && text.isEmpty()) return

        val now = System.currentTimeMillis()
        val notifKey = sbn.key ?: "$pkg:${sbn.id}"
        val signature = "$notifKey|$title|$text"
        val prevTime = recentSignatures[signature]
        if (prevTime != null && (now - prevTime) < DEDUP_WINDOW_MS) {
            return
        }
        recentSignatures[signature] = now
        if (recentSignatures.size > 100) {
            val cutoff = now - DEDUP_WINDOW_MS * 2
            recentSignatures.entries.removeIf { it.value < cutoff }
        }

        val replyHandle = extractReplyHandle(notification, now)
        if (replyHandle != null) {
            replyHandles[notifKey] = replyHandle
            pruneReplyHandles()
        }

        val appName = resolveAppName(pkg)
        val canReply = replyHandle != null

        listenerScope.launch {
            val app = application as? PocketAgentApp ?: return@launch
            app.dbHelper.insertNotification(
                notifKey = notifKey,
                packageName = pkg,
                appName = appName,
                title = title,
                text = text,
                canReply = canReply,
                timestamp = now
            )

            maybeAutoForwardToTelegram(app, appName, pkg, title, text, canReply)
        }
    }

    private suspend fun maybeAutoForwardToTelegram(
        app: PocketAgentApp,
        appName: String,
        packageName: String,
        title: String,
        text: String,
        canReply: Boolean
    ) {
        val currentSettings = app.settings.current
        if (!currentSettings.notifAutoForwardEnabled) return
        if (!currentSettings.telegramEnabled) return
        val token = currentSettings.telegramBotToken.trim()
        if (token.isEmpty()) return

        val primaryChatId = currentSettings.parsedAllowedChatIds().firstOrNull() ?: return
        val keywords = currentSettings.parsedForwardKeywords()
        if (keywords.isEmpty()) return

        val haystack = "$appName $packageName $title $text"
        val matched = keywords.any { kw -> haystack.contains(kw, ignoreCase = true) }
        if (!matched) return

        val summary = buildString {
            append("🔔 [").append(appName).append("]")
            if (canReply) append(" (trả lời nhanh)")
            appendLine()
            if (title.isNotEmpty()) appendLine(title)
            if (text.isNotEmpty()) append(text.take(600))
        }.trim()

        runCatching {
            app.telegramBotClient.sendMessage(
                token = token,
                chatId = primaryChatId,
                text = summary
            )
        }
    }

    private fun extractReplyHandle(notification: Notification, timestamp: Long): ReplyHandle? {
        val actions = notification.actions ?: return null
        for (action in actions) {
            val remoteInputs = action.remoteInputs ?: continue
            val firstInput = remoteInputs.firstOrNull() ?: continue
            val intent = action.actionIntent ?: continue
            return ReplyHandle(
                pendingIntent = intent,
                remoteInput = firstInput,
                timestamp = timestamp
            )
        }
        return null
    }

    private fun resolveAppName(pkg: String): String {
        return runCatching {
            val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                packageManager.getApplicationInfo(pkg, PackageManager.ApplicationInfoFlags.of(0L))
            } else {
                @Suppress("DEPRECATION")
                packageManager.getApplicationInfo(pkg, 0)
            }
            packageManager.getApplicationLabel(info).toString().trim().ifBlank { pkg }
        }.getOrDefault(pkg)
    }

    private fun pruneReplyHandles() {
        if (replyHandles.size <= MAX_REPLY_HANDLES) return
        val keysToDrop = replyHandles.entries
            .sortedBy { it.value.timestamp }
            .take(replyHandles.size - MAX_REPLY_HANDLES)
            .map { it.key }
        for (k in keysToDrop) {
            replyHandles.remove(k)
        }
    }

    data class ReplyHandle(
        val pendingIntent: PendingIntent,
        val remoteInput: RemoteInput,
        val timestamp: Long
    )

    companion object {
        private const val DEDUP_WINDOW_MS = 3_000L
        private const val MAX_REPLY_HANDLES = 30

        private val _isConnected = MutableStateFlow(false)
        val isConnected: StateFlow<Boolean> = _isConnected.asStateFlow()

        @Volatile
        var instance: PocketNotificationListener? = null
            private set

        private val replyHandles = ConcurrentHashMap<String, ReplyHandle>()

        fun hasReplyHandle(notifKey: String): Boolean = replyHandles.containsKey(notifKey)

        fun sendDirectReply(context: Context, notifKey: String, message: String): Result<String> {
            val handle = replyHandles[notifKey]
                ?: return Result.failure(
                    IllegalStateException("Thông báo này không còn hỗ trợ trả lời nhanh (đã bị đóng hoặc không có RemoteInput).")
                )

            return runCatching {
                val fillInIntent = Intent()
                val results = Bundle().apply {
                    putCharSequence(handle.remoteInput.resultKey, message)
                }
                RemoteInput.addResultsToIntent(arrayOf(handle.remoteInput), fillInIntent, results)
                handle.pendingIntent.send(context.applicationContext, 0, fillInIntent)
                "Đã gửi trả lời nhanh thành công."
            }
        }
    }
}
