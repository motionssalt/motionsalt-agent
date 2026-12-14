package com.motionsalt.agent

import android.app.Application
import com.motionsalt.agent.data.ApiKeysKeystoreStorage
import com.motionsalt.agent.data.AppPrefs
import com.motionsalt.agent.data.LocalCacheStore
import com.motionsalt.agent.data.PatKeystoreStorage
import com.motionsalt.agent.data.TransferManager
import java.io.File

class MsaApp : Application() {
    lateinit var prefs: AppPrefs
        private set
    lateinit var patStorage: PatKeystoreStorage
        private set
    lateinit var apiKeysStorage: ApiKeysKeystoreStorage
        private set
    lateinit var cacheStore: LocalCacheStore
        private set
    lateinit var transferManager: TransferManager
        private set

    override fun onCreate() {
        super.onCreate()
        instance = this
        prefs = AppPrefs(this)
        patStorage = PatKeystoreStorage(this)
        apiKeysStorage = ApiKeysKeystoreStorage(this)
        cacheStore = LocalCacheStore(File(filesDir, "msa_cache"))
        transferManager = TransferManager(File(cacheDir, "msa_transfers"))
    }

    companion object {
        lateinit var instance: MsaApp
            private set
    }
}
