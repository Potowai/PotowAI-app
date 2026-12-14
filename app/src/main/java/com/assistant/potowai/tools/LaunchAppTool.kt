package com.assistant.potowai.tools

import android.content.Context
import android.content.Intent
import com.assistant.potowai.agent.str
import com.assistant.potowai.agent.AssistantTool
import com.assistant.potowai.agent.ToolResult
import com.assistant.potowai.agent.ToolSchema
import kotlinx.serialization.json.JsonObject

private data class InstalledApp(val label: String, val packageName: String)

/** launch_app — fuzzy-match launcher apps via PackageManager, then launch. */
class LaunchAppTool(private val context: Context) : AssistantTool {
    override val name = "launch_app"
    override val description = "Open an installed app by name. Args: app_name (e.g. WhatsApp, Camera)."
    override val parametersSchema = ToolSchema.obj(
        properties = mapOf("app_name" to ("string" to "Name of the app to open")),
        required = listOf("app_name"),
    )

    override suspend fun execute(args: JsonObject): ToolResult {
        val query = args.str( "app_name")
            ?: return ToolResult.failure(name, "Missing 'app_name'.")
        val apps = queryLauncherApps()
        if (apps.isEmpty()) return ToolResult.failure(name, "No launcher apps found on this device.")
        val matches = FuzzyMatch.best(query, apps, { it.label }, limit = 3)
        val best = matches.firstOrNull()
            ?: return ToolResult.failure(
                name,
                "No app matching '$query'. Closest: ${apps.take(5).joinToString { it.label }}.",
            )
        val intent = context.packageManager.getLaunchIntentForPackage(best.packageName)
            ?: return ToolResult.failure(name, "'${best.label}' has no launch intent.")
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching {
            context.startActivity(intent)
            ToolResult.success(name, "Opening ${best.label}.")
        }.getOrElse { e -> ToolResult.failure(name, "Could not open ${best.label}: ${e.message}") }
    }

    private fun queryLauncherApps(): List<InstalledApp> {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val resolved = context.packageManager.queryIntentActivities(intent, 0)
        return resolved.mapNotNull { ri ->
            val label = ri.loadLabel(context.packageManager)?.toString()?.takeIf { it.isNotBlank() }
                ?: return@mapNotNull null
            InstalledApp(label = label, packageName = ri.activityInfo.packageName)
        }.distinctBy { it.packageName }
    }
}
