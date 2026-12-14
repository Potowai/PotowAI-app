package com.assistant.potowai.ui.onboarding

import android.Manifest
import android.app.role.RoleManager
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.core.content.ContextCompat
import com.assistant.potowai.system.AssistantAccessibilityService
import com.assistant.potowai.system.AssistantNotificationListener

/** Runtime permissions the assistant needs, with user-facing labels. */
val RUNTIME_PERMISSIONS: List<Pair<String, String>> = listOf(
    Manifest.permission.RECORD_AUDIO to "Microphone (voice input)",
    Manifest.permission.READ_CONTACTS to "Contacts (lookup for SMS/calls)",
    Manifest.permission.SEND_SMS to "SMS (sending messages)",
    Manifest.permission.CALL_PHONE to "Phone calls",
    Manifest.permission.READ_CALENDAR to "Calendar (reading events)",
    Manifest.permission.WRITE_CALENDAR to "Calendar (creating events)",
    "android.permission.POST_NOTIFICATIONS" to "Notifications permission", // API 33+ constant, inlined as string for minSdk 26
)

object ReadinessChecks {

    fun isIgnoringBatteryOptimizations(context: Context): Boolean {
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return false
        return pm.isIgnoringBatteryOptimizations(context.packageName)
    }

    fun isNotificationListenerEnabled(context: Context): Boolean {
        val flat = Settings.Secure.getString(
            context.contentResolver, "enabled_notification_listeners",
        ) ?: return false
        val ours = ComponentName(context, AssistantNotificationListener::class.java).flattenToString()
        return flat.split(':').any { it.equals(ours, ignoreCase = true) }
    }

    fun isAccessibilityEnabled(context: Context): Boolean {
        val flat = Settings.Secure.getString(
            context.contentResolver, "enabled_accessibility_services",
        ) ?: return false
        val ours = ComponentName(context, AssistantAccessibilityService::class.java).flattenToString()
        return flat.split(':').any { it.equals(ours, ignoreCase = true) }
    }

    fun isDefaultAssistant(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val rm = context.getSystemService(RoleManager::class.java)
            if (rm != null && rm.isRoleAvailable(RoleManager.ROLE_ASSISTANT)) {
                return rm.isRoleHeld(RoleManager.ROLE_ASSISTANT)
            }
        }
        val assistant = Settings.Secure.getString(
            context.contentResolver, "assistant",
        )
        return assistant?.contains(context.packageName) == true
    }

    fun permissionGranted(context: Context, permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    fun wakeServiceUsable(context: Context): Boolean =
        permissionGranted(context, Manifest.permission.RECORD_AUDIO)
}
