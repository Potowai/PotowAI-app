package com.assistant.potowai.tools

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.telephony.SmsManager
import androidx.core.content.ContextCompat
import com.assistant.potowai.agent.str
import com.assistant.potowai.agent.AssistantTool
import com.assistant.potowai.agent.ToolResult
import com.assistant.potowai.agent.ToolSchema
import kotlinx.serialization.json.JsonObject

/**
 * send_sms — CONFIRMATION REQUIRED, unlock required.
 * Resolves the contact first (or accepts a raw number), then the agent's
 * Safety Gate asks the user before anything is sent.
 */
class SendSmsTool(private val context: Context) : AssistantTool {
    override val name = "send_sms"
    override val description = "Send an SMS. Args: contact (name) or number, and message text. Needs user confirmation."
    override val parametersSchema = ToolSchema.obj(
        properties = mapOf(
            "contact" to ("string" to "Contact name"),
            "number" to ("string" to "Phone number (alternative to contact)"),
            "message" to ("string" to "SMS text to send"),
        ),
        required = listOf("message"),
    )
    override val requiresConfirmation: (JsonObject) -> Boolean = { true }
    override val requiresUnlocked: (JsonObject) -> Boolean = { true }

    override suspend fun execute(args: JsonObject): ToolResult {
        val message = args.str( "message")
            ?: return ToolResult.failure(name, "Missing 'message' to send.")
        val direct = args.str( "number")
        val contactName = args.str( "contact")
        val destination: String? = when {
            !direct.isNullOrBlank() -> direct.replace(" ", "")
            !contactName.isNullOrBlank() -> {
                if (!ContactResolver.hasPermission(context)) {
                    return ToolResult.failure(name, "Contacts permission needed to look up '$contactName'.")
                }
                val hit = ContactResolver.first(context, contactName)
                    ?: return ToolResult.failure(name, "No contact matching '$contactName'.")
                hit.number.replace(" ", "")
            }
            else -> null
        } ?: return ToolResult.failure(name, "Provide either 'contact' or 'number'.")

        if (ContextCompat.checkSelfPermission(context, Manifest.permission.SEND_SMS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return ToolResult.failure(name, "SEND_SMS permission is not granted. Enable it in Readiness.")
        }
        return runCatching {
            @Suppress("DEPRECATION")
            val manager = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
                context.getSystemService(SmsManager::class.java)
            } else {
                SmsManager.getDefault()
            } ?: return ToolResult.failure(name, "SmsManager unavailable on this device.")
            if (message.length > 160) {
                val parts = manager.divideMessage(message)
                manager.sendMultipartTextMessage(destination, null, parts, null, null)
            } else {
                manager.sendTextMessage(destination, null, message, null, null)
            }
            ToolResult.success(name, "SMS sent to $destination: $message")
        }.getOrElse { e -> ToolResult.failure(name, "SMS failed: ${e.message}") }
    }
}

/**
 * make_call — CONFIRMATION REQUIRED, unlock required.
 * Resolves the contact, then dials via ACTION_CALL once confirmed.
 */
class MakeCallTool(private val context: Context) : AssistantTool {
    override val name = "make_call"
    override val description = "Call a contact by name or number. Args: contact (name) or number. Needs user confirmation."
    override val parametersSchema = ToolSchema.obj(
        properties = mapOf(
            "contact" to ("string" to "Contact name"),
            "number" to ("string" to "Phone number (alternative to contact)"),
        ),
    )
    override val requiresConfirmation: (JsonObject) -> Boolean = { true }
    override val requiresUnlocked: (JsonObject) -> Boolean = { true }

    override suspend fun execute(args: JsonObject): ToolResult {
        val direct = args.str( "number")
        val contactName = args.str( "contact")
        val (destination, display) = when {
            !direct.isNullOrBlank() -> direct to direct
            !contactName.isNullOrBlank() -> {
                if (!ContactResolver.hasPermission(context)) {
                    return ToolResult.failure(name, "Contacts permission needed to look up '$contactName'.")
                }
                val hit = ContactResolver.first(context, contactName)
                    ?: return ToolResult.failure(name, "No contact matching '$contactName'.")
                hit.number to hit.displayName
            }
            else -> return ToolResult.failure(name, "Provide either 'contact' or 'number'.")
        }
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CALL_PHONE) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return ToolResult.failure(name, "CALL_PHONE permission is not granted. Enable it in Readiness.")
        }
        val intent = Intent(Intent.ACTION_CALL).apply {
            data = Uri.parse("tel:" + Uri.encode(destination.replace(" ", "")))
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            context.startActivity(intent)
            ToolResult.success(name, "Calling $display.")
        }.getOrElse { e -> ToolResult.failure(name, "Call failed: ${e.message}") }
    }
}
