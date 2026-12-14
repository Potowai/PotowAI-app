package com.assistant.di

import android.app.KeyguardManager
import android.content.Context
import com.assistant.agent.AgentLoop
import com.assistant.agent.ConfirmationGate
import com.assistant.agent.DeviceContextProvider
import com.assistant.agent.ToolRegistry
import com.assistant.data.SettingsRepository
import com.assistant.inference.EmbeddedLlamaJniProvider
import com.assistant.inference.LocalHttpLlmProvider
import com.assistant.inference.TieredLlmRouter
import com.assistant.tools.CalendarTool
import com.assistant.tools.ContactResolver
import com.assistant.tools.FlashlightTool
import com.assistant.tools.LaunchAppTool
import com.assistant.tools.MakeCallTool
import com.assistant.tools.ReadNotificationsTool
import com.assistant.tools.ReplyNotificationTool
import com.assistant.tools.SearchContactsTool
import com.assistant.tools.SendSmsTool
import com.assistant.tools.SetAlarmTool
import com.assistant.tools.SetTimerTool
import com.assistant.tools.UiAutomateTool
import com.assistant.voice.AndroidSpeechSttEngine
import com.assistant.voice.AudioRecorder
import com.assistant.voice.AndroidTtsEngine
import com.assistant.voice.EnergyVadDetector
import com.assistant.voice.HttpWhisperSttEngine
import com.assistant.voice.SttEngine
import com.assistant.voice.TtsEngine
import com.assistant.voice.WakeWordDetector
import java.io.File

/**
 * Manual DI container (spec allows Hilt or manual). Singletons wired once in
 * [com.assistant.LocalAssistantApp]; endpoint-dependent providers read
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

    /** Phase 2 provider — unavailable (throws) until the JNI lib + GGUF exist. */
    val embeddedLlm: EmbeddedLlamaJniProvider = EmbeddedLlamaJniProvider(
        modelPathProvider = {
            listOf("fast.gguf", "complex.gguf", "model.gguf")
                .map { File(appContext.filesDir, "models/$it") }
                .firstOrNull { it.exists() }
        },
    )

    /**
     * Effective router: prefers embedded JNI when it reports healthy,
     * otherwise HTTP. The embedded provider throws LlmUnavailableException
     * while Phase 2 is unbuilt, and TieredLlmRouter's fallback covers it —
     * so wiring embedded *inside* the fast slot is safe. To keep Phase 1
     * behaviour obvious in logs, fast slot = embedded wrapper that falls
     * back to HTTP-fast on unavailability.
     */
    val llm: TieredLlmRouter = TieredLlmRouter(
        fast = FallbackLlmProvider(primary = embeddedLlm, fallback = fastHttpLlm),
        complex = complexHttpLlm,
        fastModelProvider = { settings.fastModel.value },
        complexModelProvider = { settings.complexModel.value },
        routingEnabledProvider = { settings.tierRoutingEnabled.value },
    )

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
    private val primary: com.assistant.inference.LlmProvider,
    private val fallback: com.assistant.inference.LlmProvider,
) : com.assistant.inference.LlmProvider {
    override val providerName = "fallback(${primary.providerName}->${fallback.providerName})"

    override suspend fun chat(
        request: com.assistant.inference.LlmRequest,
    ): com.assistant.inference.LlmResponse =
        try {
            primary.chat(request)
        } catch (e: com.assistant.inference.LlmUnavailableException) {
            fallback.chat(request)
        }

    override suspend fun healthCheck(): Boolean =
        primary.healthCheck() || fallback.healthCheck()
}
