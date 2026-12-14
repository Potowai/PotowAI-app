package com.assistant.potowai.system

import android.content.Intent
import android.service.voice.VoiceInteractionService
import android.service.voice.VoiceInteractionSession
import android.service.voice.VoiceInteractionSessionService

/**
 * Default Digital Assistant entry point (Settings > Default assistant apps).
 * Declared in xml/voice_interaction_service.xml with supportsAssist +
 * supportsLaunchVoiceAssistFromKeyguard so wake/keyguard invocation opens
 * [AssistantActivity] (show-when-locked) instead of a system sheet.
 */
class AssistantVoiceService : VoiceInteractionService() {
    override fun onReady() {
        super.onReady()
        // Nothing to preload in Phase 1 (HTTP LLM). Phase 2 would warm the
        // embedded llama.cpp context / sherpa-onnx models here.
    }

    override fun onLaunchVoiceAssistFromKeyguard() {
        super.onLaunchVoiceAssistFromKeyguard()
        // Invoked from the lock screen: open the show-when-locked overlay.
        // Safe actions run locked; sensitive tools dismiss the keyguard
        // via the confirmation gate before executing.
        val intent = Intent(this, AssistantActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
            putExtra(AssistantActivity.EXTRA_OPENED_BY_ASSISTANT, true)
        }
        runCatching { startActivity(intent) }
    }
}

/**
 * Session factory. [AssistantSession.onShow] launches the overlay activity;
 * the heavy lifting (STT/LLM/TTS/tools) lives there + in the ViewModel, so
 * the voice-interaction session itself stays a thin trigger.
 */
class AssistantSessionService : VoiceInteractionSessionService() {
    override fun onNewSession(args: android.os.Bundle?): VoiceInteractionSession =
        AssistantSession(this)
}

class AssistantSession(context: android.content.Context) : VoiceInteractionSession(context) {

    override fun onShow(args: android.os.Bundle?, showFlags: Int) {
        super.onShow(args, showFlags)
        launchOverlay()
    }

    override fun onHandleAssist(state: android.service.voice.VoiceInteractionSession.AssistState) {
        super.onHandleAssist(state)
        launchOverlay()
    }

    private fun launchOverlay() {
        val intent = Intent(context, AssistantActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
            putExtra(AssistantActivity.EXTRA_OPENED_BY_ASSISTANT, true)
        }
        runCatching { context.startActivity(intent) }
        // End the system session shell; our activity is the UI now.
        runCatching { finish() }
    }
}
