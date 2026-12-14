package com.assistant

import android.app.Application
import com.assistant.di.AppContainer

/** Application + manual DI root. */
class LocalAssistantApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
    }
}
