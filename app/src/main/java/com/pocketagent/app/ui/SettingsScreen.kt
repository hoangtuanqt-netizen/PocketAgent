package com.pocketagent.app.ui

import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.pocketagent.app.accessibility.PocketAccessibilityService
import com.pocketagent.app.data.prefs.AppSettings
import com.pocketagent.app.data.prefs.ProviderPreset
import com.pocketagent.app.mcp.McpManager
import com.pocketagent.app.notifications.PocketNotificationListener
import com.pocketagent.app.scheduler.TaskScheduler
import com.pocketagent.app.telegram.TelegramBotClient
import com.pocketagent.app.telegram.TelegramBridgeManager
import com.pocketagent.app.voice.VoiceOutputManager
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    settings: AppSettings,
    telegramBotClient: TelegramBotClient,
    telegramBridgeManager: TelegramBridgeManager,
    mcpManager: McpManager,
    taskScheduler: TaskScheduler,
    voiceOutputManager: VoiceOutputManager,
    onToggleBackgroundService: (Boolean) -> Unit,
    onToggleTelegram: (Boolean) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state by settings.state.collectAsState()
    val isAccessibilityConnected by PocketAccessibilityService.isConnected.collectAsState()
    val isNotificationConnected by PocketNotificationListener.isConnected.collectAsState()
    val telegramStatus by telegramBridgeManager.status.collectAsState()
    var showApiKey by remember { mutableStateOf(false) }
    var showTelegramToken by remember { mutableStateOf(false) }
    var botCheckResult by remember { mutableStateOf<String?>(null) }
    var isCheckingBot by remember { mutableStateOf(false) }

    val powerManager = remember(context) {
        context.getSystemService(PowerManager::class.java)
    }
    val isIgnoringBatteryOpt = powerManager?.isIgnoringBatteryOptimizations(context.packageName) == true

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
    ) {
        TopAppBar(
            title = { Text("Cài đặt") },
            colors = TopAppBarDefaults.topAppBarColors(
                containerColor = MaterialTheme.colorScheme.surface
            )
        )

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text(
                text = "Nhà cung cấp LLM",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary
            )

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                ProviderPreset.entries.forEach { preset ->
                    FilterChip(
                        selected = state.providerPreset == preset,
                        onClick = { settings.selectPreset(preset) },
                        label = { Text(preset.displayName) }
                    )
                }
            }

            OutlinedTextField(
                value = state.baseUrl,
                onValueChange = { settings.setBaseUrl(it) },
                label = { Text("Base URL") },
                placeholder = { Text("https://openrouter.ai/api/v1") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            OutlinedTextField(
                value = state.apiKey,
                onValueChange = { settings.setApiKey(it) },
                label = { Text("API Key") },
                singleLine = true,
                visualTransformation = if (showApiKey) {
                    VisualTransformation.None
                } else {
                    PasswordVisualTransformation()
                },
                trailingIcon = {
                    TextButton(onClick = { showApiKey = !showApiKey }) {
                        Text(if (showApiKey) "Ẩn" else "Hiện")
                    }
                },
                modifier = Modifier.fillMaxWidth()
            )

            OutlinedTextField(
                value = state.modelId,
                onValueChange = { settings.setModelId(it) },
                label = { Text("Model ID") },
                placeholder = { Text("google/gemini-2.0-flash-001") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            OutlinedTextField(
                value = state.systemPrompt,
                onValueChange = { settings.setSystemPrompt(it) },
                label = { Text("System Prompt mặc định") },
                minLines = 3,
                maxLines = 6,
                modifier = Modifier.fillMaxWidth()
            )

            Spacer(modifier = Modifier.height(4.dp))

            Text(
                text = "Điều khiển màn hình (Accessibility)",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary
            )

            Surface(
                color = MaterialTheme.colorScheme.surface,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "Trạng thái Trợ năng",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        val badgeBg = if (isAccessibilityConnected) {
                            MaterialTheme.colorScheme.secondaryContainer
                        } else {
                            MaterialTheme.colorScheme.error.copy(alpha = 0.18f)
                        }
                        val badgeFg = if (isAccessibilityConnected) {
                            MaterialTheme.colorScheme.secondary
                        } else {
                            MaterialTheme.colorScheme.error
                        }
                        Surface(
                            color = badgeBg,
                            shape = RoundedCornerShape(999.dp)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                androidx.compose.foundation.layout.Box(
                                    modifier = Modifier
                                        .size(8.dp)
                                        .clip(CircleShape)
                                        .background(badgeFg)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = if (isAccessibilityConnected) "Đã kết nối" else "Chưa cấp quyền",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = badgeFg
                                )
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Cho phép Agent thao tác màn hình",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = "Tắt để khóa nhanh quyền bấm/gõ màn hình khi chỉ muốn chat thuần.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = state.screenControlEnabled,
                            onCheckedChange = { settings.setScreenControlEnabled(it) }
                        )
                    }

                    Column(modifier = Modifier.fillMaxWidth()) {
                        Text(
                            text = "Số vòng gọi tool tối đa mỗi lượt: ${state.maxToolRounds}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Slider(
                            value = state.maxToolRounds.toFloat(),
                            onValueChange = { settings.setMaxToolRounds(it.roundToInt()) },
                            valueRange = 5f..30f,
                            steps = 24
                        )
                    }

                    OutlinedButton(
                        onClick = {
                            runCatching {
                                context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                            }.onFailure {
                                Toast.makeText(
                                    context,
                                    "Không thể mở Cài đặt Trợ năng trên thiết bị này.",
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Mở Cài đặt Trợ năng")
                    }

                    Text(
                        text = "Android 13+: Nếu nút bật Trợ năng bị mờ, vào Thông tin ứng dụng PocketAgent → dấu 3 chấm góc trên → Cho phép cài đặt bị hạn chế.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Spacer(modifier = Modifier.height(4.dp))

            Text(
                text = "Thông báo ngầm (Notification Listener)",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary
            )

            Surface(
                color = MaterialTheme.colorScheme.surface,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "Quyền đọc thông báo",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        StatusBadge(
                            connected = isNotificationConnected,
                            connectedLabel = "Đã kết nối",
                            disconnectedLabel = "Chưa cấp quyền"
                        )
                    }

                    OutlinedButton(
                        onClick = {
                            runCatching {
                                context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                            }.onFailure {
                                Toast.makeText(
                                    context,
                                    "Không thể mở cài đặt quyền đọc thông báo trên thiết bị này.",
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Mở quyền đọc thông báo")
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Tự chuyển tiếp thông báo về Telegram",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = "Tự gửi tóm tắt về Telegram khi khớp từ khóa hoặc tên app bên dưới (không tốn token).",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = state.notifAutoForwardEnabled,
                            onCheckedChange = { settings.setNotifAutoForwardEnabled(it) }
                        )
                    }

                    OutlinedTextField(
                        value = state.notifForwardKeywords,
                        onValueChange = { settings.setNotifForwardKeywords(it) },
                        label = { Text("Từ khóa / Tên app lọc (ngăn cách dấu phẩy)") },
                        placeholder = { Text("biến động, số dư, ACB, MBBank, chuyển khoản, zalo") },
                        minLines = 2,
                        maxLines = 3,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }

            Spacer(modifier = Modifier.height(4.dp))

            Text(
                text = "Điều khiển từ xa qua Telegram Bot",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary
            )

            Surface(
                color = MaterialTheme.colorScheme.surface,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = "Telegram Bot",
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            StatusBadge(
                                connected = telegramStatus.isConnected,
                                connectedLabel = telegramStatus.statusLabel,
                                disconnectedLabel = telegramStatus.statusLabel
                            )
                        }
                        Switch(
                            checked = state.telegramEnabled,
                            onCheckedChange = onToggleTelegram
                        )
                    }

                    OutlinedTextField(
                        value = state.telegramBotToken,
                        onValueChange = { settings.setTelegramBotToken(it) },
                        label = { Text("Bot Token (@BotFather)") },
                        singleLine = true,
                        visualTransformation = if (showTelegramToken) {
                            VisualTransformation.None
                        } else {
                            PasswordVisualTransformation()
                        },
                        trailingIcon = {
                            TextButton(onClick = { showTelegramToken = !showTelegramToken }) {
                                Text(if (showTelegramToken) "Ẩn" else "Hiện")
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    )

                    OutlinedTextField(
                        value = state.telegramAllowedChatIds,
                        onValueChange = { settings.setTelegramAllowedChatIds(it) },
                        label = { Text("Allowed Chat IDs (bắt buộc, cách nhau dấu phẩy)") },
                        placeholder = { Text("123456789") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )

                    val unauthorizedId = telegramStatus.lastUnauthorizedChatId
                    if (unauthorizedId != null) {
                        Surface(
                            color = MaterialTheme.colorScheme.primaryContainer,
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    settings.addTelegramAllowedChatId(unauthorizedId)
                                    telegramBridgeManager.clearLastUnauthorizedChatId()
                                    Toast.makeText(
                                        context,
                                        "Đã thêm Chat ID $unauthorizedId vào Allowlist",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                }
                        ) {
                            Text(
                                text = "Chat ID vừa nhắn tới: $unauthorizedId [Chạm để thêm]",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                            )
                        }
                    }

                    OutlinedButton(
                        onClick = {
                            if (isCheckingBot) return@OutlinedButton
                            isCheckingBot = true
                            botCheckResult = "Đang kiểm tra kết nối..."
                            scope.launch {
                                val res = telegramBotClient.getMe(state.telegramBotToken)
                                botCheckResult = res.fold(
                                    onSuccess = { info ->
                                        val handle = info.username?.let { "@$it" } ?: info.firstName.orEmpty()
                                        "Kết nối thành công: $handle (id=${info.id})"
                                    },
                                    onFailure = { err ->
                                        "Kiểm tra thất bại: ${err.message}"
                                    }
                                )
                                isCheckingBot = false
                            }
                        },
                        enabled = !isCheckingBot,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(if (isCheckingBot) "Đang kiểm tra..." else "Kiểm tra Bot")
                    }

                    if (!botCheckResult.isNullOrBlank()) {
                        Text(
                            text = botCheckResult.orEmpty(),
                            style = MaterialTheme.typography.bodySmall,
                            color = if (botCheckResult!!.startsWith("Kết nối thành công")) {
                                MaterialTheme.colorScheme.secondary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            }
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(4.dp))

            McpServersSection(mcpManager = mcpManager)

            Spacer(modifier = Modifier.height(4.dp))

            ScheduledTasksSection(taskScheduler = taskScheduler)

            Spacer(modifier = Modifier.height(4.dp))

            Text(
                text = "Giọng nói (STT / TTS miễn phí)",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary
            )

            Surface(
                color = MaterialTheme.colorScheme.surface,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Tự động đọc câu trả lời của Agent",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = "Tự phát giọng nói tiếng Việt sau khi Agent trả lời xong.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = state.voiceAutoSpeak,
                            onCheckedChange = { settings.setVoiceAutoSpeak(it) }
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Tự gửi ngay sau khi nói xong",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = "Tắt nếu bạn muốn xem/sửa văn bản nhận diện trước khi gửi.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = state.voiceAutoSend,
                            onCheckedChange = { settings.setVoiceAutoSend(it) }
                        )
                    }

                    Column(modifier = Modifier.fillMaxWidth()) {
                        val rateLabel = String.format(Locale.US, "%.1fx", state.voiceSpeechRate)
                        Text(
                            text = "Tốc độ giọng đọc: $rateLabel",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Slider(
                            value = state.voiceSpeechRate,
                            onValueChange = { raw ->
                                val stepped = (raw * 10f).roundToInt() / 10f
                                settings.setVoiceSpeechRate(stepped)
                            },
                            valueRange = 0.7f..1.8f,
                            steps = 10
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = {
                                voiceOutputManager.speak(
                                    "Xin chào, tôi là PocketAgent. Hệ thống giọng nói tiếng Việt đã sẵn sàng hỗ trợ bạn.",
                                    flush = true
                                )
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Đọc thử giọng Việt")
                        }
                        OutlinedButton(
                            onClick = {
                                runCatching {
                                    context.startActivity(Intent("com.android.settings.TTS_SETTINGS"))
                                }.onFailure {
                                    runCatching {
                                        context.startActivity(Intent(Settings.ACTION_SETTINGS))
                                    }.onFailure {
                                        Toast.makeText(
                                            context,
                                            "Không thể mở cài đặt giọng đọc hệ thống.",
                                            Toast.LENGTH_SHORT
                                        ).show()
                                    }
                                }
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Cài đặt TTS")
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(4.dp))

            Text(
                text = "Chạy ngầm & Pin",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary
            )

            Surface(
                color = MaterialTheme.colorScheme.surface,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Dịch vụ chạy ngầm 24/7",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = "Giữ Foreground Service hoạt động để hoàn tất tác vụ ngay cả khi tắt màn hình.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = state.backgroundServiceEnabled,
                        onCheckedChange = onToggleBackgroundService
                    )
                }
            }

            OutlinedButton(
                onClick = {
                    val directIntent = Intent(
                        Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                        Uri.parse("package:${context.packageName}")
                    )
                    runCatching {
                        context.startActivity(directIntent)
                    }.onFailure {
                        runCatching {
                            context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                        }.onFailure {
                            Toast.makeText(
                                context,
                                "Không thể mở cài đặt tối ưu pin trên thiết bị này.",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    }
                },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = if (isIgnoringBatteryOpt) {
                        "Đã tắt giới hạn pin cho app"
                    } else {
                        "Tắt giới hạn pin cho app"
                    }
                )
            }

            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}

@Composable
private fun StatusBadge(
    connected: Boolean,
    connectedLabel: String,
    disconnectedLabel: String
) {
    val badgeBg = if (connected) {
        MaterialTheme.colorScheme.secondaryContainer
    } else {
        MaterialTheme.colorScheme.error.copy(alpha = 0.18f)
    }
    val badgeFg = if (connected) {
        MaterialTheme.colorScheme.secondary
    } else {
        MaterialTheme.colorScheme.error
    }
    Surface(
        color = badgeBg,
        shape = RoundedCornerShape(999.dp)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(badgeFg)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = if (connected) connectedLabel else disconnectedLabel,
                style = MaterialTheme.typography.labelMedium,
                color = badgeFg
            )
        }
    }
}
