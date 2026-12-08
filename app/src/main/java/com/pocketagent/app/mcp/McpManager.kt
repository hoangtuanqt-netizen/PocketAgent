package com.pocketagent.app.mcp

import com.pocketagent.app.agent.AgentTool
import com.pocketagent.app.data.db.AgentDbHelper
import com.pocketagent.app.data.db.McpServerRecord
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject

data class McpServerUiItem(
    val record: McpServerRecord,
    val cachedToolCount: Int
)

class McpManager(
    private val dbHelper: AgentDbHelper,
    private val mcpClient: McpClient
) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val _servers = MutableStateFlow<List<McpServerUiItem>>(emptyList())
    val servers: StateFlow<List<McpServerUiItem>> = _servers.asStateFlow()

    @Volatile
    private var activeToolsCache: List<AgentTool> = emptyList()

    init {
        reloadFromDb()
    }

    fun reloadFromDb() {
        val records = dbHelper.getAllMcpServers()
        val uiItems = mutableListOf<McpServerUiItem>()
        val dynamicTools = mutableListOf<AgentTool>()

        for (record in records) {
            val parsedTools = decodeCachedTools(record.cachedToolsJson)
            uiItems.add(McpServerUiItem(record = record, cachedToolCount = parsedTools.size))
            if (record.enabled) {
                val config = record.toConfig()
                for (toolInfo in parsedTools) {
                    dynamicTools.add(wrapAsAgentTool(config, toolInfo))
                }
            }
        }

        activeToolsCache = dynamicTools
        _servers.value = uiItems
    }

    fun getActiveMcpTools(): List<AgentTool> = activeToolsCache

    suspend fun addServer(
        name: String,
        url: String,
        transport: String,
        authHeader: String?
    ): McpServerRecord = withContext(Dispatchers.IO) {
        val created = dbHelper.insertMcpServer(
            name = name,
            url = url,
            transport = transport,
            authHeader = authHeader,
            enabled = true
        )
        reloadFromDb()
        created
    }

    suspend fun updateServer(
        id: Long,
        name: String,
        url: String,
        transport: String,
        authHeader: String?,
        enabled: Boolean
    ) = withContext(Dispatchers.IO) {
        dbHelper.updateMcpServer(
            id = id,
            name = name,
            url = url,
            transport = transport,
            authHeader = authHeader,
            enabled = enabled
        )
        reloadFromDb()
    }

    suspend fun setServerEnabled(id: Long, enabled: Boolean) = withContext(Dispatchers.IO) {
        dbHelper.setMcpServerEnabled(id, enabled)
        reloadFromDb()
    }

    suspend fun deleteServer(id: Long) = withContext(Dispatchers.IO) {
        dbHelper.deleteMcpServer(id)
        reloadFromDb()
    }

    suspend fun syncServer(serverId: Long): Result<Int> = withContext(Dispatchers.IO) {
        val record = dbHelper.getMcpServerById(serverId)
            ?: return@withContext Result.failure(IllegalArgumentException("Không tìm thấy MCP Server #$serverId."))

        val result = mcpClient.listTools(record.toConfig())
        result.map { tools ->
            val encoded = json.encodeToString(ListSerializer(McpToolInfo.serializer()), tools)
            dbHelper.updateMcpServerCache(serverId, encoded, System.currentTimeMillis())
            reloadFromDb()
            tools.size
        }
    }

    private fun wrapAsAgentTool(server: McpServerConfig, toolInfo: McpToolInfo): AgentTool {
        val sanitizedName = sanitizeMcpToolName(server.id, toolInfo.name)
        val combinedDesc = "[MCP: ${server.name}] ${toolInfo.description}".trim()

        return object : AgentTool {
            override val name: String = sanitizedName
            override val description: String = combinedDesc
            override val parametersSchema: JsonObject = toolInfo.inputSchema

            override suspend fun execute(argsJson: String): String {
                val parsedArgs = runCatching {
                    json.parseToJsonElement(argsJson.ifBlank { "{}" }).jsonObject
                }.getOrElse { buildJsonObject {} }

                return mcpClient.callTool(
                    server = server,
                    toolName = toolInfo.name,
                    arguments = parsedArgs
                ).fold(
                    onSuccess = { output ->
                        if (output.length > MAX_MCP_RESULT_CHARS) {
                            output.take(MAX_MCP_RESULT_CHARS) + "\n...[đã rút gọn]"
                        } else {
                            output
                        }
                    },
                    onFailure = { err ->
                        """{"ok":false,"error":"MCP ${server.name}/${toolInfo.name}: ${err.message}"}"""
                    }
                )
            }
        }
    }

    private fun decodeCachedTools(rawJson: String?): List<McpToolInfo> {
        if (rawJson.isNullOrBlank()) return emptyList()
        return runCatching {
            json.decodeFromString(ListSerializer(McpToolInfo.serializer()), rawJson)
        }.getOrDefault(emptyList())
    }

    private fun McpServerRecord.toConfig(): McpServerConfig = McpServerConfig(
        id = id,
        name = name,
        url = url,
        transport = transport,
        authHeader = authHeader,
        enabled = enabled
    )

    companion object {
        private const val MAX_TOOL_NAME_LEN = 64
        private const val MAX_MCP_RESULT_CHARS = 8000

        fun sanitizeMcpToolName(serverId: Long, rawToolName: String): String {
            val prefix = "mcp_${serverId}_"
            val cleaned = rawToolName
                .replace(Regex("[^a-zA-Z0-9_-]"), "_")
                .trim('_')
                .ifEmpty { "tool" }
            val full = prefix + cleaned
            return if (full.length > MAX_TOOL_NAME_LEN) full.take(MAX_TOOL_NAME_LEN) else full
        }
    }
}
