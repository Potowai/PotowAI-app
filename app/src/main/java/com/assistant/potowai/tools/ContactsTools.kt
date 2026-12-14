package com.assistant.potowai.tools

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.ContactsContract
import androidx.core.content.ContextCompat
import com.assistant.potowai.agent.str
import com.assistant.potowai.agent.AssistantTool
import com.assistant.potowai.agent.ToolResult
import com.assistant.potowai.agent.ToolSchema
import kotlinx.serialization.json.JsonObject

data class ContactHit(val displayName: String, val number: String, val score: Double)

/**
 * Shared contact lookup: fuzzy name match over phone numbers.
 * Returns an error ToolResult-style message when READ_CONTACTS is missing —
 * callers (sms/call tools) surface it verbatim to the LLM.
 */
object ContactResolver {

    fun hasPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) ==
            PackageManager.PERMISSION_GRANTED

    fun search(context: Context, query: String, limit: Int = 3): List<ContactHit> {
        if (!hasPermission(context)) return emptyList()
        val all = mutableListOf<ContactHit>()
        val projection = arrayOf(
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
            ContactsContract.CommonDataKinds.Phone.NUMBER,
        )
        context.contentResolver.query(
            ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            projection, null, null,
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME + " ASC",
        )?.use { cursor ->
            val nameIdx = cursor.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
            val numIdx = cursor.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Phone.NUMBER)
            while (cursor.moveToNext()) {
                val name = cursor.getString(nameIdx) ?: continue
                val number = cursor.getString(numIdx) ?: continue
                all += ContactHit(name, number, 0.0)
            }
        }
        return FuzzyMatch.best(query, all, { it.displayName }, limit = limit)
            .map { hit ->
                hit.copy(score = FuzzyMatch.score(query, hit.displayName))
            }
            .sortedByDescending { it.score }
    }

    /** First hit comfortably above threshold, or null. */
    fun first(context: Context, query: String): ContactHit? =
        search(context, query, limit = 1).firstOrNull { it.score >= 0.55 }
}

/** search_contacts — fuzzy name lookup. No confirmation. */
class SearchContactsTool(private val context: Context) : AssistantTool {
    override val name = "search_contacts"
    override val description = "Find contacts by name and return their phone numbers. Args: query (name words)."
    override val parametersSchema = ToolSchema.obj(
        properties = mapOf("query" to ("string" to "Contact name to search for")),
        required = listOf("query"),
    )

    override suspend fun execute(args: JsonObject): ToolResult {
        val query = args.str( "query")
            ?: return ToolResult.failure(name, "Missing 'query' name to search.")
        if (!ContactResolver.hasPermission(context)) {
            return ToolResult.failure(name, "Contacts permission is not granted. Ask the user to enable it in Readiness.")
        }
        val hits = ContactResolver.search(context, query)
        if (hits.isEmpty()) return ToolResult.success(name, "No contact matching '$query'.")
        val text = hits.joinToString("; ") { "${it.displayName}: ${it.number}" }
        return ToolResult.success(name, text)
    }
}
