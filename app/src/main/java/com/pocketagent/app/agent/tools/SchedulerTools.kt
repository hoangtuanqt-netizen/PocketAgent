package com.pocketagent.app.agent.tools

import com.pocketagent.app.agent.AgentTool
import com.pocketagent.app.data.db.AgentDbHelper
import com.pocketagent.app.scheduler.TaskScheduler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.util.Locale

private val schedulerToolJson = Json { ignoreUnknownKeys = true }

class CreateScheduledTaskTool(
    private val taskScheduler: TaskScheduler
) : AgentTool {
    override val name: String = "create_scheduled_task"
    override val description: String =
        "Tạo và kích hoạt một lịch chạy tự động (cronjob) mới để PocketAgent tự thực thi câu lệnh theo giờ hẹn và tùy chọn gửi báo cáo lên Telegram."

    override val parametersSchema: JsonObject = buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {
            putJsonObject("name") {
                put("type", "string")
                put("description", "Tên ngắn gọn của tác vụ, ví dụ: Tóm tắt thông báo sáng")
            }
            putJsonObject("prompt") {
                put("type", "string")
                put("description", "Câu lệnh đầy đủ giao cho PocketAgent thực thi khi đến giờ")
            }
            putJsonObject("hour") {
                put("type", "integer")
                put("description", "Giờ chạy theo định dạng 24h (0-23)")
            }
            putJsonObject("minute") {
                put("type", "integer")
                put("description", "Phút chạy (0-59)")
            }
            putJsonObject("repeat_type") {
                put("type", "string")
                put("description", "Chu kỳ lặp: 'daily' (hàng ngày), 'once' (một lần), hoặc 'interval_hours' (mỗi N giờ)")
            }
            putJsonObject("interval_hours") {
                put("type", "integer")
                put("description", "Số giờ lặp lại khi repeat_type='interval_hours' (mặc định 24)")
            }
            putJsonObject("notify_telegram") {
                put("type", "boolean")
                put("description", "Có gửi kết quả báo cáo về Telegram hay không (mặc định true)")
            }
        }
        putJsonArray("required") {
            add(JsonPrimitive("name"))
            add(JsonPrimitive("prompt"))
            add(JsonPrimitive("hour"))
            add(JsonPrimitive("minute"))
            add(JsonPrimitive("repeat_type"))
        }
    }

    override suspend fun execute(argsJson: String): String = withContext(Dispatchers.IO) {
        val obj = runCatching { schedulerToolJson.parseToJsonElement(argsJson).jsonObject }.getOrNull()
            ?: return@withContext """{"ok":false,"error":"Tham số JSON không hợp lệ."}"""

        val name = obj["name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val prompt = obj["prompt"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val hour = obj["hour"]?.jsonPrimitive?.intOrNull
        val minute = obj["minute"]?.jsonPrimitive?.intOrNull
        val repeatType = obj["repeat_type"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase(Locale.US)
            ?: TaskScheduler.REPEAT_DAILY
        val intervalHours = obj["interval_hours"]?.jsonPrimitive?.intOrNull ?: 24
        val notifyTelegram = obj["notify_telegram"]?.jsonPrimitive?.booleanOrNull ?: true

        if (name.isEmpty() || prompt.isEmpty() || hour == null || minute == null) {
            return@withContext """{"ok":false,"error":"Thiếu tham số bắt buộc (name, prompt, hour, minute)."}"""
        }

        val created = taskScheduler.createAndScheduleTask(
            name = name,
            prompt = prompt,
            hour = hour,
            minute = minute,
            repeatType = repeatType,
            intervalHours = intervalHours,
            notifyTelegram = notifyTelegram
        )

        val timeText = String.format(Locale.US, "%02d:%02d", created.hour, created.minute)
        buildJsonObject {
            put("ok", true)
            put("task_id", created.id)
            put("message", "Đã tạo lịch #${created.id} '${created.name}' lúc $timeText (${created.repeatType}).")
        }.toString()
    }
}

class ManageScheduledTasksTool(
    private val dbHelper: AgentDbHelper,
    private val taskScheduler: TaskScheduler
) : AgentTool {
    override val name: String = "manage_scheduled_tasks"
    override val description: String =
        "Quản lý danh sách lịch chạy tự động: xem danh sách (list), bật/tắt (toggle), hoặc xóa (delete) theo task_id."

    override val parametersSchema: JsonObject = buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {
            putJsonObject("action") {
                put("type", "string")
                put("description", "Một trong các giá trị: list, toggle, delete")
            }
            putJsonObject("task_id") {
                put("type", "integer")
                put("description", "ID của lịch cần bật/tắt hoặc xóa (bắt buộc với toggle/delete)")
            }
        }
        putJsonArray("required") {
            add(JsonPrimitive("action"))
        }
    }

    override suspend fun execute(argsJson: String): String = withContext(Dispatchers.IO) {
        val obj = runCatching { schedulerToolJson.parseToJsonElement(argsJson).jsonObject }.getOrNull()
            ?: return@withContext """{"ok":false,"error":"Tham số JSON không hợp lệ."}"""

        val action = obj["action"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase(Locale.US).orEmpty()
        val taskId = obj["task_id"]?.jsonPrimitive?.longOrNull

        when (action) {
            "list" -> {
                val tasks = dbHelper.getAllScheduledTasks()
                if (tasks.isEmpty()) {
                    return@withContext """{"ok":true,"count":0,"tasks":"Chưa có lịch chạy tự động nào."}"""
                }
                val formatted = tasks.joinToString("\n") { t ->
                    val time = String.format(Locale.US, "%02d:%02d", t.hour, t.minute)
                    val state = if (t.enabled) "BẬT" else "TẮT"
                    val repeat = when (t.repeatType) {
                        TaskScheduler.REPEAT_ONCE -> "Một lần"
                        TaskScheduler.REPEAT_INTERVAL_HOURS -> "Mỗi ${t.intervalHours}h"
                        else -> "Hàng ngày"
                    }
                    "id=${t.id} | [$state] ${t.name} | $time ($repeat) | prompt=${t.prompt.take(100)}"
                }
                buildJsonObject {
                    put("ok", true)
                    put("count", tasks.size)
                    put("tasks", formatted)
                }.toString()
            }

            "toggle" -> {
                if (taskId == null) {
                    return@withContext """{"ok":false,"error":"Cần truyền task_id để bật/tắt lịch."}"""
                }
                val existing = dbHelper.getScheduledTaskById(taskId)
                    ?: return@withContext """{"ok":false,"error":"Không tìm thấy lịch #$taskId."}"""
                val newState = !existing.enabled
                taskScheduler.setTaskEnabled(taskId, newState)
                buildJsonObject {
                    put("ok", true)
                    put("task_id", taskId)
                    put("enabled", newState)
                    put("message", "Đã ${if (newState) "bật" else "tắt"} lịch #$taskId '${existing.name}'.")
                }.toString()
            }

            "delete" -> {
                if (taskId == null) {
                    return@withContext """{"ok":false,"error":"Cần truyền task_id để xóa lịch."}"""
                }
                val existing = dbHelper.getScheduledTaskById(taskId)
                    ?: return@withContext """{"ok":false,"error":"Không tìm thấy lịch #$taskId."}"""
                taskScheduler.deleteTask(taskId)
                buildJsonObject {
                    put("ok", true)
                    put("task_id", taskId)
                    put("message", "Đã xóa lịch #$taskId '${existing.name}'.")
                }.toString()
            }

            else -> """{"ok":false,"error":"Hành động không hợp lệ '$action'. Hỗ trợ: list, toggle, delete."}"""
        }
    }
}
