package com.assistant.potowai.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.assistant.potowai.PotowAIApp
import com.assistant.potowai.agent.AgentStep
import com.assistant.potowai.agent.PendingConfirmation
import com.assistant.potowai.inference.ChatMessage
import com.assistant.potowai.inference.EmbeddedLlamaNative
import com.assistant.potowai.inference.LlmRequest
import com.assistant.potowai.inference.ModelEntry
import com.assistant.potowai.inference.ModelTier
import com.assistant.potowai.voice.SttException
import com.assistant.potowai.voice.WakeWordService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class LineKind { USER, ASSISTANT, TOOL, SYSTEM, ERROR }

data class ChatLine(val kind: LineKind, val text: String)

data class AssistantUiState(
    val lines: List<ChatLine> = listOf(
        ChatLine(LineKind.SYSTEM, "Fully offline. Ask me to set a timer, open an app, or answer a question."),
    ),
    val status: String = "Ready",
    val isListening: Boolean = false,
    val isThinking: Boolean = false,
    val pendingConfirmation: PendingConfirmation? = null,
    val isSpeaking: Boolean = false,
    val llmReachable: Boolean? = null,
)

/**
 * Single ViewModel shared by MainActivity and the lock-screen overlay:
 * owns one conversation turn at a time (listen [barge-in] -> agent loop ->
 * confirmation gate -> speak), with STT fallback chaining
 * (selected engine first, the other second).
 */
class AssistantViewModel(app: PotowAIApp) : ViewModel() {

    private val container = app.container
    private val applicationContext: Context = app.applicationContext

    private val _state = MutableStateFlow(AssistantUiState())
    val state: StateFlow<AssistantUiState> = _state.asStateFlow()

    val settings = container.settings

    /** In-app AI installer (Models tab). */
    val modelStore = container.modelStore

    fun downloadModel(entry: ModelEntry) {
        modelStore.downloadAsync(entry)
        _state.update { it.copy(status = "Downloading ${entry.displayName} into PotowAI…") }
    }

    fun cancelModelDownload(entry: ModelEntry) {
        modelStore.cancelDownload(entry)
    }

    fun deleteModel(entry: ModelEntry) {
        modelStore.delete(entry)
        _state.update { it.copy(status = "Deleted ${entry.displayName}") }
    }

    /**
     * Direct embedded-engine test (bypasses HTTP fallback): proves whether
     * the native engine + this model actually generate on this device, and
     * surfaces the exact error/timing in the Models tab.
     */
    fun testEmbeddedEngine(entry: ModelEntry) {
        _engineTestResults.update { it + (entry.id to "Running embedded engine… first load can take ~30s") }
        viewModelScope.launch(Dispatchers.IO) {
            val started = System.currentTimeMillis()
            val provider = if (entry.tier == ModelTier.FAST) {
                container.embeddedFastLlm
            } else {
                container.embeddedComplexLlm
            }
            val text = runCatching {
                provider.chat(
                    LlmRequest(
                        messages = listOf(
                            ChatMessage(role = "system", content = "You are a concise voice assistant."),
                            ChatMessage(role = "user", content = "Reply with exactly: hello from PotowAI"),
                        ),
                        tools = null,
                        temperature = 0.1,
                        maxTokens = 64,
                    )
                )
            }.fold(
                onSuccess = { resp ->
                    val secs = (System.currentTimeMillis() - started) / 1000.0
                    "✓ Engine OK in ${"%.1f".format(secs)}s — the model replied: " +
                        "\"${resp.message.content.orEmpty().take(160)}\""
                },
                onFailure = { e ->
                    "✗ Engine test failed: ${e.message} " +
                        "(engineLoaded=${EmbeddedLlamaNative.isLibraryLoaded()}, " +
                        "loadError=${EmbeddedLlamaNative.loadError})"
                },
            )
            _engineTestResults.update { it + (entry.id to text) }
        }
    }

    private var turnJob: Job? = null
    private var speakJob: Job? = null

    /** "Native engine loaded ✓" or the exact dlopen failure, for the Models tab. */
    private val _engineStatus = MutableStateFlow("checking embedded engine…")
    val engineStatus: StateFlow<String> = _engineStatus.asStateFlow()

    /** Per-model embedded-engine test results (Models tab diagnostics). */
    private val _engineTestResults = MutableStateFlow<Map<String, String>>(emptyMap())
    val engineTestResults: StateFlow<Map<String, String>> = _engineTestResults.asStateFlow()

    init {
        viewModelScope.launch(Dispatchers.IO) {
            _engineStatus.value = if (EmbeddedLlamaNative.isLibraryLoaded()) {
                "Native engine loaded ✓ (libpotowai_llama.so)"
            } else {
                "Native engine FAILED to load: ${EmbeddedLlamaNative.loadError ?: "unknown error"}"
            }
        }
        viewModelScope.launch {
            container.confirmationGate.pending.collect { pending ->
                _state.update { it.copy(pendingConfirmation = pending) }
            }
        }
        viewModelScope.launch {
            container.tts.isSpeaking.collect { speaking ->
                _state.update { it.copy(isSpeaking = speaking) }
            }
        }
    }

    // ---- typed / voice turns ----------------------------------------------

    fun sendText(text: String) {
        val clean = text.trim()
        if (clean.isBlank()) return
        container.tts.stop()
        runTurn(clean)
    }

    fun startVoiceTurn() {
        if (_state.value.isListening || _state.value.isThinking) {
            // Barge-in: tapping again while speaking/thinking stops playback
            // and starts a fresh listening turn.
            container.tts.stop()
            speakJob?.cancel()
        }
        if (!hasMicPermission()) {
            _state.update {
                it.copy(status = "Microphone permission needed — grant it in the Readiness tab.")
            }
            addLine(LineKind.ERROR, "Microphone permission is not granted.")
            return
        }
        turnJob?.cancel()
        turnJob = viewModelScope.launch {
            _state.update { it.copy(isListening = true, status = "Listening… speak now") }
            val transcript = try {
                listenWithFallback()
            } catch (e: SttException) {
                _state.update { s -> s.copy(isListening = false, status = "Ready") }
                addLine(LineKind.ERROR, e.message ?: "Speech recognition failed.")
                return@launch
            }
            _state.update { it.copy(isListening = false) }
            runTurnInternal(transcript)
        }
    }

    private suspend fun listenWithFallback(): String {
        val engines = listOf(container.selectedStt(), container.fallbackStt())
        var lastError: SttException? = null
        for (engine in engines) {
            try {
                val text = engine.listenOnce().trim()
                if (text.isNotBlank()) return text
            } catch (e: SttException) {
                lastError = e
            }
        }
        throw lastError ?: SttException("Speech recognition failed in both engines.")
    }

    private fun runTurn(userText: String) {
        turnJob?.cancel()
        turnJob = viewModelScope.launch { runTurnInternal(userText) }
    }

    private suspend fun runTurnInternal(userText: String) {
        speakJob?.cancel()
        addLine(LineKind.USER, userText)
        _state.update { it.copy(isThinking = true, status = "Thinking…") }
        val finalText = container.agentLoop.run(userText) { step ->
            when (step) {
                is AgentStep.Thinking ->
                    _state.update { it.copy(status = "Thinking…") }
                is AgentStep.ToolCallStarted -> {
                    _state.update { s ->
                        s.copy(status = "Running ${step.toolName}…")
                    }
                    addLine(LineKind.TOOL, "→ ${step.toolName}(${step.argsSummary})")
                }
                is AgentStep.ToolCallFinished ->
                    addLine(LineKind.TOOL, if (step.ok) "✓ ${step.summary}" else "✗ ${step.summary}")
                is AgentStep.ConfirmationNeeded ->
                    _state.update { s -> s.copy(status = "Waiting for your confirmation…") }
                is AgentStep.Final ->
                    _state.update { s -> s.copy(status = "Speaking…") }
                is AgentStep.Failed ->
                    _state.update { s -> s.copy(status = "Problem") }
            }
        }
        _state.update { it.copy(isThinking = false) }
        addLine(LineKind.ASSISTANT, finalText)
        if (finalText.isNotBlank()) {
            speakJob = viewModelScope.launch {
                runCatching { container.tts.speak(finalText) }
                _state.update { s -> if (!s.isThinking) s.copy(status = "Ready") else s }
            }
        }
    }

    // ---- confirmation gate --------------------------------------------------

    fun approveConfirmation() {
        container.tts.stop()
        container.confirmationGate.approve()
    }

    fun denyConfirmation() {
        container.tts.stop()
        container.confirmationGate.deny()
    }

    /** Voice confirmation: listen once, treat yes/confirm/ok/sure as approval. */
    fun voiceConfirm() {
        if (!hasMicPermission()) {
            denyConfirmation()
            return
        }
        viewModelScope.launch {
            _state.update { it.copy(isListening = true, status = "Say \"yes\" to confirm, \"no\" to cancel…") }
            val answer = runCatching { listenWithFallback() }.getOrDefault("")
            _state.update { it.copy(isListening = false) }
            if (isAffirmative(answer)) approveConfirmation() else denyConfirmation()
        }
    }

    private fun isAffirmative(answer: String): Boolean {
        val a = answer.lowercase()
        return listOf("yes", "confirm", "ok", "okay", "sure", "go ahead", "do it", "correct")
            .any { it in a }
    }

    // ---- misc ----------------------------------------------------------------

    fun stopSpeaking() {
        container.tts.stop()
        speakJob?.cancel()
        _state.update { s -> if (!s.isThinking) s.copy(status = "Ready", isSpeaking = false) else s }
    }

    fun clearConversation() {
        container.agentLoop.clearHistory()
        _state.value = AssistantUiState()
    }

    fun checkLlmHealth() {
        viewModelScope.launch {
            _state.update { it.copy(status = "Checking local LLM…") }
            val ok = runCatching { container.llm.healthCheck() }.getOrDefault(false)
            _state.update {
                it.copy(
                    llmReachable = ok,
                    status = if (ok) "Local LLM reachable." else "Local LLM NOT reachable — start llama-server (see README).",
                )
            }
        }
    }

    fun setWakeWordEnabled(enabled: Boolean) {
        settings.setWakeWordEnabled(enabled)
        val intent = Intent(applicationContext, WakeWordService::class.java)
        if (enabled) {
            intent.action = WakeWordService.ACTION_START
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                applicationContext.startForegroundService(intent)
            } else {
                applicationContext.startService(intent)
            }
        } else {
            applicationContext.stopService(intent)
        }
    }

    private fun hasMicPermission(): Boolean =
        ContextCompat.checkSelfPermission(applicationContext, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    private fun addLine(kind: LineKind, text: String) {
        _state.update { s -> s.copy(lines = (s.lines + ChatLine(kind, text)).takeLast(MAX_LINES)) }
    }

    override fun onCleared() {
        container.tts.stop()
        super.onCleared()
    }

    companion object {
        private const val MAX_LINES = 120

        fun factory(app: PotowAIApp): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    require(modelClass.isAssignableFrom(AssistantViewModel::class.java)) {
                        "Unknown ViewModel $modelClass"
                    }
                    return AssistantViewModel(app) as T
                }
            }
    }
}
