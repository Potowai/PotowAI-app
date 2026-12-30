package com.assistant.potowai.di

import android.app.KeyguardManager
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.assistant.potowai.agent.AgentLoop
import com.assistant.potowai.agent.ConfirmationGate
import com.assistant.potowai.agent.DeviceContextProvider
import com.assistant.potowai.agent.ToolRegistry
import com.assistant.potowai.data.SettingsRepository
import com.assistant.potowai.inference.CloudProxyLlmProvider
import com.assistant.potowai.inference.EmbeddedLlamaJniProvider
import com.assistant.potowai.inference.LocalHttpLlmProvider
import com.assistant.potowai.inference.ModelStore
import com.assistant.potowai.inference.ModelTier
import com.assistant.potowai.inference.TieredLlmRouter
import com.assistant.potowai.tools.CalendarTool
import com.assistant.potowai.tools.ContactResolver
import com.assistant.potowai.tools.FlashlightTool
import com.assistant.potowai.tools.LaunchAppTool
import com.assistant.potowai.tools.MakeCallTool
import com.assistant.potowai.tools.ReadNotificationsTool
import com.assistant.potowai.tools.ReplyNotificationTool
import com.assistant.potowai.tools.SearchContactsTool
import com.assistant.potowai.tools.SendSmsTool
import com.assistant.potowai.tools.SetAlarmTool
import com.assistant.potowai.tools.SetTimerTool
import com.assistant.potowai.tools.UiAutomateTool
import com.assistant.potowai.voice.AndroidSpeechSttEngine
import com.assistant.potowai.voice.AudioRecorder
import com.assistant.potowai.voice.AndroidTtsEngine
import com.assistant.potowai.voice.EnergyVadDetector
import com.assistant.potowai.voice.HttpWhisperSttEngine
import com.assistant.potowai.voice.SttEngine
import com.assistant.potowai.voice.TtsEngine
import com.assistant.potowai.voice.WakeWordDetector

/**
 * Manual DI container (spec allows Hilt or manual). Singletons wired once in
 * [com.assistant.potowai.PotowAIApp]; endpoint-dependent providers read
 * [SettingsRepository] StateFlows on every call so Settings edits apply live.
 */
class AppContainer(context: Context) {

    private val appContext: Context = context.applicationContext

    val settings: SettingsRepository = SettingsRepository(appContext)

    /** Phase 1 provider (fast endpoint). */
    val fastHttpLlm: LocalHttpLlmProvider = LocalHttpLlmProvider(
        baseUrlProvider = { settings.fastBaseUrl.value },
        modelProvider = { settings.fastModel.value },
        providerName = "http-fast",
    )

    /** Phase 1 provider (complex endpoint; same server until user splits ports). */
    val complexHttpLlm: LocalHttpLlmProvider = LocalHttpLlmProvider(
        baseUrlProvider = { settings.complexBaseUrl.value },
        modelProvider = { settings.complexModel.value },
        providerName = "http-complex",
    )

    /** In-app model installer: GGUF files live in filesDir/models, downloaded from the Models tab. */
    val modelStore: ModelStore = ModelStore(appContext)

    /** Embedded fast-tier engine (LFM3-1.7B once installed from the Models tab). */
    val embeddedFastLlm: EmbeddedLlamaJniProvider = EmbeddedLlamaJniProvider(
        context = appContext,
        modelFileProvider = { modelStore.fileForTier(ModelTier.FAST) },
        providerName = "embedded-fast",
    )

    /** Embedded complex-tier engine (Qwen3.5-4B once installed from the Models tab). */
    val embeddedComplexLlm: EmbeddedLlamaJniProvider = EmbeddedLlamaJniProvider(
        context = appContext,
        modelFileProvider = { modelStore.fileForTier(ModelTier.COMPLEX) },
        providerName = "embedded-complex",
    )

    /** Hybrid cloud proxy provider (reads URL & device token from Settings per request). */
    val cloudProxyLlm: CloudProxyLlmProvider = CloudProxyLlmProvider(
        baseUrlProvider = { settings.cloudProxyUrl.value },
        deviceTokenProvider = { settings.cloudDeviceToken.value },
        providerName = "cloud-proxy",
    )

    /**
     * Effective router: in AUTO_HYBRID mode when validated online, tries the
     * configured cloud proxy first and falls back to local tiers (embedded
     * llama.cpp first per tier, HTTP localhost fallback).
     */
    val llm: TieredLlmRouter = TieredLlmRouter(
        fast = FallbackLlmProvider(primary = embeddedFastLlm, fallback = fastHttpLlm),
        complex = FallbackLlmProvider(primary = embeddedComplexLlm, fallback = complexHttpLlm),
        fastModelProvider = { settings.fastModel.value },
        complexModelProvider = { settings.complexModel.value },
        routingEnabledProvider = { settings.tierRoutingEnabled.value },
        cloudProvider = cloudProxyLlm,
        isOnline = ::isNetworkValidated,
        routingModeProvider = { settings.routingMode.value },
    )

    private fun isNetworkValidated(): Boolean = runCatching {
        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return false
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }.getOrDefault(false)

    val confirmationGate: ConfirmationGate = ConfirmationGate(
        isKeyguardLocked = {
            val km = appContext.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
            km?.isKeyguardLocked == true
        },
    )

    val toolRegistry: ToolRegistry = ToolRegistry(
        listOf(
            SetAlarmTool(appContext),
            SetTimerTool(appContext),
            FlashlightTool(appContext),
            LaunchAppTool(appContext),
            SearchContactsTool(appContext),
            SendSmsTool(appContext),
            MakeCallTool(appContext),
            CalendarTool(appContext),
            ReadNotificationsTool(),
            ReplyNotificationTool(),
            UiAutomateTool(),
        ),
    )

    val agentLoop: AgentLoop = AgentLoop(
        llm = llm,
        registry = toolRegistry,
        contextProvider = DeviceContextProvider(appContext),
        gate = confirmationGate,
    )

    val audioRecorder: AudioRecorder = AudioRecorder()

    val androidStt: AndroidSpeechSttEngine = AndroidSpeechSttEngine(appContext)

    val httpStt: HttpWhisperSttEngine = HttpWhisperSttEngine(
        endpointProvider = { settings.sttEndpoint.value },
        recorder = audioRecorder,
    )

    val tts: TtsEngine = AndroidTtsEngine(appContext, rateProvider = { settings.ttsRate.value })

    val wakeWordDetector: WakeWordDetector = EnergyVadDetector()

    /** STT engine selected in Settings (ViewModel chains the other as fallback). */
    fun selectedStt(): SttEngine =
        if (settings.sttEngine.value == "http") httpStt else androidStt

    fun fallbackStt(): SttEngine =
        if (settings.sttEngine.value == "http") androidStt else httpStt

    companion object {
        @Suppress("unused") private val contactsRef = ContactResolver::class
    }
}

/** Tries [primary]; on LlmUnavailableException retries once with [fallback]. */
private class FallbackLlmProvider(
    private val primary: com.assistant.potowai.inference.LlmProvider,
    private val fallback: com.assistant.potowai.inference.LlmProvider,
) : com.assistant.potowai.inference.LlmProvider {
    override val providerName = "fallback(${primary.providerName}->${fallback.providerName})"

    override suspend fun chat(
        request: com.assistant.potowai.inference.LlmRequest,
    ): com.assistant.potowai.inference.LlmResponse =
        try {
            primary.chat(request)
        } catch (primaryErr: Throwable) {
            if (primaryErr is kotlinx.coroutines.CancellationException) throw primaryErr
            try {
                fallback.chat(request)
            } catch (fallbackErr: Throwable) {
                if (fallbackErr is kotlinx.coroutines.CancellationException) throw fallbackErr
                throw com.assistant.potowai.inference.LlmUnavailableException(
                    "${primary.providerName}: ${primaryErr.message} | " +
                        "${fallback.providerName}: ${fallbackErr.message}",
                    fallbackErr,
                )
            }
        }

    override suspend fun healthCheck(): Boolean =
        runCatching { primary.healthCheck() }.getOrDefault(false) || runCatching { fallback.healthCheck() }.getOrDefault(false)
}
