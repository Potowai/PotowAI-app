package com.assistant.potowai.agent

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Result of a tool execution, serialised back to the LLM as a tool message. */
data class ToolResult(
    val toolName: String,
    val ok: Boolean,
    val output: String,
    val error: String? = null,
) {
    fun toLlmMessageContent(): String = buildJsonObject {
        put("ok", ok)
        put("tool", toolName)
        put("result", output)
        if (!ok) put("error", error ?: output)
    }.toString()

    /** Short human-readable line for the overlay UI. */
    fun spokenSummary(): String =
        if (ok) output.take(240) else (error ?: output).take(240)

    companion object {
        fun success(tool: String, output: String) = ToolResult(tool, true, output)
        fun failure(tool: String, error: String) = ToolResult(tool, false, error, error)
    }
}

/**
 * One Android capability exposed to the LLM.
 *
 * [parametersSchema] must be terse: the whole registry is budgeted under
 * ~1,200 tokens so 2B-4B models do not degrade. Keep descriptions to one
 * short sentence; argument names should be self-explanatory.
 *
 * [requiresConfirmation] / [requiresUnlocked] may depend on the arguments
 * (e.g. calendar read vs. write) — the Safety Gate evaluates them per call.
 * [requiresUnlocked] = needs the keyguard dismissed first (SMS, calls,
 * notification replies, UI typing); safe actions run while locked.
 */
interface AssistantTool {
    val name: String
    val description: String
    val parametersSchema: JsonObject
    val requiresConfirmation: (JsonObject) -> Boolean get() = { false }
    val requiresUnlocked: (JsonObject) -> Boolean get() = { false }

    /** Must never throw for expected failures — return [ToolResult.failure]. */
    suspend fun execute(args: JsonObject): ToolResult
}

/** Builders for compact tool parameter schemas. */
object ToolSchema {
    fun obj(
        properties: Map<String, Pair<String, String>>, // name -> (type, description)
        required: List<String> = emptyList(),
    ): JsonObject = buildJsonObject {
        put("type", "object")
        put("properties", buildJsonObject {
            properties.forEach { (name, spec) ->
                put(name, buildJsonObject {
                    put("type", spec.first)
                    put("description", spec.second)
                })
            }
        })
        if (required.isNotEmpty()) {
            putJsonArrayStrings("required", required)
        }
        put("additionalProperties", false)
    }

    private fun kotlinx.serialization.json.JsonObjectBuilder.putJsonArrayStrings(
        key: String,
        values: List<String>,
    ) {
        put(key, kotlinx.serialization.json.buildJsonArray { values.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) } })
    }
}

/**
 * Defensive argument accessors for small-model hallucinated types:
 * numbers arrive as strings, booleans as "true", etc. These coerce instead
 * of crashing, and return null so the tool can answer with a clear error
 * that the LLM can act on (the agent loop feeds errors back to the model).
 */
fun JsonObject.str(name: String): String? =
    (this[name] as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() && it != "null" }

fun JsonObject.int(name: String): Int? {
    val p = this[name] as? JsonPrimitive ?: return null
    return p.content.toIntOrNull() ?: p.content.toDoubleOrNull()?.toInt()
}

fun JsonObject.long(name: String): Long? {
    val p = this[name] as? JsonPrimitive ?: return null
    return p.content.toLongOrNull() ?: p.content.toDoubleOrNull()?.toLong()
}

fun JsonObject.bool(name: String): Boolean? {
    val p = this[name] as? JsonPrimitive ?: return null
    return when (p.content.lowercase()) {
        "true", "1", "yes" -> true
        "false", "0", "no" -> false
        else -> p.booleanOrNull
    }
}

fun JsonObject.double(name: String): Double? {
    val p = this[name] as? JsonPrimitive ?: return null
    return p.content.toDoubleOrNull()
}

/** Human one-liner of args for the confirmation card. */
fun JsonObject.summary(max: Int = 160): String {
        val s = entries.joinToString(", ") { (k, v) ->
            val raw = (v as? JsonPrimitive)?.content ?: v.toString()
            "$k=$raw"
        }
        return if (s.length > max) s.take(max - 1) + "…" else s
    }
