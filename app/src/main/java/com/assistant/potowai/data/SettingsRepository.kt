package com.assistant.potowai.data

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Hybrid inference routing mode. */
enum class RoutingMode {
    AUTO_HYBRID,
    LOCAL_ONLY,
    CLOUD_ONLY,
}

/**
 * App settings: hybrid routing mode, cloud proxy endpoint, localhost inference
 * endpoints, model names, STT/TTS choice and the wake-word toggle.
 * SharedPreferences-backed (no extra dependency) with StateFlow mirrors so
 * providers always read the *current* values — changing an endpoint in Settings
 * takes effect without recreating providers.
 */
class SettingsRepository(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private val _fastBaseUrl = MutableStateFlow(prefs.getString(KEY_FAST_URL, DEFAULT_FAST_URL) ?: DEFAULT_FAST_URL)
    val fastBaseUrl: StateFlow<String> = _fastBaseUrl.asStateFlow()

    private val _fastModel = MutableStateFlow(prefs.getString(KEY_FAST_MODEL, DEFAULT_FAST_MODEL) ?: DEFAULT_FAST_MODEL)
    val fastModel: StateFlow<String> = _fastModel.asStateFlow()

    private val _complexBaseUrl = MutableStateFlow(prefs.getString(KEY_COMPLEX_URL, DEFAULT_FAST_URL) ?: DEFAULT_FAST_URL)
    val complexBaseUrl: StateFlow<String> = _complexBaseUrl.asStateFlow()

    private val _complexModel = MutableStateFlow(prefs.getString(KEY_COMPLEX_MODEL, DEFAULT_COMPLEX_MODEL) ?: DEFAULT_COMPLEX_MODEL)
    val complexModel: StateFlow<String> = _complexModel.asStateFlow()

    private val _sttEndpoint = MutableStateFlow(prefs.getString(KEY_STT_ENDPOINT, DEFAULT_STT_ENDPOINT) ?: DEFAULT_STT_ENDPOINT)
    val sttEndpoint: StateFlow<String> = _sttEndpoint.asStateFlow()

    /** "http" (localhost whisper) or "android" (framework SpeechRecognizer). */
    private val _sttEngine = MutableStateFlow(prefs.getString(KEY_STT_ENGINE, "android") ?: "android")
    val sttEngine: StateFlow<String> = _sttEngine.asStateFlow()

    private val _ttsRate = MutableStateFlow(prefs.getFloat(KEY_TTS_RATE, 1.0f))
    val ttsRate: StateFlow<Float> = _ttsRate.asStateFlow()

    private val _wakeWordEnabled = MutableStateFlow(prefs.getBoolean(KEY_WAKE_ENABLED, false))
    val wakeWordEnabled: StateFlow<Boolean> = _wakeWordEnabled.asStateFlow()

    private val _tierRoutingEnabled = MutableStateFlow(prefs.getBoolean(KEY_TIER_ROUTING, true))
    val tierRoutingEnabled: StateFlow<Boolean> = _tierRoutingEnabled.asStateFlow()

    private val _routingMode = MutableStateFlow(
        runCatching {
            RoutingMode.valueOf(
                prefs.getString(KEY_ROUTING_MODE, DEFAULT_ROUTING_MODE.name) ?: DEFAULT_ROUTING_MODE.name
            )
        }.getOrDefault(DEFAULT_ROUTING_MODE)
    )
    val routingMode: StateFlow<RoutingMode> = _routingMode.asStateFlow()

    private val _cloudProxyUrl = MutableStateFlow(
        prefs.getString(KEY_CLOUD_PROXY_URL, DEFAULT_CLOUD_PROXY_URL) ?: DEFAULT_CLOUD_PROXY_URL
    )
    val cloudProxyUrl: StateFlow<String> = _cloudProxyUrl.asStateFlow()

    private val _cloudDeviceToken = MutableStateFlow(
        prefs.getString(KEY_CLOUD_DEVICE_TOKEN, DEFAULT_CLOUD_DEVICE_TOKEN) ?: DEFAULT_CLOUD_DEVICE_TOKEN
    )
    val cloudDeviceToken: StateFlow<String> = _cloudDeviceToken.asStateFlow()

    fun setFastBaseUrl(v: String) { prefs.edit().putString(KEY_FAST_URL, v).apply(); _fastBaseUrl.value = v }
    fun setFastModel(v: String) { prefs.edit().putString(KEY_FAST_MODEL, v).apply(); _fastModel.value = v }
    fun setComplexBaseUrl(v: String) { prefs.edit().putString(KEY_COMPLEX_URL, v).apply(); _complexBaseUrl.value = v }
    fun setComplexModel(v: String) { prefs.edit().putString(KEY_COMPLEX_MODEL, v).apply(); _complexModel.value = v }
    fun setSttEndpoint(v: String) { prefs.edit().putString(KEY_STT_ENDPOINT, v).apply(); _sttEndpoint.value = v }
    fun setSttEngine(v: String) { prefs.edit().putString(KEY_STT_ENGINE, v).apply(); _sttEngine.value = v }
    fun setTtsRate(v: Float) { prefs.edit().putFloat(KEY_TTS_RATE, v).apply(); _ttsRate.value = v }
    fun setWakeWordEnabled(v: Boolean) { prefs.edit().putBoolean(KEY_WAKE_ENABLED, v).apply(); _wakeWordEnabled.value = v }
    fun setTierRoutingEnabled(v: Boolean) { prefs.edit().putBoolean(KEY_TIER_ROUTING, v).apply(); _tierRoutingEnabled.value = v }
    fun setRoutingMode(v: RoutingMode) { prefs.edit().putString(KEY_ROUTING_MODE, v.name).apply(); _routingMode.value = v }
    fun setCloudProxyUrl(v: String) { prefs.edit().putString(KEY_CLOUD_PROXY_URL, v).apply(); _cloudProxyUrl.value = v }
    fun setCloudDeviceToken(v: String) { prefs.edit().putString(KEY_CLOUD_DEVICE_TOKEN, v).apply(); _cloudDeviceToken.value = v }

    companion object {
        private const val PREFS = "local_assistant_settings"
        private const val KEY_FAST_URL = "fast_base_url"
        private const val KEY_FAST_MODEL = "fast_model"
        private const val KEY_COMPLEX_URL = "complex_base_url"
        private const val KEY_COMPLEX_MODEL = "complex_model"
        private const val KEY_STT_ENDPOINT = "stt_endpoint"
        private const val KEY_STT_ENGINE = "stt_engine"
        private const val KEY_TTS_RATE = "tts_rate"
        private const val KEY_WAKE_ENABLED = "wake_enabled"
        private const val KEY_TIER_ROUTING = "tier_routing"
        private const val KEY_ROUTING_MODE = "routing_mode"
        private const val KEY_CLOUD_PROXY_URL = "cloud_proxy_url"
        private const val KEY_CLOUD_DEVICE_TOKEN = "cloud_device_token"

        const val DEFAULT_FAST_URL = "http://127.0.0.1:8080/v1"
        const val DEFAULT_FAST_MODEL = "local-fast"
        const val DEFAULT_COMPLEX_MODEL = "local-complex"
        const val DEFAULT_STT_ENDPOINT = "http://127.0.0.1:8081/inference"
        val DEFAULT_ROUTING_MODE = RoutingMode.AUTO_HYBRID
        const val DEFAULT_CLOUD_PROXY_URL = ""
        const val DEFAULT_CLOUD_DEVICE_TOKEN = ""
    }
}
