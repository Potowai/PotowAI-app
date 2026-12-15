package com.assistant.potowai.ui.overlay

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Send
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.assistant.potowai.ui.AssistantViewModel
import com.assistant.potowai.ui.ChatLine
import com.assistant.potowai.ui.LineKind
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

/**
 * Shared assistant UI: used embedded in MainActivity and full-screen in the
 * lock-screen overlay activity. Includes the confirmation card (tap or
 * voice yes/no), barge-in stop, and typed-text fallback for testing without
 * a microphone/server.
 */
@Composable
fun AssistantScreen(
    viewModel: AssistantViewModel,
    modifier: Modifier = Modifier,
    onClose: (() -> Unit)? = null,
    headline: String = "PotowAI — offline",
) {
    val state by viewModel.state.collectAsState()
    var draft by remember { mutableStateOf("") }
    val listState = rememberLazyListState()

    // Elapsed timer while the (embedded) model generates — first answers
    // on-device include model load time and can take tens of seconds.
    var thinkingSeconds by remember { mutableStateOf(0) }
    LaunchedEffect(state.isThinking) {
        if (state.isThinking) {
            thinkingSeconds = 0
            while (isActive) {
                delay(1000)
                thinkingSeconds++
            }
        }
    }

    LaunchedEffect(state.lines.size) {
        if (state.lines.isNotEmpty()) {
            listState.animateScrollToItem(state.lines.lastIndex)
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .clip(RoundedCornerShape(24.dp))
            .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.97f))
            .padding(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(headline, style = MaterialTheme.typography.titleMedium)
                Text(state.status, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (state.isThinking) {
                    Text("Generating on-device… ${thinkingSeconds}s (first answer includes model load)",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary)
                }
            }
            if (state.llmReachable != null) {
                Text(
                    if (state.llmReachable == true) "LLM ●" else "LLM ○",
                    style = MaterialTheme.typography.labelMedium,
                    color = if (state.llmReachable == true) Color(0xFF16A34A) else Color(0xFFDC2626),
                )
                Spacer(Modifier.width(8.dp))
            }
            if (onClose != null) {
                IconButton(onClick = onClose) {
                    Icon(Icons.Filled.Close, contentDescription = "Close assistant")
                }
            }
        }

        LazyColumn(
            state = listState,
            modifier = Modifier.weight(1f).fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            items(state.lines) { line ->
                ChatBubble(line)
            }
        }

        state.pendingConfirmation?.let { pending ->
            Spacer(Modifier.height(10.dp))
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(12.dp)) {
                    Text(
                        "Confirm: ${pending.toolName}",
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Text(pending.argsSummary, style = MaterialTheme.typography.bodySmall)
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { viewModel.approveConfirmation() }) { Text("Yes, do it") }
                        OutlinedButton(onClick = { viewModel.denyConfirmation() }) { Text("No") }
                        OutlinedButton(onClick = { viewModel.voiceConfirm() }) {
                            Icon(Icons.Filled.Mic, contentDescription = "Voice confirm")
                            Spacer(Modifier.width(4.dp))
                            Text("Say yes")
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            FilledIconButton(
                onClick = {
                    if (state.isSpeaking || state.isThinking) viewModel.stopSpeaking()
                    viewModel.startVoiceTurn()
                },
                modifier = Modifier.padding(end = 8.dp),
            ) {
                Icon(
                    if (state.isSpeaking) Icons.Filled.Stop else Icons.Filled.Mic,
                    contentDescription = if (state.isSpeaking) "Stop speaking and listen" else "Voice turn",
                )
            }
            OutlinedTextField(
                value = draft,
                onValueChange = { draft = it },
                label = { Text("Type a command (testing)") },
                modifier = Modifier.weight(1f),
                singleLine = true,
            )
            Spacer(Modifier.width(8.dp))
            FilledIconButton(
                onClick = {
                    val text = draft.trim()
                    if (text.isNotEmpty()) {
                        draft = ""
                        viewModel.sendText(text)
                    }
                },
            ) {
                Icon(Icons.Filled.Send, contentDescription = "Send")
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { viewModel.checkLlmHealth() }) { Text("Test LLM") }
            OutlinedButton(onClick = { viewModel.stopSpeaking() }) { Text("Stop voice") }
            OutlinedButton(onClick = { viewModel.clearConversation() }) { Text("Clear") }
        }
        if (state.isListening) {
            Text("Listening…", color = MaterialTheme.colorScheme.primary,
                style = MaterialTheme.typography.labelLarge)
        }
    }
}

@Composable
private fun ChatBubble(line: ChatLine) {
    val (bg, fg, alignEnd) = when (line.kind) {
        LineKind.USER -> Triple(
            MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.onPrimary, true,
        )
        LineKind.ASSISTANT -> Triple(
            MaterialTheme.colorScheme.secondaryContainer, MaterialTheme.colorScheme.onSecondaryContainer, false,
        )
        LineKind.TOOL -> Triple(
            MaterialTheme.colorScheme.tertiaryContainer, MaterialTheme.colorScheme.onTertiaryContainer, false,
        )
        LineKind.ERROR -> Triple(
            MaterialTheme.colorScheme.errorContainer, MaterialTheme.colorScheme.onErrorContainer, false,
        )
        LineKind.SYSTEM -> Triple(
            MaterialTheme.colorScheme.surfaceVariant, MaterialTheme.colorScheme.onSurfaceVariant, false,
        )
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (alignEnd) Arrangement.End else Arrangement.Start,
    ) {
        Card(
            colors = CardDefaults.cardColors(containerColor = bg, contentColor = fg),
            shape = RoundedCornerShape(
                topStart = 16.dp, topEnd = 16.dp,
                bottomStart = if (alignEnd) 16.dp else 4.dp,
                bottomEnd = if (alignEnd) 4.dp else 16.dp,
            ),
        ) {
            Text(line.text, modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                style = MaterialTheme.typography.bodyMedium)
        }
    }
}
