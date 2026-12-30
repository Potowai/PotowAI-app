package com.assistant.potowai.inference

import android.util.Log
import kotlinx.coroutines.CancellationException
import com.assistant.potowai.data.RoutingMode

/**
 * Hybrid + two-tier routing:
 *  - FAST (~1.7B-2B: LFM3-1.7B / Gemma E2B) for short commands and tool calls —
 *    actions do not need a big model, and first-token latency matters most.
 *  - COMPLEX (~4B: Qwen3.5-4B / Gemma E4B) for long, multi-step, summarising
 *    or explicitly reasoning-heavy requests.
 *
 * Routing mode:
 *  - [RoutingMode.AUTO_HYBRID]: when online and [cloudProvider] is set, try
 *    cloud first (passing the tier hint in [LlmRequest.model]) and fall back
 *    to local tiers on [LlmUnavailableException]. When offline or cloud is null,
 *    use local tiers directly.
 *  - [RoutingMode.LOCAL_ONLY]: always use local tiers.
 *  - [RoutingMode.CLOUD_ONLY]: use [cloudProvider] only (no local fallback);
 *    if [cloudProvider] is null, use local tiers.
 *
 * When multiple providers fail, all error messages are preserved in the
 * resulting [LlmUnavailableException].
 */
class TieredLlmRouter(
    private val fast: LlmProvider,
    private val complex: LlmProvider,
    private val fastModelProvider: () -> String,
    private val complexModelProvider: () -> String,
    private val routingEnabledProvider: () -> Boolean = { true },
    private val cloudProvider: LlmProvider? = null,
    private val isOnline: () -> Boolean = { false },
    private val routingModeProvider: () -> RoutingMode = { RoutingMode.AUTO_HYBRID },
) : LlmProvider {

    override val providerName: String = buildString {
        append("tiered:")
        cloudProvider?.let { append("${it.providerName}+") }
        append("${fast.providerName}+${complex.providerName}")
    }

    fun tierFor(userText: String): ModelTier {
        if (!routingEnabledProvider()) return ModelTier.FAST
        val t = userText.lowercase()
        val complexHints = listOf(
            "summar", "explain", "compare", "analyse", "analyze", "plan how",
            "write a", "draft", "translate this long", "step by step",
            "reason about", " pros and cons", "elaborate",
        )
        val longInput = t.length > 220 || t.split(Regex("\\s+")).size > 45
        val hinted = complexHints.any { it in t }
        val multiStep = listOf(" and then ", ", then ", " after that ").any { it in t }
        return if (longInput || hinted || (multiStep && t.length > 120)) ModelTier.COMPLEX
        else ModelTier.FAST
    }

    override suspend fun chat(request: LlmRequest): LlmResponse {
        val lastUser = request.messages.lastOrNull { it.role == "user" }?.content.orEmpty()
        val tier = tierFor(lastUser)
        val cloudModelHint = if (tier == ModelTier.FAST) "fast" else "complex"
        val cloud = cloudProvider
        val mode = routingModeProvider()

        if (cloud != null && mode == RoutingMode.CLOUD_ONLY) {
            return try {
                cloud.chat(request.copy(model = cloudModelHint))
            } catch (e: Throwable) {
                if (e is CancellationException) throw e
                throw LlmUnavailableException(
                    "Cloud LLM unavailable. ${cloud.providerName}: ${e.message}",
                    e,
                )
            }
        }

        val errors = StringBuilder()
        if (cloud != null && mode == RoutingMode.AUTO_HYBRID && isOnline()) {
            try {
                return cloud.chat(request.copy(model = cloudModelHint))
            } catch (e: Throwable) {
                if (e is CancellationException) throw e
                errors.append("${cloud.providerName}: ${e.message}")
                Log.w(TAG, "Cloud (${cloud.providerName}) unavailable, falling back to local: ${e.message}")
            }
        }

        val primary = if (tier == ModelTier.FAST) fast else complex
        val secondary = if (tier == ModelTier.FAST) complex else fast
        val primaryModel = if (tier == ModelTier.FAST) fastModelProvider() else complexModelProvider()
        val secondaryModel = if (tier == ModelTier.FAST) complexModelProvider() else fastModelProvider()

        try {
            return primary.chat(request.copy(model = primaryModel))
        } catch (e: Throwable) {
                if (e is CancellationException) throw e
            if (errors.isNotEmpty()) errors.append(" | ")
            errors.append("${primary.providerName}: ${e.message}")
            Log.w(TAG, "Primary (${primary.providerName}) unavailable, falling back: ${e.message}")
        }
        return try {
            secondary.chat(request.copy(model = secondaryModel))
        } catch (e: Throwable) {
                if (e is CancellationException) throw e
            errors.append(" | ${secondary.providerName}: ${e.message}")
            throw LlmUnavailableException(
                "No LLM reachable. $errors " +
                    "Open the Models tab: install a model inside PotowAI and tap 'Test engine' to see the exact embedded-engine error, " +
                    "or configure your cloud proxy URL in Settings.",
                e,
            )
        }
    }

    override suspend fun healthCheck(): Boolean {
        val localOk = runCatching { fast.healthCheck() }.getOrDefault(false) ||
            runCatching { complex.healthCheck() }.getOrDefault(false)
        val cloud = cloudProvider
        return when (routingModeProvider()) {
            RoutingMode.LOCAL_ONLY -> localOk
            RoutingMode.CLOUD_ONLY -> cloud != null && isOnline() &&
                runCatching { cloud.healthCheck() }.getOrDefault(false)
            RoutingMode.AUTO_HYBRID -> (cloud != null && isOnline() &&
                runCatching { cloud.healthCheck() }.getOrDefault(false)) || localOk
        }
    }

    companion object {
        private const val TAG = "TieredLlmRouter"
    }
}
