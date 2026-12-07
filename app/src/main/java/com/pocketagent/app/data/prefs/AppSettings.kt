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
    val backgroundServiceEnabled: Boolean
)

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
            backgroundServiceEnabled = prefs.getBoolean(KEY_BACKGROUND_SERVICE, false)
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

    companion object {
        private const val PREFS_NAME = "pocket_agent_settings"
        private const val KEY_PROVIDER_PRESET = "provider_preset"
        private const val KEY_BASE_URL = "base_url"
        private const val KEY_API_KEY = "api_key"
        private const val KEY_MODEL_ID = "model_id"
        private const val KEY_SYSTEM_PROMPT = "system_prompt"
        private const val KEY_BACKGROUND_SERVICE = "background_service_enabled"

        const val DEFAULT_SYSTEM_PROMPT =
            "Bạn là PocketAgent, một trợ lý AI cá nhân siêu nhẹ chạy trực tiếp trên Android. " +
                "Hãy trả lời súc tích, rõ ràng, trung thực và ưu tiên tiếng Việt khi người dùng trao đổi bằng tiếng Việt. " +
                "Khi cần thông tin thiết bị, ghi nhớ dài hạn hoặc gọi API ngoài, hãy chủ động sử dụng các công cụ (tools) được cung cấp."
    }
}
