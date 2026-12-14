package com.assistant.potowai

import android.app.Application
import com.assistant.potowai.di.AppContainer

/** Application + manual DI root. */
class PotowAIApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
    }
}
