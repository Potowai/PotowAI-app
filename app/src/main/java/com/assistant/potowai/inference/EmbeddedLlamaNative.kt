package com.assistant.potowai.inference

/**
 * JNI entry point to the embedded llama.cpp engine (`libpotowai_llama.so`,
 * source in app/src/main/cpp/jni_bridge.cpp, built for arm64-v8a).
 *
 * This is what makes the app itself the AI server: no Termux, no external
 * llama-server needed when a model is installed from the Models tab.
 * If the native library is absent (e.g. JVM unit tests, non-arm64 builds),
 * [loadLibrary] simply fails and the provider reports unavailable, letting
 * the tiered router fall back to the HTTP localhost provider.
 */
object EmbeddedLlamaNative {

    @Volatile private var loadTried = false
    @Volatile private var loadOk = false

    /** Exact dlopen failure (UnsatisfiedLinkError message), null when loaded. */
    @Volatile var loadError: String? = null
        private set

    fun isLibraryLoaded(): Boolean {
        if (!loadTried) {
            synchronized(this) {
                if (!loadTried) {
                    loadOk = try { System.loadLibrary("potowai_llama"); Result.success(Unit) } catch (t: Throwable) { Result.failure(t) }
                        .onFailure { loadError = "${it.javaClass.simpleName}: ${it.message}" }
                        .isSuccess
                    loadTried = true
                }
            }
        }
        return loadOk
    }

    @JvmStatic
    external fun nativeChat(
        modelPath: String,
        messagesJson: String,
        toolsJson: String,
        maxTokens: Int,
        temperature: Float,
    ): String
}
