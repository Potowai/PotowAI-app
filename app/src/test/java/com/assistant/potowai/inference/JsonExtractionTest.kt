package com.assistant.potowai.inference

import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class JsonExtractionTest {

    @Test
    fun stripsMarkdownFences() {
        val raw = "```json\n{\"a\": 1}\n```"
        val obj = JsonExtraction.parseObjectLenient(raw)
        assertEquals(1, obj?.get("a")?.jsonPrimitive?.content?.toInt())
    }

    @Test
    fun stripsThinkBlocks() {
        val raw = "<think>secret reasoning</think>The answer is 4."
        assertEquals("The answer is 4.", JsonExtraction.cleanSpokenText(raw))
    }

    @Test
    fun stripsUnclosedThink() {
        val raw = "Hello<think>still thinking"
        assertEquals("Hello", JsonExtraction.cleanSpokenText(raw))
    }

    @Test
    fun stripsMultipleThinkBlocks() {
        val raw = "<think>first</think>Hello <think>second</think>world."
        assertEquals("Hello world.", JsonExtraction.cleanSpokenText(raw))
    }

    @Test
    fun stripsMultipleThinkBlocksIncludingUnclosedTail() {
        val raw = "<think>first</think>Answer<think>dangling reasoning"
        assertEquals("Answer", JsonExtraction.cleanSpokenText(raw))
    }

    @Test
    fun thinkOnlyResponseDoesNotLeakInLocalHttpParser() {
        val rawJson = """
            {"choices":[{"message":{"role":"assistant","content":"<think>only internal reasoning</think>"},"finish_reason":"stop"}]}
        """.trimIndent()
        val resp = LocalHttpLlmProvider.parseChatResponse(rawJson, "test")
        assertEquals("", resp.message.content)
    }

    @Test
    fun extractsFirstBalancedObjectWithProseAround() {
        val raw = "Sure! {\"name\": \"set_timer\", \"arguments\": {\"seconds\": 60}} done"
        val obj = JsonExtraction.parseObjectLenient(raw)
        assertEquals("set_timer", obj?.get("name")?.jsonPrimitive?.content)
    }

    @Test
    fun handlesBracesInsideStrings() {
        val raw = """{"text": "use {curly} braces"}"""
        val obj = JsonExtraction.parseObjectLenient(raw)
        assertEquals("use {curly} braces", obj?.get("text")?.jsonPrimitive?.content?.trim('"'))
    }

    @Test
    fun returnsNullForNoJson() {
        assertNull(JsonExtraction.parseObjectLenient("plain text, no object"))
        assertTrue(JsonExtraction.parseObjectOrEmpty("junk").isEmpty())
    }

    @Test
    fun cleanSpokenTextPullsTextFieldFromJsonBlob() {
        assertEquals("Alarm set.", JsonExtraction.cleanSpokenText("""{"text":"Alarm set."}"""))
    }

    @Test
    fun normalizeBaseUrlVariants() {
        assertEquals("http://127.0.0.1:8080/v1", LocalHttpLlmProvider.normalizeBase("http://127.0.0.1:8080/v1"))
        assertEquals("http://127.0.0.1:8080/v1", LocalHttpLlmProvider.normalizeBase("http://127.0.0.1:8080/v1/"))
        assertEquals("http://127.0.0.1:8080/v1", LocalHttpLlmProvider.normalizeBase("http://127.0.0.1:8080"))
        assertEquals(
            "http://127.0.0.1:8080/v1",
            LocalHttpLlmProvider.normalizeBase("http://127.0.0.1:8080/v1/chat/completions"),
        )
    }
}
