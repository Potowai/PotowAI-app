package com.assistant.potowai.voice

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import kotlin.math.sqrt

/**
 * 16 kHz mono PCM16 capture shared by STT and the wake-word service.
 * Pure helpers ([WavWriter], [PcmVad]) are unit-tested without Android audio.
 */
class AudioRecorder(private val sampleRate: Int = SAMPLE_RATE) {

    @SuppressLint("MissingPermission") // RECORD_AUDIO is checked by callers/onboarding.
    suspend fun recordUntilSilence(
        maxMs: Int = 15_000,
        silenceMs: Int = 700,
        energyThreshold: Int = DEFAULT_ENERGY_THRESHOLD,
    ): ByteArray = withContext(Dispatchers.IO) {
        val rec = createRecorder()
        val frameSamples = sampleRate / 10 // 100 ms frames
        val buf = ShortArray(frameSamples)
        val out = java.io.ByteArrayOutputStream()
        var heardSpeech = false
        var silentFrames = 0
        val maxFrames = (maxMs / 100).coerceAtLeast(1)
        val silenceFramesNeeded = (silenceMs / 100).coerceAtLeast(1)
        try {
            rec.startRecording()
            var frames = 0
            while (frames < maxFrames) {
                currentCoroutineContext().ensureActive()
                val read = rec.read(buf, 0, buf.size)
                if (read <= 0) break
                appendPcm16(out, buf, read)
                val rms = PcmVad.rms(buf, read)
                if (rms >= energyThreshold) {
                    heardSpeech = true
                    silentFrames = 0
                } else if (heardSpeech) {
                    if (++silentFrames >= silenceFramesNeeded) break
                }
                frames++
            }
        } finally {
            runCatching { rec.stop() }
            rec.release()
        }
        out.toByteArray()
    }

    /** Streaming frames for the wake-word service. Emits 100 ms PCM16 chunks. */
    @SuppressLint("MissingPermission")
    fun streamFrames(): Flow<ShortArray> = flow {
        val rec = createRecorder()
        val frameSamples = sampleRate / 10
        val buf = ShortArray(frameSamples)
        try {
            rec.startRecording()
            while (true) {
                currentCoroutineContext().ensureActive()
                val read = rec.read(buf, 0, buf.size)
                if (read <= 0) break
                emit(buf.copyOf(read))
            }
        } finally {
            runCatching { rec.stop() }
            rec.release()
        }
    }.flowOn(Dispatchers.IO)

    @SuppressLint("MissingPermission") // RECORD_AUDIO checked by callers/onboarding.
    private fun createRecorder(): AudioRecord {
        val minBuf = AudioRecord.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        val rec = AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            maxOf(minBuf * 2, sampleRate),
        )
        require(rec.state == AudioRecord.STATE_INITIALIZED) {
            "AudioRecord failed to initialise (microphone busy or permission missing)"
        }
        return rec
    }

    private fun appendPcm16(out: java.io.ByteArrayOutputStream, data: ShortArray, count: Int) {
        for (i in 0 until count) {
            val v = data[i].toInt()
            out.write(v and 0xFF)
            out.write((v shr 8) and 0xFF)
        }
    }

    companion object {
        const val SAMPLE_RATE = 16_000
        const val DEFAULT_ENERGY_THRESHOLD = 900

        fun rmsOf(pcm: ShortArray, count: Int = pcm.size): Double = PcmVad.rms(pcm, count)
    }
}

object PcmVad {
    fun rms(pcm: ShortArray, count: Int = pcm.size): Double {
        if (count <= 0) return 0.0
        var sum = 0.0
        for (i in 0 until count) {
            val v = pcm[i].toDouble()
            sum += v * v
        }
        return sqrt(sum / count)
    }

    fun isSpeech(pcm: ShortArray, threshold: Int = AudioRecorder.DEFAULT_ENERGY_THRESHOLD): Boolean =
        rms(pcm) >= threshold
}

/** Minimal RIFF/WAV encoder for whisper.cpp / whisper-server uploads. */
object WavWriter {
    fun encodePcm16(pcm: ByteArray, sampleRate: Int = AudioRecorder.SAMPLE_RATE): ByteArray {
        val dataSize = pcm.size
        val out = java.io.ByteArrayOutputStream(44 + dataSize)
        fun le16(v: Int) { out.write(v and 0xFF); out.write((v shr 8) and 0xFF) }
        fun le32(v: Int) {
            out.write(v and 0xFF); out.write((v shr 8) and 0xFF)
            out.write((v shr 16) and 0xFF); out.write((v shr 24) and 0xFF)
        }
        out.write("RIFF".toByteArray(Charsets.US_ASCII))
        le32(36 + dataSize)
        out.write("WAVE".toByteArray(Charsets.US_ASCII))
        out.write("fmt ".toByteArray(Charsets.US_ASCII))
        le32(16); le16(1); le16(1) // PCM, mono
        le32(sampleRate); le32(sampleRate * 2); le16(2); le16(16)
        out.write("data".toByteArray(Charsets.US_ASCII))
        le32(dataSize)
        out.write(pcm)
        return out.toByteArray()
    }
}
