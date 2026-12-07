package com.pocketagent.app.agent

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import com.pocketagent.app.data.db.AgentDbHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val toolJson = Json { ignoreUnknownKeys = true }

class GetDeviceStatusTool(private val context: Context) : AgentTool {
    override val name: String = "get_device_status"
    override val description: String =
        "Lấy thông tin hiện tại của thiết bị Android: ngày giờ hiện tại, phần trăm pin, trạng thái sạc và dung lượng RAM trống."

    override val parametersSchema: JsonObject = buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {}
        putJsonArray("required") {}
    }

    override suspend fun execute(argsJson: String): String = withContext(Dispatchers.Default) {
        val appContext = context.applicationContext
        val dateFormat = SimpleDateFormat("yyyy-MM-dd HH:mm:ss z", Locale.getDefault())
        val nowStr = dateFormat.format(Date())

        val batteryIntent = appContext.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = batteryIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = batteryIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        val batteryPct = if (level >= 0 && scale > 0) (level * 100) / scale else -1

        val status = batteryIntent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val isCharging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL
        val chargingLabel = when (status) {
            BatteryManager.BATTERY_STATUS_CHARGING -> "Đang sạc"
            BatteryManager.BATTERY_STATUS_FULL -> "Pin đầy"
            BatteryManager.BATTERY_STATUS_DISCHARGING -> "Đang dùng pin"
            BatteryManager.BATTERY_STATUS_NOT_CHARGING -> "Không sạc"
            else -> "Không xác định"
        }

        val activityManager = appContext.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        activityManager?.getMemoryInfo(memInfo)
        val availRamMb = memInfo.availMem / (1024 * 1024)
        val totalRamMb = memInfo.totalMem / (1024 * 1024)

        buildJsonObject {
            put("current_time", nowStr)
            put("battery_percent", batteryPct)
            put("is_charging", isCharging)
            put("charging_status", chargingLabel)
            put("available_ram_mb", availRamMb)
            put("total_ram_mb", totalRamMb)
        }.toString()
    }
}

class SaveMemoryTool(private val dbHelper: AgentDbHelper) : AgentTool {
    override val name: String = "save_memory"
    override val description: String =
        "Lưu hoặc cập nhật một ghi nhớ dài hạn (key, value) vào cơ sở dữ liệu SQLite để dùng cho các cuộc trò chuyện sau."

    override val parametersSchema: JsonObject = buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {
            putJsonObject("key") {
                put("type", "string")
                put("description", "Tên khóa ngắn gọn đại diện cho thông tin, ví dụ: user_name, favorite_language")
            }
            putJsonObject("value") {
                put("type", "string")
                put("description", "Nội dung cần ghi nhớ")
            }
        }
        putJsonArray("required") {
            add(kotlinx.serialization.json.JsonPrimitive("key"))
            add(kotlinx.serialization.json.JsonPrimitive("value"))
        }
    }

    override suspend fun execute(argsJson: String): String = withContext(Dispatchers.IO) {
        val obj = runCatching { toolJson.parseToJsonElement(argsJson).jsonObject }.getOrNull()
            ?: return@withContext """{"ok":false,"error":"Tham số JSON không hợp lệ"}"""

        val key = obj["key"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val value = obj["value"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()

        if (key.isEmpty() || value.isEmpty()) {
            return@withContext """{"ok":false,"error":"Thiếu key hoặc value"}"""
        }

        dbHelper.saveMemory(key, value)
        buildJsonObject {
            put("ok", true)
            put("saved_key", key)
            put("saved_value", value)
        }.toString()
    }
}

class ReadMemoriesTool(private val dbHelper: AgentDbHelper) : AgentTool {
    override val name: String = "read_memories"
    override val description: String =
        "Đọc toàn bộ các ghi nhớ dài hạn đang lưu trong cơ sở dữ liệu SQLite."

    override val parametersSchema: JsonObject = buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {}
        putJsonArray("required") {}
    }

    override suspend fun execute(argsJson: String): String = withContext(Dispatchers.IO) {
        val memories = dbHelper.getAllMemories()
        val array = buildJsonArray {
            for (entry in memories) {
                add(
                    buildJsonObject {
                        put("key", entry.key)
                        put("value", entry.value)
                        put("updated_at", entry.updatedAt)
                    }
                )
            }
        }
        buildJsonObject {
            put("count", memories.size)
            put("memories", array)
        }.toString()
    }
}

class HttpRequestTool(private val httpClient: OkHttpClient) : AgentTool {
    override val name: String = "http_request"
    override val description: String =
        "Gửi yêu cầu HTTP GET hoặc POST (kèm headers và body JSON tùy chọn) để gọi API ngoài hoặc webhook như n8n."

    override val parametersSchema: JsonObject = buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {
            putJsonObject("method") {
                put("type", "string")
                put("description", "Phương thức HTTP: GET hoặc POST")
            }
            putJsonObject("url") {
                put("type", "string")
                put("description", "Đường dẫn URL đầy đủ bắt đầu bằng http:// hoặc https://")
            }
            putJsonObject("headers") {
                put("type", "object")
                put("description", "Các HTTP header tùy chọn dạng key-value")
            }
            putJsonObject("body") {
                put("type", "string")
                put("description", "Nội dung JSON body tùy chọn khi dùng POST")
            }
        }
        putJsonArray("required") {
            add(kotlinx.serialization.json.JsonPrimitive("method"))
            add(kotlinx.serialization.json.JsonPrimitive("url"))
        }
    }

    override suspend fun execute(argsJson: String): String = withContext(Dispatchers.IO) {
        val obj = runCatching { toolJson.parseToJsonElement(argsJson).jsonObject }.getOrNull()
            ?: return@withContext """{"ok":false,"error":"Tham số JSON không hợp lệ"}"""

        val method = obj["method"]?.jsonPrimitive?.contentOrNull?.trim()?.uppercase(Locale.US) ?: "GET"
        val url = obj["url"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            return@withContext """{"ok":false,"error":"URL phải bắt đầu bằng http:// hoặc https://"}"""
        }
        if (method != "GET" && method != "POST") {
            return@withContext """{"ok":false,"error":"Chỉ hỗ trợ phương thức GET hoặc POST"}"""
        }

        val requestBuilder = Request.Builder().url(url)

        val headersObj = runCatching { obj["headers"]?.jsonObject }.getOrNull()
        var contentType = "application/json; charset=utf-8"
        headersObj?.forEach { (k, v) ->
            val headerVal = v.jsonPrimitive.contentOrNull ?: v.toString()
            if (k.equals("Content-Type", ignoreCase = true)) {
                contentType = headerVal
            }
            requestBuilder.header(k, headerVal)
        }

        if (method == "POST") {
            val bodyElement = obj["body"]
            val bodyText = when {
                bodyElement == null -> "{}"
                bodyElement is JsonObject -> bodyElement.toString()
                else -> bodyElement.jsonPrimitive.contentOrNull ?: bodyElement.toString()
            }
            requestBuilder.post(bodyText.toRequestBody(contentType.toMediaTypeOrNull()))
        } else {
            requestBuilder.get()
        }

        runCatching {
            httpClient.newCall(requestBuilder.build()).execute().use { response ->
                val rawBody = response.body?.string().orEmpty()
                val truncated = if (rawBody.length > MAX_BODY_CHARS) {
                    rawBody.take(MAX_BODY_CHARS) + "\n...[đã rút gọn]"
                } else {
                    rawBody
                }
                buildJsonObject {
                    put("ok", response.isSuccessful)
                    put("status_code", response.code)
                    put("body", truncated)
                }.toString()
            }
        }.getOrElse { err ->
            buildJsonObject {
                put("ok", false)
                put("error", err.message ?: err.javaClass.simpleName)
            }.toString()
        }
    }

    companion object {
        private const val MAX_BODY_CHARS = 8000
    }
}
