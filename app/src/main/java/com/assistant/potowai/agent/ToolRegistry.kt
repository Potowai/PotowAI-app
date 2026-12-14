package com.assistant.potowai.agent

import com.assistant.potowai.inference.ToolDef
import com.assistant.potowai.inference.ToolFunctionDef
import kotlinx.serialization.json.JsonObject

/**
 * Registry of [AssistantTool]s. Owns:
 *  - the OpenAI-style tool definitions sent to the model (kept < ~1,200 tokens),
 *  - name lookup with graceful handling of hallucinated tool names,
 *  - per-call confirmation/unlock policy evaluation.
 */
class ToolRegistry(tools: List<AssistantTool>) {

    private val byName: Map<String, AssistantTool> = tools.associateBy { it.name }

    val toolNames: List<String> = byName.keys.toList()

    fun find(name: String): AssistantTool? = byName[name]

    fun defs(): List<ToolDef> = byName.values.map { tool ->
        ToolDef(
            function = ToolFunctionDef(
                name = tool.name,
                description = tool.description,
                parameters = tool.parametersSchema,
            ),
        )
    }

    fun requiresConfirmation(toolName: String, args: JsonObject): Boolean =
        byName[toolName]?.requiresConfirmation?.invoke(args) ?: false

    fun requiresUnlock(toolName: String, args: JsonObject): Boolean =
        byName[toolName]?.requiresUnlocked?.invoke(args) ?: false

    /** Dispatch with the confirmation gate applied. Never throws. */
    suspend fun execute(
        toolName: String,
        args: JsonObject,
        gate: ConfirmationGate,
        onConfirmationNeeded: (PendingConfirmation) -> Unit = {},
    ): ToolResult {
        val tool = byName[toolName]
            ?: return ToolResult.failure(
                toolName,
                "Unknown tool '$toolName'. Available tools: ${toolNames.joinToString(", ")}",
            )
        if (tool.requiresConfirmation(args)) {
            val pending = PendingConfirmation(toolName, args.summary(), args)
            onConfirmationNeeded(pending)
            val approved = gate.confirm(
                toolName = toolName,
                args = args,
                requiresUnlock = tool.requiresUnlocked(args),
            )
            if (!approved) {
                return ToolResult.failure(
                    toolName,
                    "User did not confirm this action. It was NOT done. Apologise briefly and do not retry it.",
                )
            }
        } else if (tool.requiresUnlocked(args)) {
            // Unlock-only without a confirmation step (e.g. write calendar
            // handled by its own confirmation): dismiss keyguard if locked.
            if (gate.pending.value != null) Unit
            // requestDismiss is triggered by gate.confirm in the confirm path;
            // for unlock-only tools we surface it by running a no-confirm
            // confirm() with an instantly-approved gate is wrong, so instead
            // invoke the dismiss callback directly when available.
            // (ConfirmationGate exposes it as a public var.)
            gate.requestDismissKeyguard?.invoke()
        }
        return runCatching { tool.execute(args) }
            .getOrElse { e -> ToolResult.failure(toolName, "Tool crashed: ${e.message ?: e.javaClass.simpleName}") }
    }
}
