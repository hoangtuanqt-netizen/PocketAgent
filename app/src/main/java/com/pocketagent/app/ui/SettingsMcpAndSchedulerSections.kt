package com.pocketagent.app.ui

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.pocketagent.app.data.db.McpServerRecord
import com.pocketagent.app.data.db.ScheduledTaskRecord
import com.pocketagent.app.mcp.McpManager
import com.pocketagent.app.mcp.McpServerConfig
import com.pocketagent.app.scheduler.TaskScheduler
import com.pocketagent.app.service.AgentForegroundService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun McpServersSection(mcpManager: McpManager) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val servers by mcpManager.servers.collectAsState()

    var showEditorDialog by remember { mutableStateOf(false) }
    var editingRecord by remember { mutableStateOf<McpServerRecord?>(null) }
    var syncingServerId by remember { mutableStateOf<Long?>(null) }
    var syncFeedback by remember { mutableStateOf<String?>(null) }

    Text(
        text = "Kết nối MCP Server (VPS / n8n / PC)",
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
            if (servers.isEmpty()) {
                Text(
                    text = "Chưa có MCP Server nào. Thêm server để mở rộng công cụ từ n8n, FastMCP hoặc VPS của bạn.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                servers.forEachIndexed { idx, item ->
                    val rec = item.record
                    val isSyncing = syncingServerId == rec.id
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = rec.name,
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "${rec.url.take(48)} • ${item.cachedToolCount} tools",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Switch(
                                checked = rec.enabled,
                                onCheckedChange = { enabled ->
                                    scope.launch { mcpManager.setServerEnabled(rec.id, enabled) }
                                }
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            OutlinedButton(
                                onClick = {
                                    if (syncingServerId != null) return@OutlinedButton
                                    syncingServerId = rec.id
                                    syncFeedback = "Đang đồng bộ ${rec.name}..."
                                    scope.launch {
                                        val res = mcpManager.syncServer(rec.id)
                                        syncFeedback = res.fold(
                                            onSuccess = { count ->
                                                "Đã đồng bộ '${rec.name}': tải về $count tools."
                                            },
                                            onFailure = { err ->
                                                "Lỗi đồng bộ '${rec.name}': ${err.message}"
                                            }
                                        )
                                        syncingServerId = null
                                    }
                                },
                                enabled = syncingServerId == null
                            ) {
                                if (isSyncing) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(14.dp),
                                        strokeWidth = 2.dp
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Đang đồng bộ...")
                                } else {
                                    Icon(
                                        imageVector = Icons.Default.Refresh,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text("Đồng bộ")
                                }
                            }
                            Spacer(modifier = Modifier.weight(1f))
                            IconButton(
                                onClick = {
                                    editingRecord = rec
                                    showEditorDialog = true
                                }
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Edit,
                                    contentDescription = "Sửa MCP Server",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            IconButton(
                                onClick = {
                                    scope.launch {
                                        mcpManager.deleteServer(rec.id)
                                        Toast.makeText(context, "Đã xóa ${rec.name}", Toast.LENGTH_SHORT).show()
                                    }
                                }
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Delete,
                                    contentDescription = "Xóa MCP Server",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }

                    if (idx < servers.lastIndex) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outline)
                    }
                }
            }

            if (!syncFeedback.isNullOrBlank()) {
                Text(
                    text = syncFeedback.orEmpty(),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (syncFeedback!!.startsWith("Đã đồng bộ")) {
                        MaterialTheme.colorScheme.secondary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    }
                )
            }

            Button(
                onClick = {
                    editingRecord = null
                    showEditorDialog = true
                },
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(imageVector = Icons.Default.Add, contentDescription = null)
                Spacer(modifier = Modifier.width(6.dp))
                Text("Thêm MCP Server")
            }
        }
    }

    if (showEditorDialog) {
        McpServerEditorDialog(
            initial = editingRecord,
            onDismiss = { showEditorDialog = false },
            onSave = { name, url, transport, authHeader ->
                showEditorDialog = false
                val existing = editingRecord
                scope.launch {
                    if (existing == null) {
                        mcpManager.addServer(name, url, transport, authHeader)
                        Toast.makeText(context, "Đã thêm MCP Server '$name'", Toast.LENGTH_SHORT).show()
                    } else {
                        mcpManager.updateServer(existing.id, name, url, transport, authHeader, existing.enabled)
                        Toast.makeText(context, "Đã cập nhật '$name'", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun McpServerEditorDialog(
    initial: McpServerRecord?,
    onDismiss: () -> Unit,
    onSave: (name: String, url: String, transport: String, authHeader: String?) -> Unit
) {
    var name by remember(initial) { mutableStateOf(initial?.name.orEmpty()) }
    var url by remember(initial) { mutableStateOf(initial?.url.orEmpty()) }
    var transport by remember(initial) {
        mutableStateOf(initial?.transport ?: McpServerConfig.TRANSPORT_STREAMABLE_HTTP)
    }
    var authHeader by remember(initial) { mutableStateOf(initial?.authHeader.orEmpty()) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (initial == null) "Thêm MCP Server" else "Sửa MCP Server") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Tên Server (ví dụ: n8n VPS)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it },
                    label = { Text("URL Endpoint") },
                    placeholder = { Text("https://mcp.example.com/mcp") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = transport == McpServerConfig.TRANSPORT_STREAMABLE_HTTP,
                        onClick = { transport = McpServerConfig.TRANSPORT_STREAMABLE_HTTP },
                        label = { Text("Streamable HTTP") }
                    )
                    FilterChip(
                        selected = transport == McpServerConfig.TRANSPORT_SSE,
                        onClick = { transport = McpServerConfig.TRANSPORT_SSE },
                        label = { Text("SSE") }
                    )
                }
                OutlinedTextField(
                    value = authHeader,
                    onValueChange = { authHeader = it },
                    label = { Text("Header xác thực (tùy chọn)") },
                    placeholder = { Text("Bearer xxx hoặc X-API-Key: xxx") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onSave(name, url, transport, authHeader.ifBlank { null }) },
                enabled = name.isNotBlank() && url.isNotBlank()
            ) {
                Text("Lưu")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Hủy")
            }
        }
    )
}

@Composable
fun ScheduledTasksSection(taskScheduler: TaskScheduler) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val tasks by taskScheduler.tasks.collectAsState()
    var showCreateDialog by remember { mutableStateOf(false) }

    val timeFmt = remember { SimpleDateFormat("HH:mm dd/MM", Locale.getDefault()) }

    Text(
        text = "Lịch chạy tự động (Cronjob)",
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
            if (tasks.isEmpty()) {
                Text(
                    text = "Chưa có lịch chạy tự động nào. Bạn có thể tạo tại đây hoặc nhắn trực tiếp cho PocketAgent để hẹn lịch.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                tasks.forEachIndexed { idx, task ->
                    ScheduledTaskCardItem(
                        task = task,
                        timeFmt = timeFmt,
                        onToggle = { enabled ->
                            scope.launch {
                                withContext(Dispatchers.IO) {
                                    taskScheduler.setTaskEnabled(task.id, enabled)
                                }
                            }
                        },
                        onRunNow = {
                            runCatching {
                                AgentForegroundService.runScheduledTask(context, task.id, isManualTest = true)
                                Toast.makeText(
                                    context,
                                    "Đang chạy thử '${task.name}'...",
                                    Toast.LENGTH_SHORT
                                ).show()
                            }.onFailure { err ->
                                Toast.makeText(
                                    context,
                                    "Không thể chạy thử: ${err.message}",
                                    Toast.LENGTH_LONG
                                ).show()
                            }
                        },
                        onDelete = {
                            scope.launch {
                                withContext(Dispatchers.IO) {
                                    taskScheduler.deleteTask(task.id)
                                }
                                Toast.makeText(context, "Đã xóa lịch '${task.name}'", Toast.LENGTH_SHORT).show()
                            }
                        }
                    )
                    if (idx < tasks.lastIndex) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outline)
                    }
                }
            }

            Button(
                onClick = { showCreateDialog = true },
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(imageVector = Icons.Default.Add, contentDescription = null)
                Spacer(modifier = Modifier.width(6.dp))
                Text("Tạo lịch mới")
            }
        }
    }

    if (showCreateDialog) {
        CreateScheduledTaskDialog(
            onDismiss = { showCreateDialog = false },
            onCreate = { name, prompt, hour, minute, repeatType, intervalHours, notifyTelegram ->
                showCreateDialog = false
                scope.launch {
                    withContext(Dispatchers.IO) {
                        taskScheduler.createAndScheduleTask(
                            name = name,
                            prompt = prompt,
                            hour = hour,
                            minute = minute,
                            repeatType = repeatType,
                            intervalHours = intervalHours,
                            notifyTelegram = notifyTelegram
                        )
                    }
                    Toast.makeText(context, "Đã tạo lịch '$name'", Toast.LENGTH_SHORT).show()
                }
            }
        )
    }
}

@Composable
private fun ScheduledTaskCardItem(
    task: ScheduledTaskRecord,
    timeFmt: SimpleDateFormat,
    onToggle: (Boolean) -> Unit,
    onRunNow: () -> Unit,
    onDelete: () -> Unit
) {
    val timeLabel = String.format(Locale.US, "%02d:%02d", task.hour, task.minute)
    val repeatLabel = when (task.repeatType) {
        TaskScheduler.REPEAT_ONCE -> "Một lần"
        TaskScheduler.REPEAT_INTERVAL_HOURS -> "Mỗi ${task.intervalHours} giờ"
        else -> "Hàng ngày"
    }

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = task.name,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "$timeLabel • $repeatLabel${if (task.notifyTelegram) " • Telegram" else ""}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            Switch(
                checked = task.enabled,
                onCheckedChange = onToggle
            )
        }

        if (task.lastRunAt > 0L || !task.lastResult.isNullOrBlank()) {
            val lastRunStr = if (task.lastRunAt > 0L) timeFmt.format(Date(task.lastRunAt)) else ""
            Text(
                text = "Lần chạy gần nhất ($lastRunStr): ${task.lastResult.orEmpty()}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedButton(onClick = onRunNow) {
                Icon(
                    imageVector = Icons.Default.PlayArrow,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text("Chạy ngay")
            }
            Spacer(modifier = Modifier.weight(1f))
            IconButton(onClick = onDelete) {
                Icon(
                    imageVector = Icons.Default.Delete,
                    contentDescription = "Xóa lịch",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CreateScheduledTaskDialog(
    onDismiss: () -> Unit,
    onCreate: (
        name: String,
        prompt: String,
        hour: Int,
        minute: Int,
        repeatType: String,
        intervalHours: Int,
        notifyTelegram: Boolean
    ) -> Unit
) {
    var name by remember { mutableStateOf("") }
    var prompt by remember { mutableStateOf("") }
    var hourText by remember { mutableStateOf("07") }
    var minuteText by remember { mutableStateOf("30") }
    var repeatType by remember { mutableStateOf(TaskScheduler.REPEAT_DAILY) }
    var intervalHoursText by remember { mutableStateOf("6") }
    var notifyTelegram by remember { mutableStateOf(true) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Tạo lịch tự động mới") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Tên tác vụ") },
                    placeholder = { Text("Tóm tắt thông báo sáng") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = prompt,
                    onValueChange = { prompt = it },
                    label = { Text("Câu lệnh (Prompt)") },
                    placeholder = { Text("Đọc 10 thông báo mới nhất và tóm tắt ngắn gọn") },
                    minLines = 2,
                    maxLines = 4,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = hourText,
                        onValueChange = { hourText = it.filter(Char::isDigit).take(2) },
                        label = { Text("Giờ (0-23)") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = minuteText,
                        onValueChange = { minuteText = it.filter(Char::isDigit).take(2) },
                        label = { Text("Phút (0-59)") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.weight(1f)
                    )
                }

                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(
                        selected = repeatType == TaskScheduler.REPEAT_DAILY,
                        onClick = { repeatType = TaskScheduler.REPEAT_DAILY },
                        label = { Text("Hàng ngày") }
                    )
                    FilterChip(
                        selected = repeatType == TaskScheduler.REPEAT_ONCE,
                        onClick = { repeatType = TaskScheduler.REPEAT_ONCE },
                        label = { Text("Một lần") }
                    )
                    FilterChip(
                        selected = repeatType == TaskScheduler.REPEAT_INTERVAL_HOURS,
                        onClick = { repeatType = TaskScheduler.REPEAT_INTERVAL_HOURS },
                        label = { Text("Mỗi N giờ") }
                    )
                }

                if (repeatType == TaskScheduler.REPEAT_INTERVAL_HOURS) {
                    OutlinedTextField(
                        value = intervalHoursText,
                        onValueChange = { intervalHoursText = it.filter(Char::isDigit).take(3) },
                        label = { Text("Số giờ lặp lại") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Gửi báo cáo về Telegram",
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f)
                    )
                    Switch(
                        checked = notifyTelegram,
                        onCheckedChange = { notifyTelegram = it }
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val h = (hourText.toIntOrNull() ?: 7).coerceIn(0, 23)
                    val m = (minuteText.toIntOrNull() ?: 0).coerceIn(0, 59)
                    val interval = (intervalHoursText.toIntOrNull() ?: 6).coerceAtLeast(1)
                    onCreate(name, prompt, h, m, repeatType, interval, notifyTelegram)
                },
                enabled = name.isNotBlank() && prompt.isNotBlank()
            ) {
                Text("Tạo lịch")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Hủy")
            }
        }
    )
}
