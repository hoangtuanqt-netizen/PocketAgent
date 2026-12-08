package com.pocketagent.app.data.prefs

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class ProviderPreset(
    val displayName: String,
    val defaultBaseUrl: String,
    val defaultModel: String
) {
    OPENROUTER(
        displayName = "OpenRouter",
        defaultBaseUrl = "https://openrouter.ai/api/v1",
        defaultModel = "google/gemini-2.0-flash-001"
    ),
    GOOGLE_AI_STUDIO(
        displayName = "Google AI Studio",
        defaultBaseUrl = "https://generativelanguage.googleapis.com/v1beta/openai",
        defaultModel = "gemini-2.0-flash"
    ),
    CUSTOM(
        displayName = "Custom",
        defaultBaseUrl = "http://localhost:8080/v1",
        defaultModel = "gpt-4o-mini"
    );

    companion object {
        fun fromName(name: String?): ProviderPreset {
            return entries.firstOrNull { it.name == name } ?: OPENROUTER
        }
    }
}

data class SettingsSnapshot(
    val providerPreset: ProviderPreset,
    val baseUrl: String,
    val apiKey: String,
    val modelId: String,
    val systemPrompt: String,
    val backgroundServiceEnabled: Boolean,
    val screenControlEnabled: Boolean,
    val maxToolRounds: Int,
    val notifAutoForwardEnabled: Boolean,
    val notifForwardKeywords: String,
    val telegramEnabled: Boolean,
    val telegramBotToken: String,
    val telegramAllowedChatIds: String,
    val voiceAutoSpeak: Boolean,
    val voiceAutoSend: Boolean,
    val voiceSpeechRate: Float
) {
    fun parsedAllowedChatIds(): List<Long> {
        return telegramAllowedChatIds
            .split(',', ';', ' ', '\n')
            .mapNotNull { it.trim().toLongOrNull() }
            .distinct()
    }

    fun parsedForwardKeywords(): List<String> {
        return notifForwardKeywords
            .split(',', ';', '\n')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
    }
}

class AppSettings(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _state = MutableStateFlow(loadSnapshot())
    val state: StateFlow<SettingsSnapshot> = _state.asStateFlow()

    val current: SettingsSnapshot
        get() = _state.value

    private fun loadSnapshot(): SettingsSnapshot {
        val preset = ProviderPreset.fromName(prefs.getString(KEY_PROVIDER_PRESET, ProviderPreset.OPENROUTER.name))
        return SettingsSnapshot(
            providerPreset = preset,
            baseUrl = prefs.getString(KEY_BASE_URL, preset.defaultBaseUrl).orEmpty(),
            apiKey = prefs.getString(KEY_API_KEY, "").orEmpty(),
            modelId = prefs.getString(KEY_MODEL_ID, preset.defaultModel).orEmpty(),
            systemPrompt = prefs.getString(KEY_SYSTEM_PROMPT, DEFAULT_SYSTEM_PROMPT) ?: DEFAULT_SYSTEM_PROMPT,
            backgroundServiceEnabled = prefs.getBoolean(KEY_BACKGROUND_SERVICE, false),
            screenControlEnabled = prefs.getBoolean(KEY_SCREEN_CONTROL, false),
            maxToolRounds = prefs.getInt(KEY_MAX_TOOL_ROUNDS, DEFAULT_MAX_TOOL_ROUNDS).coerceIn(1, 30),
            notifAutoForwardEnabled = prefs.getBoolean(KEY_NOTIF_AUTO_FORWARD, false),
            notifForwardKeywords = prefs.getString(KEY_NOTIF_FORWARD_KEYWORDS, DEFAULT_FORWARD_KEYWORDS)
                ?: DEFAULT_FORWARD_KEYWORDS,
            telegramEnabled = prefs.getBoolean(KEY_TELEGRAM_ENABLED, false),
            telegramBotToken = prefs.getString(KEY_TELEGRAM_BOT_TOKEN, "").orEmpty(),
            telegramAllowedChatIds = prefs.getString(KEY_TELEGRAM_ALLOWED_CHAT_IDS, "").orEmpty(),
            voiceAutoSpeak = prefs.getBoolean(KEY_VOICE_AUTO_SPEAK, false),
            voiceAutoSend = prefs.getBoolean(KEY_VOICE_AUTO_SEND, true),
            voiceSpeechRate = prefs.getFloat(KEY_VOICE_SPEECH_RATE, DEFAULT_SPEECH_RATE).coerceIn(0.7f, 1.8f)
        )
    }

    fun selectPreset(preset: ProviderPreset) {
        val editor = prefs.edit().putString(KEY_PROVIDER_PRESET, preset.name)
        if (preset != ProviderPreset.CUSTOM) {
            editor.putString(KEY_BASE_URL, preset.defaultBaseUrl)
            editor.putString(KEY_MODEL_ID, preset.defaultModel)
        }
        editor.apply()
        _state.value = loadSnapshot()
    }

    fun setBaseUrl(value: String) {
        prefs.edit().putString(KEY_BASE_URL, value.trim()).apply()
        _state.value = loadSnapshot()
    }

    fun setApiKey(value: String) {
        prefs.edit().putString(KEY_API_KEY, value.trim()).apply()
        _state.value = loadSnapshot()
    }

    fun setModelId(value: String) {
        prefs.edit().putString(KEY_MODEL_ID, value.trim()).apply()
        _state.value = loadSnapshot()
    }

    fun setSystemPrompt(value: String) {
        prefs.edit().putString(KEY_SYSTEM_PROMPT, value).apply()
        _state.value = loadSnapshot()
    }

    fun setBackgroundServiceEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_BACKGROUND_SERVICE, enabled).apply()
        _state.value = loadSnapshot()
    }

    fun setScreenControlEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_SCREEN_CONTROL, enabled).apply()
        _state.value = loadSnapshot()
    }

    fun setMaxToolRounds(rounds: Int) {
        val clamped = rounds.coerceIn(1, 30)
        prefs.edit().putInt(KEY_MAX_TOOL_ROUNDS, clamped).apply()
        _state.value = loadSnapshot()
    }

    fun setNotifAutoForwardEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_NOTIF_AUTO_FORWARD, enabled).apply()
        _state.value = loadSnapshot()
    }

    fun setNotifForwardKeywords(keywords: String) {
        prefs.edit().putString(KEY_NOTIF_FORWARD_KEYWORDS, keywords).apply()
        _state.value = loadSnapshot()
    }

    fun setTelegramEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_TELEGRAM_ENABLED, enabled).apply()
        _state.value = loadSnapshot()
    }

    fun setTelegramBotToken(token: String) {
        prefs.edit().putString(KEY_TELEGRAM_BOT_TOKEN, token.trim()).apply()
        _state.value = loadSnapshot()
    }

    fun setTelegramAllowedChatIds(chatIds: String) {
        prefs.edit().putString(KEY_TELEGRAM_ALLOWED_CHAT_IDS, chatIds).apply()
        _state.value = loadSnapshot()
    }

    fun addTelegramAllowedChatId(chatId: Long) {
        val currentIds = current.parsedAllowedChatIds().toMutableList()
        if (!currentIds.contains(chatId)) {
            currentIds.add(chatId)
            setTelegramAllowedChatIds(currentIds.joinToString(", "))
        }
    }

    fun getTelegramLastUpdateId(): Long = prefs.getLong(KEY_TELEGRAM_LAST_UPDATE_ID, 0L)

    fun setTelegramLastUpdateId(updateId: Long) {
        prefs.edit().putLong(KEY_TELEGRAM_LAST_UPDATE_ID, updateId).apply()
    }

    fun getTelegramSessionId(): Long = prefs.getLong(KEY_TELEGRAM_SESSION_ID, -1L)

    fun setTelegramSessionId(sessionId: Long) {
        prefs.edit().putLong(KEY_TELEGRAM_SESSION_ID, sessionId).apply()
    }

    fun setVoiceAutoSpeak(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_VOICE_AUTO_SPEAK, enabled).apply()
        _state.value = loadSnapshot()
    }

    fun setVoiceAutoSend(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_VOICE_AUTO_SEND, enabled).apply()
        _state.value = loadSnapshot()
    }

    fun setVoiceSpeechRate(rate: Float) {
        val clamped = rate.coerceIn(0.7f, 1.8f)
        prefs.edit().putFloat(KEY_VOICE_SPEECH_RATE, clamped).apply()
        _state.value = loadSnapshot()
    }

    companion object {
        private const val PREFS_NAME = "pocket_agent_settings"
        private const val KEY_PROVIDER_PRESET = "provider_preset"
        private const val KEY_BASE_URL = "base_url"
        private const val KEY_API_KEY = "api_key"
        private const val KEY_MODEL_ID = "model_id"
        private const val KEY_SYSTEM_PROMPT = "system_prompt"
        private const val KEY_BACKGROUND_SERVICE = "background_service_enabled"
        private const val KEY_SCREEN_CONTROL = "screen_control_enabled"
        private const val KEY_MAX_TOOL_ROUNDS = "max_tool_rounds"
        private const val KEY_NOTIF_AUTO_FORWARD = "notif_auto_forward_enabled"
        private const val KEY_NOTIF_FORWARD_KEYWORDS = "notif_forward_keywords"
        private const val KEY_TELEGRAM_ENABLED = "telegram_enabled"
        private const val KEY_TELEGRAM_BOT_TOKEN = "telegram_bot_token"
        private const val KEY_TELEGRAM_ALLOWED_CHAT_IDS = "telegram_allowed_chat_ids"
        private const val KEY_TELEGRAM_LAST_UPDATE_ID = "telegram_last_update_id"
        private const val KEY_TELEGRAM_SESSION_ID = "telegram_session_id"
        private const val KEY_VOICE_AUTO_SPEAK = "voice_auto_speak"
        private const val KEY_VOICE_AUTO_SEND = "voice_auto_send"
        private const val KEY_VOICE_SPEECH_RATE = "voice_speech_rate"

        const val DEFAULT_MAX_TOOL_ROUNDS = 15
        const val DEFAULT_SPEECH_RATE = 1.1f
        const val DEFAULT_FORWARD_KEYWORDS = "biến động, số dư, ACB, MBBank, chuyển khoản, zalo"

        const val DEFAULT_SYSTEM_PROMPT =
            "Bạn là PocketAgent, một trợ lý AI cá nhân siêu nhẹ chạy trực tiếp trên Android. " +
                "Hãy trả lời súc tích, rõ ràng, trung thực và ưu tiên tiếng Việt khi người dùng trao đổi bằng tiếng Việt. " +
                "Khi cần thông tin thiết bị, ghi nhớ dài hạn hoặc gọi API ngoài, hãy chủ động sử dụng các công cụ (tools) được cung cấp."
    }
}
