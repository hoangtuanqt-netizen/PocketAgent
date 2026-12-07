package com.pocketagent.app.agent.tools

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.os.Build
import com.pocketagent.app.accessibility.PocketAccessibilityService
import com.pocketagent.app.agent.AgentTool
import com.pocketagent.app.data.prefs.AppSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

private val phoneToolJson = Json { ignoreUnknownKeys = true }

private fun errorJson(message: String): String {
    return buildJsonObject {
        put("ok", false)
        put("error", message)
    }.toString()
}

private fun successJson(message: String): String {
    return buildJsonObject {
        put("ok", true)
        put("message", message)
    }.toString()
}

private fun checkScreenControlAllowed(settings: AppSettings): String? {
    if (!settings.current.screenControlEnabled) {
        return errorJson(
            "Tính năng 'Cho phép Agent thao tác màn hình' đang tắt. " +
                "Hãy hướng dẫn người dùng vào tab Cài đặt -> mục Điều khiển màn hình (Accessibility) để bật công tắc này."
        )
    }
    return null
}

private fun requireAccessibilityService(settings: AppSettings): Pair<PocketAccessibilityService?, String?> {
    checkScreenControlAllowed(settings)?.let { return null to it }
    val service = PocketAccessibilityService.instance
        ?: return null to errorJson(
            "Dịch vụ Trợ năng (AccessibilityService) của PocketAgent chưa được cấp quyền hoặc chưa kết nối. " +
                "Hãy hướng dẫn người dùng vào tab Cài đặt -> bấm 'Mở Cài đặt Trợ năng' và bật PocketAgent."
        )
    return service to null
}

private data class InstalledAppEntry(
    val label: String,
    val packageName: String
)

private fun queryLauncherApps(context: Context): List<InstalledAppEntry> {
    val pm = context.applicationContext.packageManager
    val launcherIntent = Intent(Intent.ACTION_MAIN).apply {
        addCategory(Intent.CATEGORY_LAUNCHER)
    }

    val resolved: List<ResolveInfo> = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        pm.queryIntentActivities(launcherIntent, PackageManager.ResolveInfoFlags.of(0L))
    } else {
        @Suppress("DEPRECATION")
        pm.queryIntentActivities(launcherIntent, 0)
    }

    val byPackage = LinkedHashMap<String, InstalledAppEntry>()
    for (info in resolved) {
        val pkg = info.activityInfo?.packageName ?: continue
        if (!byPackage.containsKey(pkg)) {
            val label = runCatching { info.loadLabel(pm).toString().trim() }.getOrDefault(pkg)
            byPackage[pkg] = InstalledAppEntry(label = label.ifBlank { pkg }, packageName = pkg)
        }
    }
    return byPackage.values.sortedBy { it.label.lowercase() }
}

class ListInstalledAppsTool(
    private val context: Context,
    private val settings: AppSettings
) : AgentTool {
    override val name: String = "list_installed_apps"
    override val description: String =
        "Liệt kê các ứng dụng đã cài đặt trên điện thoại (tối đa 30 app). Có thể truyền tham số query để tìm gần đúng theo tên app."

    override val parametersSchema: JsonObject = buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {
            putJsonObject("query") {
                put("type", "string")
                put("description", "Từ khóa tìm kiếm tên ứng dụng hoặc package (tùy chọn), ví dụ: zalo, youtube, ngan hang")
            }
        }
        putJsonArray("required") {}
    }

    override suspend fun execute(argsJson: String): String = withContext(Dispatchers.IO) {
        checkScreenControlAllowed(settings)?.let { return@withContext it }

        val obj = runCatching { phoneToolJson.parseToJsonElement(argsJson).jsonObject }.getOrNull()
        val query = obj?.get("query")?.jsonPrimitive?.contentOrNull?.trim().orEmpty()

        val apps = queryLauncherApps(context)
        val filtered = if (query.isEmpty()) {
            apps
        } else {
            apps.filter {
                it.label.contains(query, ignoreCase = true) ||
                    it.packageName.contains(query, ignoreCase = true)
            }
        }.take(30)

        if (filtered.isEmpty()) {
            return@withContext buildJsonObject {
                put("ok", true)
                put("count", 0)
                put("apps", "Không tìm thấy ứng dụng nào khớp với '$query'.")
            }.toString()
        }

        val listing = filtered.joinToString("\n") { "${it.label} -> ${it.packageName}" }
        buildJsonObject {
            put("ok", true)
            put("count", filtered.size)
            put("apps", listing)
        }.toString()
    }
}

class OpenAppTool(
    private val context: Context,
    private val settings: AppSettings
) : AgentTool {
    override val name: String = "open_app"
    override val description: String =
        "Mở một ứng dụng trên điện thoại bằng package_name hoặc app_name, sau đó chờ giao diện tải xong."

    override val parametersSchema: JsonObject = buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {
            putJsonObject("package_name") {
                put("type", "string")
                put("description", "Tên gói đầy đủ của ứng dụng, ví dụ: com.zing.zalo")
            }
            putJsonObject("app_name") {
                put("type", "string")
                put("description", "Tên hiển thị của ứng dụng nếu chưa biết package_name, ví dụ: Zalo")
            }
        }
        putJsonArray("required") {}
    }

    override suspend fun execute(argsJson: String): String {
        checkScreenControlAllowed(settings)?.let { return it }

        val obj = runCatching { phoneToolJson.parseToJsonElement(argsJson).jsonObject }.getOrNull()
            ?: return errorJson("Tham số JSON không hợp lệ.")

        var pkg = obj["package_name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val appName = obj["app_name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()

        if (pkg.isEmpty() && appName.isEmpty()) {
            return errorJson("Cần truyền package_name hoặc app_name.")
        }

        if (pkg.isEmpty()) {
            val apps = withContext(Dispatchers.IO) { queryLauncherApps(context) }
            val matched = apps.firstOrNull { it.label.equals(appName, ignoreCase = true) }
                ?: apps.firstOrNull { it.label.contains(appName, ignoreCase = true) }
                ?: apps.firstOrNull { it.packageName.contains(appName, ignoreCase = true) }
                ?: return errorJson("Không tìm thấy ứng dụng nào có tên '$appName'. Hãy thử gọi list_installed_apps.")
            pkg = matched.packageName
        }

        val launchIntent = context.applicationContext.packageManager.getLaunchIntentForPackage(pkg)
            ?: return errorJson("Không thể tìm thấy Activity khởi chạy cho gói '$pkg'.")

        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)

        val launched = withContext(Dispatchers.Main) {
            runCatching {
                context.applicationContext.startActivity(launchIntent)
            }
        }
        if (launched.isFailure) {
            return errorJson("Lỗi khi mở ứng dụng '$pkg': ${launched.exceptionOrNull()?.message}")
        }

        delay(1200)
        return successJson("Đã mở ứng dụng '$pkg'. Hãy gọi read_screen để xem giao diện hiện tại.")
    }
}

class ReadScreenTool(
    private val settings: AppSettings
) : AgentTool {
    override val name: String = "read_screen"
    override val description: String =
        "Đọc tên ứng dụng hiện tại và danh sách các phần tử giao diện đang hiển thị trên màn hình theo chỉ số [1]..[n]."

    override val parametersSchema: JsonObject = buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {}
        putJsonArray("required") {}
    }

    override suspend fun execute(argsJson: String): String {
        val (service, err) = requireAccessibilityService(settings)
        if (service == null) return err!!

        return service.readCurrentScreen().fold(
            onSuccess = { tree ->
                buildJsonObject {
                    put("ok", true)
                    put("screen", tree)
                }.toString()
            },
            onFailure = { errorJson(it.message ?: "Không thể đọc màn hình hiện tại.") }
        )
    }
}

class TapElementTool(
    private val settings: AppSettings
) : AgentTool {
    override val name: String = "tap_element"
    override val description: String =
        "Bấm vào một phần tử trên màn hình theo index lấy từ read_screen (ưu tiên) hoặc theo tọa độ x, y."

    override val parametersSchema: JsonObject = buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {
            putJsonObject("index") {
                put("type", "integer")
                put("description", "Số thứ tự [index] của phần tử từ lần gọi read_screen gần nhất")
            }
            putJsonObject("x") {
                put("type", "number")
                put("description", "Tọa độ X trên màn hình (chỉ dùng khi không có index)")
            }
            putJsonObject("y") {
                put("type", "number")
                put("description", "Tọa độ Y trên màn hình (chỉ dùng khi không có index)")
            }
        }
        putJsonArray("required") {}
    }

    override suspend fun execute(argsJson: String): String {
        val (service, err) = requireAccessibilityService(settings)
        if (service == null) return err!!

        val obj = runCatching { phoneToolJson.parseToJsonElement(argsJson).jsonObject }.getOrNull()
            ?: return errorJson("Tham số JSON không hợp lệ.")

        val index = obj["index"]?.jsonPrimitive?.intOrNull
        val x = obj["x"]?.jsonPrimitive?.floatOrNull
        val y = obj["y"]?.jsonPrimitive?.floatOrNull

        val result = when {
            index != null -> service.tapByIndex(index)
            x != null && y != null -> service.tapCoordinate(x, y)
            else -> return errorJson("Cần truyền index hoặc cặp tọa độ x, y.")
        }

        return result.fold(
            onSuccess = { msg ->
                delay(700)
                successJson(msg)
            },
            onFailure = { errorJson(it.message ?: "Lỗi khi bấm phần tử.") }
        )
    }
}

class InputTextTool(
    private val settings: AppSettings
) : AgentTool {
    override val name: String = "input_text"
    override val description: String =
        "Nhập văn bản vào ô nhập liệu trên màn hình. Có thể truyền index từ read_screen để tự bấm chọn ô trước khi gõ."

    override val parametersSchema: JsonObject = buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {
            putJsonObject("text") {
                put("type", "string")
                put("description", "Nội dung văn bản cần điền vào ô nhập liệu")
            }
            putJsonObject("index") {
                put("type", "integer")
                put("description", "Số thứ tự [index] của ô nhập liệu từ read_screen (tùy chọn)")
            }
        }
        putJsonArray("required") {
            add(JsonPrimitive("text"))
        }
    }

    override suspend fun execute(argsJson: String): String {
        val (service, err) = requireAccessibilityService(settings)
        if (service == null) return err!!

        val obj = runCatching { phoneToolJson.parseToJsonElement(argsJson).jsonObject }.getOrNull()
            ?: return errorJson("Tham số JSON không hợp lệ.")

        val text = obj["text"]?.jsonPrimitive?.contentOrNull
            ?: return errorJson("Thiếu tham số 'text'.")
        val index = obj["index"]?.jsonPrimitive?.intOrNull

        return service.inputText(index = index, text = text).fold(
            onSuccess = { msg ->
                delay(400)
                successJson(msg)
            },
            onFailure = { errorJson(it.message ?: "Lỗi khi nhập văn bản.") }
        )
    }
}

class SwipeScreenTool(
    private val settings: AppSettings
) : AgentTool {
    override val name: String = "swipe_screen"
    override val description: String =
        "Vuốt/cuộn màn hình theo hướng (up, down, left, right) hoặc theo tọa độ (x1, y1, x2, y2)."

    override val parametersSchema: JsonObject = buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {
            putJsonObject("direction") {
                put("type", "string")
                put("description", "Hướng vuốt: up (cuộn xuống nội dung bên dưới), down (cuộn lên), left, right")
            }
            putJsonObject("x1") { put("type", "number") }
            putJsonObject("y1") { put("type", "number") }
            putJsonObject("x2") { put("type", "number") }
            putJsonObject("y2") { put("type", "number") }
            putJsonObject("duration_ms") {
                put("type", "integer")
                put("description", "Thời lượng vuốt tính bằng mili-giây (mặc định 350)")
            }
        }
        putJsonArray("required") {}
    }

    override suspend fun execute(argsJson: String): String {
        val (service, err) = requireAccessibilityService(settings)
        if (service == null) return err!!

        val obj = runCatching { phoneToolJson.parseToJsonElement(argsJson).jsonObject }.getOrNull()
            ?: return errorJson("Tham số JSON không hợp lệ.")

        val direction = obj["direction"]?.jsonPrimitive?.contentOrNull
        val x1 = obj["x1"]?.jsonPrimitive?.floatOrNull
        val y1 = obj["y1"]?.jsonPrimitive?.floatOrNull
        val x2 = obj["x2"]?.jsonPrimitive?.floatOrNull
        val y2 = obj["y2"]?.jsonPrimitive?.floatOrNull
        val durationMs = obj["duration_ms"]?.jsonPrimitive?.longOrNull ?: 350L

        return service.swipe(
            direction = direction,
            x1 = x1,
            y1 = y1,
            x2 = x2,
            y2 = y2,
            durationMs = durationMs
        ).fold(
            onSuccess = { msg ->
                delay(600)
                successJson(msg)
            },
            onFailure = { errorJson(it.message ?: "Lỗi khi vuốt màn hình.") }
        )
    }
}

class GlobalActionTool(
    private val settings: AppSettings
) : AgentTool {
    override val name: String = "global_action"
    override val description: String =
        "Thực hiện điều hướng hệ thống Android: back (quay lại), home (màn hình chính), recents (đa nhiệm), notifications (thanh thông báo)."

    override val parametersSchema: JsonObject = buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {
            putJsonObject("action") {
                put("type", "string")
                put("description", "Một trong các giá trị: back, home, recents, notifications")
            }
        }
        putJsonArray("required") {
            add(JsonPrimitive("action"))
        }
    }

    override suspend fun execute(argsJson: String): String {
        val (service, err) = requireAccessibilityService(settings)
        if (service == null) return err!!

        val obj = runCatching { phoneToolJson.parseToJsonElement(argsJson).jsonObject }.getOrNull()
            ?: return errorJson("Tham số JSON không hợp lệ.")

        val action = obj["action"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (action.isEmpty()) {
            return errorJson("Thiếu tham số 'action' (back, home, recents, notifications).")
        }

        return service.performGlobal(action).fold(
            onSuccess = { msg ->
                delay(500)
                successJson(msg)
            },
            onFailure = { errorJson(it.message ?: "Lỗi khi thực hiện hành động hệ thống.") }
        )
    }
}
