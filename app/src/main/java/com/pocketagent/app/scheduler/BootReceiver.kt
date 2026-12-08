package com.pocketagent.app.scheduler

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.pocketagent.app.PocketAgentApp
import com.pocketagent.app.service.AgentForegroundService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != Intent.ACTION_BOOT_COMPLETED) return

        val app = context.applicationContext as? PocketAgentApp ?: return
        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                app.taskScheduler.rescheduleAllEnabled()
                val current = app.settings.current
                if (current.backgroundServiceEnabled || current.telegramEnabled) {
                    runCatching { AgentForegroundService.start(context.applicationContext) }
                }
            } finally {
                pendingResult.finish()
            }
        }
    }
}
