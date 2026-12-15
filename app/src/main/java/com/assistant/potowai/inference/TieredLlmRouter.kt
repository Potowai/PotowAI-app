package com.assistant.potowai.inference

import android.util.Log

/**
 * Two-tier routing for 2B-4B local models:
 *  - FAST (~1.7B-2B: LFM3-1.7B / Gemma E2B) for short commands and tool calls —
 *    actions do not need a big model, and first-token latency matters most.
 *  - COMPLEX (~4B: Qwen3.5-4B / Gemma E4B) for long, multi-step, summarising
 *    or explicitly reasoning-heavy requests.
 *
 * The router injects the tier's model name, and if the preferred provider is
 * unavailable (e.g. embedded JNI not built yet) falls back to the other one,
 * finally surfacing [LlmUnavailableException] with both failure reasons.
 */
class TieredLlmRouter(
    private val fast: LlmProvider,
    private val complex: LlmProvider,
    private val fastModelProvider: () -> String,
    private val complexModelProvider: () -> String,
    private val routingEnabledProvider: () -> Boolean = { true },
) : LlmProvider {

    override val providerName: String = "tiered:${fast.providerName}+${complex.providerName}"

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
        val primary = if (tier == ModelTier.FAST) fast else complex
        val secondary = if (tier == ModelTier.FAST) complex else fast
        val primaryModel = if (tier == ModelTier.FAST) fastModelProvider() else complexModelProvider()
        val secondaryModel = if (tier == ModelTier.FAST) complexModelProvider() else fastModelProvider()

        val errors = StringBuilder()
        try {
            return primary.chat(request.copy(model = primaryModel))
        } catch (e: LlmUnavailableException) {
            errors.append("${primary.providerName}: ${e.message}")
            Log.w(TAG, "Primary (${primary.providerName}) unavailable, falling back: ${e.message}")
        }
        return try {
            secondary.chat(request.copy(model = secondaryModel))
        } catch (e: LlmUnavailableException) {
            errors.append(" | ${secondary.providerName}: ${e.message}")
            throw LlmUnavailableException(
                "No local LLM reachable. $errors " +
                    "Open the Models tab: install a model inside PotowAI and tap 'Test engine' to see the exact embedded-engine error. " +
                    "The HTTP endpoints in Settings are only a fallback."
            )
        }
    }

    override suspend fun healthCheck(): Boolean =
        runCatching { fast.healthCheck() }.getOrDefault(false) ||
            runCatching { complex.healthCheck() }.getOrDefault(false)

    companion object {
        private const val TAG = "TieredLlmRouter"
    }
}
