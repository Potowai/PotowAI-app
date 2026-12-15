package com.assistant.potowai.ui.models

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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.assistant.potowai.inference.DownloadStatus
import com.assistant.potowai.inference.ModelCatalog
import com.assistant.potowai.inference.ModelEntry
import com.assistant.potowai.ui.AssistantViewModel
import kotlinx.coroutines.launch

/**
 * In-app AI installation: download the GGUF models straight into the app's
 * own storage. Once installed, the embedded llama.cpp engine runs them
 * inside PotowAI — no Termux, no external llama-server.
 */
@Composable
fun ModelsScreen(viewModel: AssistantViewModel, modifier: Modifier = Modifier) {
    val store = viewModel.modelStore
    val states by store.states.collectAsState()
    val engineStatus by viewModel.engineStatus.collectAsState()
    val testResults by viewModel.engineTestResults.collectAsState()
    var verifyMessage by remember { mutableStateOf<String?>(null) }

    Column(
        modifier = modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("AI models on this phone", style = MaterialTheme.typography.headlineSmall)
        Text(
            "Everything runs inside PotowAI (embedded llama.cpp engine). " +
                "Download a model once, here — no other app/server needed. " +
                "If nothing is installed, PotowAI falls back to a local llama-server on 127.0.0.1 if one is running (Settings).",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Embedded engine", style = MaterialTheme.typography.titleSmall)
                Text(engineStatus, style = MaterialTheme.typography.bodySmall)
                Text(
                    "If a chat gets no answer: tap 'Test engine' on an installed model below — " +
                        "it runs the engine directly (no server) and shows the exact error or reply here.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        val usedGb = store.installedBytes() / 1_000_000_000.0
        Text(
            "Installed on device: ${"%.2f".format(usedGb)} GB",
            style = MaterialTheme.typography.labelLarge,
        )

        ModelCatalog.all.forEach { entry ->
            ModelCard(
                entry = entry,
                installed = store.isInstalled(entry),
                downloading = states[entry.id]?.status == DownloadStatus.DOWNLOADING,
                progress = states[entry.id]?.progress ?: 0f,
                failed = states[entry.id]?.status == DownloadStatus.FAILED,
                error = states[entry.id]?.error,
                onDownload = { viewModel.downloadModel(entry) },
                onTestEngine = { viewModel.testEmbeddedEngine(entry) },
                testResult = testResults[entry.id],
                onCancel = { viewModel.cancelModelDownload(entry) },
                onDelete = { viewModel.deleteModel(entry); verifyMessage = null },
                onVerify = { vmScope ->
                    verifyMessage = "Verifying ${entry.fileName}… (reading the whole file)"
                    vmScope.launch {
                        val ok = store.verifyInstalled(entry)
                        verifyMessage = if (ok) {
                            "✓ ${entry.displayName}: file integrity OK (SHA-256 match)"
                        } else {
                            "✗ ${entry.displayName}: integrity FAILED — delete and re-download"
                        }
                    }
                },
            )
        }

        verifyMessage?.let { msg ->
            Card(Modifier.fillMaxWidth()) {
                Text(msg, modifier = Modifier.padding(12.dp), style = MaterialTheme.typography.bodySmall)
            }
        }

        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("How it works", style = MaterialTheme.typography.titleSmall)
                Text(
                    "• Fast tier = short commands & tool calls. Complex tier = long / multi-step questions.\n" +
                        "• Files download from Hugging Face, are SHA-256-verified, then stored inside PotowAI.\n" +
                        "• Both tiers together ≈ 3.8 GB on disk, ≈ 6 GB RAM — comfortable on 16 GB.\n" +
                        "• You only need internet for the one-time download; afterwards it's 100% offline.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}

@Composable
private fun ModelCard(
    entry: ModelEntry,
    installed: Boolean,
    downloading: Boolean,
    progress: Float,
    failed: Boolean,
    error: String?,
    onDownload: () -> Unit,
    onTestEngine: () -> Unit,
    testResult: String?,
    onCancel: () -> Unit,
    onDelete: () -> Unit,
    onVerify: (kotlinx.coroutines.CoroutineScope) -> Unit,
) {
    val scope = rememberCoroutineScope()
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(entry.displayName, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                Text(
                    if (installed) "INSTALLED" else if (downloading) "DOWNLOADING" else "NOT INSTALLED",
                    style = MaterialTheme.typography.labelMedium,
                    color = if (installed) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(entry.description, style = MaterialTheme.typography.bodySmall)
            Text(
                "${entry.fileName} · ${"%.2f".format(entry.sizeBytes / 1e9)} GB · ${entry.sourceLabel}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (downloading) {
                LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
                Text("Downloading… ${(progress * 100).toInt()}%", style = MaterialTheme.typography.bodySmall)
            }
            if (failed && error != null) {
                Text(error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
            if (downloading) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = onCancel) { Text("Cancel") }
                }
            } else if (installed) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Filled.CheckCircle, contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary)
                    Button(onClick = onTestEngine) { Text("Test engine") }
                    OutlinedButton(onClick = { onVerify(scope) }) { Text("Verify file") }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = onDelete) {
                        Icon(Icons.Filled.Delete, contentDescription = "Delete model")
                        Spacer(Modifier.padding(horizontal = 2.dp))
                        Text("Delete")
                    }
                }
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = onDownload) {
                        Icon(Icons.Filled.Download, contentDescription = null)
                        Spacer(Modifier.padding(horizontal = 2.dp))
                        Text(if (failed) "Retry download" else "Download in PotowAI")
                    }
                }
            }
            testResult?.let { result ->
                Text(result, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}
