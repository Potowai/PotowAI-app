package com.assistant.potowai.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.assistant.potowai.data.RoutingMode
import com.assistant.potowai.ui.AssistantViewModel

/**
 * Inference endpoints & engine choices. Phase 1 defaults:
 * fast + complex LLM both on http://127.0.0.1:8080/v1 (one llama-server),
 * STT http://127.0.0.1:8081/inference — or split ports for two servers,
 * e.g. fast 8080 (1.7B) and complex 8082 (4B).
 */
@Composable
fun SettingsScreen(viewModel: AssistantViewModel, modifier: Modifier = Modifier) {
    val s = viewModel.settings
    val fastUrl by s.fastBaseUrl.collectAsState()
    val fastModel by s.fastModel.collectAsState()
    val complexUrl by s.complexBaseUrl.collectAsState()
    val complexModel by s.complexModel.collectAsState()
    val sttEndpoint by s.sttEndpoint.collectAsState()
    val sttEngine by s.sttEngine.collectAsState()
    val ttsRate by s.ttsRate.collectAsState()
    val tierRouting by s.tierRoutingEnabled.collectAsState()
    val routingMode by s.routingMode.collectAsState()
    val cloudProxyUrl by s.cloudProxyUrl.collectAsState()
    val cloudDeviceToken by s.cloudDeviceToken.collectAsState()

    var fastUrlDraft by remember(fastUrl) { mutableStateOf(fastUrl) }
    var fastModelDraft by remember(fastModel) { mutableStateOf(fastModel) }
    var complexUrlDraft by remember(complexUrl) { mutableStateOf(complexUrl) }
    var complexModelDraft by remember(complexModel) { mutableStateOf(complexModel) }
    var sttDraft by remember(sttEndpoint) { mutableStateOf(sttEndpoint) }
    var cloudUrlDraft by remember(cloudProxyUrl) { mutableStateOf(cloudProxyUrl) }
    var cloudTokenDraft by remember(cloudDeviceToken) { mutableStateOf(cloudDeviceToken) }

    Column(
        modifier = modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Settings", style = MaterialTheme.typography.headlineSmall)
        Text(
            "Primary engine: embedded llama.cpp inside PotowAI (Models tab — download a model there, nothing else to install). " +
                "The loopback endpoints below are only a fallback if you also run llama-server yourself. Changes apply immediately.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Cloud proxy & routing mode", style = MaterialTheme.typography.titleSmall)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        onClick = { s.setRoutingMode(RoutingMode.AUTO_HYBRID) },
                        enabled = routingMode != RoutingMode.AUTO_HYBRID,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                        modifier = Modifier.weight(1f),
                    ) { Text("Auto", maxLines = 1) }
                    OutlinedButton(
                        onClick = { s.setRoutingMode(RoutingMode.LOCAL_ONLY) },
                        enabled = routingMode != RoutingMode.LOCAL_ONLY,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                        modifier = Modifier.weight(1f),
                    ) { Text("Local", maxLines = 1) }
                    OutlinedButton(
                        onClick = { s.setRoutingMode(RoutingMode.CLOUD_ONLY) },
                        enabled = routingMode != RoutingMode.CLOUD_ONLY,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                        modifier = Modifier.weight(1f),
                    ) { Text("Cloud", maxLines = 1) }
                }
                Text(
                    "Selected: ${routingMode.name.lowercase().replace('_', ' ')}. " +
                        "Auto tries cloud proxy when online with local fallback; " +
                        "Local runs on-device only; Cloud uses proxy only.",
                    style = MaterialTheme.typography.bodySmall,
                )
                UrlField("Cloud proxy URL (HTTPS)", cloudUrlDraft, { cloudUrlDraft = it })
                OutlinedTextField(
                    value = cloudTokenDraft,
                    onValueChange = { cloudTokenDraft = it },
                    label = { Text("Device token (optional)") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth(),
                )
                Button(onClick = {
                    s.setCloudProxyUrl(cloudUrlDraft.trim())
                    s.setCloudDeviceToken(cloudTokenDraft.trim())
                }) { Text("Save cloud settings") }
                Text(
                    "No provider API key is stored in the app — only your HTTPS proxy URL and optional device Bearer token.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }

        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Local LLM — fast tier (commands & tools)", style = MaterialTheme.typography.titleSmall)
                UrlField("Fast base URL", fastUrlDraft, { fastUrlDraft = it })
                UrlField("Fast model name", fastModelDraft, { fastModelDraft = it })
                Text("Local LLM — complex tier (long/multi-step)", style = MaterialTheme.typography.titleSmall)
                UrlField("Complex base URL", complexUrlDraft, { complexUrlDraft = it })
                UrlField("Complex model name", complexModelDraft, { complexModelDraft = it })
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Two-tier routing", Modifier.weight(1f))
                    Switch(checked = tierRouting, onCheckedChange = { s.setTierRoutingEnabled(it) })
                }
                Text(
                    "On: short commands -> fast model, long/summary/multi-step -> complex model. " +
                        "Off: everything uses the fast model.",
                    style = MaterialTheme.typography.bodySmall,
                )
                Button(onClick = {
                    s.setFastBaseUrl(fastUrlDraft.trim())
                    s.setFastModel(fastModelDraft.trim())
                    s.setComplexBaseUrl(complexUrlDraft.trim())
                    s.setComplexModel(complexModelDraft.trim())
                }) { Text("Save LLM endpoints") }
                OutlinedButton(onClick = { viewModel.checkLlmHealth() }) { Text("Test LLM connection") }
            }
        }

        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Speech-to-text", style = MaterialTheme.typography.titleSmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = { s.setSttEngine("android") },
                        enabled = sttEngine != "android",
                    ) { Text(if (sttEngine == "android") "Android (selected)" else "Android recognizer") }
                    OutlinedButton(
                        onClick = { s.setSttEngine("http") },
                        enabled = sttEngine != "http",
                    ) { Text(if (sttEngine == "http") "Whisper server (selected)" else "Whisper server") }
                }
                UrlField("Whisper endpoint", sttDraft, { sttDraft = it })
                Button(onClick = { s.setSttEndpoint(sttDraft.trim()) }) { Text("Save STT endpoint") }
                Text(
                    "The other engine is always tried as a fallback if the selected one fails.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }

        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Text-to-speech rate: ${"%.2f".format(ttsRate)}x", style = MaterialTheme.typography.titleSmall)
                Slider(
                    value = ttsRate,
                    onValueChange = { s.setTtsRate(it) },
                    valueRange = 0.7f..1.5f,
                )
                Text(
                    "Uses the installed offline Android TTS voice. Say \"stop\" (barge-in button) to interrupt.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }

        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Server quick reference", style = MaterialTheme.typography.titleSmall)
                Text(
                    "llama-server --jinja --temp 0.1 --port 8080 -m model.gguf\n" +
                        "whisper-server (port 8081) for HTTP STT\n\n" +
                        "Second tier: run another llama-server on 8082 with the 4B model and point the complex URL there.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}

@Composable
private fun UrlField(label: String, value: String, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )
}
