package com.adolfstreamx.app.player

import android.content.Intent
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.adolfstreamx.app.AdolfStreamXApp

@OptIn(UnstableApi::class)
class PlayerPlaybackService : MediaSessionService() {

    private var session: MediaSession? = null

    override fun onCreate() {
        super.onCreate()
        val app = application as? AdolfStreamXApp
        if (app != null) {
            session = app.playerSessionHost.getOrCreateMediaSession(this)
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? {
        return session ?: (application as? AdolfStreamXApp)?.playerSessionHost?.getOrCreateMediaSession(this)
            ?.also { session = it }
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        val player = session?.player
        if (player == null || !player.playWhenReady || player.mediaItemCount == 0) {
            stopSelf()
        }
    }

    override fun onDestroy() {
        // Session & ExoPlayer lifecycle are owned by PlayerSessionHost.
        session = null
        super.onDestroy()
    }
}
