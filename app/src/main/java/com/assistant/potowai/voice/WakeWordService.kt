package com.assistant.potowai.voice

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.telephony.PhoneStateListener
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import androidx.core.app.NotificationCompat
import com.assistant.potowai.PotowAIApp
import com.assistant.potowai.MainActivity
import com.assistant.potowai.R
import com.assistant.potowai.system.AssistantActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * Always-on foreground listener (microphone type).
 *
 * Pauses capture while a phone call is active/ringing and when audio focus
 * is lost (camera, other voice apps), resumes afterwards. Holds a partial
 * wake lock only while running — on HyperOS the user must also allow
 * "No restrictions" battery + background pop-ups (see onboarding screen).
 *
 * On [WakeEvent.SpeechDetected] it opens [AssistantActivity], which is
 * show-when-locked + turn-screen-on, so the full voice turn works locked.
 */
class WakeWordService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var listenJob: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var pausedForCall = false
    private var pausedForFocus = false
    private var focusRequest: AudioFocusRequest? = null
    private var telephonyCallback: TelephonyCallback? = null
    private var phoneListener: PhoneStateListener? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val app = application as? PotowAIApp
        if (app?.container?.settings?.wakeWordEnabled?.value != true && intent?.action != ACTION_START) {
            stopSelf()
            return START_NOT_STICKY
        }
        startForegroundWithNotification()
        acquireWakeLock()
        registerCallPause()
        requestBriefFocus()
        startListeningIfNeeded()
        return START_STICKY
    }

    override fun onDestroy() {
        stopListening()
        unregisterCallPause()
        abandonFocus()
        wakeLock?.takeIf { it.isHeld }?.release()
        scope.cancel()
        super.onDestroy()
    }

    private fun startListeningIfNeeded() {
        if (listenJob?.isActive == true || pausedForCall || pausedForFocus) return
        val app = application as? PotowAIApp ?: return
        val detector = app.container.wakeWordDetector
        val recorder = AudioRecorder()
        listenJob = scope.launch {
            runCatching {
                detector.detect(recorder.streamFrames()).collectLatest { event ->
                    if (event is WakeEvent.SpeechDetected) {
                        openAssistant()
                    }
                }
            }
        }
    }

    private fun startListeningIfNeededAfterResume() {
        if (!pausedForCall && !pausedForFocus) startListeningIfNeeded()
    }

    private fun stopListening() {
        listenJob?.cancel()
        listenJob = null
    }

    private fun openAssistant() {
        val intent = Intent(this, AssistantActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
            putExtra(AssistantActivity.EXTRA_OPENED_BY_WAKE_WORD, true)
        }
        runCatching { startActivity(intent) }
    }

    // ---- call-state pause -------------------------------------------------

    private fun registerCallPause() {
        if (telephonyCallback != null || phoneListener != null) return
        val tm = getSystemService(TELEPHONY_SERVICE) as? TelephonyManager ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val cb = object : TelephonyCallback(), TelephonyCallback.CallStateListener {
                override fun onCallStateChanged(state: Int) = onTelephonyState(state)
            }
            telephonyCallback = cb
            runCatching { tm.registerTelephonyCallback(mainExecutor, cb) }
        } else {
            @Suppress("DEPRECATION")
            val l = object : PhoneStateListener() {
                @Deprecated("Deprecated in API 31")
                override fun onCallStateChanged(state: Int, phoneNumber: String?) = onTelephonyState(state)
            }
            phoneListener = l
            @Suppress("DEPRECATION")
            runCatching { tm.listen(l, PhoneStateListener.LISTEN_CALL_STATE) }
        }
    }

    private fun unregisterCallPause() {
        val tm = getSystemService(TELEPHONY_SERVICE) as? TelephonyManager ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            telephonyCallback?.let { runCatching { tm.unregisterTelephonyCallback(it) } }
        }
        telephonyCallback = null
        phoneListener?.let {
            @Suppress("DEPRECATION")
            runCatching { tm.listen(it, PhoneStateListener.LISTEN_NONE) }
        }
        phoneListener = null
    }

    private fun onTelephonyState(state: Int) {
        val busy = state == TelephonyManager.CALL_STATE_RINGING ||
            state == TelephonyManager.CALL_STATE_OFFHOOK
        if (busy && !pausedForCall) {
            pausedForCall = true
            stopListening()
        } else if (!busy && pausedForCall) {
            pausedForCall = false
            startListeningIfNeededAfterResume()
        }
    }

    // ---- audio focus pause (camera / other voice apps claim the mic) ------

    private fun requestBriefFocus() {
        val am = getSystemService(AUDIO_SERVICE) as? AudioManager ?: return
        val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setOnAudioFocusChangeListener { change ->
                when (change) {
                    AudioManager.AUDIOFOCUS_LOSS, AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                        if (!pausedForFocus) { pausedForFocus = true; stopListening() }
                    }
                    AudioManager.AUDIOFOCUS_GAIN -> {
                        if (pausedForFocus) { pausedForFocus = false; startListeningIfNeededAfterResume() }
                    }
                }
            }
            .build()
        focusRequest = req
        runCatching { am.requestAudioFocus(req) }
    }

    private fun abandonFocus() {
        val am = getSystemService(AUDIO_SERVICE) as? AudioManager ?: return
        focusRequest?.let { runCatching { am.abandonAudioFocusRequest(it) } }
        focusRequest = null
    }

    // ---- foreground notification + wake lock ------------------------------

    private fun startForegroundWithNotification() {
        val nm = getSystemService(NotificationManager::class.java)
        val channelId = "wake_word"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm?.createNotificationChannel(
                NotificationChannel(channelId, "Wake-word listening", NotificationManager.IMPORTANCE_LOW)
            )
        }
        val openIntent = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notification: Notification = NotificationCompat.Builder(this, channelId)
            .setContentTitle("PotowAI is listening")
            .setContentText("Offline voice listener running. Tap to open settings.")
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID, notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        val pm = getSystemService(POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "PotowAI:WakeWord").apply {
            setReferenceCounted(false)
            acquire(60 * 60 * 1000L) // 1h, renewed by onStartCommand on restart
        }
    }

    companion object {
        const val ACTION_START = "com.assistant.potowai.wake.START"
        const val ACTION_STOP = "com.assistant.potowai.wake.STOP"
        private const val NOTIFICATION_ID = 1001
    }
}
