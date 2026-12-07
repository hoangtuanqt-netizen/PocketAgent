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

    fun register(tool: AgentTool) {
        tools[tool.name] = tool
    }

    fun get(name: String): AgentTool? = tools[name]

    fun listAll(): List<AgentTool> = tools.values.toList()

    fun toOpenAiToolsJson(): JsonArray {
        return buildJsonArray {
            for (tool in tools.values) {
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
