package com.assistant.potowai.inference

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File

/**
 * Phase 2 provider: llama.cpp via JNI (Arm KleidiAI CPU build, optional
 * Adreno OpenCL backend — both are compile-time choices of the native lib,
 * not runtime switches in Kotlin).
 *
 * Native contract (implemented in cpp/localassistant_llama.cpp, Phase 2):
 *   String nativeChat(String modelPath, String requestJson)
 * where requestJson is the OpenAI-style body built by this class and the
 * return value is an OpenAI-style chat-completion JSON string.
 *
 * Until `liblocalassistant_llama.so` and a GGUF model exist on device this
 * provider throws [LlmUnavailableException]; [TieredLlmRouter] then falls
 * back to the HTTP provider. It never fabricates a response.
 */
class EmbeddedLlamaJniProvider(
    private val modelPathProvider: () -> File?,
    override val providerName: String = "embedded-llama-jni",
) : LlmProvider {

    @Volatile private var libLoaded: Boolean? = null

    private fun ensureLib(): Boolean {
        libLoaded?.let { return it }
        val ok = runCatching { System.loadLibrary("localassistant_llama") }.isSuccess
        libLoaded = ok
        return ok
    }

    override suspend fun chat(request: LlmRequest): LlmResponse {
        if (!ensureLib()) {
            throw LlmUnavailableException(
                "Embedded llama.cpp lib (liblocalassistant_llama.so) not present — " +
                    "Phase 1 HTTP provider will be used instead."
            )
        }
        val model = modelPathProvider()
            ?: throw LlmUnavailableException(
                "No embedded GGUF model configured (filesDir/models/*.gguf missing)."
            )
        val requestJson = buildString {
            // Reuse the HTTP wire format: serialize request, then post it.
            append(Json { encodeDefaults = true }.encodeToString(LlmRequest.serializer(), request))
        }
        val raw = runCatching {
            EmbeddedLlamaNative.nativeChat(model.absolutePath, requestJson)
        }.getOrElse { e ->
            throw LlmUnavailableException("Embedded llama.cpp inference failed: ${e.message}", e)
        }
        val root = runCatching { Json { ignoreUnknownKeys = true }.parseToJsonElement(raw).jsonObject }
            .getOrElse { throw LlmUnavailableException("Embedded LLM returned non-JSON: ${raw.take(200)}") }
        val first = (root["choices"] as? kotlinx.serialization.json.JsonArray)?.firstOrNull()?.jsonObject
        val msgObj = first?.get("message")?.jsonObject
        val content = msgObj?.get("content")?.jsonPrimitive?.content
        val toolCalls = (msgObj?.get("tool_calls") as? kotlinx.serialization.json.JsonArray)?.mapNotNull { item ->
            val obj = item as? JsonObject ?: return@mapNotNull null
            val fn = obj["function"]?.jsonObject ?: return@mapNotNull null
            val name = fn["name"]?.jsonPrimitive?.content ?: return@mapNotNull null
            ToolCall(
                id = obj["id"]?.jsonPrimitive?.content ?: "call_embedded",
                function = FunctionCall(
                    name = name,
                    arguments = fn["arguments"]?.jsonPrimitive?.content ?: "{}",
                ),
            )
        }.orEmpty()
        return LlmResponse(
            message = ChatMessage(
                role = "assistant",
                content = JsonExtraction.cleanSpokenText(content).ifBlank { content },
                toolCalls = toolCalls.takeIf { it.isNotEmpty() },
            ),
            finishReason = first?.get("finish_reason")?.jsonPrimitive?.content,
            rawJson = raw,
            providerName = providerName,
        )
    }

    override suspend fun healthCheck(): Boolean =
        ensureLib() && modelPathProvider()?.exists() == true

    private object EmbeddedLlamaNative {
        @JvmStatic external fun nativeChat(modelPath: String, requestJson: String): String
    }
}
