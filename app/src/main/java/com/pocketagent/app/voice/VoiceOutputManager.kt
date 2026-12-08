package com.pocketagent.app.voice

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.pocketagent.app.data.prefs.AppSettings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

class VoiceOutputManager(
    context: Context,
    private val settings: AppSettings
) {
    private val appContext = context.applicationContext
    private val utteranceCounter = AtomicInteger(0)

    @Volatile
    private var tts: TextToSpeech? = null

    @Volatile
    private var lastUtteranceId: String? = null

    @Volatile
    private var pendingSpeech: Pair<String, Boolean>? = null

    private val _isReady = MutableStateFlow(false)
    val isReady: StateFlow<Boolean> = _isReady.asStateFlow()

    private val _isSpeaking = MutableStateFlow(false)
    val isSpeaking: StateFlow<Boolean> = _isSpeaking.asStateFlow()

    init {
        initTts()
    }

    private fun initTts() {
        tts = TextToSpeech(appContext) { status ->
            if (status == TextToSpeech.SUCCESS) {
                val engine = tts ?: return@TextToSpeech
                val viLocale = Locale.forLanguageTag("vi-VN")
                val langResult = engine.setLanguage(viLocale)
                if (langResult == TextToSpeech.LANG_MISSING_DATA || langResult == TextToSpeech.LANG_NOT_SUPPORTED) {
                    engine.setLanguage(Locale.getDefault())
                }
                engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {
                        _isSpeaking.value = true
                    }

                    override fun onDone(utteranceId: String?) {
                        if (utteranceId == lastUtteranceId) {
                            _isSpeaking.value = false
                        }
                    }

                    @Deprecated("Deprecated in API 21")
                    override fun onError(utteranceId: String?) {
                        if (utteranceId == lastUtteranceId) {
                            _isSpeaking.value = false
                        }
                    }

                    override fun onError(utteranceId: String?, errorCode: Int) {
                        if (utteranceId == lastUtteranceId) {
                            _isSpeaking.value = false
                        }
                    }
                })
                _isReady.value = true
                val pending = pendingSpeech
                if (pending != null) {
                    pendingSpeech = null
                    speak(pending.first, pending.second)
                }
            } else {
                _isReady.value = false
            }
        }
    }

    fun speak(text: String, flush: Boolean = true) {
        val cleaned = cleanForSpeech(text)
        if (cleaned.isBlank()) return

        val engine = tts
        if (engine == null || !_isReady.value) {
            pendingSpeech = cleaned to flush
            if (engine == null) initTts()
            return
        }

        val rate = settings.current.voiceSpeechRate.coerceIn(0.7f, 1.8f)
        engine.setSpeechRate(rate)

        val maxLen = runCatching { TextToSpeech.getMaxSpeechInputLength() }
            .getOrDefault(MAX_CHUNK_CHARS)
            .coerceIn(500, MAX_CHUNK_CHARS)

        val chunks = splitIntoSpeechChunks(cleaned, maxLen)
        if (chunks.isEmpty()) return

        chunks.forEachIndexed { idx, chunk ->
            val utteranceId = "pa_tts_${utteranceCounter.incrementAndGet()}"
            if (idx == chunks.lastIndex) {
                lastUtteranceId = utteranceId
            }
            val queueMode = if (idx == 0 && flush) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
            engine.speak(chunk, queueMode, null, utteranceId)
        }
        _isSpeaking.value = true
    }

    fun stop() {
        pendingSpeech = null
        lastUtteranceId = null
        runCatching { tts?.stop() }
        _isSpeaking.value = false
    }

    fun release() {
        stop()
        runCatching { tts?.shutdown() }
        tts = null
        _isReady.value = false
    }

    companion object {
        private const val MAX_CHUNK_CHARS = 3400

        private val CODE_BLOCK_REGEX = Regex("```[\\s\\S]*?```")
        private val URL_REGEX = Regex("https?://\\S+")
        private val MARKDOWN_LINK_REGEX = Regex("\\[([^\\]]+)]\\((https?://[^)]+)\\)")
        private val HEADING_REGEX = Regex("(?m)^#{1,6}\\s*")
        private val BULLET_REGEX = Regex("(?m)^\\s*[-*+]\\s+")
        private val MULTI_SPACE_REGEX = Regex("[ \\t]+")
        private val MULTI_NEWLINE_REGEX = Regex("\\n{2,}")

        fun cleanForSpeech(raw: String): String {
            if (raw.isBlank()) return ""
            var text = raw
            text = CODE_BLOCK_REGEX.replace(text, " đoạn mã ")
            text = MARKDOWN_LINK_REGEX.replace(text, "$1")
            text = URL_REGEX.replace(text, " đường dẫn liên kết ")
            text = HEADING_REGEX.replace(text, "")
            text = BULLET_REGEX.replace(text, "")
            text = text
                .replace("**", "")
                .replace("__", "")
                .replace("`", "")
                .replace("*", "")
                .replace("|", ", ")
            text = MULTI_SPACE_REGEX.replace(text, " ")
            text = MULTI_NEWLINE_REGEX.replace(text, "\n")
            return text.trim()
        }

        private fun splitIntoSpeechChunks(text: String, maxLen: Int): List<String> {
            if (text.length <= maxLen) return listOf(text)
            val result = mutableListOf<String>()
            var start = 0
            while (start < text.length) {
                val end = (start + maxLen).coerceAtMost(text.length)
                if (end == text.length) {
                    val tail = text.substring(start, end).trim()
                    if (tail.isNotEmpty()) result.add(tail)
                    break
                }
                val slice = text.substring(start, end)
                val breakPos = maxOf(
                    slice.lastIndexOf('\n'),
                    slice.lastIndexOf('.'),
                    slice.lastIndexOf('?'),
                    slice.lastIndexOf('!')
                )
                val cut = if (breakPos > maxLen / 3) start + breakPos + 1 else end
                val part = text.substring(start, cut).trim()
                if (part.isNotEmpty()) result.add(part)
                start = cut
            }
            return result
        }
    }
}
