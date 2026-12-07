package com.adolfstreamx.app

import android.app.Application
import com.adolfstreamx.app.data.CredentialsStore
import com.adolfstreamx.app.data.NetworkMonitor
import com.adolfstreamx.app.tdlib.TdlibManager

class AdolfStreamXApp : Application() {

    lateinit var credentialsStore: CredentialsStore
        private set

    lateinit var networkMonitor: NetworkMonitor
        private set

    lateinit var tdlibManager: TdlibManager
        private set

    override fun onCreate() {
        super.onCreate()
        credentialsStore = CredentialsStore(this)
        networkMonitor = NetworkMonitor(this)
        tdlibManager = TdlibManager(this, credentialsStore)
    }

    override fun onTerminate() {
        tdlibManager.shutdown()
        super.onTerminate()
    }
}
