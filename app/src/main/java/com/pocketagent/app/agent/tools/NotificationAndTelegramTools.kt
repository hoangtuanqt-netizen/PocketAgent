package com.pocketagent.app.agent.tools

import android.content.Context
import com.pocketagent.app.agent.AgentTool
import com.pocketagent.app.data.db.AgentDbHelper
import com.pocketagent.app.data.prefs.AppSettings
import com.pocketagent.app.notifications.PocketNotificationListener
import com.pocketagent.app.telegram.TelegramBotClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val notifToolJson = Json { ignoreUnknownKeys = true }

class GetRecentNotificationsTool(
    private val dbHelper: AgentDbHelper
) : AgentTool {
    override val name: String = "get_recent_notifications"
    override val description: String =
        "Đọc danh sách các thông báo gần đây trên điện thoại từ SQLite (mặc định 10, tối đa 30). Có thể lọc theo tên app hoặc nội dung qua tham số query."

    override val parametersSchema: JsonObject = buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {
            putJsonObject("limit") {
                put("type", "integer")
                put("description", "Số lượng thông báo tối đa cần lấy (mặc định 10, tối đa 30)")
            }
            putJsonObject("query") {
                put("type", "string")
                put("description", "Từ khóa lọc theo tên app, tiêu đề hoặc nội dung thông báo (tùy chọn)")
            }
        }
        putJsonArray("required") {}
    }

    override suspend fun execute(argsJson: String): String = withContext(Dispatchers.IO) {
        val obj = runCatching { notifToolJson.parseToJsonElement(argsJson).jsonObject }.getOrNull()
        val limit = (obj?.get("limit")?.jsonPrimitive?.intOrNull ?: 10).coerceIn(1, 30)
        val query = obj?.get("query")?.jsonPrimitive?.contentOrNull?.trim()

        val items = dbHelper.getRecentNotifications(limit = limit, query = query)
        if (items.isEmpty()) {
            val note = if (!PocketNotificationListener.isConnected.value) {
                "Không có thông báo nào. Lưu ý: quyền đọc thông báo (Notification Listener) hiện chưa được bật trong Cài đặt."
            } else {
                "Không có thông báo nào phù hợp."
            }
            return@withContext buildJsonObject {
                put("ok", true)
                put("count", 0)
                put("notifications", note)
            }.toString()
        }

        val fmt = SimpleDateFormat("HH:mm:ss dd/MM", Locale.getDefault())
        val formatted = items.joinToString("\n") { item ->
            val timeStr = fmt.format(Date(item.timestamp))
            val quickReplyFlag = if (item.canReply && PocketNotificationListener.hasReplyHandle(item.notifKey)) {
                " [có thể trả lời nhanh]"
            } else {
                ""
            }
            "id=${item.id} | ${item.appName} | $timeStr$quickReplyFlag | ${item.title}: ${item.text.take(240)}"
        }

        buildJsonObject {
            put("ok", true)
            put("count", items.size)
            put("notifications", formatted)
        }.toString()
    }
}

class ReplyNotificationTool(
    private val context: Context,
    private val dbHelper: AgentDbHelper
) : AgentTool {
    override val name: String = "reply_notification"
    override val description: String =
        "Trả lời trực tiếp một thông báo qua RemoteInput mà không cần mở ứng dụng. Cần notification_id lấy từ get_recent_notifications và nội dung message."

    override val parametersSchema: JsonObject = buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {
            putJsonObject("notification_id") {
                put("type", "integer")
                put("description", "ID của thông báo lấy từ công cụ get_recent_notifications")
            }
            putJsonObject("message") {
                put("type", "string")
                put("description", "Nội dung tin nhắn cần trả lời")
            }
        }
        putJsonArray("required") {
            add(JsonPrimitive("notification_id"))
            add(JsonPrimitive("message"))
        }
    }

    override suspend fun execute(argsJson: String): String = withContext(Dispatchers.IO) {
        val obj = runCatching { notifToolJson.parseToJsonElement(argsJson).jsonObject }.getOrNull()
            ?: return@withContext """{"ok":false,"error":"Tham số JSON không hợp lệ."}"""

        val notificationId = obj["notification_id"]?.jsonPrimitive?.longOrNull
            ?: return@withContext """{"ok":false,"error":"Thiếu hoặc sai định dạng notification_id."}"""
        val message = obj["message"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (message.isEmpty()) {
            return@withContext """{"ok":false,"error":"Nội dung message không được để trống."}"""
        }

        val record = dbHelper.getNotificationById(notificationId)
            ?: return@withContext buildJsonObject {
                put("ok", false)
                put("error", "Không tìm thấy thông báo với id=$notificationId.")
            }.toString()

        if (!record.canReply || !PocketNotificationListener.hasReplyHandle(record.notifKey)) {
            return@withContext buildJsonObject {
                put("ok", false)
                put(
                    "error",
                    "Thông báo id=$notificationId (${record.appName}) không còn hỗ trợ trả lời nhanh qua RemoteInput. " +
                        "Bạn có thể chuyển sang mở ứng dụng '${record.packageName}' bằng open_app và thao tác qua Accessibility."
                )
            }.toString()
        }

        PocketNotificationListener.sendDirectReply(context, record.notifKey, message).fold(
            onSuccess = { msg ->
                buildJsonObject {
                    put("ok", true)
                    put("message", "$msg (${record.appName} - ${record.title})")
                }.toString()
            },
            onFailure = { err ->
                buildJsonObject {
                    put("ok", false)
                    put(
                        "error",
                        "Không thể gửi trả lời nhanh (${err.message}). Hãy thử dùng Accessibility (open_app '${record.packageName}')."
                    )
                }.toString()
            }
        )
    }
}

class SendTelegramMessageTool(
    private val settings: AppSettings,
    private val botClient: TelegramBotClient
) : AgentTool {
    override val name: String = "send_telegram_message"
    override val description: String =
        "Chủ động gửi một tin nhắn báo cáo hoặc cảnh báo tới Chat ID chính đầu tiên trong danh sách Allowlist Telegram của chủ máy."

    override val parametersSchema: JsonObject = buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {
            putJsonObject("text") {
                put("type", "string")
                put("description", "Nội dung tin nhắn cần gửi tới Telegram")
            }
        }
        putJsonArray("required") {
            add(JsonPrimitive("text"))
        }
    }

    override suspend fun execute(argsJson: String): String = withContext(Dispatchers.IO) {
        val obj = runCatching { notifToolJson.parseToJsonElement(argsJson).jsonObject }.getOrNull()
            ?: return@withContext """{"ok":false,"error":"Tham số JSON không hợp lệ."}"""

        val text = obj["text"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (text.isEmpty()) {
            return@withContext """{"ok":false,"error":"Nội dung text không được để trống."}"""
        }

        val current = settings.current
        val token = current.telegramBotToken.trim()
        if (token.isEmpty()) {
            return@withContext """{"ok":false,"error":"Chưa cấu hình Telegram Bot Token trong mục Cài đặt."}"""
        }

        val primaryChatId = current.parsedAllowedChatIds().firstOrNull()
            ?: return@withContext """{"ok":false,"error":"Danh sách Allowed Chat IDs đang trống. Vui lòng thêm Chat ID của chủ máy trong mục Cài đặt."}"""

        botClient.sendMessage(token = token, chatId = primaryChatId, text = text).fold(
            onSuccess = {
                buildJsonObject {
                    put("ok", true)
                    put("message", "Đã gửi tin nhắn tới Telegram chat_id=$primaryChatId.")
                }.toString()
            },
            onFailure = { err ->
                buildJsonObject {
                    put("ok", false)
                    put("error", "Gửi Telegram thất bại: ${err.message}")
                }.toString()
            }
        )
    }
}
