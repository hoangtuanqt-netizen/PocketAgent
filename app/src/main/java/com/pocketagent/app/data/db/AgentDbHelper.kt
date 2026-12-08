package com.pocketagent.app.data.db

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

data class ChatSession(
    val id: Long,
    val title: String,
    val createdAt: Long,
    val updatedAt: Long
)

data class ChatMessage(
    val id: Long,
    val sessionId: Long,
    val role: String,
    val content: String,
    val toolCallId: String? = null,
    val toolCallsJson: String? = null,
    val timestamp: Long
)

data class MemoryEntry(
    val key: String,
    val value: String,
    val updatedAt: Long
)

data class NotificationRecord(
    val id: Long,
    val notifKey: String,
    val packageName: String,
    val appName: String,
    val title: String,
    val text: String,
    val canReply: Boolean,
    val timestamp: Long
)

data class McpServerRecord(
    val id: Long,
    val name: String,
    val url: String,
    val transport: String,
    val authHeader: String?,
    val enabled: Boolean,
    val cachedToolsJson: String?,
    val lastSynced: Long
)

data class ScheduledTaskRecord(
    val id: Long,
    val name: String,
    val prompt: String,
    val hour: Int,
    val minute: Int,
    val repeatType: String,
    val intervalHours: Int,
    val notifyTelegram: Boolean,
    val enabled: Boolean,
    val lastRunAt: Long,
    val lastResult: String?
)

class AgentDbHelper(context: Context) : SQLiteOpenHelper(
    context.applicationContext,
    DATABASE_NAME,
    null,
    DATABASE_VERSION
) {

    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        db.setForeignKeyConstraintsEnabled(true)
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE sessions (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                title TEXT NOT NULL,
                created_at INTEGER NOT NULL,
                updated_at INTEGER NOT NULL
            )
            """.trimIndent()
        )

        db.execSQL(
            """
            CREATE TABLE messages (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                session_id INTEGER NOT NULL,
                role TEXT NOT NULL,
                content TEXT NOT NULL,
                tool_call_id TEXT,
                tool_calls_json TEXT,
                timestamp INTEGER NOT NULL,
                FOREIGN KEY(session_id) REFERENCES sessions(id) ON DELETE CASCADE
            )
            """.trimIndent()
        )

        db.execSQL(
            "CREATE INDEX idx_messages_session_id ON messages(session_id, id)"
        )

        db.execSQL(
            """
            CREATE TABLE memories (
                key TEXT PRIMARY KEY,
                value TEXT NOT NULL,
                updated_at INTEGER NOT NULL
            )
            """.trimIndent()
        )

        createNotificationsTable(db)
        createMcpAndSchedulerTables(db)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            createNotificationsTable(db)
        }
        if (oldVersion < 3) {
            createMcpAndSchedulerTables(db)
        }
    }

    private fun createMcpAndSchedulerTables(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS mcp_servers (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                name TEXT NOT NULL,
                url TEXT NOT NULL,
                transport TEXT NOT NULL,
                auth_header TEXT,
                enabled INTEGER NOT NULL DEFAULT 1,
                cached_tools_json TEXT,
                last_synced INTEGER DEFAULT 0
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS scheduled_tasks (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                name TEXT NOT NULL,
                prompt TEXT NOT NULL,
                hour INTEGER NOT NULL,
                minute INTEGER NOT NULL,
                repeat_type TEXT NOT NULL,
                interval_hours INTEGER DEFAULT 24,
                notify_telegram INTEGER NOT NULL DEFAULT 1,
                enabled INTEGER NOT NULL DEFAULT 1,
                last_run_at INTEGER DEFAULT 0,
                last_result TEXT
            )
            """.trimIndent()
        )
    }

    private fun createNotificationsTable(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS notifications (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                notif_key TEXT NOT NULL,
                package_name TEXT NOT NULL,
                app_name TEXT NOT NULL,
                title TEXT NOT NULL,
                text TEXT NOT NULL,
                can_reply INTEGER NOT NULL DEFAULT 0,
                timestamp INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS idx_notifications_timestamp ON notifications(timestamp DESC, id DESC)"
        )
    }

    @Synchronized
    fun createSession(title: String = "Cuộc trò chuyện mới"): ChatSession {
        val now = System.currentTimeMillis()
        val values = ContentValues().apply {
            put("title", title)
            put("created_at", now)
            put("updated_at", now)
        }
        val id = writableDatabase.insert("sessions", null, values)
        return ChatSession(id = id, title = title, createdAt = now, updatedAt = now)
    }

    @Synchronized
    fun getAllSessions(): List<ChatSession> {
        val result = mutableListOf<ChatSession>()
        readableDatabase.rawQuery(
            "SELECT id, title, created_at, updated_at FROM sessions ORDER BY updated_at DESC, id DESC",
            null
        ).use { cursor ->
            while (cursor.moveToNext()) {
                result.add(
                    ChatSession(
                        id = cursor.getLong(0),
                        title = cursor.getString(1),
                        createdAt = cursor.getLong(2),
                        updatedAt = cursor.getLong(3)
                    )
                )
            }
        }
        return result
    }

    @Synchronized
    fun getOrCreateLatestSession(): ChatSession {
        val sessions = getAllSessions()
        return sessions.firstOrNull() ?: createSession()
    }

    @Synchronized
    fun updateSessionTitle(sessionId: Long, title: String) {
        val values = ContentValues().apply {
            put("title", title)
            put("updated_at", System.currentTimeMillis())
        }
        writableDatabase.update("sessions", values, "id = ?", arrayOf(sessionId.toString()))
    }

    @Synchronized
    fun touchSession(sessionId: Long) {
        val values = ContentValues().apply {
            put("updated_at", System.currentTimeMillis())
        }
        writableDatabase.update("sessions", values, "id = ?", arrayOf(sessionId.toString()))
    }

    @Synchronized
    fun deleteSession(sessionId: Long) {
        writableDatabase.delete("sessions", "id = ?", arrayOf(sessionId.toString()))
    }

    @Synchronized
    fun insertMessage(
        sessionId: Long,
        role: String,
        content: String,
        toolCallId: String? = null,
        toolCallsJson: String? = null,
        timestamp: Long = System.currentTimeMillis()
    ): ChatMessage {
        val values = ContentValues().apply {
            put("session_id", sessionId)
            put("role", role)
            put("content", content)
            if (toolCallId != null) put("tool_call_id", toolCallId) else putNull("tool_call_id")
            if (toolCallsJson != null) put("tool_calls_json", toolCallsJson) else putNull("tool_calls_json")
            put("timestamp", timestamp)
        }
        val id = writableDatabase.insert("messages", null, values)
        touchSession(sessionId)
        return ChatMessage(
            id = id,
            sessionId = sessionId,
            role = role,
            content = content,
            toolCallId = toolCallId,
            toolCallsJson = toolCallsJson,
            timestamp = timestamp
        )
    }

    @Synchronized
    fun getMessagesForSession(sessionId: Long): List<ChatMessage> {
        val result = mutableListOf<ChatMessage>()
        readableDatabase.rawQuery(
            """
            SELECT id, session_id, role, content, tool_call_id, tool_calls_json, timestamp
            FROM messages
            WHERE session_id = ?
            ORDER BY id ASC
            """.trimIndent(),
            arrayOf(sessionId.toString())
        ).use { cursor ->
            while (cursor.moveToNext()) {
                result.add(
                    ChatMessage(
                        id = cursor.getLong(0),
                        sessionId = cursor.getLong(1),
                        role = cursor.getString(2),
                        content = cursor.getString(3),
                        toolCallId = if (cursor.isNull(4)) null else cursor.getString(4),
                        toolCallsJson = if (cursor.isNull(5)) null else cursor.getString(5),
                        timestamp = cursor.getLong(6)
                    )
                )
            }
        }
        return result
    }

    @Synchronized
    fun saveMemory(key: String, value: String) {
        val now = System.currentTimeMillis()
        val values = ContentValues().apply {
            put("key", key.trim())
            put("value", value.trim())
            put("updated_at", now)
        }
        writableDatabase.insertWithOnConflict(
            "memories",
            null,
            values,
            SQLiteDatabase.CONFLICT_REPLACE
        )
    }

    @Synchronized
    fun getAllMemories(): List<MemoryEntry> {
        val result = mutableListOf<MemoryEntry>()
        readableDatabase.rawQuery(
            "SELECT key, value, updated_at FROM memories ORDER BY updated_at DESC",
            null
        ).use { cursor ->
            while (cursor.moveToNext()) {
                result.add(
                    MemoryEntry(
                        key = cursor.getString(0),
                        value = cursor.getString(1),
                        updatedAt = cursor.getLong(2)
                    )
                )
            }
        }
        return result
    }

    @Synchronized
    fun deleteMemory(key: String) {
        writableDatabase.delete("memories", "key = ?", arrayOf(key))
    }

    @Synchronized
    fun insertNotification(
        notifKey: String,
        packageName: String,
        appName: String,
        title: String,
        text: String,
        canReply: Boolean,
        timestamp: Long = System.currentTimeMillis()
    ): NotificationRecord {
        val values = ContentValues().apply {
            put("notif_key", notifKey)
            put("package_name", packageName)
            put("app_name", appName)
            put("title", title)
            put("text", text)
            put("can_reply", if (canReply) 1 else 0)
            put("timestamp", timestamp)
        }
        val id = writableDatabase.insert("notifications", null, values)
        pruneNotifications(MAX_NOTIFICATIONS)
        return NotificationRecord(
            id = id,
            notifKey = notifKey,
            packageName = packageName,
            appName = appName,
            title = title,
            text = text,
            canReply = canReply,
            timestamp = timestamp
        )
    }

    @Synchronized
    fun getRecentNotifications(limit: Int = 10, query: String? = null): List<NotificationRecord> {
        val safeLimit = limit.coerceIn(1, 50)
        val result = mutableListOf<NotificationRecord>()
        val trimmedQuery = query?.trim().orEmpty()

        val cursor = if (trimmedQuery.isEmpty()) {
            readableDatabase.rawQuery(
                """
                SELECT id, notif_key, package_name, app_name, title, text, can_reply, timestamp
                FROM notifications
                ORDER BY timestamp DESC, id DESC
                LIMIT ?
                """.trimIndent(),
                arrayOf(safeLimit.toString())
            )
        } else {
            val like = "%$trimmedQuery%"
            readableDatabase.rawQuery(
                """
                SELECT id, notif_key, package_name, app_name, title, text, can_reply, timestamp
                FROM notifications
                WHERE app_name LIKE ? OR package_name LIKE ? OR title LIKE ? OR text LIKE ?
                ORDER BY timestamp DESC, id DESC
                LIMIT ?
                """.trimIndent(),
                arrayOf(like, like, like, like, safeLimit.toString())
            )
        }

        cursor.use { c ->
            while (c.moveToNext()) {
                result.add(
                    NotificationRecord(
                        id = c.getLong(0),
                        notifKey = c.getString(1),
                        packageName = c.getString(2),
                        appName = c.getString(3),
                        title = c.getString(4),
                        text = c.getString(5),
                        canReply = c.getInt(6) == 1,
                        timestamp = c.getLong(7)
                    )
                )
            }
        }
        return result
    }

    @Synchronized
    fun getNotificationById(id: Long): NotificationRecord? {
        readableDatabase.rawQuery(
            """
            SELECT id, notif_key, package_name, app_name, title, text, can_reply, timestamp
            FROM notifications
            WHERE id = ?
            LIMIT 1
            """.trimIndent(),
            arrayOf(id.toString())
        ).use { c ->
            if (c.moveToFirst()) {
                return NotificationRecord(
                    id = c.getLong(0),
                    notifKey = c.getString(1),
                    packageName = c.getString(2),
                    appName = c.getString(3),
                    title = c.getString(4),
                    text = c.getString(5),
                    canReply = c.getInt(6) == 1,
                    timestamp = c.getLong(7)
                )
            }
        }
        return null
    }

    @Synchronized
    private fun pruneNotifications(maxRows: Int) {
        writableDatabase.execSQL(
            """
            DELETE FROM notifications
            WHERE id NOT IN (
                SELECT id FROM notifications
                ORDER BY timestamp DESC, id DESC
                LIMIT ?
            )
            """.trimIndent(),
            arrayOf(maxRows)
        )
    }

    // --- MCP Servers CRUD ---

    @Synchronized
    fun insertMcpServer(
        name: String,
        url: String,
        transport: String,
        authHeader: String?,
        enabled: Boolean = true
    ): McpServerRecord {
        val values = ContentValues().apply {
            put("name", name.trim())
            put("url", url.trim())
            put("transport", transport.trim())
            if (!authHeader.isNullOrBlank()) put("auth_header", authHeader.trim()) else putNull("auth_header")
            put("enabled", if (enabled) 1 else 0)
            putNull("cached_tools_json")
            put("last_synced", 0L)
        }
        val id = writableDatabase.insert("mcp_servers", null, values)
        return McpServerRecord(
            id = id,
            name = name.trim(),
            url = url.trim(),
            transport = transport.trim(),
            authHeader = authHeader?.trim()?.takeIf { it.isNotEmpty() },
            enabled = enabled,
            cachedToolsJson = null,
            lastSynced = 0L
        )
    }

    @Synchronized
    fun updateMcpServer(
        id: Long,
        name: String,
        url: String,
        transport: String,
        authHeader: String?,
        enabled: Boolean
    ) {
        val values = ContentValues().apply {
            put("name", name.trim())
            put("url", url.trim())
            put("transport", transport.trim())
            if (!authHeader.isNullOrBlank()) put("auth_header", authHeader.trim()) else putNull("auth_header")
            put("enabled", if (enabled) 1 else 0)
        }
        writableDatabase.update("mcp_servers", values, "id = ?", arrayOf(id.toString()))
    }

    @Synchronized
    fun setMcpServerEnabled(id: Long, enabled: Boolean) {
        val values = ContentValues().apply {
            put("enabled", if (enabled) 1 else 0)
        }
        writableDatabase.update("mcp_servers", values, "id = ?", arrayOf(id.toString()))
    }

    @Synchronized
    fun updateMcpServerCache(id: Long, cachedToolsJson: String, lastSynced: Long = System.currentTimeMillis()) {
        val values = ContentValues().apply {
            put("cached_tools_json", cachedToolsJson)
            put("last_synced", lastSynced)
        }
        writableDatabase.update("mcp_servers", values, "id = ?", arrayOf(id.toString()))
    }

    @Synchronized
    fun deleteMcpServer(id: Long) {
        writableDatabase.delete("mcp_servers", "id = ?", arrayOf(id.toString()))
    }

    @Synchronized
    fun getAllMcpServers(): List<McpServerRecord> {
        val result = mutableListOf<McpServerRecord>()
        readableDatabase.rawQuery(
            """
            SELECT id, name, url, transport, auth_header, enabled, cached_tools_json, last_synced
            FROM mcp_servers
            ORDER BY id ASC
            """.trimIndent(),
            null
        ).use { c ->
            while (c.moveToNext()) {
                result.add(
                    McpServerRecord(
                        id = c.getLong(0),
                        name = c.getString(1),
                        url = c.getString(2),
                        transport = c.getString(3),
                        authHeader = if (c.isNull(4)) null else c.getString(4),
                        enabled = c.getInt(5) == 1,
                        cachedToolsJson = if (c.isNull(6)) null else c.getString(6),
                        lastSynced = c.getLong(7)
                    )
                )
            }
        }
        return result
    }

    @Synchronized
    fun getMcpServerById(id: Long): McpServerRecord? {
        readableDatabase.rawQuery(
            """
            SELECT id, name, url, transport, auth_header, enabled, cached_tools_json, last_synced
            FROM mcp_servers
            WHERE id = ?
            LIMIT 1
            """.trimIndent(),
            arrayOf(id.toString())
        ).use { c ->
            if (c.moveToFirst()) {
                return McpServerRecord(
                    id = c.getLong(0),
                    name = c.getString(1),
                    url = c.getString(2),
                    transport = c.getString(3),
                    authHeader = if (c.isNull(4)) null else c.getString(4),
                    enabled = c.getInt(5) == 1,
                    cachedToolsJson = if (c.isNull(6)) null else c.getString(6),
                    lastSynced = c.getLong(7)
                )
            }
        }
        return null
    }

    // --- Scheduled Tasks CRUD ---

    @Synchronized
    fun insertScheduledTask(
        name: String,
        prompt: String,
        hour: Int,
        minute: Int,
        repeatType: String,
        intervalHours: Int = 24,
        notifyTelegram: Boolean = true,
        enabled: Boolean = true
    ): ScheduledTaskRecord {
        val safeHour = hour.coerceIn(0, 23)
        val safeMinute = minute.coerceIn(0, 59)
        val safeInterval = intervalHours.coerceAtLeast(1)
        val values = ContentValues().apply {
            put("name", name.trim())
            put("prompt", prompt.trim())
            put("hour", safeHour)
            put("minute", safeMinute)
            put("repeat_type", repeatType.trim())
            put("interval_hours", safeInterval)
            put("notify_telegram", if (notifyTelegram) 1 else 0)
            put("enabled", if (enabled) 1 else 0)
            put("last_run_at", 0L)
            putNull("last_result")
        }
        val id = writableDatabase.insert("scheduled_tasks", null, values)
        return ScheduledTaskRecord(
            id = id,
            name = name.trim(),
            prompt = prompt.trim(),
            hour = safeHour,
            minute = safeMinute,
            repeatType = repeatType.trim(),
            intervalHours = safeInterval,
            notifyTelegram = notifyTelegram,
            enabled = enabled,
            lastRunAt = 0L,
            lastResult = null
        )
    }

    @Synchronized
    fun setScheduledTaskEnabled(id: Long, enabled: Boolean) {
        val values = ContentValues().apply {
            put("enabled", if (enabled) 1 else 0)
        }
        writableDatabase.update("scheduled_tasks", values, "id = ?", arrayOf(id.toString()))
    }

    @Synchronized
    fun updateScheduledTaskRunResult(
        id: Long,
        lastRunAt: Long,
        lastResult: String
    ) {
        val values = ContentValues().apply {
            put("last_run_at", lastRunAt)
            put("last_result", lastResult.take(2000))
        }
        writableDatabase.update("scheduled_tasks", values, "id = ?", arrayOf(id.toString()))
    }

    @Synchronized
    fun deleteScheduledTask(id: Long) {
        writableDatabase.delete("scheduled_tasks", "id = ?", arrayOf(id.toString()))
    }

    @Synchronized
    fun getAllScheduledTasks(): List<ScheduledTaskRecord> {
        val result = mutableListOf<ScheduledTaskRecord>()
        readableDatabase.rawQuery(
            """
            SELECT id, name, prompt, hour, minute, repeat_type, interval_hours, notify_telegram, enabled, last_run_at, last_result
            FROM scheduled_tasks
            ORDER BY id ASC
            """.trimIndent(),
            null
        ).use { c ->
            while (c.moveToNext()) {
                result.add(
                    ScheduledTaskRecord(
                        id = c.getLong(0),
                        name = c.getString(1),
                        prompt = c.getString(2),
                        hour = c.getInt(3),
                        minute = c.getInt(4),
                        repeatType = c.getString(5),
                        intervalHours = c.getInt(6),
                        notifyTelegram = c.getInt(7) == 1,
                        enabled = c.getInt(8) == 1,
                        lastRunAt = c.getLong(9),
                        lastResult = if (c.isNull(10)) null else c.getString(10)
                    )
                )
            }
        }
        return result
    }

    @Synchronized
    fun getScheduledTaskById(id: Long): ScheduledTaskRecord? {
        readableDatabase.rawQuery(
            """
            SELECT id, name, prompt, hour, minute, repeat_type, interval_hours, notify_telegram, enabled, last_run_at, last_result
            FROM scheduled_tasks
            WHERE id = ?
            LIMIT 1
            """.trimIndent(),
            arrayOf(id.toString())
        ).use { c ->
            if (c.moveToFirst()) {
                return ScheduledTaskRecord(
                    id = c.getLong(0),
                    name = c.getString(1),
                    prompt = c.getString(2),
                    hour = c.getInt(3),
                    minute = c.getInt(4),
                    repeatType = c.getString(5),
                    intervalHours = c.getInt(6),
                    notifyTelegram = c.getInt(7) == 1,
                    enabled = c.getInt(8) == 1,
                    lastRunAt = c.getLong(9),
                    lastResult = if (c.isNull(10)) null else c.getString(10)
                )
            }
        }
        return null
    }

    companion object {
        private const val DATABASE_NAME = "pocket_agent.db"
        private const val DATABASE_VERSION = 3
        private const val MAX_NOTIFICATIONS = 200
    }
}
