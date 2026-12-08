package com.pocketagent.app.agent

import com.pocketagent.app.data.db.AgentDbHelper
import com.pocketagent.app.data.db.ChatMessage
import com.pocketagent.app.data.db.ChatSession
import com.pocketagent.app.data.prefs.AppSettings
import com.pocketagent.app.llm.OpenAiCompatClient
import com.pocketagent.app.llm.StreamEvent
import com.pocketagent.app.llm.ToolCallData
import com.pocketagent.app.llm.ToolCallFunctionData
import com.pocketagent.app.skills.SkillManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

data class AgentUiState(
    val currentSessionId: Long = -1L,
    val sessions: List<ChatSession> = emptyList(),
    val messages: List<ChatMessage> = emptyList(),
    val isRunning: Boolean = false,
    val streamingText: String = "",
    val activeToolStatus: String? = null,
    val errorMessage: String? = null
)

data class AgentTurnResult(
    val replyText: String = "",
    val toolsExecuted: List<String> = emptyList(),
    val errorMessage: String? = null
)

class AgentEngine(
    private val dbHelper: AgentDbHelper,
    private val settings: AppSettings,
    private val skillManager: SkillManager,
    private val llmClient: OpenAiCompatClient,
    private val toolRegistry: ToolRegistry
) {
    private val engineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var activeJob: Job? = null

    private val _uiState = MutableStateFlow(AgentUiState())
    val uiState: StateFlow<AgentUiState> = _uiState.asStateFlow()

    init {
        engineScope.launch {
            val latest = dbHelper.getOrCreateLatestSession()
            reloadState(latest.id)
        }
    }

    fun selectSession(sessionId: Long) {
        if (_uiState.value.isRunning) return
        engineScope.launch {
            reloadState(sessionId)
        }
    }

    fun createNewSession() {
        if (_uiState.value.isRunning) return
        engineScope.launch {
            val created = dbHelper.createSession()
            reloadState(created.id)
        }
    }

    fun deleteSession(sessionId: Long) {
        if (_uiState.value.isRunning) return
        engineScope.launch {
            dbHelper.deleteSession(sessionId)
            val latest = dbHelper.getOrCreateLatestSession()
            reloadState(latest.id)
        }
    }

    fun clearError() {
        _uiState.update { it.copy(errorMessage = null) }
    }

    fun stopCurrentRun() {
        activeJob?.cancel()
    }

    suspend fun runPromptOnSession(sessionId: Long, rawText: String): AgentTurnResult =
        withContext(Dispatchers.IO) {
            val text = rawText.trim()
            if (text.isEmpty()) {
                return@withContext AgentTurnResult(errorMessage = "Tin nhắn trống.")
            }
            if (_uiState.value.isRunning) {
                return@withContext AgentTurnResult(
                    errorMessage = "PocketAgent đang bận xử lý tác vụ khác. Gửi /stop để hủy nếu cần."
                )
            }

            var result = AgentTurnResult()
            val runJob = engineScope.launch(Dispatchers.IO) {
                result = executeTurnInternal(sessionId = sessionId, text = text)
            }
            activeJob = runJob
            try {
                runJob.join()
            } catch (e: CancellationException) {
                runJob.cancel()
                throw e
            }
            result
        }

    fun sendUserMessage(rawText: String, externalScope: CoroutineScope? = null) {
        val text = rawText.trim()
        if (text.isEmpty() || _uiState.value.isRunning) return

        val targetScope = externalScope ?: engineScope
        activeJob = targetScope.launch(Dispatchers.IO) {
            val sessionId = ensureActiveSessionId()
            executeTurnInternal(sessionId = sessionId, text = text)
        }
    }

    private suspend fun executeTurnInternal(sessionId: Long, text: String): AgentTurnResult {
        val existingMessages = dbHelper.getMessagesForSession(sessionId)
        if (existingMessages.none { it.role == "user" }) {
            val autoTitle = text.replace("\n", " ").take(40).ifBlank { "Cuộc trò chuyện mới" }
            val currentSession = dbHelper.getAllSessions().firstOrNull { it.id == sessionId }
            if (currentSession == null || currentSession.title == "Cuộc trò chuyện mới") {
                dbHelper.updateSessionTitle(sessionId, autoTitle)
            }
        }

        dbHelper.insertMessage(
            sessionId = sessionId,
            role = "user",
            content = text
        )

        val displaySessionId = _uiState.value.currentSessionId.takeIf { it > 0L } ?: sessionId
        _uiState.update {
            it.copy(
                currentSessionId = displaySessionId,
                sessions = dbHelper.getAllSessions(),
                messages = dbHelper.getMessagesForSession(displaySessionId),
                isRunning = true,
                streamingText = "",
                activeToolStatus = null,
                errorMessage = null
            )
        }

        return try {
            runReActLoop(sessionId)
        } catch (e: CancellationException) {
            val partial = _uiState.value.streamingText.trim()
            if (partial.isNotEmpty()) {
                dbHelper.insertMessage(
                    sessionId = sessionId,
                    role = "assistant",
                    content = "$partial\n\n_(Đã dừng)_"
                )
            }
            throw e
        } catch (e: Exception) {
            val msg = e.message ?: "Đã xảy ra lỗi không xác định."
            _uiState.update { it.copy(errorMessage = msg) }
            AgentTurnResult(errorMessage = msg)
        } finally {
            val activeDisplayId = _uiState.value.currentSessionId.takeIf { it > 0L } ?: sessionId
            val refreshedSessions = dbHelper.getAllSessions()
            val refreshedMessages = dbHelper.getMessagesForSession(activeDisplayId)
            _uiState.update {
                it.copy(
                    sessions = refreshedSessions,
                    messages = refreshedMessages,
                    isRunning = false,
                    streamingText = "",
                    activeToolStatus = null
                )
            }
            activeJob = null
        }
    }

    private suspend fun runReActLoop(sessionId: Long): AgentTurnResult {
        val toolsJson = toolRegistry.toOpenAiToolsJson()
        val snapshot = settings.current
        val maxRounds = snapshot.maxToolRounds.coerceIn(1, 30)
        val executedTools = mutableListOf<String>()
        val isDisplayedSession = { _uiState.value.currentSessionId == sessionId }

        for (round in 1..maxRounds) {
            currentCoroutineContext().ensureActive()
            val history = dbHelper.getMessagesForSession(sessionId)
            val requestMessages = buildRequestMessages(history)

            val contentBuilder = StringBuilder()
            val pendingCalls = LinkedHashMap<Int, ToolCallAccumulator>()
            var streamError: String? = null

            llmClient.streamChatCompletion(
                providerPreset = snapshot.providerPreset,
                baseUrl = snapshot.baseUrl,
                apiKey = snapshot.apiKey,
                modelId = snapshot.modelId,
                messages = requestMessages,
                tools = toolsJson
            ).collect { event ->
                when (event) {
                    is StreamEvent.TextDelta -> {
                        contentBuilder.append(event.text)
                        if (isDisplayedSession()) {
                            _uiState.update { it.copy(streamingText = contentBuilder.toString()) }
                        }
                    }

                    is StreamEvent.ToolCallChunk -> {
                        val acc = pendingCalls.getOrPut(event.index) { ToolCallAccumulator() }
                        if (!event.id.isNullOrBlank()) acc.id = event.id
                        if (!event.name.isNullOrBlank()) acc.name.append(event.name)
                        if (!event.argumentsDelta.isNullOrEmpty()) acc.arguments.append(event.argumentsDelta)
                    }

                    is StreamEvent.Error -> {
                        streamError = event.message
                    }

                    is StreamEvent.Finished -> Unit
                }
            }

            if (streamError != null) {
                _uiState.update { it.copy(errorMessage = streamError) }
                return AgentTurnResult(toolsExecuted = executedTools, errorMessage = streamError)
            }

            val assembledCalls = pendingCalls.entries
                .sortedBy { it.key }
                .mapIndexedNotNull { idx, entry ->
                    val acc = entry.value
                    val fnName = acc.name.toString().trim()
                    if (fnName.isEmpty()) return@mapIndexedNotNull null
                    val callId = acc.id?.takeIf { it.isNotBlank() }
                        ?: "call_${System.currentTimeMillis()}_$idx"
                    ToolCallData(
                        id = callId,
                        type = "function",
                        function = ToolCallFunctionData(
                            name = fnName,
                            arguments = acc.arguments.toString().ifBlank { "{}" }
                        )
                    )
                }

            val assistantText = contentBuilder.toString()

            if (assembledCalls.isEmpty()) {
                if (assistantText.isNotBlank()) {
                    dbHelper.insertMessage(
                        sessionId = sessionId,
                        role = "assistant",
                        content = assistantText
                    )
                }
                return AgentTurnResult(
                    replyText = assistantText,
                    toolsExecuted = executedTools
                )
            }

            val serializedCalls = llmClient.json.encodeToString(
                ListSerializer(ToolCallData.serializer()),
                assembledCalls
            )

            dbHelper.insertMessage(
                sessionId = sessionId,
                role = "assistant",
                content = assistantText,
                toolCallsJson = serializedCalls
            )

            if (isDisplayedSession()) {
                _uiState.update {
                    it.copy(
                        messages = dbHelper.getMessagesForSession(sessionId),
                        streamingText = ""
                    )
                }
            }

            for (call in assembledCalls) {
                currentCoroutineContext().ensureActive()
                executedTools.add(call.function.name)
                _uiState.update {
                    it.copy(activeToolStatus = "Đang chạy tool: ${call.function.name}...")
                }

                val tool = toolRegistry.get(call.function.name)
                val toolOutput = if (tool == null) {
                    """{"ok":false,"error":"Không tìm thấy công cụ '${call.function.name}'"}"""
                } else {
                    try {
                        tool.execute(call.function.arguments)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (err: Exception) {
                        """{"ok":false,"error":"Lỗi khi chạy tool ${call.function.name}: ${err.message}"}"""
                    }
                }

                dbHelper.insertMessage(
                    sessionId = sessionId,
                    role = "tool",
                    content = toolOutput,
                    toolCallId = call.id
                )

                if (isDisplayedSession()) {
                    _uiState.update {
                        it.copy(messages = dbHelper.getMessagesForSession(sessionId))
                    }
                }
            }

            _uiState.update { it.copy(activeToolStatus = "Đang tổng hợp kết quả...") }
        }

        val limitMsg = "Đã đạt giới hạn $maxRounds vòng gọi công cụ trong một lượt."
        dbHelper.insertMessage(
            sessionId = sessionId,
            role = "assistant",
            content = limitMsg
        )
        return AgentTurnResult(replyText = limitMsg, toolsExecuted = executedTools)
    }

    private fun buildRequestMessages(history: List<ChatMessage>): JsonArray {
        val currentSettings = settings.current
        val basePrompt = currentSettings.systemPrompt.trim()
        val screenControlGuidance = if (currentSettings.screenControlEnabled) {
            SCREEN_CONTROL_SYSTEM_GUIDANCE
        } else {
            ""
        }
        val skillsPrompt = skillManager.buildActiveSkillsPrompt()
        val fullSystemPrompt = (basePrompt + screenControlGuidance + skillsPrompt).trim()

        return buildJsonArray {
            if (fullSystemPrompt.isNotEmpty()) {
                add(
                    buildJsonObject {
                        put("role", "system")
                        put("content", fullSystemPrompt)
                    }
                )
            }

            for (msg in history) {
                when (msg.role) {
                    "user" -> {
                        add(
                            buildJsonObject {
                                put("role", "user")
                                put("content", msg.content)
                            }
                        )
                    }

                    "assistant" -> {
                        val toolCalls = msg.toolCallsJson?.let { raw ->
                            runCatching {
                                llmClient.json.decodeFromString(
                                    ListSerializer(ToolCallData.serializer()),
                                    raw
                                )
                            }.getOrNull()
                        }
                        add(
                            buildJsonObject {
                                put("role", "assistant")
                                if (msg.content.isNotEmpty() || toolCalls.isNullOrEmpty()) {
                                    put("content", msg.content)
                                } else {
                                    put("content", JsonNull)
                                }
                                if (!toolCalls.isNullOrEmpty()) {
                                    put(
                                        "tool_calls",
                                        buildJsonArray {
                                            for (tc in toolCalls) {
                                                add(
                                                    buildJsonObject {
                                                        put("id", tc.id)
                                                        put("type", tc.type)
                                                        put(
                                                            "function",
                                                            buildJsonObject {
                                                                put("name", tc.function.name)
                                                                put("arguments", tc.function.arguments)
                                                            }
                                                        )
                                                    }
                                                )
                                            }
                                        }
                                    )
                                }
                            }
                        )
                    }

                    "tool" -> {
                        add(
                            buildJsonObject {
                                put("role", "tool")
                                put("tool_call_id", msg.toolCallId.orEmpty())
                                put("content", msg.content)
                            }
                        )
                    }
                }
            }
        }
    }

    private suspend fun ensureActiveSessionId(): Long = withContext(Dispatchers.IO) {
        val current = _uiState.value.currentSessionId
        if (current > 0L) current else dbHelper.getOrCreateLatestSession().id
    }

    private fun reloadState(sessionId: Long) {
        val sessions = dbHelper.getAllSessions()
        val messages = dbHelper.getMessagesForSession(sessionId)
        _uiState.update {
            it.copy(
                currentSessionId = sessionId,
                sessions = sessions,
                messages = messages,
                errorMessage = null
            )
        }
    }

    private class ToolCallAccumulator {
        var id: String? = null
        val name = StringBuilder()
        val arguments = StringBuilder()
    }

    companion object {
        private val SCREEN_CONTROL_SYSTEM_GUIDANCE = """


            === QUY TẮC ĐIỀU KHIỂN MÀN HÌNH (ACCESSIBILITY) ===
            1. Luôn gọi `read_screen` để xem danh sách phần tử `[index]` trước khi bấm (`tap_element`) hoặc nhập chữ (`input_text`).
            2. Sau mỗi lần mở app (`open_app`), bấm nút chuyển trang, hoặc cuộn màn hình (`swipe_screen`), hãy gọi lại `read_screen` để cập nhật giao diện mới nhất.
            3. Với các thao tác nhạy cảm (chuyển tiền, thanh toán, xóa dữ liệu quan trọng, gửi tin nhắn/email có nội dung rủi ro), BẮT BUỘC dừng lại và hỏi xác nhận rõ ràng của người dùng trước khi bấm.
        """.trimIndent()
    }
}
