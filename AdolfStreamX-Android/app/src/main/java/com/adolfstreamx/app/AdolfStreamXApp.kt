package com.adolfstreamx.app

import android.app.Application
import com.adolfstreamx.app.data.CredentialsStore
import com.adolfstreamx.app.data.NetworkMonitor
import com.adolfstreamx.app.download.DownloadController
import com.adolfstreamx.app.download.DownloadForegroundService
import com.adolfstreamx.app.download.DownloadRecoveryWorker
import com.adolfstreamx.app.download.DownloadStatus
import com.adolfstreamx.app.download.JsonFileDownloadStore
import com.adolfstreamx.app.player.PlayerPrefsStore
import com.adolfstreamx.app.player.PlayerSessionHost
import com.adolfstreamx.app.player.TdlibStreamCoordinator
import com.adolfstreamx.app.tdlib.TdlibManager
import java.io.File

class AdolfStreamXApp : Application() {

    lateinit var credentialsStore: CredentialsStore
        private set

    lateinit var networkMonitor: NetworkMonitor
        private set

    lateinit var tdlibManager: TdlibManager
        private set

    lateinit var streamCoordinator: TdlibStreamCoordinator
        private set

    lateinit var downloadController: DownloadController
        private set

    lateinit var playerSessionHost: PlayerSessionHost
        private set

    override fun onCreate() {
        super.onCreate()
        credentialsStore = CredentialsStore(this)
        networkMonitor = NetworkMonitor(this)
        tdlibManager = TdlibManager(this, credentialsStore, networkMonitor)
        streamCoordinator = TdlibStreamCoordinator(tdlibManager)

        val downloadStore = JsonFileDownloadStore(File(filesDir, "download_tasks.json"))
        downloadController = DownloadController(
            backend = tdlibManager,
            store = downloadStore,
            onActiveDownloadsChanged = { hasActive ->
                if (hasActive) {
                    DownloadForegroundService.start(this)
                    DownloadRecoveryWorker.schedule(this)
                } else {
                    val hasWaiting = downloadController.downloads.value.any {
                        it.status == DownloadStatus.WAITING_FOR_NETWORK
                    }
                    if (hasWaiting) {
                        DownloadRecoveryWorker.schedule(this)
                    } else {
                        DownloadRecoveryWorker.cancel(this)
                    }
                }
            },
        )
        tdlibManager.attachDownloadController(downloadController)

        playerSessionHost = PlayerSessionHost(
            appContext = this,
            streamCoordinator = streamCoordinator,
            prefsStore = PlayerPrefsStore(this),
        )
    }

    override fun onTerminate() {
        playerSessionHost.shutdown()
        streamCoordinator.shutdown()
        downloadController.shutdown()
        tdlibManager.shutdown()
        networkMonitor.shutdown()
        super.onTerminate()
    }
}
