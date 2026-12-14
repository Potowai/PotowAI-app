package com.assistant.potowai.agent

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject

data class PendingConfirmation(
    val toolName: String,
    val argsSummary: String,
    val args: JsonObject,
)

/**
 * Safety Confirmation Gate.
 *
 * Sensitive tools suspend here until the user approves (overlay button or
 * voice "yes") or denies; unanswered requests time out to DENY after
 * [timeoutMs]. If the device is locked and the tool needs an unlocked
 * keyguard, [requestDismissKeyguard] is invoked first (the overlay activity
 * wires this to `KeyguardManager.requestDismissKeyguard`).
 */
class ConfirmationGate(
    private val isKeyguardLocked: () -> Boolean = { false },
    private val timeoutMs: Long = 30_000,
) {
    private val _pending = MutableStateFlow<PendingConfirmation?>(null)
    val pending: StateFlow<PendingConfirmation?> = _pending.asStateFlow()

    /** Set by AssistantActivity; invoked before prompting when locked. */
    @Volatile var requestDismissKeyguard: (() -> Unit)? = null

    private var deferred: CompletableDeferred<Boolean>? = null

    /** Returns true only on explicit approval within the timeout. */
    suspend fun confirm(toolName: String, args: JsonObject, requiresUnlock: Boolean): Boolean {
        if (requiresUnlock && isKeyguardLocked()) {
            requestDismissKeyguard?.invoke()
        }
        val d = CompletableDeferred<Boolean>()
        deferred = d
        _pending.value = PendingConfirmation(toolName, args.summary(), args)
        val approved = withTimeoutOrNull(timeoutMs) { d.await() } ?: false
        _pending.value = null
        if (deferred === d) deferred = null
        return approved
    }

    fun approve() {
        deferred?.takeIf { it.isActive }?.complete(true)
    }

    fun deny() {
        deferred?.takeIf { it.isActive }?.complete(false)
    }

    val hasPending: Boolean get() = _pending.value != null
}
