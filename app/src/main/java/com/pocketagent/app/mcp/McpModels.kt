package com.pocketagent.app.mcp

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

@Serializable
data class McpServerConfig(
    val id: Long,
    val name: String,
    val url: String,
    val transport: String = TRANSPORT_STREAMABLE_HTTP,
    val authHeader: String? = null,
    val enabled: Boolean = true
) {
    companion object {
        const val TRANSPORT_STREAMABLE_HTTP = "streamable_http"
        const val TRANSPORT_SSE = "sse"
    }
}

@Serializable
data class McpToolInfo(
    val name: String,
    val description: String = "",
    val inputSchema: JsonObject = defaultEmptySchema()
) {
    companion object {
        fun defaultEmptySchema(): JsonObject = buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {}
        }
    }
}
