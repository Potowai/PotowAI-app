package com.assistant.potowai.tools

import java.text.Normalizer
import java.util.Locale

/** Small, dependency-free fuzzy matching for app/contact names. */
object FuzzyMatch {

    fun normalize(s: String): String {
        val decomposed = Normalizer.normalize(s, Normalizer.Form.NFD)
        return decomposed.replace(Regex("\\p{Mn}+"), "")
            .lowercase(Locale.ROOT)
            .replace(Regex("[^a-z0-9 ]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    fun levenshtein(a: String, b: String): Int {
        if (a == b) return 0
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length
        var prev = IntArray(b.length + 1) { it }
        var curr = IntArray(b.length + 1)
        for (i in 1..a.length) {
            curr[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                curr[j] = minOf(
                    curr[j - 1] + 1,
                    prev[j] + 1,
                    prev[j - 1] + cost,
                )
            }
            val tmp = prev; prev = curr; curr = tmp
        }
        return prev[b.length]
    }

    /**
     * 0..1 similarity: token containment first, then edit-distance ratio.
     * Good enough for "whatsap" -> WhatsApp, "mom" -> "Mom".
     */
    fun score(query: String, candidate: String): Double {
        val q = normalize(query)
        val c = normalize(candidate)
        if (q.isBlank() || c.isBlank()) return 0.0
        if (c == q) return 1.0
        if (c.contains(q) || q.contains(c)) return 0.92
        val qTokens = q.split(" ")
        val cTokens = c.split(" ")
        val tokenHit = qTokens.any { qt -> cTokens.any { ct -> ct.startsWith(qt) || ct.contains(qt) } }
        if (tokenHit && qTokens.size > 1) return 0.85
        val maxLen = maxOf(q.length, c.length)
        val dist = levenshtein(q, c)
        val ratio = 1.0 - dist.toDouble() / maxLen
        return if (tokenHit) maxOf(ratio, 0.6) else ratio
    }

    fun <T> best(query: String, items: List<T>, nameOf: (T) -> String, limit: Int = 5): List<T> =
        items.map { it to score(query, nameOf(it)) }
            .filter { it.second > 0.45 }
            .sortedByDescending { it.second }
            .take(limit)
            .map { it.first }
}
