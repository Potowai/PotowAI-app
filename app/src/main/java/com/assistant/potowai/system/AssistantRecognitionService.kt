package com.assistant.potowai.system

import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionService
import com.assistant.potowai.PotowAIApp
import com.assistant.potowai.voice.AndroidSpeechSttEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * RecognitionService required by voice_interaction_service.xml. Delegates to
 * the framework offline-preferring recognizer via [AndroidSpeechSttEngine],
 * so "default assistant" voice entry points that speak to RecognitionService
 * still work in Phase 1 (direct AssistantActivity invocation is primary).
 */
class AssistantRecognitionService : RecognitionService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var job: Job? = null

    override fun onStartListening(recognizerIntent: Intent?, listener: Callback?) {
        if (listener == null) return
        val app = application as? PotowAIApp
        val engine = app?.container?.androidStt ?: AndroidSpeechSttEngine(this)
        job?.cancel()
        job = scope.launch {
            runCatching { engine.listenOnce() }
                .onSuccess { text ->
                    val results = ArrayList<String>().apply { add(text) }
                    listener.results(Bundle().apply {
                        putStringArrayList(android.speech.SpeechRecognizer.RESULTS_RECOGNITION, results)
                    })
                }
                .onFailure {
                    listener.error(android.speech.SpeechRecognizer.ERROR_CLIENT)
                }
        }
    }

    override fun onCancel(listener: Callback?) {
        job?.cancel()
        listener?.error(android.speech.SpeechRecognizer.ERROR_CLIENT)
    }

    override fun onStopListening(listener: Callback?) {
        job?.cancel()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
