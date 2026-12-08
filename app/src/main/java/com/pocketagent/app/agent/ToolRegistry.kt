package com.pocketagent.app.agent

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

interface AgentTool {
    val name: String
    val description: String
    val parametersSchema: JsonObject
    suspend fun execute(argsJson: String): String
}

class ToolRegistry {
    private val tools = LinkedHashMap<String, AgentTool>()
    private var dynamicToolProvider: (() -> List<AgentTool>)? = null

    fun register(tool: AgentTool) {
        tools[tool.name] = tool
    }

    fun setDynamicToolProvider(provider: () -> List<AgentTool>) {
        dynamicToolProvider = provider
    }

    fun get(name: String): AgentTool? {
        tools[name]?.let { return it }
        return dynamicToolProvider?.invoke()?.firstOrNull { it.name == name }
    }

    fun listAll(): List<AgentTool> {
        val merged = LinkedHashMap<String, AgentTool>(tools)
        val dynamic = dynamicToolProvider?.invoke().orEmpty()
        for (tool in dynamic) {
            if (!merged.containsKey(tool.name)) {
                merged[tool.name] = tool
            }
        }
        return merged.values.toList()
    }

    fun toOpenAiToolsJson(): JsonArray {
        val allTools = listAll()
        return buildJsonArray {
            for (tool in allTools) {
                add(
                    buildJsonObject {
                        put("type", "function")
                        put(
                            "function",
                            buildJsonObject {
                                put("name", tool.name)
                                put("description", tool.description)
                                put("parameters", tool.parametersSchema)
                            }
                        )
                    }
                )
            }
        }
    }
}
