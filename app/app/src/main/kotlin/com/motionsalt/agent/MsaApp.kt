package com.motionsalt.agent

import android.app.Application
import com.motionsalt.agent.data.AppPrefs
import com.motionsalt.agent.data.PatKeystoreStorage

class MsaApp : Application() {
    lateinit var prefs: AppPrefs
        private set
    lateinit var patStorage: PatKeystoreStorage
        private set

    override fun onCreate() {
        super.onCreate()
        instance = this
        prefs = AppPrefs(this)
        patStorage = PatKeystoreStorage(this)
    }

    companion object {
        lateinit var instance: MsaApp
            private set
    }
}
