package com.assistant.potowai.inference

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

/**
 * Defensive parsing for small local models (2B-4B).
 *
 * Models frequently wrap JSON in markdown fences, emit `<think>` blocks,
 * or return prose around a JSON object. These helpers extract the first
 * balanced `{...}` object / strip fences and reasoning tags so the agent
 * loop can recover instead of crashing.
 */
object JsonExtraction {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    /** Remove ```json fences and <think>...</think> blocks (including unclosed). */
    fun stripNoise(raw: String): String {
        var s = raw.trim()
        // Reasoning blocks (Qwen / Gemma thinking): drop all closed and unclosed tails.
        while (true) {
            val thinkStart = s.indexOf("<think", ignoreCase = true)
            if (thinkStart < 0) break
            val thinkEnd = s.indexOf("</think>", thinkStart, ignoreCase = true)
            s = if (thinkEnd >= 0) {
                s.substring(0, thinkStart) + s.substring(thinkEnd + "</think>".length)
            } else {
                s.substring(0, thinkStart)
            }
            s = s.trim()
        }
        // Markdown fences anywhere around the payload.
        val fence = "```"
        if (s.contains(fence)) {
            val first = s.indexOf(fence)
            val afterFirst = first + fence.length
            val second = s.indexOf(fence, afterFirst)
            val inner = if (second >= 0) s.substring(afterFirst, second) else s.substring(afterFirst)
            // Drop a language tag line such as "json" at the start.
            val lines = inner.trim().lines()
            s = if (lines.isNotEmpty() && lines[0].trim().matches(Regex("[A-Za-z0-9_-]+"))) {
                lines.drop(1).joinToString("\n")
            } else {
                inner
            }
        }
        return s.trim()
    }

    /** First balanced `{...}` substring, respecting strings and escapes. Null if none. */
    fun firstBalancedObject(raw: String): String? {
        val start = raw.indexOf('{')
        if (start < 0) return null
        var depth = 0
        var inString = false
        var escaped = false
        for (i in start until raw.length) {
            val c = raw[i]
            if (inString) {
                if (escaped) escaped = false
                else if (c == '\\') escaped = true
                else if (c == '"') inString = false
            } else {
                when (c) {
                    '"' -> inString = true
                    '{' -> depth++
                    '}' -> {
                        depth--
                        if (depth == 0) return raw.substring(start, i + 1)
                    }
                }
            }
        }
        return null
    }

    /** Parse [raw] into a JsonObject after noise-stripping, or return null. */
    fun parseObjectLenient(raw: String?): JsonObject? {
        if (raw.isNullOrBlank()) return null
        val cleaned = stripNoise(raw)
        val candidate = firstBalancedObject(cleaned) ?: return null
        return runCatching { json.parseToJsonElement(candidate).jsonObject }.getOrNull()
    }

    /** Same as [parseObjectLenient] but returns an empty object on failure (tool args). */
    fun parseObjectOrEmpty(raw: String?): JsonObject =
        parseObjectLenient(raw) ?: JsonObject(emptyMap())

    /** Strip reasoning tags/fences from plain-text spoken replies. */
    fun cleanSpokenText(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        var s = stripNoise(raw)
        // A final fallback: if the model answered with a JSON blob, pull a text field.
        if (s.startsWith("{")) {
            val obj = parseObjectLenient(s)
            val text = obj?.get("text")?.toString()?.trim('"')
                ?: obj?.get("content")?.toString()?.trim('"')
                ?: obj?.get("response")?.toString()?.trim('"')
            if (!text.isNullOrBlank()) s = text
        }
        return s.trim()
    }
}
