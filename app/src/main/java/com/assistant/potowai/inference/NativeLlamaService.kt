package com.assistant.potowai.inference

import android.app.Service
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Message
import android.os.Messenger
import android.os.Process

/**
 * Native llama.cpp runs ONLY in this service's :llama process.
 * A native abort/segfault kills this process, never the UI process.
 */
class NativeLlamaService : Service() {
    private lateinit var thread: HandlerThread
    private lateinit var messenger: Messenger

    override fun onCreate() {
        super.onCreate()
        thread = HandlerThread("potowai-llama").apply { start() }
        val handler = object : Handler(thread.looper) {
            override fun handleMessage(msg: Message) {
                if (msg.what != MSG_CHAT) return
                val data = msg.data
                val reply = Message.obtain(null, MSG_RESULT)
                val out = Bundle()
                try {
                    if (!EmbeddedLlamaNative.isLibraryLoaded()) {
                        out.putString(KEY_ERROR, "Embedded engine failed to load: ${EmbeddedLlamaNative.loadError ?: "unknown"}")
                    } else {
                        val raw = EmbeddedLlamaNative.nativeChat(
                            data.getString(KEY_MODEL).orEmpty(),
                            data.getString(KEY_MESSAGES).orEmpty(),
                            data.getString(KEY_TOOLS).orEmpty(),
                            data.getInt(KEY_MAX_TOKENS, 256),
                            data.getFloat(KEY_TEMPERATURE, 0.1f),
                        )
                        out.putString(KEY_RAW, raw)
                    }
                } catch (t: Throwable) {
                    out.putString(KEY_ERROR, "Embedded inference crashed in isolated process: ${t.javaClass.simpleName}: ${t.message}")
                }
                reply.data = out
                runCatching { msg.replyTo?.send(reply) }
            }
        }
        messenger = Messenger(handler)
    }

    override fun onBind(intent: Intent?): IBinder = messenger.binder

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_KILL) {
            stopSelf()
            Process.killProcess(Process.myPid())
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        if (::thread.isInitialized) thread.quitSafely()
        super.onDestroy()
    }

    companion object {
        const val ACTION_KILL = "com.assistant.potowai.KILL_LLAMA"
        const val MSG_CHAT = 1
        const val MSG_RESULT = 2
        const val KEY_MODEL = "model"
        const val KEY_MESSAGES = "messages"
        const val KEY_TOOLS = "tools"
        const val KEY_MAX_TOKENS = "maxTokens"
        const val KEY_TEMPERATURE = "temperature"
        const val KEY_RAW = "raw"
        const val KEY_ERROR = "error"
    }
}
