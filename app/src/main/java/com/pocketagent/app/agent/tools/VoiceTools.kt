package com.pocketagent.app.agent.tools

import com.pocketagent.app.agent.AgentTool
import com.pocketagent.app.voice.VoiceOutputManager
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

private val voiceToolJson = Json { ignoreUnknownKeys = true }

class SpeakAloudTool(
    private val voiceOutputManager: VoiceOutputManager
) : AgentTool {
    override val name: String = "speak_aloud"
    override val description: String =
        "Đọc thành tiếng một đoạn nội dung tiếng Việt ra loa điện thoại hoặc tai nghe Bluetooth bằng bộ đọc giọng nói tích hợp sẵn (TTS)."

    override val parametersSchema: JsonObject = buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {
            putJsonObject("text") {
                put("type", "string")
                put("description", "Nội dung cần đọc thành tiếng")
            }
        }
        putJsonArray("required") {
            add(JsonPrimitive("text"))
        }
    }

    override suspend fun execute(argsJson: String): String {
        val obj = runCatching { voiceToolJson.parseToJsonElement(argsJson).jsonObject }.getOrNull()
            ?: return """{"ok":false,"error":"Tham số JSON không hợp lệ."}"""

        val text = obj["text"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (text.isEmpty()) {
            return """{"ok":false,"error":"Nội dung text cần đọc không được để trống."}"""
        }

        voiceOutputManager.speak(text, flush = true)
        return buildJsonObject {
            put("ok", true)
            put("message", "Đang phát giọng nói tiếng Việt (${text.length} ký tự).")
        }.toString()
    }
}
