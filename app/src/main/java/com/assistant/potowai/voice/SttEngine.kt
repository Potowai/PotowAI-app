package com.assistant.potowai.voice

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class SttException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * Offline speech-to-text seam.
 *
 * Implementations: [AndroidSpeechSttEngine] (framework recognizer,
 * `EXTRA_PREFER_OFFLINE` — works with no server) and [HttpWhisperSttEngine]
 * (whisper.cpp server on loopback). A sherpa-onnx Whisper/Moonshine engine
 * drops in here in Phase 2 (see assets/models/README.md).
 */
interface SttEngine {
    val engineName: String
    /** Listen for one utterance and return its transcript. @throws SttException */
    suspend fun listenOnce(): String
}

/** Framework SpeechRecognizer with offline preference. Requires RECORD_AUDIO. */
class AndroidSpeechSttEngine(private val context: Context) : SttEngine {

    override val engineName = "android-speech"

    override suspend fun listenOnce(): String {
        if (!SpeechRecognizer.isRecognitionAvailable(context)) {
            throw SttException("Android speech recognition is not available on this device")
        }
        return withContext(Dispatchers.Main) {
            withTimeoutOrNull(20_000) {
                suspendCancellableCoroutine { cont ->
                    val recognizer = SpeechRecognizer.createSpeechRecognizer(context)
                    val listener = object : RecognitionListener {
                        override fun onResults(results: Bundle?) {
                            val texts = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                            val text = texts?.firstOrNull()?.trim().orEmpty()
                            recognizer.destroy()
                            if (cont.isActive) {
                                if (text.isBlank()) cont.resumeWithException(SttException("Heard nothing — please try again"))
                                else cont.resume(text)
                            }
                        }

                        override fun onError(error: Int) {
                            recognizer.destroy()
                            if (cont.isActive) {
                                cont.resumeWithException(
                                    SttException("Speech recognition failed (${errorName(error)}). If offline recognition is unavailable, set STT engine to HTTP whisper in Settings.")
                                )
                            }
                        }

                        override fun onReadyForSpeech(params: Bundle?) {}
                        override fun onBeginningOfSpeech() {}
                        override fun onRmsChanged(rmsdB: Float) {}
                        override fun onBufferReceived(buffer: ByteArray?) {}
                        override fun onEndOfSpeech() {}
                        override fun onPartialResults(partialResults: Bundle?) {}
                        override fun onEvent(eventType: Int, params: Bundle?) {}
                    }
                    recognizer.setRecognitionListener(listener)
                    val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                        putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag())
                        putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
                        putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                        putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                    }
                    cont.invokeOnCancellation { runCatching { recognizer.destroy() } }
                    recognizer.startListening(intent)
                }
            } ?: throw SttException("Speech recognition timed out — please try again")
        }
    }

    private fun errorName(error: Int): String = when (error) {
        SpeechRecognizer.ERROR_AUDIO -> "audio"
        SpeechRecognizer.ERROR_CLIENT -> "client"
        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "missing permission"
        SpeechRecognizer.ERROR_NETWORK -> "network"
        SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "network timeout"
        SpeechRecognizer.ERROR_NO_MATCH -> "no match"
        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "recognizer busy"
        SpeechRecognizer.ERROR_SERVER -> "server"
        SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "speech timeout"
        else -> "error $error"
    }
}

/**
 * whisper.cpp server on loopback: records PCM via [AudioRecorder]
 * (energy VAD endpointing), wraps it as WAV and POSTs multipart to
 * `{endpoint}` (default `http://127.0.0.1:8081/inference`, field `file`).
 * If the server speaks the OpenAI audio API instead, point Settings at
 * `http://127.0.0.1:8081/v1/audio/transcriptions` — both shapes are parsed.
 */
class HttpWhisperSttEngine(
    private val endpointProvider: () -> String,
    private val recorder: AudioRecorder = AudioRecorder(),
    private val client: OkHttpClient = LocalHttpClient.shared,
) : SttEngine {

    override val engineName = "http-whisper"

    override suspend fun listenOnce(): String {
        val pcm = recorder.recordUntilSilence()
        if (pcm.isEmpty()) throw SttException("No audio captured — microphone permission granted?")
        val wav = WavWriter.encodePcm16(pcm)
        return postWav(wav)
    }

    /** Exposed for tests/callers that already hold WAV/PCM audio. */
    suspend fun transcribeWav(wav: ByteArray): String = withContext(Dispatchers.IO) { postWavBlocking(wav) }

    private suspend fun postWav(wav: ByteArray): String =
        withContext(Dispatchers.IO) { postWavBlocking(wav) }

    private fun postWavBlocking(wav: ByteArray): String {
        val endpoint = endpointProvider().trim()
        val body = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart(
                "file", "speech.wav",
                wav.toRequestBody("audio/wav".toMediaType()),
            )
            .build()
        val req = Request.Builder().url(endpoint).post(body).build()
        val raw = try {
            client.newCall(req).execute().use { resp ->
                val text = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    throw SttException("Whisper server at $endpoint returned HTTP ${resp.code}: ${text.take(200)}")
                }
                text
            }
        } catch (e: SttException) {
            throw e
        } catch (e: Exception) {
            throw SttException("Cannot reach whisper server at $endpoint. Is it running? (${e.message})", e)
        }
        val root = runCatching { Json { ignoreUnknownKeys = true }.parseToJsonElement(raw) }.getOrNull()
        val transcript = root?.jsonObject?.get("text")?.jsonPrimitive?.content
            ?: root?.jsonObject?.get("transcription")?.jsonPrimitive?.content
            ?: raw.trim().trim('"')
        if (transcript.isBlank()) throw SttException("Whisper server returned an empty transcript")
        return transcript.trim()
    }
}

/** Shared OkHttp client with localhost-friendly timeouts. */
object LocalHttpClient {
    val shared: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(5, java.util.concurrent.TimeUnit.SECONDS)
        .readTimeout(60, java.util.concurrent.TimeUnit.SECONDS)
        .writeTimeout(30, java.util.concurrent.TimeUnit.SECONDS)
        .build()
}
