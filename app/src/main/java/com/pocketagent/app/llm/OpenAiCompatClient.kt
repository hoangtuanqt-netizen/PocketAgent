package com.pocketagent.app.llm

import com.pocketagent.app.data.prefs.ProviderPreset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.job
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

@Serializable
data class ToolCallData(
    val id: String,
    val type: String = "function",
    val function: ToolCallFunctionData
)

@Serializable
data class ToolCallFunctionData(
    val name: String,
    val arguments: String
)

sealed interface StreamEvent {
    data class TextDelta(val text: String) : StreamEvent
    data class ToolCallChunk(
        val index: Int,
        val id: String?,
        val name: String?,
        val argumentsDelta: String?
    ) : StreamEvent
    data class Finished(val finishReason: String?) : StreamEvent
    data class Error(val message: String, val cause: Throwable? = null) : StreamEvent
}

class OpenAiCompatClient(
    private val httpClient: OkHttpClient = defaultHttpClient()
) {
    val json: Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun streamChatCompletion(
        providerPreset: ProviderPreset,
        baseUrl: String,
        apiKey: String,
        modelId: String,
        messages: JsonArray,
        tools: JsonArray? = null
    ): Flow<StreamEvent> = flow {
        val normalizedBase = baseUrl.trim().trimEnd('/')
        if (normalizedBase.isEmpty()) {
            emit(StreamEvent.Error("Base URL chưa được cấu hình. Vui lòng kiểm tra mục Cài đặt."))
            return@flow
        }
        if (modelId.trim().isEmpty()) {
            emit(StreamEvent.Error("Model ID chưa được cấu hình. Vui lòng kiểm tra mục Cài đặt."))
            return@flow
        }

        val payload = buildJsonObject {
            put("model", modelId.trim())
            put("messages", messages)
            put("stream", true)
            if (tools != null && tools.isNotEmpty()) {
                put("tools", tools)
                put("tool_choice", JsonPrimitive("auto"))
            }
        }

        val endpoint = "$normalizedBase/chat/completions"
        val requestBuilder = Request.Builder()
            .url(endpoint)
            .header("Content-Type", "application/json")
            .header("Accept", "text/event-stream")
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))

        if (apiKey.isNotBlank()) {
            requestBuilder.header("Authorization", "Bearer ${apiKey.trim()}")
        }

        if (providerPreset == ProviderPreset.OPENROUTER || normalizedBase.contains("openrouter.ai", ignoreCase = true)) {
            requestBuilder.header("HTTP-Referer", "https://pocketagent.local")
            requestBuilder.header("X-Title", "PocketAgent")
        }

        val call = httpClient.newCall(requestBuilder.build())
        val completionHandle = currentCoroutineContext().job.invokeOnCompletion {
            if (!call.isCanceled()) {
                call.cancel()
            }
        }

        try {
            call.execute().use { response ->
                if (!response.isSuccessful) {
                    val errorBody = runCatching { response.body?.string() }.getOrNull().orEmpty()
                    val snippet = errorBody.take(400).ifBlank { response.message }
                    emit(StreamEvent.Error("HTTP ${response.code}: $snippet"))
                    return@flow
                }

                val body = response.body
                if (body == null) {
                    emit(StreamEvent.Error("Phản hồi rỗng từ máy chủ LLM."))
                    return@flow
                }

                val source = body.source()
                var lastFinishReason: String? = null
                var emittedFinish = false

                while (!source.exhausted()) {
                    currentCoroutineContext().ensureActive()
                    val line = source.readUtf8Line() ?: break
                    val trimmed = line.trim()
                    if (trimmed.isEmpty() || trimmed.startsWith(":")) continue
                    if (!trimmed.startsWith("data:")) continue

                    val data = trimmed.removePrefix("data:").trim()
                    if (data == "[DONE]") {
                        if (!emittedFinish) {
                            emittedFinish = true
                            emit(StreamEvent.Finished(lastFinishReason))
                        }
                        break
                    }

                    val rootObj = runCatching { json.parseToJsonElement(data).jsonObject }.getOrNull()
                        ?: continue

                    val errorObj = rootObj["error"]
                    if (errorObj != null) {
                        val errMsg = runCatching {
                            errorObj.jsonObject["message"]?.jsonPrimitive?.contentOrNull
                        }.getOrNull() ?: errorObj.toString()
                        emit(StreamEvent.Error("Lỗi từ API: $errMsg"))
                        return@flow
                    }

                    val choices = rootObj["choices"]?.jsonArray ?: continue
                    if (choices.isEmpty()) continue
                    val firstChoice = choices[0].jsonObject

                    val finishReason = firstChoice["finish_reason"]?.jsonPrimitive?.contentOrNull
                    if (!finishReason.isNullOrBlank()) {
                        lastFinishReason = finishReason
                    }

                    val delta = firstChoice["delta"]?.jsonObject ?: continue

                    val contentDelta = delta["content"]?.jsonPrimitive?.contentOrNull
                    if (!contentDelta.isNullOrEmpty()) {
                        emit(StreamEvent.TextDelta(contentDelta))
                    }

                    val toolCalls = delta["tool_calls"]?.jsonArray
                    if (toolCalls != null) {
                        for (element in toolCalls) {
                            val tcObj = element.jsonObject
                            val index = tcObj["index"]?.jsonPrimitive?.intOrNull ?: 0
                            val id = tcObj["id"]?.jsonPrimitive?.contentOrNull
                            val fnObj = tcObj["function"]?.jsonObject
                            val fnName = fnObj?.get("name")?.jsonPrimitive?.contentOrNull
                            val fnArgs = fnObj?.get("arguments")?.jsonPrimitive?.contentOrNull
                            emit(
                                StreamEvent.ToolCallChunk(
                                    index = index,
                                    id = id,
                                    name = fnName,
                                    argumentsDelta = fnArgs
                                )
                            )
                        }
                    }
                }

                if (!emittedFinish) {
                    emit(StreamEvent.Finished(lastFinishReason))
                }
            }
        } catch (e: IOException) {
            if (!call.isCanceled()) {
                emit(StreamEvent.Error("Lỗi kết nối mạng: ${e.message ?: e.javaClass.simpleName}", e))
            }
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            emit(StreamEvent.Error("Lỗi xử lý luồng phản hồi: ${e.message ?: e.javaClass.simpleName}", e))
        } finally {
            completionHandle.dispose()
        }
    }.flowOn(Dispatchers.IO)

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        fun defaultHttpClient(): OkHttpClient {
            return OkHttpClient.Builder()
                .connectTimeout(30, TimeUnit.SECONDS)
                .readTimeout(120, TimeUnit.SECONDS)
                .writeTimeout(60, TimeUnit.SECONDS)
                .build()
        }
    }
}
