package com.pocketagent.app.scheduler

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import com.pocketagent.app.data.db.AgentDbHelper
import com.pocketagent.app.data.db.ScheduledTaskRecord
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Calendar
import java.util.concurrent.TimeUnit

class TaskScheduler(
    context: Context,
    private val dbHelper: AgentDbHelper
) {
    private val appContext = context.applicationContext
    private val alarmManager: AlarmManager? = appContext.getSystemService(AlarmManager::class.java)

    private val _tasks = MutableStateFlow<List<ScheduledTaskRecord>>(emptyList())
    val tasks: StateFlow<List<ScheduledTaskRecord>> = _tasks.asStateFlow()

    init {
        reloadFromDb()
    }

    fun reloadFromDb() {
        _tasks.value = dbHelper.getAllScheduledTasks()
    }

    fun createAndScheduleTask(
        name: String,
        prompt: String,
        hour: Int,
        minute: Int,
        repeatType: String,
        intervalHours: Int = 24,
        notifyTelegram: Boolean = true
    ): ScheduledTaskRecord {
        val normalizedRepeat = when (repeatType.trim().lowercase()) {
            REPEAT_ONCE -> REPEAT_ONCE
            REPEAT_INTERVAL_HOURS -> REPEAT_INTERVAL_HOURS
            else -> REPEAT_DAILY
        }
        val created = dbHelper.insertScheduledTask(
            name = name,
            prompt = prompt,
            hour = hour,
            minute = minute,
            repeatType = normalizedRepeat,
            intervalHours = intervalHours.coerceAtLeast(1),
            notifyTelegram = notifyTelegram,
            enabled = true
        )
        scheduleTask(created)
        reloadFromDb()
        return created
    }

    fun setTaskEnabled(taskId: Long, enabled: Boolean) {
        dbHelper.setScheduledTaskEnabled(taskId, enabled)
        val updated = dbHelper.getScheduledTaskById(taskId)
        if (enabled && updated != null) {
            scheduleTask(updated)
        } else {
            cancelTask(taskId)
        }
        reloadFromDb()
    }

    fun deleteTask(taskId: Long) {
        cancelTask(taskId)
        dbHelper.deleteScheduledTask(taskId)
        reloadFromDb()
    }

    fun recordRunResult(taskId: Long, lastRunAt: Long, lastResult: String) {
        dbHelper.updateScheduledTaskRunResult(taskId, lastRunAt, lastResult)
        reloadFromDb()
    }

    fun scheduleTask(task: ScheduledTaskRecord) {
        if (!task.enabled) {
            cancelTask(task.id)
            return
        }
        val manager = alarmManager ?: return
        val triggerAtMillis = computeNextTriggerMillis(task)
        val pendingIntent = buildPendingIntent(task.id)

        val canExact = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            manager.canScheduleExactAlarms()
        } else {
            true
        }

        if (canExact) {
            runCatching {
                manager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, pendingIntent)
            }.onFailure {
                manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, pendingIntent)
            }
        } else {
            manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, pendingIntent)
        }
    }

    fun cancelTask(taskId: Long) {
        val manager = alarmManager ?: return
        manager.cancel(buildPendingIntent(taskId))
    }

    fun rescheduleAllEnabled() {
        val all = dbHelper.getAllScheduledTasks()
        for (task in all) {
            if (task.enabled) {
                scheduleTask(task)
            } else {
                cancelTask(task.id)
            }
        }
        _tasks.value = all
    }

    fun computeNextTriggerMillis(
        task: ScheduledTaskRecord,
        nowMillis: Long = System.currentTimeMillis()
    ): Long {
        if (task.repeatType == REPEAT_INTERVAL_HOURS) {
            val intervalMs = TimeUnit.HOURS.toMillis(task.intervalHours.coerceAtLeast(1).toLong())
            if (task.lastRunAt > 0L) {
                val candidate = task.lastRunAt + intervalMs
                return if (candidate > nowMillis + 5_000L) candidate else nowMillis + intervalMs
            }
            val cal = Calendar.getInstance().apply {
                timeInMillis = nowMillis
                set(Calendar.HOUR_OF_DAY, task.hour.coerceIn(0, 23))
                set(Calendar.MINUTE, task.minute.coerceIn(0, 59))
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
            }
            var trigger = cal.timeInMillis
            while (trigger <= nowMillis + 5_000L) {
                trigger += intervalMs
            }
            return trigger
        }

        val cal = Calendar.getInstance().apply {
            timeInMillis = nowMillis
            set(Calendar.HOUR_OF_DAY, task.hour.coerceIn(0, 23))
            set(Calendar.MINUTE, task.minute.coerceIn(0, 59))
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        if (cal.timeInMillis <= nowMillis + 5_000L) {
            cal.add(Calendar.DAY_OF_YEAR, 1)
        }
        return cal.timeInMillis
    }

    private fun buildPendingIntent(taskId: Long): PendingIntent {
        val intent = Intent(appContext, ScheduledTaskReceiver::class.java).apply {
            action = ScheduledTaskReceiver.ACTION_ALARM_TRIGGERED
            putExtra(ScheduledTaskReceiver.EXTRA_TASK_ID, taskId)
        }
        return PendingIntent.getBroadcast(
            appContext,
            taskId.toInt(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    companion object {
        const val REPEAT_DAILY = "daily"
        const val REPEAT_ONCE = "once"
        const val REPEAT_INTERVAL_HOURS = "interval_hours"
    }
}
