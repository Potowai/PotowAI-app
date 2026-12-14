package com.assistant.potowai.inference

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread

/**
 * Wire-format test: a tiny raw-socket HTTP server on 127.0.0.1 mimics
 * llama-server's OpenAI-compatible endpoint. Asserts the provider sends
 * temperature=0.1 + tools and parses tool_calls / fenced replies.
 * (com.sun.net.httpserver is unavailable on the Android unit-test classpath.)
 */
class LocalHttpLlmProviderTest {

    private lateinit var serverSocket: ServerSocket
    private var port: Int = 0
    @Volatile private var responseBody: String = "{}"
    @Volatile private var lastRequestBody: String = ""
    @Volatile private var running = true

    @Before
    fun setUp() {
        serverSocket = ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))
        port = serverSocket.localPort
        thread(isDaemon = true, name = "fake-llama") {
            while (running) {
                val socket = runCatching { serverSocket.accept() }.getOrNull() ?: break
                thread(isDaemon = true) {
                    socket.use { s ->
                        val input = s.getInputStream()
                        val headerBytes = mutableListOf<Byte>()
                        // Read until end of headers.
                        var matched = 0
                        val terminator = byteArrayOf('\r'.code.toByte(), '\n'.code.toByte(), '\r'.code.toByte(), '\n'.code.toByte())
                        while (matched < 4) {
                            val b = input.read()
                            if (b == -1) break
                            headerBytes += b.toByte()
                            matched = if (b.toByte() == terminator[matched]) matched + 1 else 0
                        }
                        val headers = String(headerBytes.toByteArray(), Charsets.ISO_8859_1)
                        val contentLength = headers.lines()
                            .firstOrNull { it.lowercase().startsWith("content-length:") }
                            ?.substringAfter(':')?.trim()?.toIntOrNull() ?: 0
                        val body = if (contentLength > 0) {
                            val buf = ByteArray(contentLength)
                            var read = 0
                            while (read < contentLength) {
                                val n = input.read(buf, read, contentLength - read)
                                if (n == -1) break
                                read += n
                            }
                            String(buf, 0, read, Charsets.UTF_8)
                        } else ""
                        lastRequestBody = body
                        val resp = responseBody.toByteArray(Charsets.UTF_8)
                        val head = "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\n" +
                            "Content-Length: ${resp.size}\r\nConnection: close\r\n\r\n"
                        s.getOutputStream().write(head.toByteArray(Charsets.US_ASCII))
                        s.getOutputStream().write(resp)
                        s.getOutputStream().flush()
                    }
                }
            }
        }
    }

    @After
    fun tearDown() {
        running = false
        runCatching { serverSocket.close() }
    }

    private fun provider() = LocalHttpLlmProvider(
        baseUrlProvider = { "http://127.0.0.1:$port/v1" },
        modelProvider = { "test-model" },
    )

    private fun toolDef() = ToolDef(
        function = ToolFunctionDef(
            name = "set_timer",
            description = "timers",
            parameters = Json.parseToJsonElement("""{"type":"object","properties":{"seconds":{"type":"integer"}}}""").jsonObject,
        ),
    )

    @Test
    fun parsesStructuredToolCallsAndSendsLowTemp() = runBlocking {
        responseBody = """
            {"choices":[{"message":{"role":"assistant","content":null,
              "tool_calls":[{"id":"call_9","type":"function",
                "function":{"name":"set_timer","arguments":"{\"seconds\":30}"}}]},
              "finish_reason":"tool_calls"}]}
        """.trimIndent()

        val resp = provider().chat(
            LlmRequest(
                messages = listOf(ChatMessage("user", "timer 30 seconds")),
                tools = listOf(toolDef()),
            ),
        )

        assertEquals("set_timer", resp.message.toolCalls?.first()?.function?.name)
        assertEquals("""{"seconds":30}""", resp.message.toolCalls?.first()?.function?.arguments)
        val sent = Json.parseToJsonElement(lastRequestBody).jsonObject
        assertEquals("test-model", sent["model"]?.jsonPrimitive?.content)
        assertEquals(0.1, sent["temperature"]?.jsonPrimitive?.content?.toDouble() ?: -1.0, 0.0001)
        assertEquals(
            "set_timer",
            (sent["tools"] as JsonArray)[0].jsonObject["function"]!!.jsonObject["name"]!!.jsonPrimitive.content,
        )
    }

    @Test
    fun recoversInlineJsonToolCallFromContent() = runBlocking {
        responseBody = """
            {"choices":[{"message":{"role":"assistant",
              "content":"```json {\"name\":\"set_timer\",\"arguments\":{\"seconds\":45}} ```"},
              "finish_reason":"stop"}]}
        """.trimIndent()

        val resp = provider().chat(LlmRequest(messages = listOf(ChatMessage("user", "timer"))))

        val call = resp.message.toolCalls?.firstOrNull()
        assertEquals("set_timer", call?.function?.name)
        assertTrue(call?.function?.arguments.orEmpty().contains("45"))
    }

    @Test
    fun unreachableServerThrowsUnavailable() {
        val dead = LocalHttpLlmProvider(
            baseUrlProvider = { "http://127.0.0.1:1/v1" },
            modelProvider = { "m" },
        )
        assertThrows(LlmUnavailableException::class.java) {
            runBlocking { dead.chat(LlmRequest(messages = listOf(ChatMessage("user", "hi")))) }
        }
    }
}
