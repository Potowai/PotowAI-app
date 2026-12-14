package com.assistant.system

import android.app.KeyguardManager
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.assistant.LocalAssistantApp
import com.assistant.ui.AssistantViewModel
import com.assistant.ui.overlay.AssistantScreen
import com.assistant.ui.theme.LocalAssistantTheme

/**
 * Lock-screen overlay assistant.
 *
 * Manifest + window flags: showWhenLocked + turnScreenOn (API 27+ attrs and
 * code flags for API 26). Safe actions run while locked; the confirmation
 * gate dismisses the keyguard (via [KeyguardManager.requestDismissKeyguard])
 * only before sensitive tools, wired below into the shared gate singleton —
 * so dismissal also works when the turn started from MainActivity.
 *
 * Launched by: default-assistant session, ACTION_ASSIST / VOICE_COMMAND,
 * wake-word service, and the in-app voice button flows.
 */
class AssistantActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        @Suppress("DEPRECATION")
        window.addFlags(
            WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON or
                WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        }

        val app = application as LocalAssistantApp
        app.container.confirmationGate.requestDismissKeyguard = { dismissKeyguardIfLocked() }

        // Optional: wake-word / assistant invocation should listen promptly.
        // The user taps the mic (or barge-in) — auto-starting the recognizer
        // from onCreate races startup and is unreliable, so we only surface UI.

        setContent {
            LocalAssistantTheme {
                val vm: AssistantViewModel = viewModel(factory = AssistantViewModel.factory(app))
                Box(
                    Modifier
                        .fillMaxSize()
                        .background(MaterialTheme.colorScheme.background.copy(alpha = 0.35f))
                        .padding(12.dp),
                ) {
                    AssistantScreen(
                        viewModel = vm,
                        onClose = { finish() },
                        headline = "LocalAssistant",
                    )
                }
            }
        }
    }

    override fun onDestroy() {
        // Leave the gate's dismiss callback pointing at a dead activity would
        // be wrong; clear it (MainActivity doesn't set one — gate checks
        // isKeyguardLocked and simply skips dismissal when callback absent).
        val app = application as? LocalAssistantApp
        if (app?.container?.confirmationGate?.requestDismissKeyguard != null) {
            // Only clear if it still references this activity's lambda: we
            // cannot compare lambdas reliably, and a fresh AssistantActivity
            // re-sets it — safest is to clear on destroy.
            app.container.confirmationGate.requestDismissKeyguard = null
        }
        super.onDestroy()
    }

    private fun dismissKeyguardIfLocked() {
        val km = getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager ?: return
        if (!km.isKeyguardLocked) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            km.requestDismissKeyguard(this, object : KeyguardManager.KeyguardDismissCallback() {
                override fun onDismissSucceeded() {
                    super.onDismissSucceeded()
                }

                override fun onDismissError() {
                    super.onDismissError()
                    // Locked stays locked: the confirmation card remains
                    // visible (show-when-locked) and the user can unlock
                    // manually; the gate times out to DENY if they don't.
                }
            })
        }
    }

    companion object {
        const val EXTRA_OPENED_BY_WAKE_WORD = "opened_by_wake_word"
        const val EXTRA_OPENED_BY_ASSISTANT = "opened_by_assistant"
    }
}
