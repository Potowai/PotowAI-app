package com.assistant.potowai.tools

import android.content.Context
import android.content.Intent
import android.provider.AlarmClock
import com.assistant.potowai.agent.str
import com.assistant.potowai.agent.int
import com.assistant.potowai.agent.bool
import com.assistant.potowai.agent.AssistantTool
import com.assistant.potowai.agent.ToolResult
import com.assistant.potowai.agent.ToolSchema
import kotlinx.serialization.json.JsonObject

/** set_alarm — AlarmClock.ACTION_SET_ALARM, skip UI (hands-free). No confirmation. */
class SetAlarmTool(private val context: Context) : AssistantTool {
    override val name = "set_alarm"
    override val description = "Set an alarm at hour/minute today. Args: hour (0-23), minute (0-59), optional label."
    override val parametersSchema = ToolSchema.obj(
        properties = mapOf(
            "hour" to ("integer" to "Hour 0-23"),
            "minute" to ("integer" to "Minute 0-59"),
            "label" to ("string" to "Optional alarm label"),
        ),
        required = listOf("hour", "minute"),
    )

    override suspend fun execute(args: JsonObject): ToolResult {
        val hour = args.int("hour") ?: return ToolResult.failure(name, "Missing 'hour' (0-23).")
        val minute = args.int("minute") ?: 0
        if (hour !in 0..23 || minute !in 0..59) {
            return ToolResult.failure(name, "Hour must be 0-23 and minute 0-59, got $hour:$minute.")
        }
        val label = args.str("label")
        val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
            putExtra(AlarmClock.EXTRA_HOUR, hour)
            putExtra(AlarmClock.EXTRA_MINUTES, minute)
            putExtra(AlarmClock.EXTRA_SKIP_UI, true)
            label?.let { putExtra(AlarmClock.EXTRA_MESSAGE, it) }
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            context.startActivity(intent)
            ToolResult.success(name, "Alarm set for %02d:%02d%s.".format(hour, minute, label?.let { " ($it)" } ?: ""))
        }.getOrElse { e -> ToolResult.failure(name, "Could not set alarm: ${e.message}") }
    }
}

/** set_timer — AlarmClock.ACTION_SET_TIMER, skip UI. No confirmation. */
class SetTimerTool(private val context: Context) : AssistantTool {
    override val name = "set_timer"
    override val description = "Start a countdown timer. Args: seconds (total seconds), optional label."
    override val parametersSchema = ToolSchema.obj(
        properties = mapOf(
            "seconds" to ("integer" to "Timer length in seconds"),
            "label" to ("string" to "Optional timer label"),
        ),
        required = listOf("seconds"),
    )

    override suspend fun execute(args: JsonObject): ToolResult {
        val seconds = args.int("seconds") ?: run {
            // Accept minutes as a convenience/hallucination recovery path.
            val mins = (args["minutes"] as? kotlinx.serialization.json.JsonPrimitive)?.content?.toIntOrNull()
            mins?.times(60)
        } ?: return ToolResult.failure(name, "Missing 'seconds' for the timer.")
        if (seconds <= 0) return ToolResult.failure(name, "Timer seconds must be positive.")
        val label = args.str("label")
        val intent = Intent(AlarmClock.ACTION_SET_TIMER).apply {
            putExtra(AlarmClock.EXTRA_LENGTH, seconds)
            putExtra(AlarmClock.EXTRA_SKIP_UI, true)
            label?.let { putExtra(AlarmClock.EXTRA_MESSAGE, it) }
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            context.startActivity(intent)
            ToolResult.success(name, "Timer set for $seconds seconds${label?.let { " ($it)" } ?: ""}.")
        }.getOrElse { e -> ToolResult.failure(name, "Could not set timer: ${e.message}") }
    }
}

/** toggle_flashlight — CameraManager torch. No confirmation, works locked. */
class FlashlightTool(private val context: Context) : AssistantTool {
    override val name = "toggle_flashlight"
    override val description = "Turn the phone flashlight/torch on or off. Args: on (boolean)."
    override val parametersSchema = ToolSchema.obj(
        properties = mapOf("on" to ("boolean" to "true to turn on, false to turn off")),
        required = listOf("on"),
    )

    override suspend fun execute(args: JsonObject): ToolResult {
        val on = args.bool( "on") ?: return ToolResult.failure(name, "Missing 'on' boolean for flashlight.")
        return runCatching {
            val cm = context.getSystemService(Context.CAMERA_SERVICE) as android.hardware.camera2.CameraManager
            // Camera2 exposes the torch capability; legacy CameraManager ids also work via setTorchMode.
            val cameraId = cm.cameraIdList.firstOrNull { id ->
                val chars = cm.getCameraCharacteristics(id)
                chars.get(android.hardware.camera2.CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            } ?: cm.cameraIdList.firstOrNull()
            ?: return ToolResult.failure(name, "No camera/flash found on this device.")
            cm.setTorchMode(cameraId, on)
            ToolResult.success(name, if (on) "Flashlight on." else "Flashlight off.")
        }.getOrElse { e -> ToolResult.failure(name, "Flashlight failed: ${e.message}") }
    }
}
