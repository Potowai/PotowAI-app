package com.assistant.potowai.agent

import android.app.usage.UsageStatsManager
import android.app.usage.UsageEvents
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Live device context injected into the system prompt on every turn. */
data class DeviceContext(
    val localDateTime: String,
    val dayOfWeek: String,
    val batteryPercent: Int,
    val isCharging: Boolean,
    val foregroundPackage: String?,
) {
    fun toSystemPromptSnippet(): String = buildJsonObject {
        put("now", localDateTime)
        put("day", dayOfWeek)
        put("battery_percent", batteryPercent)
        put("charging", isCharging)
        foregroundPackage?.let { put("foreground_app", it) }
    }.toString()
}

/** Seam so [AgentLoop] is unit-testable without an Android Context. */
interface DeviceContextSource {
    fun current(): DeviceContext
}

class DeviceContextProvider(private val context: Context) : DeviceContextSource {

    override fun current(): DeviceContext {
        val now = LocalDateTime.now()
        return DeviceContext(
            localDateTime = now.format(ISO_MIN),
            dayOfWeek = now.dayOfWeek.getDisplayName(java.time.format.TextStyle.FULL, Locale.getDefault()),
            batteryPercent = batteryPercent(),
            isCharging = isCharging(),
            foregroundPackage = foregroundPackage(),
        )
    }

    private fun batteryIntent(): Intent? =
        context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))

    private fun batteryPercent(): Int {
        val intent = batteryIntent() ?: return -1
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
        if (level < 0 || scale <= 0) return -1
        return (level * 100 / scale)
    }

    private fun isCharging(): Boolean {
        val intent = batteryIntent() ?: return false
        val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        return status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL
    }

    /**
     * Best-effort foreground app via UsageStats (needs PACKAGE_USAGE_STATS,
     * granted from the app's App-info screen). Returns null when unavailable
     * instead of guessing.
     */
    private fun foregroundPackage(): String? {
        return runCatching {
            val usm = context.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager
                ?: return null
            val end = System.currentTimeMillis()
            val begin = end - 10 * 60 * 1000L
            val events = usm.queryEvents(begin, end) ?: return null
            val event = UsageEvents.Event()
            var lastForeground: String? = null
            while (events.hasNextEvent()) {
                events.getNextEvent(event)
                if (event.eventType == UsageEvents.Event.MOVE_TO_FOREGROUND) {
                    lastForeground = event.packageName
                }
            }
            lastForeground
        }.getOrNull()
    }

    companion object {
        private val ISO_MIN: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.US)
    }
}
