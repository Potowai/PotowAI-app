package com.assistant.potowai.ui.onboarding

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.assistant.potowai.ui.AssistantViewModel

/**
 * Device Readiness & Permissions onboarding (also the permanent Readiness tab):
 * default-assistant role, battery optimisation + HyperOS notes, runtime
 * permissions, and the two special system bindings.
 */
@Composable
fun OnboardingScreen(
    viewModel: AssistantViewModel,
    modifier: Modifier = Modifier,
    onDone: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    var refreshTick by remember { mutableStateOf(0) }

    fun refresh() { refreshTick++ }
    // Recompute checks whenever refreshTick changes (after returning from Settings).
    val checks = remember(refreshTick) {
        object {
            val battery = ReadinessChecks.isIgnoringBatteryOptimizations(context)
            val notif = ReadinessChecks.isNotificationListenerEnabled(context)
            val a11y = ReadinessChecks.isAccessibilityEnabled(context)
            val assistant = ReadinessChecks.isDefaultAssistant(context)
        }
    }

    val permLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { refresh() }

    val wakeEnabled by viewModel.settings.wakeWordEnabled.collectAsState()

    Column(
        modifier = modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Device readiness", style = MaterialTheme.typography.headlineSmall)
        Text(
            "PotowAI runs 100% offline. Grant these once; safe actions " +
                "(timer, alarm, flashlight) work even while locked, sensitive ones ask first and unlock.",
            style = MaterialTheme.typography.bodyMedium,
        )

        ReadinessRow(
            title = "Default digital assistant",
            done = checks.assistant,
            body = "Lets the power button / assist gesture open PotowAI, including from the lock screen.",
            actionLabel = "Open voice settings",
            onAction = {
                context.startActivity(Intent(Settings.ACTION_VOICE_INPUT_SETTINGS))
                refresh()
            },
        )

        ReadinessRow(
            title = "Battery: ignore optimisations",
            done = checks.battery,
            body = "Keeps the wake-word listener alive.\nHyperOS: also set Battery saver = No restrictions for this app, and allow " +
                "\"Display pop-up windows while running in the background\" + autostart.",
            actionLabel = "Allow background use",
            onAction = {
                val intent = Intent(
                    Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:${context.packageName}"),
                )
                runCatching { context.startActivity(intent) }
                    .onFailure { context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))) }
                refresh()
            },
        )

        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp)) {
                val missing = RUNTIME_PERMISSIONS.filter { !ReadinessChecks.permissionGranted(context, it.first) }
                Text(
                    "Runtime permissions (${RUNTIME_PERMISSIONS.size - missing.size}/${RUNTIME_PERMISSIONS.size} granted)",
                    style = MaterialTheme.typography.titleSmall,
                )
                RUNTIME_PERMISSIONS.forEach { (perm, label) ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            if (ReadinessChecks.permissionGranted(context, perm)) "✓ " else "○ ",
                            color = if (ReadinessChecks.permissionGranted(context, perm))
                                MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(label, style = MaterialTheme.typography.bodyMedium)
                    }
                }
                Spacer(Modifier.height(8.dp))
                Button(onClick = {
                    @Suppress("UNUSED_EXPRESSION")
                    Manifest.permission.RECORD_AUDIO
                    permLauncher.launch(RUNTIME_PERMISSIONS.map { it.first }.toTypedArray())
                }) { Text("Grant missing permissions") }
            }
        }

        ReadinessRow(
            title = "Notification access",
            done = checks.notif,
            body = "Lets the assistant read your latest notifications and reply (WhatsApp/SMS/Telegram). Stored only in memory (last 20).",
            actionLabel = "Open notification access",
            onAction = {
                val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP_MR1) {
                    Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
                } else Intent(Settings.ACTION_SETTINGS)
                context.startActivity(intent)
                refresh()
            },
        )

        ReadinessRow(
            title = "Accessibility service",
            done = checks.a11y,
            body = "Only for \"tap/type on screen\" commands (ui_automate). The assistant dumps the current screen's controls and acts on the node you confirm.",
            actionLabel = "Open accessibility settings",
            onAction = {
                context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                refresh()
            },
        )

        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Wake-word listener", style = MaterialTheme.typography.titleSmall)
                        Text(
                            "Foreground service listening for speech (Phase 1 VAD gate; true keyword spotting is Phase 2). " +
                                "Pauses during calls/camera. Needs microphone permission + battery exemption.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    Switch(
                        checked = wakeEnabled,
                        onCheckedChange = { viewModel.setWakeWordEnabled(it) },
                    )
                }
            }
        }

        OutlinedButton(onClick = { refresh() }, modifier = Modifier.fillMaxWidth()) {
            Text("Re-check status")
        }
        if (onDone != null) {
            Button(onClick = onDone, modifier = Modifier.fillMaxWidth()) { Text("Continue") }
        }
    }
}

@Composable
private fun ReadinessRow(
    title: String,
    done: Boolean,
    body: String,
    actionLabel: String,
    onAction: () -> Unit,
) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(if (done) "✓" else "○", color = MaterialTheme.colorScheme.primary,
                    style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.padding(horizontal = 4.dp))
                Text(title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                if (!done) {
                    OutlinedButton(onClick = onAction) { Text(actionLabel) }
                }
            }
            Text(body, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
