package com.assistant.potowai.tools

import com.assistant.potowai.agent.str
import com.assistant.potowai.agent.int
import com.assistant.potowai.agent.AssistantTool
import com.assistant.potowai.agent.ToolResult
import com.assistant.potowai.agent.ToolSchema
import com.assistant.potowai.system.AssistantAccessibilityService
import kotlinx.serialization.json.JsonObject

/**
 * ui_automate — AccessibilityService UI automation.
 *  - action="dump"         -> compact JSON of interactive nodes (ids stable
 *                             until the next dump). No confirmation (read-only).
 *  - action="click"        -> tap node by id (or target_text). CONFIRMATION.
 *  - action="set_text"     -> type into editable node. CONFIRMATION.
 */
class UiAutomateTool : AssistantTool {
    override val name = "ui_automate"
    override val description = "Inspect or control the current screen. action=dump|click|set_text; use dump first, then node id or target_text. click/set_text need confirmation."
    override val parametersSchema = ToolSchema.obj(
        properties = mapOf(
            "action" to ("string" to "dump, click or set_text"),
            "node_id" to ("integer" to "Node id from the last dump"),
            "target_text" to ("string" to "Visible text/description to find"),
            "text" to ("string" to "Text to type for set_text"),
        ),
        required = listOf("action"),
    )

    override val requiresConfirmation: (JsonObject) -> Boolean = { args ->
        val a = args.str( "action")?.lowercase()
        a == "click" || a == "set_text"
    }
    override val requiresUnlocked: (JsonObject) -> Boolean = { args ->
        val a = args.str( "action")?.lowercase()
        a == "click" || a == "set_text"
    }

    override suspend fun execute(args: JsonObject): ToolResult {
        val service = AssistantAccessibilityService.instance
            ?: return ToolResult.failure(
                name,
                "Accessibility service is not enabled. Ask the user to turn it on in Readiness settings, then open the target app and try again.",
            )
        val action = args.str( "action")?.lowercase()
            ?: return ToolResult.failure(name, "Missing 'action' (dump|click|set_text).")
        return when (action) {
            "dump" -> ToolResult.success(name, service.dumpUiTree().toString())
            "click" -> {
                val id = resolveNodeId(service, args)
                    ?: return ToolResult.failure(name, "No matching UI node. Run action=dump first to see ids.")
                if (service.clickById(id)) ToolResult.success(name, "Tapped node $id.")
                else ToolResult.failure(name, "Node $id could not be tapped (screen may have changed; dump again).")
            }
            "set_text" -> {
                val id = resolveNodeId(service, args)
                    ?: return ToolResult.failure(name, "No matching UI node. Run action=dump first to see ids.")
                val text = args.str( "text")
                    ?: return ToolResult.failure(name, "Missing 'text' to type.")
                if (service.setTextById(id, text)) ToolResult.success(name, "Typed '$text' into node $id.")
                else ToolResult.failure(name, "Node $id is not editable (screen may have changed; dump again).")
            }
            else -> ToolResult.failure(name, "Unknown action '$action'. Use dump, click or set_text.")
        }
    }

    private fun resolveNodeId(service: AssistantAccessibilityService, args: JsonObject): Int? {
        args.int( "node_id")?.let { return it }
        val target = args.str( "target_text") ?: return null
        return service.findIdByText(target)
    }
}
