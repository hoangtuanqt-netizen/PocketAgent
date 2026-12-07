package com.pocketagent.app

import android.app.Application
import com.pocketagent.app.agent.AgentEngine
import com.pocketagent.app.agent.GetDeviceStatusTool
import com.pocketagent.app.agent.HttpRequestTool
import com.pocketagent.app.agent.ReadMemoriesTool
import com.pocketagent.app.agent.SaveMemoryTool
import com.pocketagent.app.agent.ToolRegistry
import com.pocketagent.app.data.db.AgentDbHelper
import com.pocketagent.app.data.prefs.AppSettings
import com.pocketagent.app.llm.OpenAiCompatClient
import com.pocketagent.app.service.AgentForegroundService
import com.pocketagent.app.skills.SkillManager
import okhttp3.OkHttpClient

class PocketAgentApp : Application() {

    lateinit var dbHelper: AgentDbHelper
        private set
    lateinit var settings: AppSettings
        private set
    lateinit var skillManager: SkillManager
        private set
    lateinit var httpClient: OkHttpClient
        private set
    lateinit var llmClient: OpenAiCompatClient
        private set
    lateinit var toolRegistry: ToolRegistry
        private set
    lateinit var agentEngine: AgentEngine
        private set

    override fun onCreate() {
        super.onCreate()
        dbHelper = AgentDbHelper(this)
        settings = AppSettings(this)
        skillManager = SkillManager(this)
        httpClient = OpenAiCompatClient.defaultHttpClient()
        llmClient = OpenAiCompatClient(httpClient)

        toolRegistry = ToolRegistry().apply {
            register(GetDeviceStatusTool(this@PocketAgentApp))
            register(SaveMemoryTool(dbHelper))
            register(ReadMemoriesTool(dbHelper))
            register(HttpRequestTool(httpClient))
        }

        agentEngine = AgentEngine(
            dbHelper = dbHelper,
            settings = settings,
            skillManager = skillManager,
            llmClient = llmClient,
            toolRegistry = toolRegistry
        )
    }

    fun dispatchUserMessage(text: String) {
        if (settings.current.backgroundServiceEnabled) {
            runCatching {
                AgentForegroundService.sendMessage(this, text)
            }.onFailure {
                agentEngine.sendUserMessage(text)
            }
        } else {
            agentEngine.sendUserMessage(text)
        }
    }
}
