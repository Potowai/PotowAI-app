package com.assistant

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.viewmodel.compose.viewModel
import com.assistant.ui.AssistantViewModel
import com.assistant.ui.onboarding.OnboardingScreen
import com.assistant.ui.overlay.AssistantScreen
import com.assistant.ui.settings.SettingsScreen
import com.assistant.ui.theme.LocalAssistantTheme

private enum class MainTab(val label: String) {
    ASSISTANT("Assistant"),
    READINESS("Readiness"),
    SETTINGS("Settings"),
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val app = application as LocalAssistantApp
        setContent {
            LocalAssistantTheme {
                val vm: AssistantViewModel = viewModel(factory = AssistantViewModel.factory(app))
                var tab by remember { mutableStateOf(MainTab.ASSISTANT) }
                Scaffold(
                    bottomBar = {
                        NavigationBar {
                            MainTab.entries.forEach { t ->
                                NavigationBarItem(
                                    selected = tab == t,
                                    onClick = { tab = t },
                                    icon = {
                                        Icon(
                                            when (t) {
                                                MainTab.ASSISTANT -> Icons.Filled.Home
                                                MainTab.READINESS -> Icons.Filled.CheckCircle
                                                MainTab.SETTINGS -> Icons.Filled.Settings
                                            },
                                            contentDescription = t.label,
                                        )
                                    },
                                    label = { Text(t.label) },
                                )
                            }
                        }
                    },
                ) { padding ->
                    when (tab) {
                        MainTab.ASSISTANT -> AssistantScreen(vm, modifier = Modifier.padding(padding))
                        MainTab.READINESS -> OnboardingScreen(
                            vm,
                            modifier = Modifier.padding(padding),
                            onDone = { tab = MainTab.ASSISTANT },
                        )
                        MainTab.SETTINGS -> SettingsScreen(vm, modifier = Modifier.padding(padding))
                    }
                }
            }
        }
    }
}
