package com.assistant.potowai.tools

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CalendarContract
import androidx.core.content.ContextCompat
import com.assistant.potowai.agent.str
import com.assistant.potowai.agent.int
import com.assistant.potowai.agent.long
import com.assistant.potowai.agent.AssistantTool
import com.assistant.potowai.agent.ToolResult
import com.assistant.potowai.agent.ToolSchema
import kotlinx.serialization.json.JsonObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

/**
 * calendar_manage — mode "read" (upcoming events, no confirmation) or
 * mode "create" (insert event, CONFIRMATION required).
 * Times: ISO local `yyyy-MM-ddTHH:mm` or epoch millis in `start_ms`.
 * Defaults: next 24h for reads; now+1h..+2h for creates with no times given.
 */
class CalendarTool(private val context: Context) : AssistantTool {
    override val name = "calendar_manage"
    override val description = "Read upcoming calendar events (mode=read) or create an event (mode=create). Create needs confirmation."
    override val parametersSchema = ToolSchema.obj(
        properties = mapOf(
            "mode" to ("string" to "'read' or 'create'"),
            "title" to ("string" to "Event title (create)"),
            "description" to ("string" to "Optional event notes"),
            "start" to ("string" to "Start ISO yyyy-MM-ddTHH:mm or epoch millis as start_ms"),
            "duration_minutes" to ("integer" to "Event length in minutes, default 60"),
        ),
        required = listOf("mode"),
    )
    override val requiresConfirmation: (JsonObject) -> Boolean = { args ->
        args.str( "mode")?.lowercase() == "create"
    }
    override val requiresUnlocked: (JsonObject) -> Boolean = { args ->
        args.str( "mode")?.lowercase() == "create"
    }

    override suspend fun execute(args: JsonObject): ToolResult {
        val mode = args.str( "mode")?.lowercase()
            ?: return ToolResult.failure(name, "Missing 'mode' (read|create).")
        return when (mode) {
            "read" -> readEvents()
            "create" -> createEvent(args)
            else -> ToolResult.failure(name, "Unknown mode '$mode'. Use read or create.")
        }
    }

    private fun readEvents(): ToolResult {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALENDAR) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return ToolResult.failure(name, "READ_CALENDAR permission is not granted. Enable it in Readiness.")
        }
        val now = System.currentTimeMillis()
        val until = now + 24 * 60 * 60 * 1000L
        val projection = arrayOf(
            CalendarContract.Instances.EVENT_ID,
            CalendarContract.Instances.TITLE,
            CalendarContract.Instances.BEGIN,
            CalendarContract.Instances.END,
        )
        // Instances.CONTENT_URI expects the [begin, end] window as path segments.
        val uri = CalendarContract.Instances.CONTENT_URI.buildUpon()
            .appendPath(now.toString())
            .appendPath(until.toString())
            .build()
        val events = mutableListOf<String>()
        runCatching {
            context.contentResolver.query(
                uri, projection, null, null,
                "${CalendarContract.Instances.BEGIN} ASC",
            )?.use { c ->
                val fmt = SimpleDateFormat("EEE HH:mm", Locale.getDefault())
                while (c.moveToNext() && events.size < 8) {
                    val title = c.getString(1) ?: "(no title)"
                    val begin = c.getLong(2)
                    events += "$title at ${fmt.format(begin)}"
                }
            }
        }
        return if (events.isEmpty()) ToolResult.success(name, "No events in the next 24 hours.")
        else ToolResult.success(name, "Upcoming: ${events.joinToString("; ")}.")
    }

    private fun createEvent(args: JsonObject): ToolResult {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_CALENDAR) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return ToolResult.failure(name, "WRITE_CALENDAR permission is not granted. Enable it in Readiness.")
        }
        val title = args.str( "title")
            ?: return ToolResult.failure(name, "Missing 'title' for the new event.")
        val startMs = parseStart(args) ?: (System.currentTimeMillis() + 60 * 60 * 1000L)
        val durationMin = args.int( "duration_minutes") ?: 60
        val endMs = startMs + durationMin.coerceAtLeast(1) * 60_000L
        val calendarId = primaryCalendarId()
            ?: return ToolResult.failure(name, "No writable calendar found on this device.")

        val values = ContentValues().apply {
            put(CalendarContract.Events.DTSTART, startMs)
            put(CalendarContract.Events.DTEND, endMs)
            put(CalendarContract.Events.TITLE, title)
            put(CalendarContract.Events.EVENT_TIMEZONE, TimeZone.getDefault().id)
            put(CalendarContract.Events.CALENDAR_ID, calendarId)
            args.str( "description")?.let { put(CalendarContract.Events.DESCRIPTION, it) }
            put(CalendarContract.Events.HAS_ALARM, 1)
        }
        return runCatching {
            val uri = context.contentResolver.insert(CalendarContract.Events.CONTENT_URI, values)
            if (uri == null) ToolResult.failure(name, "Calendar insert returned no event.")
            else {
                val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())
                ToolResult.success(name, "Event '$title' created for ${fmt.format(startMs)}.")
            }
        }.getOrElse { e -> ToolResult.failure(name, "Could not create event: ${e.message}") }
    }

    private fun primaryCalendarId(): Long? {
        val projection = arrayOf(
            CalendarContract.Calendars._ID,
            "cal_access_level",
            CalendarContract.Calendars.VISIBLE,
        )
        var fallback: Long? = null
        context.contentResolver.query(
            CalendarContract.Calendars.CONTENT_URI, projection,
            "${CalendarContract.Calendars.VISIBLE} = 1", null, null,
        )?.use { c ->
            while (c.moveToNext()) {
                val id = c.getLong(0)
                val access = c.getInt(1)
                if (access >= CalendarContract.Calendars.CAL_ACCESS_CONTRIBUTOR) return id
                if (fallback == null) fallback = id
            }
        }
        return fallback
    }

    private fun parseStart(args: JsonObject): Long? {
        args.long( "start_ms")?.let { return it }
        val text = args.str( "start") ?: return null
        text.toLongOrNull()?.let { return it }
        val patterns = listOf("yyyy-MM-dd'T'HH:mm", "yyyy-MM-dd HH:mm", "yyyy-MM-dd'T'HH:mm:ss")
        for (p in patterns) {
            val parsed = runCatching { SimpleDateFormat(p, Locale.US).parse(text) }.getOrNull()
            if (parsed != null) return parsed.time
        }
        return null
    }
}
