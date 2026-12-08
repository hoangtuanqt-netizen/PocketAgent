package com.pocketagent.app

import android.app.Application
import com.pocketagent.app.agent.AgentEngine
import com.pocketagent.app.agent.GetDeviceStatusTool
import com.pocketagent.app.agent.HttpRequestTool
import com.pocketagent.app.agent.ReadMemoriesTool
import com.pocketagent.app.agent.SaveMemoryTool
import com.pocketagent.app.agent.ToolRegistry
import com.pocketagent.app.agent.tools.CreateScheduledTaskTool
import com.pocketagent.app.agent.tools.GetRecentNotificationsTool
import com.pocketagent.app.agent.tools.GlobalActionTool
import com.pocketagent.app.agent.tools.InputTextTool
import com.pocketagent.app.agent.tools.ListInstalledAppsTool
import com.pocketagent.app.agent.tools.ManageScheduledTasksTool
import com.pocketagent.app.agent.tools.OpenAppTool
import com.pocketagent.app.agent.tools.ReadScreenTool
import com.pocketagent.app.agent.tools.ReplyNotificationTool
import com.pocketagent.app.agent.tools.SendTelegramMessageTool
import com.pocketagent.app.agent.tools.SpeakAloudTool
import com.pocketagent.app.agent.tools.SwipeScreenTool
import com.pocketagent.app.agent.tools.TapElementTool
import com.pocketagent.app.data.db.AgentDbHelper
import com.pocketagent.app.data.prefs.AppSettings
import com.pocketagent.app.llm.OpenAiCompatClient
import com.pocketagent.app.mcp.McpClient
import com.pocketagent.app.mcp.McpManager
import com.pocketagent.app.scheduler.TaskScheduler
import com.pocketagent.app.service.AgentForegroundService
import com.pocketagent.app.skills.SkillManager
import com.pocketagent.app.telegram.TelegramBotClient
import com.pocketagent.app.telegram.TelegramBridgeManager
import com.pocketagent.app.voice.VoiceInputManager
import com.pocketagent.app.voice.VoiceOutputManager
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
    lateinit var telegramBotClient: TelegramBotClient
        private set
    lateinit var telegramBridgeManager: TelegramBridgeManager
        private set
    lateinit var mcpClient: McpClient
        private set
    lateinit var mcpManager: McpManager
        private set
    lateinit var taskScheduler: TaskScheduler
        private set
    lateinit var voiceInputManager: VoiceInputManager
        private set
    lateinit var voiceOutputManager: VoiceOutputManager
        private set

    override fun onCreate() {
        super.onCreate()
        dbHelper = AgentDbHelper(this)
        settings = AppSettings(this)
        skillManager = SkillManager(this)
        httpClient = OpenAiCompatClient.defaultHttpClient()
        llmClient = OpenAiCompatClient(httpClient)
        telegramBotClient = TelegramBotClient(httpClient)
        mcpClient = McpClient(httpClient)
        mcpManager = McpManager(dbHelper, mcpClient)
        taskScheduler = TaskScheduler(this, dbHelper)
        voiceInputManager = VoiceInputManager(this)
        voiceOutputManager = VoiceOutputManager(this, settings)

        toolRegistry = ToolRegistry().apply {
            register(GetDeviceStatusTool(this@PocketAgentApp))
            register(SaveMemoryTool(dbHelper))
            register(ReadMemoriesTool(dbHelper))
            register(HttpRequestTool(httpClient))

            // Phase 2: Phone screen control tools (guarded by Accessibility + Settings toggle)
            register(ListInstalledAppsTool(this@PocketAgentApp, settings))
            register(OpenAppTool(this@PocketAgentApp, settings))
            register(ReadScreenTool(settings))
            register(TapElementTool(settings))
            register(InputTextTool(settings))
            register(SwipeScreenTool(settings))
            register(GlobalActionTool(settings))

            // Phase 3: Notifications & Telegram remote control tools
            register(GetRecentNotificationsTool(dbHelper))
            register(ReplyNotificationTool(this@PocketAgentApp, dbHelper))
            register(SendTelegramMessageTool(settings, telegramBotClient))

            // Phase 4: Scheduler tools & dynamic MCP tools
            register(CreateScheduledTaskTool(taskScheduler))
            register(ManageScheduledTasksTool(dbHelper, taskScheduler))
            setDynamicToolProvider { mcpManager.getActiveMcpTools() }

            // Phase 5: Voice TTS tool
            register(SpeakAloudTool(voiceOutputManager))
        }

        agentEngine = AgentEngine(
            dbHelper = dbHelper,
            settings = settings,
            skillManager = skillManager,
            llmClient = llmClient,
            toolRegistry = toolRegistry
        )

        telegramBridgeManager = TelegramBridgeManager(
            context = this,
            dbHelper = dbHelper,
            settings = settings,
            botClient = telegramBotClient,
            agentEngine = agentEngine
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
