package com.pocketagent.app.scheduler

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.pocketagent.app.service.AgentForegroundService

class ScheduledTaskReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val taskId = intent?.getLongExtra(EXTRA_TASK_ID, -1L) ?: -1L
        if (taskId <= 0L) return

        val serviceIntent = Intent(context, AgentForegroundService::class.java).apply {
            action = AgentForegroundService.ACTION_RUN_SCHEDULED_TASK
            putExtra(AgentForegroundService.EXTRA_TASK_ID, taskId)
        }
        runCatching {
            context.startForegroundService(serviceIntent)
        }
    }

    companion object {
        const val ACTION_ALARM_TRIGGERED = "com.pocketagent.app.action.ALARM_TRIGGERED"
        const val EXTRA_TASK_ID = "extra_task_id"
    }
}
