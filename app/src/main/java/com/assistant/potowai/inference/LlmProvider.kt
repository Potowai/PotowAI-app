package com.assistant.potowai.inference

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

/** Which local model tier serves a request. See [TieredLlmRouter]. */
enum class ModelTier { FAST, COMPLEX }

@Serializable
data class FunctionCall(
    val name: String,
    val arguments: String = "{}",
)

@Serializable
data class ToolCall(
    val id: String = "",
    val type: String = "function",
    val function: FunctionCall,
)

@Serializable
data class ToolFunctionDef(
    val name: String,
    val description: String = "",
    val parameters: JsonObject,
)

@Serializable
data class ToolDef(
    val type: String = "function",
    val function: ToolFunctionDef,
)

/**
 * One OpenAI-style chat message. [content] is nullable because assistant
 * messages that carry tool_calls usually have null/empty content.
 */
@Serializable
data class ChatMessage(
    val role: String, // system | user | assistant | tool
    val content: String? = null,
    val toolCalls: List<ToolCall>? = null,
    val toolCallId: String? = null,
    val name: String? = null,
)

@Serializable
data class LlmRequest(
    val model: String? = null,
    val messages: List<ChatMessage>,
    val tools: List<ToolDef>? = null,
    /** Small 2B-4B models: keep this low. Endpoint defaults enforce 0.1 too. */
    val temperature: Double = 0.1,
    val maxTokens: Int = 512,
)

data class LlmResponse(
    val message: ChatMessage,
    val finishReason: String? = null,
    val rawJson: String = "",
    val providerName: String = "",
)

class LlmUnavailableException(message: String, cause: Throwable? = null) :
    Exception(message, cause)

interface LlmProvider {
    val providerName: String

    /** @throws LlmUnavailableException when the backend is unreachable/unavailable. */
    suspend fun chat(request: LlmRequest): LlmResponse

    /** Cheap reachability probe for the Readiness/Settings screens. */
    suspend fun healthCheck(): Boolean = false
}
