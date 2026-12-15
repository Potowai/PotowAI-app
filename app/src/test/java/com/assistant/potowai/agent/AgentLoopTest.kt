package com.assistant.potowai.agent

import com.assistant.potowai.inference.ChatMessage
import com.assistant.potowai.inference.FunctionCall
import com.assistant.potowai.inference.LlmProvider
import com.assistant.potowai.inference.LlmRequest
import com.assistant.potowai.inference.LlmResponse
import com.assistant.potowai.inference.ModelTier
import com.assistant.potowai.inference.TieredLlmRouter
import com.assistant.potowai.inference.ToolCall
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Scripted LLM: each chat() pops the next queued response and records the request. */
private class ScriptedLlm(
    responses: List<LlmResponse>,
    override val providerName: String = "scripted",
) : LlmProvider {
    private val queue = ArrayDeque(responses)
    val requests = mutableListOf<LlmRequest>()

    override suspend fun chat(request: LlmRequest): LlmResponse {
        requests += request
        check(queue.isNotEmpty()) { "ScriptedLlm ran out of responses (call #${requests.size})" }
        return queue.removeFirst()
    }

    override suspend fun healthCheck(): Boolean = true
}

private fun textResponse(text: String) = LlmResponse(
    message = ChatMessage(role = "assistant", content = text),
    providerName = "scripted",
)

private fun toolResponse(tool: String, argsJson: String) = LlmResponse(
    message = ChatMessage(
        role = "assistant",
        content = null,
        toolCalls = listOf(ToolCall(id = "call_1", function = FunctionCall(tool, argsJson))),
    ),
    providerName = "scripted",
)

private class FakeTool(
    override val name: String,
    private val confirm: Boolean = false,
    private val output: String = "did it",
) : AssistantTool {
    var executions = 0
        private set
    var lastArgs: JsonObject? = null
        private set

    override val description = "fake $name"
    override val parametersSchema = buildJsonObject { put("type", "object") }
    override val requiresConfirmation: (JsonObject) -> Boolean = { confirm }

    override suspend fun execute(args: JsonObject): ToolResult {
        executions++
        lastArgs = args
        return ToolResult.success(name, output)
    }
}

private val fakeContext = object : DeviceContextSource {
    override fun current() = DeviceContext(
        localDateTime = "2026-12-13 10:00",
        dayOfWeek = "Sunday",
        batteryPercent = 82,
        isCharging = false,
        foregroundPackage = "com.example.app",
    )
}

class AgentLoopTest {

    @Test
    fun plainTextReplySkipsToolsAndKeepsHistory() = runBlocking {
        val llm = ScriptedLlm(listOf(textResponse("<think>hmm</think>It is sunny.")))
        val loop = AgentLoop(llm, ToolRegistry(listOf(FakeTool("noop"))), fakeContext, ConfirmationGate())

        val out = loop.run("what is the weather")

        assertEquals("It is sunny.", out)
        assertEquals(1, llm.requests.size)
        assertEquals(0.1, llm.requests[0].temperature, 0.0001)
        // System prompt carries live device context.
        val system = llm.requests[0].messages.first { it.role == "system" }.content.orEmpty()
        assertTrue(system.contains("82"))
        assertEquals(2, loop.history.size)
    }

    @Test
    fun toolCallAppendsToolResultAndAsksAgain() = runBlocking {
        val tool = FakeTool("set_timer", output = "Timer set for 60 seconds.")
        val llm = ScriptedLlm(
            listOf(
                toolResponse("set_timer", """{"seconds": 60}"""),
                textResponse("Timer set for one minute."),
            ),
        )
        val loop = AgentLoop(llm, ToolRegistry(listOf(tool)), fakeContext, ConfirmationGate())

        val out = loop.run("timer 1 minute")

        assertEquals("Timer set for one minute.", out)
        assertEquals(1, tool.executions)
        assertEquals(60, tool.lastArgs?.get("seconds")?.toString()?.trim('"')?.toInt())
        // Second request must contain the role=tool message.
        val second = llm.requests[1]
        assertTrue(second.messages.any { it.role == "tool" && it.content.orEmpty().contains("Timer set") })
    }

    @Test
    fun hallucinatedToolIsFedBackAsErrorNotCrash() = runBlocking {
        val llm = ScriptedLlm(
            listOf(
                toolResponse("launch_everything", "{}"),
                textResponse("Sorry, I cannot do that."),
            ),
        )
        val loop = AgentLoop(llm, ToolRegistry(listOf(FakeTool("set_timer"))), fakeContext, ConfirmationGate())

        val out = loop.run("launch everything")

        assertEquals("Sorry, I cannot do that.", out)
        val toolMsg = llm.requests[1].messages.first { it.role == "tool" }
        assertTrue(toolMsg.content.orEmpty().contains("Unknown tool"))
    }

    @Test
    fun confirmationGateBlocksUntilApproved() = runBlocking {
        val tool = FakeTool("send_sms", confirm = true, output = "SMS sent")
        val llm = ScriptedLlm(
            listOf(
                toolResponse("send_sms", """{"contact":"Mom","message":"hi"}"""),
                textResponse("Message sent to Mom."),
            ),
        )
        val gate = ConfirmationGate()
        val loop = AgentLoop(llm, ToolRegistry(listOf(tool)), fakeContext, gate)

        val deferred = async { loop.run("text mom hi") }
        // Wait for the gate to surface, then approve.
        var waited = 0
        while (gate.pending.value == null && waited < 200) {
            delay(10); waited++
        }
        assertTrue("gate never prompted", gate.pending.value != null)
        assertEquals(0, tool.executions)
        gate.approve()

        assertEquals("Message sent to Mom.", deferred.await())
        assertEquals(1, tool.executions)
    }

    @Test
    fun confirmationDeniedMeansToolNeverRuns() = runBlocking {
        val tool = FakeTool("send_sms", confirm = true, output = "SMS sent")
        val llm = ScriptedLlm(
            listOf(
                toolResponse("send_sms", """{"contact":"Mom","message":"hi"}"""),
                textResponse("Okay, I won't send it."),
            ),
        )
        val gate = ConfirmationGate()
        val loop = AgentLoop(llm, ToolRegistry(listOf(tool)), fakeContext, gate)

        val deferred = async { loop.run("text mom hi") }
        var waited = 0
        while (gate.pending.value == null && waited < 200) {
            delay(10); waited++
        }
        gate.deny()

        assertEquals("Okay, I won't send it.", deferred.await())
        assertEquals(0, tool.executions)
        val toolMsg = llm.requests[1].messages.first { it.role == "tool" }
        assertTrue(toolMsg.content.orEmpty().contains("NOT done"))
    }

    @Test
    fun tierRoutingPicksComplexForLongRequests() {
        val router = TieredLlmRouter(
            fast = ScriptedLlm(emptyList(), "fast"),
            complex = ScriptedLlm(emptyList(), "complex"),
            fastModelProvider = { "fast-model" },
            complexModelProvider = { "complex-model" },
        )
        assertEquals(ModelTier.FAST, router.tierFor("set a timer for 5 minutes"))
        assertEquals(ModelTier.COMPLEX, router.tierFor("please summarise this long article I'm about to paste"))
        assertEquals(ModelTier.COMPLEX, router.tierFor("x".repeat(300)))
    }

    @Test
    fun routerErrorGuidesUserToModelsTabWhenNothingReachable() = runBlocking {
        class Failing(private val why: String) : LlmProvider {
            override val providerName = "failing-$why"
            override suspend fun chat(request: LlmRequest): LlmResponse =
                throw com.assistant.potowai.inference.LlmUnavailableException(why)
        }
        val router = TieredLlmRouter(
            fast = Failing("embedded engine failed to load (dlopen boom)"),
            complex = Failing("no complex model"),
            fastModelProvider = { "f" },
            complexModelProvider = { "c" },
        )
        val ex = assertThrows(
            com.assistant.potowai.inference.LlmUnavailableException::class.java,
        ) {
            runBlocking {
                router.chat(LlmRequest(messages = listOf(ChatMessage("user", "hi"))))
            }
        }
        // The exact embedded error must survive to the UI, with a pointer
        // to the in-app fix instead of "start a server" instructions.
        assertTrue(ex.message.orEmpty().contains("dlopen boom"))
        assertTrue(ex.message.orEmpty().contains("Models tab"))
    }

    @Test
    fun argsCoerceHallucinatedTypes() {
        val obj = buildJsonObject {
            put("seconds", "45")
            put("on", "true")
            put("ratio", "1.5")
        }
        assertEquals(45, obj.int("seconds"))
        assertEquals(true, obj.bool("on"))
        assertEquals(1.5, obj.double("ratio") ?: -1.0, 0.001)
        assertFalse(obj.int("missing") != null)
    }
}
