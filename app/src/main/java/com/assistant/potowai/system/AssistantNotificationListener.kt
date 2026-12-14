package com.assistant.potowai.system

import android.app.Notification
import android.app.RemoteInput
import android.content.Intent
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.ConcurrentLinkedDeque

data class CachedNotification(
    val key: String,
    val packageName: String,
    val appLabel: String,
    val title: String,
    val text: String,
    val timestampMs: Long,
    /** Index of the RemoteInput action in the status bar notification, -1 if none. */
    val replyActionIndex: Int,
) {
    fun summary(): String = buildString {
        append(appLabel)
        if (title.isNotBlank()) append(": ").append(title)
        if (text.isNotBlank()) append(" — ").append(text)
    }
}

/**
 * NotificationListenerService with an in-memory ring buffer of the last
 * [MAX_CACHED] notifications, plus the StatusBarNotifications needed to
 * send replies via their RemoteInput actions (WhatsApp/SMS/Telegram...).
 *
 * Access from tools is via the process-wide [instance] singleton. If the
 * user has not granted notification access, [instance] stays null and the
 * notification tools report that clearly.
 */
class AssistantNotificationListener : NotificationListenerService() {

    override fun onListenerConnected() {
        instance = this
        // Prime the buffer with currently active notifications.
        runCatching {
            activeNotifications?.sortedByDescending { it.postTime }
                ?.take(MAX_CACHED)
                ?.forEach { cache(it) }
        }
    }

    override fun onListenerDisconnected() {
        if (instance === this) instance = null
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        sbn?.let { cache(it) }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        sbn?.key?.let { key ->
            synchronized(lock) {
                ring.removeAll { it.key == key }
                sbnByKey.remove(key)
                publish()
            }
        }
    }

    private fun cache(sbn: StatusBarNotification) {
        val extras = sbn.notification.extras
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()
            ?: extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString().orEmpty()
        val appLabel = runCatching {
            packageManager.getApplicationLabel(
                packageManager.getApplicationInfo(sbn.packageName, 0)
            ).toString()
        }.getOrDefault(sbn.packageName)
        val replyIdx = replyActionIndex(sbn.notification)
        val entry = CachedNotification(
            key = sbn.key,
            packageName = sbn.packageName,
            appLabel = appLabel,
            title = title,
            text = text,
            timestampMs = sbn.postTime,
            replyActionIndex = replyIdx,
        )
        synchronized(lock) {
            ring.removeAll { it.key == sbn.key }
            ring.addFirst(entry)
            while (ring.size > MAX_CACHED) ring.removeLast()
            sbnByKey[sbn.key] = sbn
            publish()
        }
    }

    /** Send [replyText] through the cached notification's RemoteInput action. */
    fun replyTo(key: String, replyText: String): Boolean {
        val sbn = synchronized(lock) { sbnByKey[key] } ?: return false
        val notification = sbn.notification
        val action = notification.actions?.firstOrNull { a ->
            a.remoteInputs?.any { it.resultKey != null } == true
        } ?: return false
        val remoteInput = action.remoteInputs.first { it.resultKey != null }
        val intent = Intent()
        val results = Bundle().apply { putCharSequence(remoteInput.resultKey, replyText) }
        RemoteInput.addResultsToIntent(arrayOf(remoteInput), intent, results)
        return runCatching {
            action.actionIntent.send(this, 0, intent)
            true
        }.getOrDefault(false)
    }

    private fun replyActionIndex(notification: Notification): Int =
        notification.actions?.indexOfFirst { a ->
            a.remoteInputs?.any { it.resultKey != null } == true
        } ?: -1

    private fun publish() {
        _notifications.value = ring.toList()
    }

    companion object {
        private const val MAX_CACHED = 20

        @Volatile var instance: AssistantNotificationListener? = null
            private set

        private val lock = Any()
        private val ring = ConcurrentLinkedDeque<CachedNotification>()
        private val sbnByKey = mutableMapOf<String, StatusBarNotification>()
        private val _notifications = MutableStateFlow<List<CachedNotification>>(emptyList())

        val notifications: StateFlow<List<CachedNotification>> = _notifications.asStateFlow()

        fun snapshot(): List<CachedNotification> = _notifications.value

        /** Most recent notification whose app/title/text fuzzy-matches [query], or newest overall. */
        fun findMatching(query: String): CachedNotification? {
            val all = snapshot()
            if (all.isEmpty()) return null
            val q = query.lowercase()
            if (q.isBlank()) return all.firstOrNull()
            return all.firstOrNull {
                it.appLabel.lowercase().contains(q) ||
                    it.packageName.lowercase().contains(q) ||
                    it.title.lowercase().contains(q) ||
                    it.text.lowercase().contains(q)
            } ?: all.firstOrNull()
        }
    }
}
