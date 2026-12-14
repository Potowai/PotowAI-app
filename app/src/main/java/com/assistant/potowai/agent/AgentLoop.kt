package com.assistant.potowai.agent

import android.util.Log
import com.assistant.potowai.inference.ChatMessage
import com.assistant.potowai.inference.JsonExtraction
import com.assistant.potowai.inference.LlmProvider
import com.assistant.potowai.inference.LlmRequest
import com.assistant.potowai.inference.LlmUnavailableException
import com.assistant.potowai.inference.ToolCall
import kotlinx.coroutines.CancellationException

/** UI/voice progress events emitted during a turn (for overlay + TTS decisions). */
sealed interface AgentStep {
    data class Thinking(val iteration: Int) : AgentStep
    data class ToolCallStarted(val toolName: String, val argsSummary: String) : AgentStep
    data class ToolCallFinished(val toolName: String, val ok: Boolean, val summary: String) : AgentStep
    data class ConfirmationNeeded(val pending: PendingConfirmation) : AgentStep
    data class Final(val text: String) : AgentStep
    data class Failed(val message: String) : AgentStep
}

/**
 * Bounded ReAct / OpenAI-style tool-calling loop (max 4 tool iterations).
 *
 * Per turn: system prompt = persona + live [DeviceContext] -> LLM (temp 0.1,
 * tools attached) -> if tool_calls: validate args, run the Safety Gate for
 * sensitive tools, execute, append role:"tool" results -> LLM again for a
 * concise spoken reply. Plain-text replies are spoken directly.
 *
 * Small-model defences: fence/think stripping, inline-JSON tool-call
 * recovery (in the HTTP provider), hallucinated tool names fed back as
 * tool errors, and a final no-tools pass if iterations exhaust.
 */
class AgentLoop(
    private val llm: LlmProvider,
    private val registry: ToolRegistry,
    private val contextProvider: DeviceContextSource,
    private val gate: ConfirmationGate,
    private val maxIterations: Int = DEFAULT_MAX_ITERATIONS,
) {
    /** Conversation history carried across turns (system prompt excluded). */
    val history: MutableList<ChatMessage> = mutableListOf()

    suspend fun run(userText: String, onStep: (AgentStep) -> Unit = {}): String {
        val trimmed = userText.trim()
        if (trimmed.isBlank()) return "I didn't hear anything. Try again."
        val deviceCtx = runCatching { contextProvider.current() }.getOrNull()
        val system = buildSystemPrompt(deviceCtx)

        val messages = mutableListOf<ChatMessage>()
        messages += ChatMessage(role = "system", content = system)
        // Keep last 10 turns of history so 2B-4B context stays tight.
        messages += history.takeLast(HISTORY_WINDOW)
        messages += ChatMessage(role = "user", content = trimmed)

        var iterations = 0
        while (iterations < maxIterations) {
            iterations++
            onStep(AgentStep.Thinking(iterations))
            val response = try {
                llm.chat(
                    LlmRequest(
                        messages = messages.toList(),
                        tools = registry.defs(),
                        temperature = 0.1,
                        maxTokens = 512,
                    )
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: LlmUnavailableException) {
                Log.w(TAG, "LLM unavailable", e)
                val msg = "I can't reach the local brain right now. " + (e.message ?: "Please check that the local server is running.")
                onStep(AgentStep.Failed(msg))
                return msg
            } catch (e: Exception) {
                Log.w(TAG, "LLM call failed", e)
                val msg = "Something went wrong talking to the local model: ${e.message ?: "unknown error"}"
                onStep(AgentStep.Failed(msg))
                return msg
            }

            val assistantMsg = response.message
            val calls: List<ToolCall> = assistantMsg.toolCalls.orEmpty()
                .filter { it.function.name.isNotBlank() }

            if (calls.isEmpty()) {
                val text = JsonExtraction.cleanSpokenText(assistantMsg.content)
                    .ifBlank { "Done." }
                appendTurn(trimmed, text)
                onStep(AgentStep.Final(text))
                return text
            }

            // Record the assistant tool_calls message, then one tool result each.
            messages += assistantMsg.copy(content = assistantMsg.content ?: "")
            for (call in calls) {
                val args = JsonExtraction.parseObjectOrEmpty(call.function.arguments)
                onStep(AgentStep.ToolCallStarted(call.function.name, args.summary()))
                val result = if (registry.find(call.function.name) == null) {
                    ToolResult.failure(
                        call.function.name,
                        "Unknown tool '${call.function.name}'. Available: ${registry.toolNames.joinToString(", ")}. " +
                            "Use one of those tools or answer in plain text.",
                    )
                } else {
                    registry.execute(call.function.name, args, gate) { pending ->
                        onStep(AgentStep.ConfirmationNeeded(pending))
                    }
                }
                onStep(AgentStep.ToolCallFinished(result.toolName, result.ok, result.spokenSummary()))
                messages += ChatMessage(
                    role = "tool",
                    content = result.toLlmMessageContent(),
                    toolCallId = call.id.ifBlank { null },
                    name = result.toolName,
                )
            }
            // Loop: next iteration asks the model to summarise tool results aloud.
        }

        // Iterations exhausted: one final plain-text pass (no tools).
        val finalText = runCatching {
            val resp = llm.chat(
                LlmRequest(messages = messages.toList(), tools = null, temperature = 0.1, maxTokens = 256)
            )
            JsonExtraction.cleanSpokenText(resp.message.content)
        }.getOrDefault("").ifBlank {
            "I've done what I could. Please check the result on screen."
        }
        appendTurn(trimmed, finalText)
        onStep(AgentStep.Final(finalText))
        return finalText
    }

    fun clearHistory() = history.clear()

    private fun appendTurn(user: String, assistant: String) {
        history += ChatMessage(role = "user", content = user)
        history += ChatMessage(role = "assistant", content = assistant)
        // Trim to last 20 messages (~10 turns).
        while (history.size > HISTORY_WINDOW * 2) history.removeAt(0)
    }

    private fun buildSystemPrompt(ctx: DeviceContext?): String =
        """
        You are a concise voice assistant running fully offline on this phone.
        Reply in plain text, at most 2 short sentences, friendly. Never output
        reasoning or "thinking" tags. Use a tool when the user asks you to DO
        something on the phone (alarm, timer, call, message, app, calendar,
        flashlight, notifications). For questions answer directly.
        Tool arguments must match the schemas exactly; use numbers as numbers.
        Current device context: ${ctx?.toSystemPromptSnippet() ?: "{}"}
        """.trimIndent()

    companion object {
        private const val TAG = "AgentLoop"
        const val DEFAULT_MAX_ITERATIONS = 4
        private const val HISTORY_WINDOW = 10
    }
}
