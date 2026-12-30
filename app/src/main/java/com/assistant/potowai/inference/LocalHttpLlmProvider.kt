package com.assistant.potowai.inference

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.add
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Phase 1 LLM provider: OpenAI-compatible HTTP on loopback, e.g.
 * `llama-server --jinja --port 8080 -m model.gguf --temp 0.1`
 * POST {baseUrl}/chat/completions with a strict low temperature.
 *
 * [baseUrlProvider]/[modelProvider] are read on every call so Settings
 * changes apply immediately. Responses wrapped in markdown fences or with
 * `<think>` blocks are cleaned by [JsonExtraction]; tool_calls are parsed
 * defensively (arguments may arrive as a string or, from some servers, an
 * already-decoded object).
 */
class LocalHttpLlmProvider(
    private val baseUrlProvider: () -> String,
    private val modelProvider: () -> String,
    override val providerName: String = "http-llama-server",
    private val client: OkHttpClient = defaultClient(),
) : LlmProvider {

    override suspend fun chat(request: LlmRequest): LlmResponse = withContext(Dispatchers.IO) {
        val base = normalizeBase(baseUrlProvider())
        val payload = buildChatPayload(
            request = request,
            model = request.model ?: modelProvider(),
            maxTemperature = 0.3,
        )

        val httpRequest = Request.Builder()
            .url("$base/chat/completions")
            .header("Content-Type", "application/json")
            .post(payload.toString().toRequestBody(JSON_MEDIA))
            .build()

        val raw: String = try {
            client.newCall(httpRequest).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    throw LlmUnavailableException(
                        "LLM server at $base returned HTTP ${resp.code}: ${body.take(300)}"
                    )
                }
                body
            }
        } catch (e: LlmUnavailableException) {
            throw e
        } catch (e: IOException) {
            throw LlmUnavailableException(
                "Cannot reach local LLM at $base. Is llama-server running? (${e.message})", e
            )
        }

        parseChatResponse(raw, providerName)
    }

    override suspend fun healthCheck(): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            val base = normalizeBase(baseUrlProvider())
            val req = Request.Builder().url("$base/models").get().build()
            client.newCall(req).execute().use { it.isSuccessful }
        }.getOrDefault(false)
    }

    companion object {
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
        private val sharedJson = Json { ignoreUnknownKeys = true; isLenient = true; encodeDefaults = true }

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .build()

        /** Accept "http://127.0.0.1:8080/v1", ".../v1/" or ".../chat/completions". */
        fun normalizeBase(raw: String): String {
            var b = raw.trim().trimEnd('/')
            if (b.endsWith("/chat/completions")) b = b.removeSuffix("/chat/completions")
            if (!b.endsWith("/v1")) b = "$b/v1"
            return b
        }

        internal fun buildChatPayload(
            request: LlmRequest,
            model: String?,
            maxTemperature: Double = 0.3,
        ): JsonObject = buildJsonObject {
            model?.takeIf { it.isNotBlank() }?.let { put("model", it) }
            put("temperature", request.temperature.coerceIn(0.0, maxTemperature))
            put("max_tokens", request.maxTokens)
            put("stream", false)
            putJsonArray("messages") {
                request.messages.forEach { m ->
                    add(buildJsonObject {
                        put("role", m.role)
                        put("content", m.content ?: "")
                        m.toolCallId?.let { put("tool_call_id", it) }
                        m.name?.let { put("name", it) }
                        m.toolCalls?.takeIf { it.isNotEmpty() }?.let { calls ->
                            putJsonArray("tool_calls") {
                                calls.forEach { tc ->
                                    add(buildJsonObject {
                                        put("id", tc.id)
                                        put("type", tc.type)
                                        putJsonObjectField("function") {
                                            put("name", tc.function.name)
                                            put("arguments", tc.function.arguments)
                                        }
                                    })
                                }
                            }
                        }
                    })
                }
            }
            request.tools?.takeIf { it.isNotEmpty() }?.let { tools ->
                putJsonArray("tools") {
                    tools.forEach { t ->
                        add(buildJsonObject {
                            put("type", t.type)
                            putJsonObjectField("function") {
                                put("name", t.function.name)
                                put("description", t.function.description)
                                put("parameters", t.function.parameters)
                            }
                        })
                    }
                }
            }
        }

        internal fun parseChatResponse(raw: String, providerName: String): LlmResponse {
            val root = runCatching { sharedJson.parseToJsonElement(raw).jsonObject }.getOrNull()
                ?: throw LlmUnavailableException("LLM returned non-JSON response: ${raw.take(200)}")
            val first = (root["choices"] as? kotlinx.serialization.json.JsonArray)
                ?.firstOrNull()?.jsonObject
            val messageObj = first?.get("message")?.jsonObject
            val finishReason = first?.get("finish_reason")?.jsonPrimitive?.content

            // Some servers nest content under content[].text — handled by textOf().
            val content = messageObj?.get("content")?.let { textOf(it) }
            val toolCalls = parseToolCalls(messageObj?.get("tool_calls"))
            val name = messageObj?.get("function_call")?.jsonObject
                ?.get("name")?.jsonPrimitive?.content
            val args = messageObj?.get("function_call")?.jsonObject?.get("arguments")
            val allCalls = toolCalls.ifEmpty {
                if (name != null) {
                    listOf(
                        ToolCall(
                            id = "call_legacy",
                            function = FunctionCall(name = name, arguments = textOf(args) ?: "{}"),
                        )
                    )
                } else emptyList()
            }

            // Small models often emit raw JSON tool calls in content instead of the
            // structured field. Recover: {"name": "...", "arguments": {...}}
            val recovered = if (allCalls.isEmpty()) recoverInlineToolCall(content) else null

            return LlmResponse(
                message = ChatMessage(
                    role = "assistant",
                    content = content?.let { JsonExtraction.cleanSpokenText(it) },
                    toolCalls = (allCalls + listOfNotNull(recovered)).takeIf { it.isNotEmpty() },
                ),
                finishReason = finishReason,
                rawJson = raw,
                providerName = providerName,
            )
        }

        private fun recoverInlineToolCall(content: String?): ToolCall? {
            val obj = JsonExtraction.parseObjectLenient(content) ?: return null
            val name = obj["name"]?.jsonPrimitive?.content ?: return null
            val argsEl = obj["arguments"] ?: obj["args"] ?: obj["parameters"]
            val args = when {
                argsEl == null -> "{}"
                argsEl is JsonObject -> argsEl.toString()
                else -> textOf(argsEl) ?: "{}"
            }
            return ToolCall(id = "call_inline", function = FunctionCall(name = name, arguments = args))
        }

        private fun parseToolCalls(el: kotlinx.serialization.json.JsonElement?): List<ToolCall> {
            if (el == null) return emptyList()
            val arr = el as? kotlinx.serialization.json.JsonArray ?: return emptyList()
            return arr.mapNotNull { item ->
                val obj = item as? JsonObject ?: return@mapNotNull null
                val fn = obj["function"]?.jsonObject ?: obj
                val name = fn["name"]?.jsonPrimitive?.content ?: return@mapNotNull null
                val argsEl = fn["arguments"]
                val args = when (argsEl) {
                    null -> "{}"
                    is JsonObject -> argsEl.toString()
                    else -> textOf(argsEl) ?: "{}"
                }
                ToolCall(
                    id = obj["id"]?.jsonPrimitive?.content ?: "call_${System.nanoTime()}",
                    type = obj["type"]?.jsonPrimitive?.content ?: "function",
                    function = FunctionCall(name = name, arguments = args),
                )
            }
        }

        private fun textOf(el: kotlinx.serialization.json.JsonElement?): String? {
            if (el == null) return null
            return when (el) {
                is kotlinx.serialization.json.JsonPrimitive -> el.content
                is kotlinx.serialization.json.JsonArray ->
                    el.joinToString("") { textOf(it) ?: "" }.ifBlank { null }
                is JsonObject ->
                    el["text"]?.jsonPrimitive?.content ?: el["content"]?.let { textOf(it) }
                else -> el.toString()
            }
        }
    }
}

// Small DSL helper to keep the payload building readable above.
private fun kotlinx.serialization.json.JsonObjectBuilder.putJsonObjectField(
    key: String,
    block: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit,
) {
    put(key, kotlinx.serialization.json.buildJsonObject(block))
}
