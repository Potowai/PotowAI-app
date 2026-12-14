package com.assistant.potowai.voice

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale
import java.util.UUID

/**
 * Offline TTS seam with barge-in support.
 *
 * [AndroidTtsEngine] wraps the framework engine (uses the installed offline
 * voice pack when present). A sherpa-onnx Piper/Kokoro engine implements the
 * same interface in Phase 2.
 */
interface TtsEngine {
    val engineName: String
    val isSpeaking: StateFlow<Boolean>
    /** Speak [text]; resolves when utterance finishes (or is stopped). */
    suspend fun speak(text: String)
    /** Barge-in: stop current speech immediately. */
    fun stop()
    fun shutdown()
}

class AndroidTtsEngine(
    context: Context,
    private val rateProvider: () -> Float = { 1.0f },
) : TtsEngine {

    override val engineName = "android-tts"
    private val _isSpeaking = MutableStateFlow(false)
    override val isSpeaking: StateFlow<Boolean> = _isSpeaking.asStateFlow()

    private val appContext = context.applicationContext
    private var tts: TextToSpeech? = null
    private var ready = CompletableDeferred<Boolean>()
    private var pendingDone: CompletableDeferred<Unit>? = null

    init {
        initEngine()
    }

    private fun initEngine() {
        ready = CompletableDeferred()
        tts = TextToSpeech(appContext) { status ->
            if (status == TextToSpeech.SUCCESS) {
                tts?.language = Locale.getDefault()
                tts?.setSpeechRate(rateProvider())
                tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) { _isSpeaking.value = true }
                    override fun onDone(utteranceId: String?) {
                        _isSpeaking.value = false
                        pendingDone?.takeIf { it.isActive }?.complete(Unit)
                    }

                    @Deprecated("Deprecated in API 21")
                    override fun onError(utteranceId: String?) {
                        _isSpeaking.value = false
                        pendingDone?.takeIf { it.isActive }?.complete(Unit)
                    }

                    override fun onError(utteranceId: String?, errorCode: Int) {
                        _isSpeaking.value = false
                        pendingDone?.takeIf { it.isActive }?.complete(Unit)
                    }
                })
                ready.complete(true)
            } else {
                ready.complete(false)
            }
        }
    }

    override suspend fun speak(text: String) {
        val clean = text.trim()
        if (clean.isBlank()) return
        val engine = tts
        if (engine == null || !ready.await()) return
        engine.setSpeechRate(rateProvider())
        val done = CompletableDeferred<Unit>()
        pendingDone = done
        val id = "utt-${UUID.randomUUID()}"
        // QUEUE_FLUSH = barge-in friendly: a new utterance replaces any current one.
        engine.speak(clean, TextToSpeech.QUEUE_FLUSH, null, id)
        done.await()
    }

    override fun stop() {
        tts?.stop()
        _isSpeaking.value = false
        pendingDone?.takeIf { it.isActive }?.complete(Unit)
    }

    override fun shutdown() {
        stop()
        tts?.shutdown()
        tts = null
    }
}
