package com.pocketagent.app.ui

import android.Manifest
import android.content.pm.PackageManager
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.pocketagent.app.agent.AgentEngine
import com.pocketagent.app.data.db.ChatMessage
import com.pocketagent.app.data.db.ChatSession
import com.pocketagent.app.data.prefs.AppSettings
import com.pocketagent.app.voice.VoiceInputManager
import com.pocketagent.app.voice.VoiceOutputManager

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(
    agentEngine: AgentEngine,
    settings: AppSettings,
    voiceInputManager: VoiceInputManager,
    voiceOutputManager: VoiceOutputManager,
    onSendMessage: (String) -> Unit
) {
    val context = LocalContext.current
    val state by agentEngine.uiState.collectAsState()
    val settingsState by settings.state.collectAsState()
    val isListening by voiceInputManager.isListening.collectAsState()
    val partialSpeech by voiceInputManager.partialText.collectAsState()
    val voiceError by voiceInputManager.errorMessage.collectAsState()
    val isSpeaking by voiceOutputManager.isSpeaking.collectAsState()

    var inputText by rememberSaveable { mutableStateOf("") }
    var showSessionDialog by remember { mutableStateOf(false) }
    var triggeredByVoice by remember { mutableStateOf(false) }
    var wasRunning by remember { mutableStateOf(false) }
    var lastSpokenMessageId by remember { mutableStateOf(-1L) }
    val listState = rememberLazyListState()

    fun beginVoiceRecognition() {
        voiceOutputManager.stop()
        voiceInputManager.startListening { spokenText ->
            if (settings.current.voiceAutoSend) {
                triggeredByVoice = true
                onSendMessage(spokenText)
            } else {
                inputText = if (inputText.isBlank()) spokenText else "$inputText $spokenText"
            }
        }
    }

    val recordAudioLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            beginVoiceRecognition()
        } else {
            Toast.makeText(
                context,
                "Cần cấp quyền Micro để ra lệnh bằng giọng nói.",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    val currentSession = state.sessions.firstOrNull { it.id == state.currentSessionId }
    val visibleMessages = remember(state.messages) {
        state.messages.filter { msg ->
            msg.role == "user" || msg.role == "tool" || (msg.role == "assistant" && msg.content.isNotBlank())
        }
    }

    LaunchedEffect(state.isRunning, state.messages.lastOrNull()?.id) {
        if (wasRunning && !state.isRunning) {
            val latestAssistant = state.messages.lastOrNull {
                it.role == "assistant" && it.content.isNotBlank()
            }
            if (latestAssistant != null && latestAssistant.id != lastSpokenMessageId) {
                if (settingsState.voiceAutoSpeak || triggeredByVoice) {
                    lastSpokenMessageId = latestAssistant.id
                    triggeredByVoice = false
                    voiceOutputManager.speak(latestAssistant.content, flush = true)
                }
            } else {
                triggeredByVoice = false
            }
        }
        wasRunning = state.isRunning
    }

    LaunchedEffect(visibleMessages.size, state.streamingText.length, state.activeToolStatus) {
        val totalItems = visibleMessages.size +
            (if (state.streamingText.isNotBlank()) 1 else 0) +
            (if (state.isRunning) 1 else 0)
        if (totalItems > 0) {
            listState.animateScrollToItem(totalItems - 1)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .imePadding()
    ) {
        TopAppBar(
            title = {
                Column {
                    Text(
                        text = currentSession?.title ?: "PocketAgent",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.titleMedium
                    )
                    Text(
                        text = if (state.isRunning) "Đang xử lý..." else "Sẵn sàng",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            },
            actions = {
                TextButton(
                    onClick = {
                        if (isSpeaking) {
                            voiceOutputManager.stop()
                        } else {
                            val latest = state.messages.lastOrNull {
                                it.role == "assistant" && it.content.isNotBlank()
                            }
                            if (latest != null) {
                                voiceOutputManager.speak(latest.content, flush = true)
                            } else {
                                Toast.makeText(context, "Chưa có câu trả lời để đọc.", Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                ) {
                    Text(if (isSpeaking) "🔇 Dừng" else "🔊 Đọc")
                }
                IconButton(
                    onClick = { showSessionDialog = true },
                    enabled = !state.isRunning
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.List,
                        contentDescription = "Danh sách phiên chat"
                    )
                }
                IconButton(
                    onClick = { agentEngine.createNewSession() },
                    enabled = !state.isRunning
                ) {
                    Icon(
                        imageVector = Icons.Default.Add,
                        contentDescription = "Phiên chat mới"
                    )
                }
            },
            colors = TopAppBarDefaults.topAppBarColors(
                containerColor = MaterialTheme.colorScheme.surface
            )
        )

        if (!state.errorMessage.isNullOrBlank()) {
            Surface(
                color = MaterialTheme.colorScheme.error.copy(alpha = 0.16f),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                shape = RoundedCornerShape(10.dp)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = state.errorMessage.orEmpty(),
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(
                        onClick = { agentEngine.clearError() },
                        modifier = Modifier.size(24.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Đóng lỗi",
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }
        }

        if (!voiceError.isNullOrBlank()) {
            Surface(
                color = MaterialTheme.colorScheme.error.copy(alpha = 0.14f),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 4.dp),
                shape = RoundedCornerShape(10.dp)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = voiceError.orEmpty(),
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(
                        onClick = { voiceInputManager.clearError() },
                        modifier = Modifier.size(24.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Đóng lỗi giọng nói",
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }
        }

        if (visibleMessages.isEmpty() && !state.isRunning) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(24.dp),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = "PocketAgent",
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "Trợ lý AI siêu nhẹ chạy trên Android.\nNhập yêu cầu bên dưới hoặc cấu hình API Key trong mục Cài đặt.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(visibleMessages, key = { it.id }) { msg ->
                    MessageItem(
                        message = msg,
                        onSpeakMessage = { text ->
                            voiceOutputManager.speak(text, flush = true)
                        }
                    )
                }

                if (state.streamingText.isNotBlank()) {
                    item(key = "streaming_bubble") {
                        AssistantBubble(content = state.streamingText, onSpeak = null)
                    }
                }

                if (state.isRunning) {
                    item(key = "status_pill") {
                        StatusPill(
                            text = state.activeToolStatus ?: "Đang suy nghĩ..."
                        )
                    }
                }
            }
        }

        if (isListening || partialSpeech.isNotBlank()) {
            Surface(
                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 4.dp),
                shape = RoundedCornerShape(10.dp)
            ) {
                Text(
                    text = if (partialSpeech.isNotBlank()) {
                        "🎤 $partialSpeech"
                    } else {
                        "🎤 Đang nghe tiếng Việt..."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                )
            }
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outline)

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface)
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.Bottom
        ) {
            FilledIconButton(
                onClick = {
                    if (isListening) {
                        voiceInputManager.stopListening()
                    } else {
                        val granted = context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) ==
                            PackageManager.PERMISSION_GRANTED
                        if (granted) {
                            beginVoiceRecognition()
                        } else {
                            recordAudioLauncher.launch(Manifest.permission.RECORD_AUDIO)
                        }
                    }
                },
                enabled = !state.isRunning,
                colors = if (isListening) {
                    IconButtonDefaults.filledIconButtonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    )
                } else {
                    IconButtonDefaults.filledIconButtonColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant,
                        contentColor = MaterialTheme.colorScheme.onSurface
                    )
                }
            ) {
                Text(if (isListening) "■" else "🎤")
            }
            Spacer(modifier = Modifier.width(6.dp))
            OutlinedTextField(
                value = inputText,
                onValueChange = { inputText = it },
                modifier = Modifier.weight(1f),
                placeholder = { Text("Nhắn cho PocketAgent...") },
                maxLines = 4,
                shape = RoundedCornerShape(14.dp)
            )
            Spacer(modifier = Modifier.width(6.dp))
            if (state.isRunning) {
                FilledIconButton(
                    onClick = { agentEngine.stopCurrentRun() },
                    colors = IconButtonDefaults.filledIconButtonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    )
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "Dừng phản hồi"
                    )
                }
            } else {
                FilledIconButton(
                    onClick = {
                        val trimmed = inputText.trim()
                        if (trimmed.isNotEmpty()) {
                            inputText = ""
                            onSendMessage(trimmed)
                        }
                    },
                    enabled = inputText.isNotBlank()
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.Send,
                        contentDescription = "Gửi tin nhắn"
                    )
                }
            }
        }
    }

    if (showSessionDialog) {
        SessionPickerDialog(
            sessions = state.sessions,
            currentSessionId = state.currentSessionId,
            onDismiss = { showSessionDialog = false },
            onSelect = { sessionId ->
                showSessionDialog = false
                agentEngine.selectSession(sessionId)
            },
            onDelete = { sessionId ->
                agentEngine.deleteSession(sessionId)
            },
            onCreateNew = {
                showSessionDialog = false
                agentEngine.createNewSession()
            }
        )
    }
}

@Composable
private fun MessageItem(
    message: ChatMessage,
    onSpeakMessage: (String) -> Unit
) {
    when (message.role) {
        "user" -> {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                Surface(
                    color = MaterialTheme.colorScheme.primaryContainer,
                    shape = RoundedCornerShape(16.dp, 16.dp, 4.dp, 16.dp),
                    modifier = Modifier.widthIn(max = 300.dp)
                ) {
                    Text(
                        text = message.content,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                    )
                }
            }
        }

        "tool" -> {
            var expanded by remember(message.id) { mutableStateOf(false) }
            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { expanded = !expanded }
            ) {
                Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                    Text(
                        text = if (expanded) "Kết quả tool (bấm để thu gọn)" else "Kết quả tool (bấm để xem)",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.secondary
                    )
                    if (expanded) {
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = message.content,
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }

        else -> {
            AssistantBubble(
                content = message.content,
                onSpeak = { onSpeakMessage(message.content) }
            )
        }
    }
}

@Composable
private fun AssistantBubble(
    content: String,
    onSpeak: (() -> Unit)?
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.Start
    ) {
        Surface(
            color = MaterialTheme.colorScheme.surface,
            shape = RoundedCornerShape(16.dp, 16.dp, 16.dp, 4.dp),
            modifier = Modifier.widthIn(max = 330.dp)
        ) {
            Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                Text(
                    text = content,
                    color = MaterialTheme.colorScheme.onSurface,
                    style = MaterialTheme.typography.bodyMedium
                )
                if (onSpeak != null && content.isNotBlank()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 4.dp),
                        horizontalArrangement = Arrangement.End
                    ) {
                        Text(
                            text = "🔊 Nghe",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.clickable(onClick = onSpeak)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun StatusPill(text: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.Start
    ) {
        Surface(
            color = MaterialTheme.colorScheme.secondaryContainer,
            shape = RoundedCornerShape(999.dp)
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(14.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.onSecondaryContainer
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = text,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSecondaryContainer
                )
            }
        }
    }
}

@Composable
private fun SessionPickerDialog(
    sessions: List<ChatSession>,
    currentSessionId: Long,
    onDismiss: () -> Unit,
    onSelect: (Long) -> Unit,
    onDelete: (Long) -> Unit,
    onCreateNew: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Các phiên chat") },
        text = {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(300.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                items(sessions, key = { it.id }) { session ->
                    val isSelected = session.id == currentSessionId
                    Surface(
                        color = if (isSelected) {
                            MaterialTheme.colorScheme.primaryContainer
                        } else {
                            MaterialTheme.colorScheme.surfaceVariant
                        },
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onSelect(session.id) }
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = session.title,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                                color = if (isSelected) {
                                    MaterialTheme.colorScheme.onPrimaryContainer
                                } else {
                                    MaterialTheme.colorScheme.onSurface
                                }
                            )
                            IconButton(
                                onClick = { onDelete(session.id) },
                                modifier = Modifier.size(32.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Delete,
                                    contentDescription = "Xóa phiên chat",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onCreateNew) {
                Text("Tạo mới")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Đóng")
            }
        }
    )
}
