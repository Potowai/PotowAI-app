package com.assistant.potowai.voice

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

sealed interface WakeEvent {
    /** Sustained speech energy detected (see detector docs for semantics). */
    data object SpeechDetected : WakeEvent
}

/**
 * Wake-word seam.
 *
 * Phase 1 ships [EnergyVadDetector], which is deliberately honest about what
 * it is: an energy VAD gate. Sustained speech opens the assistant (useful
 * hands-free when the device is waking anyway, and it exercises the full
 * service -> overlay -> STT loop with zero model files). It is NOT keyword
 * spotting and will false-trigger on loud speech/TV.
 *
 * True keyword spotting ("hey assistant") drops in here in Phase 2 as a
 * sherpa-onnx KWS or openWakeWord ONNX implementation reading the same
 * 16 kHz PCM16 frames — no other code changes needed.
 */
interface WakeWordDetector {
    val detectorName: String
    fun detect(frames: Flow<ShortArray>): Flow<WakeEvent>
}

class EnergyVadDetector(
    private val rmsThreshold: Int = AudioRecorder.DEFAULT_ENERGY_THRESHOLD,
    private val sustainedFrames: Int = 4, // ~400 ms of speech to trigger
    private val cooldownMs: Long = 5_000,
) : WakeWordDetector {

    override val detectorName = "energy-vad"

    override fun detect(frames: Flow<ShortArray>): Flow<WakeEvent> = flow {
        var loudRun = 0
        var lastEmitMs = 0L
        frames.collect { frame ->
            val now = System.currentTimeMillis()
            if (PcmVad.rms(frame) >= rmsThreshold) {
                loudRun++
                if (loudRun >= sustainedFrames && now - lastEmitMs >= cooldownMs) {
                    lastEmitMs = now
                    loudRun = 0
                    emit(WakeEvent.SpeechDetected)
                    delay(50)
                }
            } else {
                loudRun = 0
            }
        }
    }
}
