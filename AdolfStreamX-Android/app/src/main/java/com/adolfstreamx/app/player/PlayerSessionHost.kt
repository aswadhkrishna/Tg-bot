package com.adolfstreamx.app.player

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.SingleSampleMediaSource
import androidx.media3.exoplayer.text.TextOutput
import androidx.media3.exoplayer.text.TextRenderer
import androidx.media3.session.MediaSession
import com.adolfstreamx.app.data.StreamItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File

data class ExternalTrackEntry(
    val uri: Uri,
    val label: String,
    val mimeType: String,
)

@OptIn(UnstableApi::class)
class PlayerSessionHost(
    private val appContext: Context,
    private val streamCoordinator: TdlibStreamCoordinator,
    val prefsStore: PlayerPrefsStore,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var player: ExoPlayer? = null
    private var mediaSession: MediaSession? = null
    private var sleepTimerJob: Job? = null
    private var positionSaverJob: Job? = null

    private val _currentItem = MutableStateFlow<StreamItem?>(null)
    val currentItem: StateFlow<StreamItem?> = _currentItem.asStateFlow()

    private val _queue = MutableStateFlow<List<StreamItem>>(emptyList())
    val queue: StateFlow<List<StreamItem>> = _queue.asStateFlow()

    private val _isPlaying = MutableStateFlow(false)
    val isPlaying: StateFlow<Boolean> = _isPlaying.asStateFlow()

    private val _isBuffering = MutableStateFlow(false)
    val isBuffering: StateFlow<Boolean> = _isBuffering.asStateFlow()

    private val _playbackError = MutableStateFlow<ClassifiedPlaybackError?>(null)
    val playbackError: StateFlow<ClassifiedPlaybackError?> = _playbackError.asStateFlow()

    private val _tracks = MutableStateFlow(ExtractedMediaTracks(emptyList(), emptyList()))
    val tracks: StateFlow<ExtractedMediaTracks> = _tracks.asStateFlow()

    private val _externalSubtitle = MutableStateFlow<ExternalTrackEntry?>(null)
    val externalSubtitle: StateFlow<ExternalTrackEntry?> = _externalSubtitle.asStateFlow()

    private val _externalAudio = MutableStateFlow<ExternalTrackEntry?>(null)
    val externalAudio: StateFlow<ExternalTrackEntry?> = _externalAudio.asStateFlow()

    private val _subtitleDelayMs = MutableStateFlow(0L)
    val subtitleDelayMs: StateFlow<Long> = _subtitleDelayMs.asStateFlow()

    private val _backgroundAudioEnabled = MutableStateFlow(prefsStore.backgroundAudioEnabled)
    val backgroundAudioEnabled: StateFlow<Boolean> = _backgroundAudioEnabled.asStateFlow()

    private val _sleepTimerRemainingSec = MutableStateFlow<Long?>(null)
    val sleepTimerRemainingSec: StateFlow<Long?> = _sleepTimerRemainingSec.asStateFlow()

    private val _sleepAtEndOfTrack = MutableStateFlow(false)
    val sleepAtEndOfTrack: StateFlow<Boolean> = _sleepAtEndOfTrack.asStateFlow()

    private val _playbackSpeed = MutableStateFlow(1.0f)
    val playbackSpeed: StateFlow<Float> = _playbackSpeed.asStateFlow()

    private val _videoSize = MutableStateFlow(0 to 0)
    val videoSize: StateFlow<Pair<Int, Int>> = _videoSize.asStateFlow()

    private val playerListener = object : Player.Listener {
        override fun onPlaybackStateChanged(playbackState: Int) {
            _isBuffering.value = playbackState == Player.STATE_BUFFERING
            if (playbackState == Player.STATE_READY) {
                _playbackError.value = null
            } else if (playbackState == Player.STATE_ENDED) {
                _currentItem.value?.let { item ->
                    prefsStore.clearResumePosition(item.fileId)
                }
                if (_sleepAtEndOfTrack.value) {
                    _sleepAtEndOfTrack.value = false
                    player?.pause()
                } else if (hasNext()) {
                    playNext()
                }
            }
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            _isPlaying.value = isPlaying
            if (!isPlaying) {
                saveCurrentResumePosition()
            }
        }

        override fun onTracksChanged(tracks: Tracks) {
            _tracks.value = TrackSelectionSupport.extractTracks(tracks)
        }

        override fun onVideoSizeChanged(videoSize: androidx.media3.common.VideoSize) {
            _videoSize.value = videoSize.width to videoSize.height
        }

        override fun onPlayerError(error: PlaybackException) {
            _isBuffering.value = false
            _playbackError.value = PlayerErrorClassifier.classify(error)
            Log.w(TAG, "ExoPlayer error (${error.errorCodeName}): ${error.message}")
        }
    }

    fun getOrCreatePlayer(): ExoPlayer {
        player?.let { return it }

        val renderersFactory = object : DefaultRenderersFactory(appContext) {
            override fun buildTextRenderers(
                context: Context,
                output: TextOutput,
                outputLooper: Looper,
                extensionRendererMode: Int,
                out: ArrayList<Renderer>,
            ) {
                val baseRenderer = TextRenderer(output, outputLooper)
                out.add(SubtitleDelayRenderer(baseRenderer) { _subtitleDelayMs.value * 1_000L })
            }
        }.setEnableDecoderFallback(true)

        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                8_000,
                25_000,
                1_500,
                3_000,
            )
            .build()

        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
            .build()

        return ExoPlayer.Builder(appContext, renderersFactory)
            .setLoadControl(loadControl)
            .setAudioAttributes(audioAttributes, /* handleAudioFocus = */ true)
            .setHandleAudioBecomingNoisy(true)
            .build()
            .also { exo ->
                exo.addListener(playerListener)
                player = exo
                startPositionSaver()
            }
    }

    fun getOrCreateMediaSession(context: Context): MediaSession {
        mediaSession?.let { return it }
        val exo = getOrCreatePlayer()
        return MediaSession.Builder(context, exo)
            .setId("adolf_streamx_session")
            .build()
            .also { mediaSession = it }
    }

    fun playItem(item: StreamItem, queueItems: List<StreamItem> = emptyList()) {
        saveCurrentResumePosition()
        if (queueItems.isNotEmpty()) {
            _queue.value = queueItems.filter { it.isPlayableMedia }
        } else if (_queue.value.none { it.messageId == item.messageId }) {
            _queue.value = listOf(item)
        }

        val isSameFile = _currentItem.value?.fileId == item.fileId && player != null
        _currentItem.value = item
        if (isSameFile && _playbackError.value == null) {
            return
        }

        _externalSubtitle.value = null
        _externalAudio.value = null
        _subtitleDelayMs.value = 0L
        _playbackError.value = null
        _videoSize.value = item.width to item.height

        val resumePos = prefsStore.getResumePosition(item.fileId)
        prepareMediaSource(item, startPositionMs = resumePos, autoPlay = true)
    }

    fun updateItemSnapshot(updated: StreamItem) {
        if (_currentItem.value?.messageId == updated.messageId) {
            _currentItem.value = updated
        }
        _queue.value = _queue.value.map { if (it.messageId == updated.messageId) updated else it }
    }

    fun retryPlayback() {
        val item = _currentItem.value ?: return
        val pos = player?.currentPosition?.coerceAtLeast(0L) ?: prefsStore.getResumePosition(item.fileId)
        _playbackError.value = null
        prepareMediaSource(item, startPositionMs = pos, autoPlay = true)
    }

    fun setExternalSubtitle(uri: Uri?, label: String?, mimeType: String?) {
        val item = _currentItem.value ?: return
        val pos = player?.currentPosition?.coerceAtLeast(0L) ?: 0L
        val wasPlaying = player?.playWhenReady ?: true
        _externalSubtitle.value = if (uri != null) {
            ExternalTrackEntry(
                uri = uri,
                label = label ?: "External Subtitles",
                mimeType = mimeType ?: guessSubtitleMimeType(label ?: uri.toString()),
            )
        } else null
        prepareMediaSource(item, startPositionMs = pos, autoPlay = wasPlaying)
    }

    fun setExternalAudio(uri: Uri?, label: String?) {
        val item = _currentItem.value ?: return
        val pos = player?.currentPosition?.coerceAtLeast(0L) ?: 0L
        val wasPlaying = player?.playWhenReady ?: true
        _externalAudio.value = if (uri != null) {
            ExternalTrackEntry(
                uri = uri,
                label = label ?: "External Audio",
                mimeType = "audio/*",
            )
        } else null
        prepareMediaSource(item, startPositionMs = pos, autoPlay = wasPlaying)
    }

    fun adjustSubtitleDelayMs(deltaMs: Long) {
        val next = (_subtitleDelayMs.value + deltaMs).coerceIn(-10_000L, 10_000L)
        _subtitleDelayMs.value = next
        player?.let { exo ->
            // Flush current text decoder buffer cleanly so delay applies immediately.
            exo.seekTo(exo.currentPosition)
        }
    }

    fun resetSubtitleDelay() {
        _subtitleDelayMs.value = 0L
        player?.let { exo -> exo.seekTo(exo.currentPosition) }
    }

    fun selectAudioTrack(option: MediaTrackOption) {
        val exo = player ?: return
        exo.trackSelectionParameters = TrackSelectionSupport.applyTrackSelection(
            exo.trackSelectionParameters,
            exo.currentTracks,
            C.TRACK_TYPE_AUDIO,
            option,
        )
    }

    fun selectSubtitleTrack(option: MediaTrackOption?) {
        val exo = player ?: return
        exo.trackSelectionParameters = TrackSelectionSupport.applyTrackSelection(
            exo.trackSelectionParameters,
            exo.currentTracks,
            C.TRACK_TYPE_TEXT,
            option,
        )
    }

    fun setPlaybackSpeed(speed: Float) {
        _playbackSpeed.value = speed
        player?.setPlaybackSpeed(speed)
    }

    fun setBackgroundAudioEnabled(enabled: Boolean) {
        _backgroundAudioEnabled.value = enabled
        prefsStore.backgroundAudioEnabled = enabled
        if (enabled && _isPlaying.value) {
            startBackgroundServiceIfNeeded()
        } else if (!enabled) {
            stopBackgroundService()
        }
    }

    fun onPlayerScreenForegrounded() {
        // Service only needed when leaving UI with background audio active.
    }

    fun onPlayerScreenClosed(keepInBackgroundIfPlaying: Boolean) {
        saveCurrentResumePosition()
        if (keepInBackgroundIfPlaying && _backgroundAudioEnabled.value && (player?.isPlaying == true || player?.playWhenReady == true)) {
            startBackgroundServiceIfNeeded()
        } else {
            stopAndRelease()
        }
    }

    fun hasNext(): Boolean {
        val q = _queue.value
        val cur = _currentItem.value ?: return false
        val idx = q.indexOfFirst { it.messageId == cur.messageId }
        return idx >= 0 && idx < q.lastIndex
    }

    fun hasPrevious(): Boolean {
        val q = _queue.value
        val cur = _currentItem.value ?: return false
        val idx = q.indexOfFirst { it.messageId == cur.messageId }
        return idx > 0
    }

    fun playNext() {
        val q = _queue.value
        val cur = _currentItem.value ?: return
        val idx = q.indexOfFirst { it.messageId == cur.messageId }
        if (idx >= 0 && idx < q.lastIndex) {
            playItem(q[idx + 1], q)
        }
    }

    fun playPrevious() {
        val q = _queue.value
        val cur = _currentItem.value ?: return
        val idx = q.indexOfFirst { it.messageId == cur.messageId }
        if (idx > 0) {
            playItem(q[idx - 1], q)
        }
    }

    fun startSleepTimerMinutes(minutes: Int) {
        sleepTimerJob?.cancel()
        _sleepAtEndOfTrack.value = false
        if (minutes <= 0) {
            _sleepTimerRemainingSec.value = null
            return
        }
        val totalSec = minutes * 60L
        _sleepTimerRemainingSec.value = totalSec
        sleepTimerJob = scope.launch {
            var remaining = totalSec
            while (remaining > 0L && isActive) {
                delay(1_000L)
                remaining -= 1L
                _sleepTimerRemainingSec.value = remaining
            }
            if (isActive) {
                _sleepTimerRemainingSec.value = null
                player?.pause()
            }
        }
    }

    fun setSleepAtEndOfTrack(enabled: Boolean) {
        sleepTimerJob?.cancel()
        _sleepTimerRemainingSec.value = null
        _sleepAtEndOfTrack.value = enabled
    }

    fun cancelSleepTimer() {
        sleepTimerJob?.cancel()
        _sleepTimerRemainingSec.value = null
        _sleepAtEndOfTrack.value = false
    }

    fun stopAndRelease() {
        saveCurrentResumePosition()
        cancelSleepTimer()
        positionSaverJob?.cancel()
        positionSaverJob = null
        stopBackgroundService()
        mediaSession?.release()
        mediaSession = null
        player?.let { exo ->
            exo.removeListener(playerListener)
            exo.release()
        }
        player = null
        _isPlaying.value = false
        _isBuffering.value = false
        _currentItem.value = null
    }

    private fun prepareMediaSource(item: StreamItem, startPositionMs: Long, autoPlay: Boolean) {
        val exo = getOrCreatePlayer()
        val local = item.localPath?.let { File(it) }
        val uri = if (item.isCompleted && local != null && local.exists()) {
            Uri.fromFile(local)
        } else {
            TdlibDataSource.buildUri(item.fileId, item.sizeBytes)
        }

        val tdlibFactory = TdlibDataSource.Factory(streamCoordinator)
        val upstreamFactory = DefaultDataSource.Factory(appContext, tdlibFactory)
        val mediaSourceFactory = DefaultMediaSourceFactory(appContext).setDataSourceFactory(upstreamFactory)

        val mediaBuilder = MediaItem.Builder()
            .setUri(uri)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(item.title)
                    .setSubtitle(item.fileName)
                    .build()
            )
        if (item.mimeType.startsWith("video/") || item.mimeType.startsWith("audio/")) {
            mediaBuilder.setMimeType(item.mimeType)
        }

        val sources = mutableListOf<MediaSource>(
            mediaSourceFactory.createMediaSource(mediaBuilder.build())
        )

        _externalSubtitle.value?.let { extSub ->
            val subConfig = MediaItem.SubtitleConfiguration.Builder(extSub.uri)
                .setMimeType(extSub.mimeType)
                .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
                .setLabel(extSub.label)
                .build()
            val subSource = SingleSampleMediaSource.Factory(DefaultDataSource.Factory(appContext))
                .createMediaSource(subConfig, C.TIME_UNSET)
            sources.add(subSource)
        }

        _externalAudio.value?.let { extAudio ->
            val audioFactory = DefaultMediaSourceFactory(appContext)
                .setDataSourceFactory(DefaultDataSource.Factory(appContext))
            sources.add(audioFactory.createMediaSource(MediaItem.fromUri(extAudio.uri)))
        }

        val finalSource = if (sources.size == 1) {
            sources.first()
        } else {
            MergingMediaSource(*sources.toTypedArray())
        }

        exo.setMediaSource(finalSource, startPositionMs.coerceAtLeast(0L))
        exo.setPlaybackSpeed(_playbackSpeed.value)
        exo.playWhenReady = autoPlay
        exo.prepare()
    }

    private fun startPositionSaver() {
        positionSaverJob?.cancel()
        positionSaverJob = scope.launch {
            while (isActive) {
                delay(3_000L)
                if (_isPlaying.value) {
                    saveCurrentResumePosition()
                }
            }
        }
    }

    fun saveCurrentResumePosition() {
        val exo = player ?: return
        val item = _currentItem.value ?: return
        prefsStore.saveResumePosition(
            fileId = item.fileId,
            positionMs = exo.currentPosition,
            durationMs = exo.duration,
        )
    }

    private fun startBackgroundServiceIfNeeded() {
        try {
            appContext.startService(Intent(appContext, PlayerPlaybackService::class.java))
        } catch (e: Exception) {
            Log.w(TAG, "Could not start PlayerPlaybackService: ${e.message}")
        }
    }

    private fun stopBackgroundService() {
        try {
            appContext.stopService(Intent(appContext, PlayerPlaybackService::class.java))
        } catch (_: Exception) {
        }
    }

    fun shutdown() {
        stopAndRelease()
        scope.cancel()
    }

    companion object {
        private const val TAG = "PlayerSessionHost"
    }
}
