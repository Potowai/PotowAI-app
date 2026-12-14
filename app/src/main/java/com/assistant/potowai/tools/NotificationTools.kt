package com.assistant.potowai.tools

import com.assistant.potowai.agent.str
import com.assistant.potowai.agent.summary
import com.assistant.potowai.agent.AssistantTool
import com.assistant.potowai.agent.ToolResult
import com.assistant.potowai.agent.ToolSchema
import com.assistant.potowai.system.AssistantNotificationListener
import kotlinx.serialization.json.JsonObject

/** read_notifications — last 20 cached notifications. No confirmation. */
class ReadNotificationsTool : AssistantTool {
    override val name = "read_notifications"
    override val description = "Read recent phone notifications (app, sender/title, text). Args: optional app filter like WhatsApp."
    override val parametersSchema = ToolSchema.obj(
        properties = mapOf("app" to ("string" to "Optional app name filter, e.g. WhatsApp")),
    )

    override suspend fun execute(args: JsonObject): ToolResult {
        val listener = AssistantNotificationListener.instance
            ?: return ToolResult.failure(
                name,
                "Notification access is not enabled. Ask the user to turn it on in Readiness settings.",
            )
        val filter = args.str( "app")?.lowercase()
        var all = AssistantNotificationListener.snapshot()
        if (!filter.isNullOrBlank()) {
            all = all.filter {
                it.appLabel.lowercase().contains(filter) ||
                    it.packageName.lowercase().contains(filter)
            }
        }
        if (all.isEmpty()) return ToolResult.success(name, "No recent notifications.")
        val text = all.take(10).joinToString("\n") { "- ${it.summary()}" }
        return ToolResult.success(name, text)
    }
}

/**
 * reply_notification — replies via the cached notification's RemoteInput
 * action (WhatsApp/SMS/Telegram). CONFIRMATION REQUIRED, unlock required.
 */
class ReplyNotificationTool : AssistantTool {
    override val name = "reply_notification"
    override val description = "Reply to a recent messaging notification. Args: app (e.g. WhatsApp), message text. Needs confirmation."
    override val parametersSchema = ToolSchema.obj(
        properties = mapOf(
            "app" to ("string" to "App of the notification, e.g. WhatsApp"),
            "message" to ("string" to "Reply text to send"),
        ),
        required = listOf("message"),
    )
    override val requiresConfirmation: (JsonObject) -> Boolean = { true }
    override val requiresUnlocked: (JsonObject) -> Boolean = { true }

    override suspend fun execute(args: JsonObject): ToolResult {
        val listener = AssistantNotificationListener.instance
            ?: return ToolResult.failure(
                name,
                "Notification access is not enabled. Ask the user to turn it on in Readiness settings.",
            )
        val message = args.str( "message")
            ?: return ToolResult.failure(name, "Missing 'message' reply text.")
        val app = args.str( "app").orEmpty()
        val target = AssistantNotificationListener.findMatching(app)
            ?: return ToolResult.failure(name, "No recent notification to reply to.")
        if (target.replyActionIndex < 0) {
            return ToolResult.failure(
                name,
                "The latest ${target.appLabel} notification has no reply action. Open the app to reply instead.",
            )
        }
        return if (listener.replyTo(target.key, message)) {
            ToolResult.success(name, "Replied to ${target.appLabel} (${target.title}): $message")
        } else {
            ToolResult.failure(name, "Could not send the reply via ${target.appLabel}. It may have expired; open the app instead.")
        }
    }
}
