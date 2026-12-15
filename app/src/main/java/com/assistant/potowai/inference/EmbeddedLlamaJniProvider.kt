package com.assistant.potowai.inference

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.File

/**
 * On-device LLM provider: the embedded llama.cpp engine (`libpotowai_llama.so`)
 * running a GGUF model installed by [ModelStore] into the app's own storage.
 * This is the primary backend — PotowAI itself is the server, no Termux or
 * external llama-server required.
 *
 * Tool calling: tool definitions are injected into the system prompt by the
 * native bridge, so the model answers with a JSON `tool_calls` object (or a
 * plain-text reply). This provider parses both shapes — including arguments
 * as a decoded JSON object — into the same [LlmResponse] the HTTP provider
 * produces, so [com.assistant.potowai.agent.AgentLoop] cannot tell the difference.
 *
 * Every unavailability (native lib missing, model not installed yet, corrupt
 * file) throws [LlmUnavailableException], and the tiered router falls back
 * to the HTTP localhost provider if the user still runs one.
 */
class EmbeddedLlamaJniProvider(
    private val modelFileProvider: () -> File?,
    override val providerName: String = "embedded-llama-jni",
) : LlmProvider {

    override suspend fun chat(request: LlmRequest): LlmResponse = withContext(Dispatchers.Default) {
        if (!EmbeddedLlamaNative.isLibraryLoaded()) {
            throw LlmUnavailableException(
                "Embedded engine failed to load (${EmbeddedLlamaNative.loadError ?: "unknown error"}). " +
                    "Tap 'Test engine' in the Models tab for details."
            )
        }
        val modelFile = modelFileProvider()
            ?: throw LlmUnavailableException(
                "No embedded model installed yet — open the Models tab and download one."
            )
        if (!modelFile.exists() || modelFile.length() == 0L) {
            throw LlmUnavailableException("Embedded model file is missing or empty: ${modelFile.name}")
        }

        fun messagesJson(messages: List<ChatMessage>): String = buildJsonArray {
            messages.takeLast(12).forEach { m ->
                add(buildJsonObject {
                    put("role", m.role)
                    put("content", m.content ?: "")
                })
            }
        }.toString()

        val toolsJson = request.tools?.takeIf { it.isNotEmpty() }?.let {
            Json { encodeDefaults = true }.encodeToString(
                kotlinx.serialization.builtins.ListSerializer(ToolDef.serializer()), it,
            )
        } ?: ""

        suspend fun generate(messages: List<ChatMessage>): String {
            val raw = withTimeoutOrNull(EMBEDDED_TIMEOUT_MS) {
                runCatching {
                    EmbeddedLlamaNative.nativeChat(
                        modelFile.absolutePath,
                        messagesJson(messages),
                        toolsJson,
                        request.maxTokens.coerceIn(64, 384),
                        request.temperature.toFloat(),
                    )
                }.getOrElse { e ->
                    throw LlmUnavailableException("Embedded inference crashed: ${e.message}", e)
                }
            } ?: throw LlmUnavailableException(
                "Embedded engine timed out after ${EMBEDDED_TIMEOUT_MS / 1000}s. " +
                    "Try the Fast model, or tap 'Test engine' in the Models tab."
            )
            if (raw.startsWith("ERROR:")) {
                throw LlmUnavailableException("Embedded inference failed: ${raw.removePrefix("ERROR:").trim()}")
            }
            return raw
        }

        val first = parseGenerated(generate(request.messages))
        // Small hybrid models sometimes spend the whole budget inside an
        // unclosed <think> block and emit nothing speakable. Retry once
        // with reasoning explicitly disabled.
        val spokenBlank = first.message.content.isNullOrBlank() &&
            first.message.toolCalls.isNullOrEmpty()
        if (spokenBlank) {
            val retryMessages = request.messages.toMutableList()
            val lastUserIdx = retryMessages.indexOfLast { it.role == "user" }
            if (lastUserIdx >= 0) {
                val u = retryMessages[lastUserIdx]
                retryMessages[lastUserIdx] = u.copy(content = (u.content.orEmpty() + " /no_think"))
                val second = runCatching { parseGenerated(generate(retryMessages)) }.getOrNull()
                if (second != null &&
                    (!second.message.content.isNullOrBlank() || !second.message.toolCalls.isNullOrEmpty())
                ) {
                    return@withContext second
                }
            }
        }
        first
    }

    override suspend fun healthCheck(): Boolean =
        EmbeddedLlamaNative.isLibraryLoaded() && modelFileProvider()?.exists() == true

    private fun parseGenerated(raw: String): LlmResponse {
        val cleaned = JsonExtraction.stripNoise(raw)
        val toolCalls = parseToolCallsFromText(cleaned)
        val spoken = if (toolCalls.isEmpty()) {
            JsonExtraction.cleanSpokenText(cleaned).ifBlank { cleaned }
        } else {
            JsonExtraction.cleanSpokenText(cleaned)
        }
        return LlmResponse(
            message = ChatMessage(
                role = "assistant",
                content = spoken,
                toolCalls = toolCalls.takeIf { it.isNotEmpty() },
            ),
            finishReason = if (toolCalls.isNotEmpty()) "tool_calls" else "stop",
            rawJson = raw,
            providerName = providerName,
        )
    }

    /**
     * Extract tool calls from generated text. Handles the shapes small GGUF
     * models actually emit:
     *  {"tool_calls":[{"function":{"name":"t","arguments":"{...}"}}]}
     *  {"tool_calls":[{"name":"t","arguments":{...}}]}
     *  {"name":"t","arguments":{...}}
     */
    private fun parseToolCallsFromText(text: String): List<ToolCall> {
        val obj = JsonExtraction.parseObjectLenient(text) ?: return emptyList()
        val calls = mutableListOf<ToolCall>()

        fun argsToString(el: kotlinx.serialization.json.JsonElement?): String = when (el) {
            null -> "{}"
            is JsonObject -> el.toString()
            is JsonPrimitive -> el.content.ifBlank { "{}" }
            else -> el.toString()
        }

        fun addFrom(item: JsonObject) {
            val fn = item["function"] as? JsonObject
            val name = fn?.get("name")?.jsonPrimitive?.content
                ?: item["name"]?.jsonPrimitive?.content
                ?: return
            val argsEl = fn?.get("arguments") ?: item["arguments"] ?: item["args"]
            calls += ToolCall(
                id = item["id"]?.jsonPrimitive?.content ?: "call_${calls.size + 1}",
                function = FunctionCall(name = name, arguments = argsToString(argsEl)),
            )
        }

        val arr = obj["tool_calls"] as? JsonArray
        if (arr != null) {
            arr.forEach { item -> (item as? JsonObject)?.let { addFrom(it) } }
        } else if (obj.containsKey("name")) {
            addFrom(obj)
        }
        return calls
    }

    companion object {
        const val EMBEDDED_TIMEOUT_MS = 180_000L
    }
}
