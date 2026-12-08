package com.pocketagent.app.mcp

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okio.BufferedSource
import java.util.concurrent.TimeUnit

class McpClient(baseHttpClient: OkHttpClient) {

    private val client: OkHttpClient = baseHttpClient.newBuilder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .build()

    val json: Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    suspend fun listTools(server: McpServerConfig): Result<List<McpToolInfo>> =
        withContext(Dispatchers.IO) {
            val rpcResult = executeMcpRequest(
                server = server,
                method = "tools/list",
                params = buildJsonObject {}
            )
            rpcResult.mapCatching { resultObj ->
                val toolsArray = resultObj["tools"]?.jsonArray ?: return@mapCatching emptyList()
                toolsArray.mapNotNull { element ->
                    val toolObj = runCatching { element.jsonObject }.getOrNull() ?: return@mapNotNull null
                    val name = toolObj["name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                    if (name.isEmpty()) return@mapNotNull null
                    val desc = toolObj["description"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                    val rawSchema = runCatching { toolObj["inputSchema"]?.jsonObject }.getOrNull()
                    val safeSchema = normalizeInputSchema(rawSchema)
                    McpToolInfo(
                        name = name,
                        description = desc,
                        inputSchema = safeSchema
                    )
                }
            }
        }

    suspend fun callTool(
        server: McpServerConfig,
        toolName: String,
        arguments: JsonObject
    ): Result<String> = withContext(Dispatchers.IO) {
        val params = buildJsonObject {
            put("name", toolName)
            put("arguments", arguments)
        }
        val rpcResult = executeMcpRequest(
            server = server,
            method = "tools/call",
            params = params
        )
        rpcResult.mapCatching { resultObj ->
            val contentArray = runCatching { resultObj["content"]?.jsonArray }.getOrNull()
            if (contentArray != null && contentArray.isNotEmpty()) {
                val texts = contentArray.mapNotNull { item ->
                    val obj = runCatching { item.jsonObject }.getOrNull() ?: return@mapNotNull item.toString()
                    obj["text"]?.jsonPrimitive?.contentOrNull
                        ?: obj["data"]?.jsonPrimitive?.contentOrNull
                        ?: obj.toString()
                }
                texts.joinToString("\n").ifBlank { resultObj.toString() }
            } else {
                resultObj.toString()
            }
        }
    }

    private suspend fun executeMcpRequest(
        server: McpServerConfig,
        method: String,
        params: JsonObject
    ): Result<JsonObject> {
        val url = server.url.trim()
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            return Result.failure(IllegalArgumentException("URL MCP Server phải bắt đầu bằng http:// hoặc https://"))
        }

        return if (server.transport.equals(McpServerConfig.TRANSPORT_SSE, ignoreCase = true)) {
            executeViaLegacySse(server, method, params)
        } else {
            executeViaStreamableHttp(server, method, params)
        }
    }

    private suspend fun executeViaStreamableHttp(
        server: McpServerConfig,
        method: String,
        params: JsonObject
    ): Result<JsonObject> {
        return try {
            val initPayload = buildInitializeRequest(id = 1)
            val initResp = postStreamableJsonRpc(
                url = server.url.trim(),
                authHeader = server.authHeader,
                sessionId = null,
                payload = initPayload
            )
            if (initResp.isFailure) {
                return Result.failure(initResp.exceptionOrNull() ?: IllegalStateException("Khởi tạo MCP thất bại."))
            }
            val sessionId = initResp.getOrThrow().sessionId

            // Step 2: notifications/initialized (best-effort)
            val notifPayload = buildJsonObject {
                put("jsonrpc", "2.0")
                put("method", "notifications/initialized")
            }
            runCatching {
                postNotification(
                    url = server.url.trim(),
                    authHeader = server.authHeader,
                    sessionId = sessionId,
                    payload = notifPayload
                )
            }

            // Step 3: actual method call (tools/list or tools/call)
            val callPayload = buildJsonObject {
                put("jsonrpc", "2.0")
                put("id", 2)
                put("method", method)
                put("params", params)
            }
            val callResp = postStreamableJsonRpc(
                url = server.url.trim(),
                authHeader = server.authHeader,
                sessionId = sessionId,
                payload = callPayload
            )
            callResp.mapCatching { extractRpcResult(it.rpcObject) }
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            Result.failure(IllegalStateException("Lỗi kết nối MCP Streamable HTTP: ${e.message ?: e.javaClass.simpleName}", e))
        }
    }

    private suspend fun executeViaLegacySse(
        server: McpServerConfig,
        method: String,
        params: JsonObject
    ): Result<JsonObject> {
        val sseUrl = server.url.trim()
        val baseHttpUrl = sseUrl.toHttpUrlOrNull()
            ?: return Result.failure(IllegalArgumentException("URL SSE không hợp lệ: $sseUrl"))

        val requestBuilder = Request.Builder()
            .url(baseHttpUrl)
            .header("Accept", "text/event-stream")
            .get()
        applyAuthHeader(requestBuilder, server.authHeader)

        val call = client.newCall(requestBuilder.build())
        val cancelHandle = currentCoroutineContext().job.invokeOnCompletion {
            if (!call.isCanceled()) call.cancel()
        }

        return try {
            call.execute().use { response ->
                if (!response.isSuccessful) {
                    return Result.failure(IllegalStateException("MCP SSE HTTP ${response.code}: ${response.message}"))
                }
                val source = response.body?.source()
                    ?: return Result.failure(IllegalStateException("Luồng SSE từ MCP Server bị rỗng."))

                val endpointRaw = readNextSseEndpoint(source)
                    ?: return Result.failure(IllegalStateException("Không nhận được sự kiện 'endpoint' từ MCP SSE Server."))

                val postUrl = baseHttpUrl.resolve(endpointRaw)?.toString()
                    ?: return Result.failure(IllegalStateException("Không thể phân giải endpoint MCP: $endpointRaw"))

                // 1. Send initialize
                postSseMessage(postUrl, server.authHeader, buildInitializeRequest(id = 1))
                val initRpc = readSseJsonRpcById(source, targetId = 1)
                    ?: return Result.failure(IllegalStateException("Không nhận được phản hồi initialize trên luồng SSE."))
                extractRpcResult(initRpc) // validate no error

                // 2. Send notifications/initialized
                val notifPayload = buildJsonObject {
                    put("jsonrpc", "2.0")
                    put("method", "notifications/initialized")
                }
                runCatching { postSseMessage(postUrl, server.authHeader, notifPayload) }

                // 3. Send actual method
                val callPayload = buildJsonObject {
                    put("jsonrpc", "2.0")
                    put("id", 2)
                    put("method", method)
                    put("params", params)
                }
                postSseMessage(postUrl, server.authHeader, callPayload)
                val targetRpc = readSseJsonRpcById(source, targetId = 2)
                    ?: return Result.failure(IllegalStateException("Không nhận được kết quả '$method' trên luồng SSE."))

                Result.success(extractRpcResult(targetRpc))
            }
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            Result.failure(IllegalStateException("Lỗi kết nối MCP SSE: ${e.message ?: e.javaClass.simpleName}", e))
        } finally {
            cancelHandle.dispose()
        }
    }

    private data class StreamableResponse(
        val sessionId: String?,
        val rpcObject: JsonObject
    )

    private suspend fun postStreamableJsonRpc(
        url: String,
        authHeader: String?,
        sessionId: String?,
        payload: JsonObject
    ): Result<StreamableResponse> {
        val builder = Request.Builder()
            .url(url)
            .header("Content-Type", "application/json")
            .header("Accept", "application/json, text/event-stream")
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))

        if (!sessionId.isNullOrBlank()) {
            builder.header("Mcp-Session-Id", sessionId)
        }
        applyAuthHeader(builder, authHeader)

        val call = client.newCall(builder.build())
        val cancelHandle = currentCoroutineContext().job.invokeOnCompletion {
            if (!call.isCanceled()) call.cancel()
        }

        return try {
            call.execute().use { response ->
                val returnedSessionId = response.header("Mcp-Session-Id") ?: sessionId
                val contentType = response.header("Content-Type").orEmpty()
                val rawBody = response.body?.string().orEmpty()

                if (!response.isSuccessful) {
                    val snippet = rawBody.take(300).ifBlank { response.message }
                    return Result.failure(IllegalStateException("MCP HTTP ${response.code}: $snippet"))
                }

                val rpcObj = if (contentType.contains("text/event-stream", ignoreCase = true)) {
                    parseFirstJsonRpcFromSseBody(rawBody)
                        ?: return Result.failure(IllegalStateException("Không đọc được JSON-RPC từ phản hồi SSE."))
                } else {
                    runCatching { json.parseToJsonElement(rawBody).jsonObject }.getOrNull()
                        ?: return Result.failure(IllegalStateException("Phản hồi JSON không hợp lệ từ MCP Server."))
                }

                Result.success(StreamableResponse(sessionId = returnedSessionId, rpcObject = rpcObj))
            }
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            Result.failure(e)
        } finally {
            cancelHandle.dispose()
        }
    }

    private fun postNotification(
        url: String,
        authHeader: String?,
        sessionId: String?,
        payload: JsonObject
    ) {
        val builder = Request.Builder()
            .url(url)
            .header("Content-Type", "application/json")
            .header("Accept", "application/json, text/event-stream")
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
        if (!sessionId.isNullOrBlank()) {
            builder.header("Mcp-Session-Id", sessionId)
        }
        applyAuthHeader(builder, authHeader)
        client.newCall(builder.build()).execute().use { /* ignore 202/204 */ }
    }

    private fun postSseMessage(
        url: String,
        authHeader: String?,
        payload: JsonObject
    ) {
        val builder = Request.Builder()
            .url(url)
            .header("Content-Type", "application/json")
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
        applyAuthHeader(builder, authHeader)
        client.newCall(builder.build()).execute().use { resp ->
            if (!resp.isSuccessful && resp.code != 202) {
                val snippet = resp.body?.string().orEmpty().take(200)
                throw IllegalStateException("Gửi lệnh SSE HTTP ${resp.code}: $snippet")
            }
        }
    }

    private suspend fun readNextSseEndpoint(source: BufferedSource): String? {
        var currentEvent = ""
        val dataLines = mutableListOf<String>()

        while (!source.exhausted()) {
            currentCoroutineContext().ensureActive()
            val line = source.readUtf8Line() ?: break
            when {
                line.startsWith("event:") -> {
                    currentEvent = line.removePrefix("event:").trim()
                }
                line.startsWith("data:") -> {
                    dataLines.add(line.removePrefix("data:").trim())
                }
                line.isBlank() -> {
                    if (dataLines.isNotEmpty()) {
                        val combined = dataLines.joinToString("\n").trim()
                        if (currentEvent == "endpoint" || (!combined.startsWith("{") && combined.isNotEmpty())) {
                            return combined
                        }
                        currentEvent = ""
                        dataLines.clear()
                    }
                }
            }
        }
        return null
    }

    private suspend fun readSseJsonRpcById(source: BufferedSource, targetId: Int): JsonObject? {
        val dataLines = mutableListOf<String>()
        while (!source.exhausted()) {
            currentCoroutineContext().ensureActive()
            val line = source.readUtf8Line() ?: break
            when {
                line.startsWith("data:") -> {
                    dataLines.add(line.removePrefix("data:").trim())
                }
                line.isBlank() -> {
                    if (dataLines.isNotEmpty()) {
                        val payload = dataLines.joinToString("\n").trim()
                        dataLines.clear()
                        val obj = runCatching { json.parseToJsonElement(payload).jsonObject }.getOrNull()
                        if (obj != null) {
                            val idVal = obj["id"]?.jsonPrimitive?.intOrNull
                            if (idVal == targetId) return obj
                        }
                    }
                }
            }
        }
        return null
    }

    private fun parseFirstJsonRpcFromSseBody(rawBody: String): JsonObject? {
        var candidate: JsonObject? = null
        val dataBuffer = StringBuilder()

        fun flushBuffer() {
            val text = dataBuffer.toString().trim()
            dataBuffer.setLength(0)
            if (text.isEmpty() || text == "[DONE]") return
            val obj = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull() ?: return
            if (obj.containsKey("result") || obj.containsKey("error")) {
                candidate = obj
            } else if (candidate == null) {
                candidate = obj
            }
        }

        for (line in rawBody.lineSequence()) {
            when {
                line.startsWith("data:") -> {
                    if (dataBuffer.isNotEmpty()) dataBuffer.append('\n')
                    dataBuffer.append(line.removePrefix("data:").trim())
                }
                line.isBlank() -> flushBuffer()
            }
        }
        flushBuffer()
        return candidate
    }

    private fun extractRpcResult(rpcObj: JsonObject): JsonObject {
        val errorEl: JsonElement? = rpcObj["error"]
        if (errorEl != null) {
            val errMsg = runCatching {
                errorEl.jsonObject["message"]?.jsonPrimitive?.contentOrNull
            }.getOrNull() ?: errorEl.toString()
            throw IllegalStateException("MCP Server trả lỗi: $errMsg")
        }
        return runCatching { rpcObj["result"]?.jsonObject }.getOrNull()
            ?: throw IllegalStateException("Phản hồi MCP thiếu trường 'result'.")
    }

    private fun buildInitializeRequest(id: Int): JsonObject = buildJsonObject {
        put("jsonrpc", "2.0")
        put("id", id)
        put("method", "initialize")
        putJsonObject("params") {
            put("protocolVersion", MCP_PROTOCOL_VERSION)
            putJsonObject("capabilities") {}
            putJsonObject("clientInfo") {
                put("name", "PocketAgent")
                put("version", "0.4.0")
            }
        }
    }

    private fun applyAuthHeader(builder: Request.Builder, authHeader: String?) {
        val raw = authHeader?.trim().orEmpty()
        if (raw.isEmpty()) return
        val colonIdx = raw.indexOf(':')
        if (colonIdx > 0 && !raw.startsWith("Bearer ", ignoreCase = true) && !raw.startsWith("Basic ", ignoreCase = true)) {
            val key = raw.substring(0, colonIdx).trim()
            val value = raw.substring(colonIdx + 1).trim()
            if (key.isNotEmpty() && value.isNotEmpty()) {
                builder.header(key, value)
                return
            }
        }
        builder.header("Authorization", raw)
    }

    private fun normalizeInputSchema(raw: JsonObject?): JsonObject {
        if (raw == null) return McpToolInfo.defaultEmptySchema()
        if (raw.containsKey("type")) return raw
        return buildJsonObject {
            put("type", "object")
            for ((k, v) in raw) {
                put(k, v)
            }
        }
    }

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private const val MCP_PROTOCOL_VERSION = "2024-11-05"
    }
}
