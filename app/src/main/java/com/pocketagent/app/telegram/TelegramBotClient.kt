package com.pocketagent.app.telegram

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

@Serializable
data class TelegramBotInfo(
    val id: Long,
    val username: String? = null,
    @SerialName("first_name") val firstName: String? = null
)

@Serializable
data class TelegramUpdate(
    @SerialName("update_id") val updateId: Long,
    val message: TelegramMessage? = null
)

@Serializable
data class TelegramMessage(
    @SerialName("message_id") val messageId: Long,
    val chat: TelegramChat,
    val text: String? = null,
    val from: TelegramUser? = null
)

@Serializable
data class TelegramChat(
    val id: Long,
    val type: String? = null,
    val username: String? = null
)

@Serializable
data class TelegramUser(
    val id: Long,
    val username: String? = null,
    @SerialName("first_name") val firstName: String? = null
)

class TelegramBotClient(baseHttpClient: OkHttpClient) {

    private val pollingClient: OkHttpClient = baseHttpClient.newBuilder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(35, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .build()

    private val json = Json {
        ignoreUnknownKeys = true
    }

    suspend fun getMe(token: String): Result<TelegramBotInfo> = withContext(Dispatchers.IO) {
        val cleanToken = token.trim()
        if (cleanToken.isEmpty()) {
            return@withContext Result.failure(IllegalArgumentException("Bot Token đang trống."))
        }
        executeGet("https://api.telegram.org/bot$cleanToken/getMe").mapCatching { root ->
            val resultEl = root["result"] ?: error("Phản hồi thiếu trường result.")
            json.decodeFromJsonElement(TelegramBotInfo.serializer(), resultEl)
        }
    }

    suspend fun getUpdates(
        token: String,
        offset: Long,
        timeoutSec: Int = 25
    ): Result<List<TelegramUpdate>> = withContext(Dispatchers.IO) {
        val cleanToken = token.trim()
        if (cleanToken.isEmpty()) {
            return@withContext Result.failure(IllegalArgumentException("Bot Token đang trống."))
        }
        val url = "https://api.telegram.org/bot$cleanToken/getUpdates?offset=$offset&timeout=$timeoutSec&allowed_updates=%5B%22message%22%5D"
        executeGet(url).mapCatching { root ->
            val resultEl = root["result"] ?: return@mapCatching emptyList()
            json.decodeFromJsonElement(ListSerializer(TelegramUpdate.serializer()), resultEl)
        }
    }

    suspend fun sendChatAction(
        token: String,
        chatId: Long,
        action: String = "typing"
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val cleanToken = token.trim()
        if (cleanToken.isEmpty()) return@withContext Result.failure(IllegalArgumentException("Bot Token đang trống."))
        val body = buildJsonObject {
            put("chat_id", chatId)
            put("action", action)
        }
        executePost("https://api.telegram.org/bot$cleanToken/sendChatAction", body).map { Unit }
    }

    suspend fun sendMessage(
        token: String,
        chatId: Long,
        text: String
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val cleanToken = token.trim()
        if (cleanToken.isEmpty()) return@withContext Result.failure(IllegalArgumentException("Bot Token đang trống."))

        val chunks = splitIntoChunks(text.ifBlank { "(Không có nội dung)" }, MAX_CHUNK_LEN)
        for (chunk in chunks) {
            currentCoroutineContext().ensureActive()
            val body = buildJsonObject {
                put("chat_id", chatId)
                put("text", chunk)
            }
            val res = executePost("https://api.telegram.org/bot$cleanToken/sendMessage", body)
            if (res.isFailure) {
                return@withContext Result.failure(res.exceptionOrNull() ?: IllegalStateException("Gửi tin nhắn Telegram thất bại."))
            }
        }
        Result.success(Unit)
    }

    private suspend fun executeGet(url: String): Result<JsonObject> {
        val request = Request.Builder().url(url).get().build()
        return executeJsonCall(request)
    }

    private suspend fun executePost(url: String, payload: JsonObject): Result<JsonObject> {
        val request = Request.Builder()
            .url(url)
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
            .build()
        return executeJsonCall(request)
    }

    private suspend fun executeJsonCall(request: Request): Result<JsonObject> {
        val call = pollingClient.newCall(request)
        val handle = currentCoroutineContext().job.invokeOnCompletion {
            if (!call.isCanceled()) call.cancel()
        }
        return try {
            call.execute().use { response ->
                val raw = response.body?.string().orEmpty()
                val root = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull()
                if (!response.isSuccessful) {
                    val desc = root?.get("description")?.jsonPrimitive?.contentOrNull
                        ?: raw.take(200).ifBlank { response.message }
                    return Result.failure(IllegalStateException("Telegram HTTP ${response.code}: $desc"))
                }
                if (root == null) {
                    return Result.failure(IllegalStateException("Phản hồi JSON không hợp lệ từ Telegram."))
                }
                val ok = root["ok"]?.jsonPrimitive?.booleanOrNull == true
                if (!ok) {
                    val desc = root["description"]?.jsonPrimitive?.contentOrNull ?: "Lỗi Telegram API"
                    return Result.failure(IllegalStateException(desc))
                }
                Result.success(root)
            }
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            Result.failure(e)
        } finally {
            handle.dispose()
        }
    }

    private fun splitIntoChunks(text: String, maxLen: Int): List<String> {
        if (text.length <= maxLen) return listOf(text)
        val chunks = mutableListOf<String>()
        var start = 0
        while (start < text.length) {
            val end = (start + maxLen).coerceAtMost(text.length)
            if (end == text.length) {
                chunks.add(text.substring(start, end))
                break
            }
            val splitAt = text.lastIndexOf('\n', end - 1)
            val cut = if (splitAt > start + maxLen / 2) splitAt + 1 else end
            chunks.add(text.substring(start, cut))
            start = cut
        }
        return chunks
    }

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private const val MAX_CHUNK_LEN = 3900
    }
}
