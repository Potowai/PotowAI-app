package com.assistant.potowai.system

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import com.assistant.potowai.PotowAIApp
import com.assistant.potowai.voice.WakeWordService

/** Restart the wake-word listener after reboot if the user enabled it. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != Intent.ACTION_BOOT_COMPLETED) return
        val app = context.applicationContext as? PotowAIApp ?: return
        if (!app.container.settings.wakeWordEnabled.value) return
        val serviceIntent = Intent(context, WakeWordService::class.java).apply {
            action = WakeWordService.ACTION_START
        }
        // Android 12+ restricts background FGS starts; BOOT_COMPLETED is
        // normally exempt, but never crash the receiver if it is denied —
        // the user can re-enable from Settings (persisted flag stays on).
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(serviceIntent)
            } else {
                context.startService(serviceIntent)
            }
        }
    }
}
