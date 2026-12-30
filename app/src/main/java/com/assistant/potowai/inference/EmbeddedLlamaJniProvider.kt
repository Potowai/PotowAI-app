package com.assistant.potowai.inference

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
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
    private val context: Context,
    private val modelFileProvider: () -> File?,
    override val providerName: String = "embedded-llama-jni",
) : LlmProvider {
    private val mutex = Mutex()

    override suspend fun chat(request: LlmRequest): LlmResponse = withContext(Dispatchers.Default) {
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
                    put("content", sanitize(m.content ?: ""))
                    m.toolCallId?.let { put("tool_call_id", it) }
                    m.name?.let { put("name", it) }
                    m.toolCalls?.let { calls ->
                        put("tool_calls", buildJsonArray {
                            calls.forEach { c -> add(buildJsonObject {
                                put("id", c.id); put("type", c.type)
                                put("function", buildJsonObject {
                                    put("name", c.function.name)
                                    put("arguments", sanitize(c.function.arguments))
                                })
                            }) }
                        })
                    }
                })
            }
        }.toString()

        val toolsJson = request.tools?.takeIf { it.isNotEmpty() }?.let {
            Json { encodeDefaults = true }.encodeToString(
                kotlinx.serialization.builtins.ListSerializer(ToolDef.serializer()), it,
            )
        } ?: ""

        suspend fun generate(messages: List<ChatMessage>): String = mutex.withLock {
            val raw = try {
                withTimeoutOrNull(EMBEDDED_TIMEOUT_MS) {
                    callIsolated(modelFile, messagesJson(messages), toolsJson, request)
                }
            } catch (e: CancellationException) {
                killIsolated(); throw e
            } catch (t: Throwable) {
                throw LlmUnavailableException("Embedded engine unavailable (isolated process): ${t.message}", t)
            } ?: run {
                killIsolated()
                throw LlmUnavailableException(
                    "Embedded engine timed out after ${EMBEDDED_TIMEOUT_MS / 1000}s and was restarted. " +
                        "Try the 49 MB test model or configure cloud proxy."
                )
            }
            if (raw.startsWith("ERROR:")) {
                throw LlmUnavailableException("Embedded inference failed: ${raw.removePrefix("ERROR:").trim()}")
            }
            raw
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

    // Never load native code in UI process for a health probe.
    override suspend fun healthCheck(): Boolean =
        runCatching { modelFileProvider()?.let { it.exists() && it.length() > 0 } == true }.getOrDefault(false)

    private fun sanitize(text: String): String {
        val out = StringBuilder(text.length)
        var i = 0
        while (i < text.length) {
            val c = text[i]
            when {
                c.isHighSurrogate() -> {
                    if (i + 1 < text.length && text[i + 1].isLowSurrogate()) {
                        out.append(c); out.append(text[i + 1]); i++
                    } else out.append('\uFFFD')
                }
                c.isLowSurrogate() -> out.append('\uFFFD')
                c.code < 0x20 && c != '\n' && c != '\t' && c != '\r' -> out.append(' ')
                else -> out.append(c)
            }
            i++
        }
        return out.toString()
    }

    private fun killIsolated() {
        runCatching {
            context.startService(Intent(context, NativeLlamaService::class.java).setAction(NativeLlamaService.ACTION_KILL))
        }
    }

    private suspend fun callIsolated(
        modelFile: File, messagesJson: String, toolsJson: String, request: LlmRequest,
    ): String = suspendCancellableCoroutine { cont ->
        var bound = false
        lateinit var connection: ServiceConnection
        fun finish(block: () -> Unit) {
            if (bound) { bound = false; runCatching { context.unbindService(connection) } }
            if (cont.isActive) block()
        }
        val replyMessenger = Messenger(object : Handler(Looper.getMainLooper()) {
            override fun handleMessage(msg: Message) {
                val error = msg.data.getString(NativeLlamaService.KEY_ERROR)
                val raw = msg.data.getString(NativeLlamaService.KEY_RAW)
                finish {
                    if (error != null) cont.resumeWithException(LlmUnavailableException(error))
                    else cont.resume(raw.orEmpty())
                }
            }
        })
        connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                bound = true
                try {
                    val msg = Message.obtain(null, NativeLlamaService.MSG_CHAT)
                    msg.data = Bundle().apply {
                        putString(NativeLlamaService.KEY_MODEL, modelFile.absolutePath)
                        putString(NativeLlamaService.KEY_MESSAGES, messagesJson)
                        putString(NativeLlamaService.KEY_TOOLS, toolsJson)
                        putInt(NativeLlamaService.KEY_MAX_TOKENS, request.maxTokens.coerceIn(64, 384))
                        putFloat(NativeLlamaService.KEY_TEMPERATURE, request.temperature.toFloat())
                    }
                    msg.replyTo = replyMessenger
                    Messenger(binder).send(msg)
                } catch (t: Throwable) {
                    finish { cont.resumeWithException(LlmUnavailableException("Cannot reach isolated engine: ${t.message}", t)) }
                }
            }
            override fun onServiceDisconnected(name: ComponentName?) {
                finish { cont.resumeWithException(LlmUnavailableException("Embedded engine process crashed or stopped. App stayed alive; retry or use cloud proxy.")) }
            }
            override fun onBindingDied(name: ComponentName?) = onServiceDisconnected(name)
            override fun onNullBinding(name: ComponentName?) = onServiceDisconnected(name)
        }
        cont.invokeOnCancellation {
            if (bound) { bound = false; runCatching { context.unbindService(connection) } }
            killIsolated()
        }
        val ok = runCatching {
            context.bindService(Intent(context, NativeLlamaService::class.java), connection, Context.BIND_AUTO_CREATE)
        }.getOrDefault(false)
        if (!ok) finish {
            cont.resumeWithException(LlmUnavailableException("Cannot start isolated embedded engine process."))
        }
    }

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
