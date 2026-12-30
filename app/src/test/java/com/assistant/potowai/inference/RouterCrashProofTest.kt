package com.assistant.potowai.inference

import com.assistant.potowai.data.RoutingMode
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class RouterCrashProofTest {
    private class Fake(
        override val providerName: String,
        private val error: Throwable? = null,
    ) : LlmProvider {
        override suspend fun chat(request: LlmRequest): LlmResponse {
            error?.let { throw it }
            return LlmResponse(ChatMessage("assistant", "ok-$providerName"), providerName = providerName)
        }
    }

    @Test fun runtimeExceptionFallsBack() = runTest {
        val router = TieredLlmRouter(
            fast = Fake("fast", RuntimeException("boom")),
            complex = Fake("complex"),
            fastModelProvider = { "fast" }, complexModelProvider = { "complex" },
            routingModeProvider = { RoutingMode.LOCAL_ONLY },
        )
        val r = router.chat(LlmRequest(messages = listOf(ChatMessage("user", "hi"))))
        assertEquals("ok-complex", r.message.content)
    }

    @Test fun errorFallsBack() = runTest {
        val router = TieredLlmRouter(
            fast = Fake("fast", UnsatisfiedLinkError("native")),
            complex = Fake("complex"),
            fastModelProvider = { "fast" }, complexModelProvider = { "complex" },
            routingModeProvider = { RoutingMode.LOCAL_ONLY },
        )
        val r = router.chat(LlmRequest(messages = listOf(ChatMessage("user", "hi"))))
        assertEquals("ok-complex", r.message.content)
    }
}
