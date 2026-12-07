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
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // Reserved for future schema migrations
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

    companion object {
        private const val DATABASE_NAME = "pocket_agent.db"
        private const val DATABASE_VERSION = 1
    }
}
