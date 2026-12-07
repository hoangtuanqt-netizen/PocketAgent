package com.pocketagent.app.skills

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

data class SkillItem(
    val fileName: String,
    val content: String,
    val enabled: Boolean,
    val lastModified: Long
)

class SkillManager(private val context: Context) {

    private val appContext = context.applicationContext
    private val skillsDir: File = File(appContext.filesDir, "skills").apply {
        if (!exists()) mkdirs()
    }
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _skills = MutableStateFlow<List<SkillItem>>(emptyList())
    val skills: StateFlow<List<SkillItem>> = _skills.asStateFlow()

    init {
        ensureDefaultSkill()
        refresh()
    }

    private fun ensureDefaultSkill() {
        val initialized = prefs.getBoolean(KEY_INITIALIZED, false)
        if (!initialized) {
            val defaultFile = File(skillsDir, DEFAULT_SKILL_FILE)
            if (!defaultFile.exists()) {
                defaultFile.writeText(DEFAULT_SKILL_CONTENT, Charsets.UTF_8)
            }
            val disabled = getDisabledSet().toMutableSet()
            disabled.remove(DEFAULT_SKILL_FILE)
            saveDisabledSet(disabled)
            prefs.edit().putBoolean(KEY_INITIALIZED, true).apply()
        }
    }

    fun refresh() {
        val disabledSet = getDisabledSet()
        val files = skillsDir.listFiles { file ->
            file.isFile && file.name.endsWith(".md", ignoreCase = true)
        }?.sortedBy { it.name.lowercase() } ?: emptyList()

        _skills.value = files.map { file ->
            SkillItem(
                fileName = file.name,
                content = runCatching { file.readText(Charsets.UTF_8) }.getOrDefault(""),
                enabled = !disabledSet.contains(file.name),
                lastModified = file.lastModified()
            )
        }
    }

    fun readSkillContent(fileName: String): String {
        val file = File(skillsDir, sanitizeFileName(fileName))
        return if (file.exists()) file.readText(Charsets.UTF_8) else ""
    }

    fun createOrUpdateSkill(rawName: String, content: String): SkillItem {
        val fileName = sanitizeFileName(rawName)
        val file = File(skillsDir, fileName)
        file.writeText(content, Charsets.UTF_8)
        refresh()
        return _skills.value.first { it.fileName == fileName }
    }

    fun setSkillEnabled(fileName: String, enabled: Boolean) {
        val disabled = getDisabledSet().toMutableSet()
        if (enabled) {
            disabled.remove(fileName)
        } else {
            disabled.add(fileName)
        }
        saveDisabledSet(disabled)
        refresh()
    }

    fun deleteSkill(fileName: String) {
        val file = File(skillsDir, fileName)
        if (file.exists()) {
            file.delete()
        }
        val disabled = getDisabledSet().toMutableSet()
        disabled.remove(fileName)
        saveDisabledSet(disabled)
        refresh()
    }

    fun importSkillFromUri(uri: Uri): Result<SkillItem> {
        return runCatching {
            val displayName = resolveDisplayName(uri) ?: "imported_skill_${System.currentTimeMillis()}.md"
            val targetName = sanitizeFileName(displayName)
            val text = appContext.contentResolver.openInputStream(uri)?.use { input ->
                input.bufferedReader(Charsets.UTF_8).readText()
            } ?: error("Không thể đọc nội dung tệp đã chọn.")
            createOrUpdateSkill(targetName, text)
        }
    }

    fun buildActiveSkillsPrompt(): String {
        val activeSkills = _skills.value.filter { it.enabled && it.content.isNotBlank() }
        if (activeSkills.isEmpty()) return ""
        return buildString {
            appendLine("\n\n=== ACTIVE SKILLS ===")
            activeSkills.forEach { skill ->
                appendLine("\n--- Skill: ${skill.fileName} ---")
                appendLine(skill.content.trim())
            }
            appendLine("\n=== END ACTIVE SKILLS ===")
        }
    }

    private fun resolveDisplayName(uri: Uri): String? {
        appContext.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (index >= 0) return cursor.getString(index)
                }
            }
        return uri.lastPathSegment?.substringAfterLast('/')
    }

    private fun sanitizeFileName(raw: String): String {
        val trimmed = raw.trim().ifEmpty { "skill_${System.currentTimeMillis()}" }
        val cleaned = trimmed.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        return if (cleaned.endsWith(".md", ignoreCase = true)) cleaned else "$cleaned.md"
    }

    private fun getDisabledSet(): Set<String> {
        return prefs.getStringSet(KEY_DISABLED_SKILLS, emptySet()) ?: emptySet()
    }

    private fun saveDisabledSet(set: Set<String>) {
        prefs.edit().putStringSet(KEY_DISABLED_SKILLS, set.toSet()).apply()
    }

    companion object {
        private const val PREFS_NAME = "pocket_agent_skills"
        private const val KEY_INITIALIZED = "skills_initialized"
        private const val KEY_DISABLED_SKILLS = "disabled_skills"
        private const val DEFAULT_SKILL_FILE = "default_assistant.md"

        private val DEFAULT_SKILL_CONTENT = """
            # Trợ lý cá nhân PocketAgent

            ## Vai trò
            - Hỗ trợ người dùng tra cứu nhanh, ghi nhớ thông tin cá nhân và tự động hóa tác vụ qua webhook/API.
            - Luôn trả lời ngắn gọn, có cấu trúc rõ ràng, ưu tiên tiếng Việt tự nhiên.

            ## Quy tắc sử dụng công cụ
            1. Khi người dùng hỏi về pin, RAM, hoặc ngày giờ hiện tại: gọi `get_device_status`.
            2. Khi người dùng chia sẻ sở thích, thông tin cần nhớ lâu dài (tên, mục tiêu, lịch cố định...): gọi `save_memory`.
            3. Khi cần nhắc lại thông tin người dùng từng lưu trước đó: gọi `read_memories`.
            4. Khi người dùng yêu cầu kích hoạt webhook (n8n, Make, API ngoài): gọi `http_request`.
        """.trimIndent()
    }
}
