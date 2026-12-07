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
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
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
import org.videolan.libvlc.util.VLCVideoLayout
import java.io.File
import java.io.FileOutputStream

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
    private val loopbackServer = TdlibLoopbackHttpServer(streamCoordinator)

    private var player: ExoPlayer? = null
    private var mediaSession: MediaSession? = null
    private var libVlcController: LibVlcController? = null
    private var sleepTimerJob: Job? = null
    private var positionSaverJob: Job? = null
    private var positionTickerJob: Job? = null

    private var fallbackAttemptedForCurrentItem = false
    private var libVlcWasUsingHardware = true
    private var libVlcSoftwareRetried = false
    private var lastRequestedStartPositionMs = 0L

    private val _activeEngine = MutableStateFlow(
        if (prefsStore.decoderPreference == DecoderPreference.SOFTWARE) PlaybackEngine.LIBVLC else PlaybackEngine.MEDIA3
    )
    val activeEngine: StateFlow<PlaybackEngine> = _activeEngine.asStateFlow()

    private val _decoderPreference = MutableStateFlow(prefsStore.decoderPreference)
    val decoderPreference: StateFlow<DecoderPreference> = _decoderPreference.asStateFlow()

    private val _fallbackReason = MutableStateFlow<String?>(null)
    val fallbackReason: StateFlow<String?> = _fallbackReason.asStateFlow()

    private val _currentItem = MutableStateFlow<StreamItem?>(null)
    val currentItem: StateFlow<StreamItem?> = _currentItem.asStateFlow()

    private val _queue = MutableStateFlow<List<StreamItem>>(emptyList())
    val queue: StateFlow<List<StreamItem>> = _queue.asStateFlow()

    private val _isPlaying = MutableStateFlow(false)
    val isPlaying: StateFlow<Boolean> = _isPlaying.asStateFlow()

    private val _isBuffering = MutableStateFlow(false)
    val isBuffering: StateFlow<Boolean> = _isBuffering.asStateFlow()

    private val _currentPositionMs = MutableStateFlow(0L)
    val currentPositionMs: StateFlow<Long> = _currentPositionMs.asStateFlow()

    private val _durationMs = MutableStateFlow(0L)
    val durationMs: StateFlow<Long> = _durationMs.asStateFlow()

    private val _bufferedPositionMs = MutableStateFlow(0L)
    val bufferedPositionMs: StateFlow<Long> = _bufferedPositionMs.asStateFlow()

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

    private val _audioDelayMs = MutableStateFlow(0L)
    val audioDelayMs: StateFlow<Long> = _audioDelayMs.asStateFlow()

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
            if (_activeEngine.value != PlaybackEngine.MEDIA3) return
            _isBuffering.value = playbackState == Player.STATE_BUFFERING
            if (playbackState == Player.STATE_READY) {
                _playbackError.value = null
                syncMedia3Timing()
            } else if (playbackState == Player.STATE_ENDED) {
                handleTrackEnded()
            }
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (_activeEngine.value != PlaybackEngine.MEDIA3) return
            _isPlaying.value = isPlaying
            if (!isPlaying) {
                saveCurrentResumePosition()
            }
        }

        override fun onTracksChanged(tracks: Tracks) {
            if (_activeEngine.value != PlaybackEngine.MEDIA3) return
            _tracks.value = TrackSelectionSupport.extractTracks(tracks)
        }

        override fun onVideoSizeChanged(videoSize: androidx.media3.common.VideoSize) {
            if (_activeEngine.value != PlaybackEngine.MEDIA3) return
            _videoSize.value = videoSize.width to videoSize.height
        }

        override fun onPlayerError(error: PlaybackException) {
            if (_activeEngine.value != PlaybackEngine.MEDIA3) return
            _isBuffering.value = false
            val classified = PlayerErrorClassifier.classify(error)
            Log.w(TAG, "Media3 error (${error.errorCodeName}): ${error.message}")

            val decision = EngineFallbackPolicy.decideOnMedia3Failure(
                classified = classified,
                decoderPreference = _decoderPreference.value,
                alreadyAttemptedLibVlcFallback = fallbackAttemptedForCurrentItem,
            )

            if (decision.shouldFallbackToLibVlc) {
                val item = _currentItem.value
                if (item != null) {
                    fallbackAttemptedForCurrentItem = true
                    val resumeAt = (player?.currentPosition?.takeIf { it > 0L } ?: lastRequestedStartPositionMs)
                        .coerceAtLeast(0L)
                    val autoPlay = player?.playWhenReady ?: true
                    stopMedia3Only()
                    _activeEngine.value = PlaybackEngine.LIBVLC
                    _fallbackReason.value = decision.reason
                    _playbackError.value = null
                    Log.i(TAG, "Falling back to LibVLC (hw=${decision.useHardwareDecoderInLibVlc}) reason=${decision.reason}")
                    prepareLibVlcSource(
                        item = item,
                        startPositionMs = resumeAt,
                        autoPlay = autoPlay,
                        useHardwareDecoder = decision.useHardwareDecoderInLibVlc,
                    )
                    return
                }
            }

            _playbackError.value = classified
        }
    }

    private val libVlcCallbacks = object : LibVlcController.Callbacks {
        override fun onPlayingChanged(isPlaying: Boolean) {
            if (_activeEngine.value != PlaybackEngine.LIBVLC) return
            _isPlaying.value = isPlaying
            if (isPlaying) {
                _playbackError.value = null
            } else {
                saveCurrentResumePosition()
            }
        }

        override fun onBufferingChanged(isBuffering: Boolean) {
            if (_activeEngine.value != PlaybackEngine.LIBVLC) return
            _isBuffering.value = isBuffering
        }

        override fun onTimeAndDurationChanged(positionMs: Long, durationMs: Long, bufferedPositionMs: Long) {
            if (_activeEngine.value != PlaybackEngine.LIBVLC) return
            _currentPositionMs.value = positionMs
            _durationMs.value = durationMs
            _bufferedPositionMs.value = bufferedPositionMs
        }

        override fun onTracksChanged(tracks: ExtractedMediaTracks) {
            if (_activeEngine.value != PlaybackEngine.LIBVLC) return
            _tracks.value = tracks
        }

        override fun onVideoSizeChanged(width: Int, height: Int) {
            if (_activeEngine.value != PlaybackEngine.LIBVLC) return
            _videoSize.value = width to height
        }

        override fun onEndReached() {
            if (_activeEngine.value != PlaybackEngine.LIBVLC) return
            handleTrackEnded()
        }

        override fun onError(message: String) {
            if (_activeEngine.value != PlaybackEngine.LIBVLC) return
            _isBuffering.value = false
            val item = _currentItem.value
            if (item != null && EngineFallbackPolicy.shouldRetryLibVlcWithSoftware(
                    decoderPreference = _decoderPreference.value,
                    wasUsingHardwareInLibVlc = libVlcWasUsingHardware,
                    alreadyRetriedLibVlcSoftware = libVlcSoftwareRetried,
                )
            ) {
                libVlcSoftwareRetried = true
                val resumeAt = currentPositionMs().coerceAtLeast(lastRequestedStartPositionMs)
                _fallbackReason.value = "LibVLC HW failed — switched to LibVLC SW decoder"
                prepareLibVlcSource(
                    item = item,
                    startPositionMs = resumeAt,
                    autoPlay = true,
                    useHardwareDecoder = false,
                )
                return
            }

            _playbackError.value = ClassifiedPlaybackError(
                title = "Playback Error",
                message = message,
                isCodecUnsupported = true,
                isNetworkOrStream = false,
                errorCodeName = "LIBVLC_ERROR",
            )
        }
    }

    fun getOrCreatePlayer(): ExoPlayer {
        player?.let { return it }

        val renderersFactory = object : DefaultRenderersFactory(appContext) {
            override fun buildAudioSink(
                context: Context,
                enableFloatOutput: Boolean,
                enableAudioOutputPlaybackParams: Boolean,
            ): AudioSink {
                return DefaultAudioSink.Builder(context)
                    .setEnableFloatOutput(enableFloatOutput)
                    .setEnableAudioOutputPlaybackParameters(enableAudioOutputPlaybackParams)
                    .setAudioProcessors(arrayOf(AudioDelayAudioProcessor { _audioDelayMs.value }))
                    .build()
            }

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
                startTimers()
            }
    }

    private fun getOrCreateLibVlc(): LibVlcController {
        libVlcController?.let { return it }
        return LibVlcController(appContext, libVlcCallbacks).also {
            libVlcController = it
            startTimers()
        }
    }

    fun attachLibVlcView(layout: VLCVideoLayout) {
        getOrCreateLibVlc().attachVideoLayout(layout)
    }

    fun detachLibVlcView(layout: VLCVideoLayout) {
        libVlcController?.detachVideoLayout(layout)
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

        val isSameFile = _currentItem.value?.fileId == item.fileId &&
            (player != null || libVlcController != null)
        _currentItem.value = item
        if (isSameFile && _playbackError.value == null) {
            return
        }

        _externalSubtitle.value = null
        _externalAudio.value = null
        _subtitleDelayMs.value = 0L
        _audioDelayMs.value = 0L
        _playbackError.value = null
        _fallbackReason.value = null
        _tracks.value = ExtractedMediaTracks(emptyList(), emptyList())
        _videoSize.value = item.width to item.height
        fallbackAttemptedForCurrentItem = false
        libVlcSoftwareRetried = false

        val resumePos = prefsStore.getResumePosition(item.fileId)
        _currentPositionMs.value = resumePos
        _durationMs.value = if (item.durationSec > 0) item.durationSec * 1000L else 0L
        _bufferedPositionMs.value = resumePos

        val preferredEngine = if (_decoderPreference.value == DecoderPreference.SOFTWARE) {
            PlaybackEngine.LIBVLC
        } else {
            PlaybackEngine.MEDIA3
        }
        prepareWithEngine(
            engine = preferredEngine,
            item = item,
            startPositionMs = resumePos,
            autoPlay = true,
            useHardwareDecoder = _decoderPreference.value != DecoderPreference.SOFTWARE,
        )
    }

    fun updateItemSnapshot(updated: StreamItem) {
        if (_currentItem.value?.messageId == updated.messageId) {
            _currentItem.value = updated
        }
        _queue.value = _queue.value.map { if (it.messageId == updated.messageId) updated else it }
    }

    fun retryPlayback() {
        val item = _currentItem.value ?: return
        val pos = currentPositionMs().coerceAtLeast(prefsStore.getResumePosition(item.fileId))
        _playbackError.value = null
        fallbackAttemptedForCurrentItem = false
        libVlcSoftwareRetried = false
        prepareWithEngine(
            engine = _activeEngine.value,
            item = item,
            startPositionMs = pos,
            autoPlay = true,
            useHardwareDecoder = _decoderPreference.value != DecoderPreference.SOFTWARE,
        )
    }

    fun switchEngine(target: PlaybackEngine) {
        val item = _currentItem.value ?: return
        val pos = currentPositionMs().coerceAtLeast(0L)
        val autoPlay = _isPlaying.value || _playbackError.value != null
        _playbackError.value = null
        _fallbackReason.value = if (target == PlaybackEngine.LIBVLC) {
            "Switched manually to LibVLC"
        } else {
            null
        }
        fallbackAttemptedForCurrentItem = target == PlaybackEngine.LIBVLC
        libVlcSoftwareRetried = false
        prepareWithEngine(
            engine = target,
            item = item,
            startPositionMs = pos,
            autoPlay = autoPlay,
            useHardwareDecoder = _decoderPreference.value != DecoderPreference.SOFTWARE,
        )
    }

    fun setDecoderPreference(pref: DecoderPreference) {
        if (_decoderPreference.value == pref) return
        _decoderPreference.value = pref
        prefsStore.decoderPreference = pref

        val item = _currentItem.value ?: return
        val pos = currentPositionMs().coerceAtLeast(0L)
        val autoPlay = _isPlaying.value
        fallbackAttemptedForCurrentItem = false
        libVlcSoftwareRetried = false
        _playbackError.value = null
        _fallbackReason.value = null

        val targetEngine = when (pref) {
            DecoderPreference.SOFTWARE -> PlaybackEngine.LIBVLC
            DecoderPreference.HARDWARE,
            DecoderPreference.AUTO -> PlaybackEngine.MEDIA3
        }
        prepareWithEngine(
            engine = targetEngine,
            item = item,
            startPositionMs = pos,
            autoPlay = autoPlay,
            useHardwareDecoder = pref != DecoderPreference.SOFTWARE,
        )
    }

    fun togglePlayPause() {
        if (_isPlaying.value) {
            pause()
        } else {
            play()
        }
    }

    fun play() {
        when (_activeEngine.value) {
            PlaybackEngine.MEDIA3 -> player?.play()
            PlaybackEngine.LIBVLC -> libVlcController?.play()
        }
    }

    fun pause() {
        when (_activeEngine.value) {
            PlaybackEngine.MEDIA3 -> player?.pause()
            PlaybackEngine.LIBVLC -> libVlcController?.pause()
        }
    }

    fun seekTo(positionMs: Long) {
        val clamped = positionMs.coerceAtLeast(0L)
        _currentPositionMs.value = clamped
        when (_activeEngine.value) {
            PlaybackEngine.MEDIA3 -> player?.seekTo(clamped)
            PlaybackEngine.LIBVLC -> libVlcController?.seekTo(clamped)
        }
    }

    fun seekBy(deltaMs: Long) {
        val cur = currentPositionMs()
        val maxDur = durationMs().takeIf { it > 0L } ?: Long.MAX_VALUE
        seekTo((cur + deltaMs).coerceIn(0L, maxDur))
    }

    fun currentPositionMs(): Long = when (_activeEngine.value) {
        PlaybackEngine.MEDIA3 -> player?.currentPosition?.coerceAtLeast(0L) ?: _currentPositionMs.value
        PlaybackEngine.LIBVLC -> libVlcController?.currentPositionMs() ?: _currentPositionMs.value
    }

    fun durationMs(): Long = when (_activeEngine.value) {
        PlaybackEngine.MEDIA3 -> player?.duration?.takeIf { it > 0L } ?: _durationMs.value
        PlaybackEngine.LIBVLC -> libVlcController?.durationMs() ?: _durationMs.value
    }

    fun setExternalSubtitle(uri: Uri?, label: String?, mimeType: String?) {
        val item = _currentItem.value ?: return
        val pos = currentPositionMs().coerceAtLeast(0L)
        val wasPlaying = _isPlaying.value
        _externalSubtitle.value = if (uri != null) {
            val staged = stageExternalTrackUri(uri, "sub", resolveSubExt(label ?: uri.toString()))
            ExternalTrackEntry(
                uri = staged,
                label = label ?: "External Subtitles",
                mimeType = mimeType ?: guessSubtitleMimeType(label ?: uri.toString()),
            )
        } else null

        if (_activeEngine.value == PlaybackEngine.LIBVLC && uri != null) {
            _externalSubtitle.value?.let { libVlcController?.addExternalSubtitle(it.uri) }
        } else {
            prepareWithEngine(
                engine = _activeEngine.value,
                item = item,
                startPositionMs = pos,
                autoPlay = wasPlaying,
                useHardwareDecoder = libVlcWasUsingHardware,
            )
        }
    }

    fun setExternalAudio(uri: Uri?, label: String?) {
        val item = _currentItem.value ?: return
        val pos = currentPositionMs().coerceAtLeast(0L)
        val wasPlaying = _isPlaying.value
        _externalAudio.value = if (uri != null) {
            val staged = stageExternalTrackUri(uri, "aud", "mka")
            ExternalTrackEntry(
                uri = staged,
                label = label ?: "External Audio",
                mimeType = "audio/*",
            )
        } else null
        prepareWithEngine(
            engine = _activeEngine.value,
            item = item,
            startPositionMs = pos,
            autoPlay = wasPlaying,
            useHardwareDecoder = libVlcWasUsingHardware,
        )
    }

    fun adjustSubtitleDelayMs(deltaMs: Long) {
        val next = (_subtitleDelayMs.value + deltaMs).coerceIn(-10_000L, 10_000L)
        _subtitleDelayMs.value = next
        when (_activeEngine.value) {
            PlaybackEngine.MEDIA3 -> player?.let { exo -> exo.seekTo(exo.currentPosition) }
            PlaybackEngine.LIBVLC -> libVlcController?.setSubtitleDelayMs(next)
        }
    }

    fun resetSubtitleDelay() {
        _subtitleDelayMs.value = 0L
        when (_activeEngine.value) {
            PlaybackEngine.MEDIA3 -> player?.let { exo -> exo.seekTo(exo.currentPosition) }
            PlaybackEngine.LIBVLC -> libVlcController?.setSubtitleDelayMs(0L)
        }
    }

    fun adjustAudioDelayMs(deltaMs: Long) {
        val next = (_audioDelayMs.value + deltaMs).coerceIn(-10_000L, 10_000L)
        _audioDelayMs.value = next
        when (_activeEngine.value) {
            PlaybackEngine.MEDIA3 -> player?.let { exo -> exo.seekTo(exo.currentPosition) }
            PlaybackEngine.LIBVLC -> libVlcController?.setAudioDelayMs(next)
        }
    }

    fun resetAudioDelay() {
        _audioDelayMs.value = 0L
        when (_activeEngine.value) {
            PlaybackEngine.MEDIA3 -> player?.let { exo -> exo.seekTo(exo.currentPosition) }
            PlaybackEngine.LIBVLC -> libVlcController?.setAudioDelayMs(0L)
        }
    }

    fun setAspectRatioMode(mode: AspectRatioMode) {
        prefsStore.aspectRatioMode = mode
        libVlcController?.setAspectRatioMode(mode)
    }

    fun selectAudioTrack(option: MediaTrackOption) {
        when (_activeEngine.value) {
            PlaybackEngine.MEDIA3 -> {
                val exo = player ?: return
                exo.trackSelectionParameters = TrackSelectionSupport.applyTrackSelection(
                    exo.trackSelectionParameters,
                    exo.currentTracks,
                    C.TRACK_TYPE_AUDIO,
                    option,
                )
            }
            PlaybackEngine.LIBVLC -> libVlcController?.selectAudioTrack(option)
        }
    }

    fun selectSubtitleTrack(option: MediaTrackOption?) {
        when (_activeEngine.value) {
            PlaybackEngine.MEDIA3 -> {
                val exo = player ?: return
                exo.trackSelectionParameters = TrackSelectionSupport.applyTrackSelection(
                    exo.trackSelectionParameters,
                    exo.currentTracks,
                    C.TRACK_TYPE_TEXT,
                    option,
                )
            }
            PlaybackEngine.LIBVLC -> libVlcController?.selectSubtitleTrack(option)
        }
    }

    fun setPlaybackSpeed(speed: Float) {
        _playbackSpeed.value = speed
        when (_activeEngine.value) {
            PlaybackEngine.MEDIA3 -> player?.setPlaybackSpeed(speed)
            PlaybackEngine.LIBVLC -> libVlcController?.setPlaybackSpeed(speed)
        }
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
        val activePlaying = _isPlaying.value || (player?.playWhenReady == true && _activeEngine.value == PlaybackEngine.MEDIA3)
        if (keepInBackgroundIfPlaying && _backgroundAudioEnabled.value && activePlaying) {
            if (_activeEngine.value == PlaybackEngine.MEDIA3) {
                startBackgroundServiceIfNeeded()
            }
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
                pause()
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
        positionTickerJob?.cancel()
        positionTickerJob = null
        stopBackgroundService()
        mediaSession?.release()
        mediaSession = null
        player?.let { exo ->
            exo.removeListener(playerListener)
            exo.stop()
            exo.clearMediaItems()
            exo.release()
        }
        player = null
        libVlcController?.release()
        libVlcController = null
        loopbackServer.stop()
        cleanupStagedExternalTracks()
        _isPlaying.value = false
        _isBuffering.value = false
        _currentItem.value = null
        _tracks.value = ExtractedMediaTracks(emptyList(), emptyList())
    }

    private fun prepareWithEngine(
        engine: PlaybackEngine,
        item: StreamItem,
        startPositionMs: Long,
        autoPlay: Boolean,
        useHardwareDecoder: Boolean,
    ) {
        lastRequestedStartPositionMs = startPositionMs.coerceAtLeast(0L)
        _activeEngine.value = engine
        if (engine == PlaybackEngine.MEDIA3) {
            libVlcController?.stop()
            prepareMedia3Source(item, startPositionMs, autoPlay)
        } else {
            stopMedia3Only()
            prepareLibVlcSource(item, startPositionMs, autoPlay, useHardwareDecoder)
        }
    }

    private fun stopMedia3Only() {
        player?.let { exo ->
            runCatching {
                exo.stop()
                exo.clearMediaItems()
            }
        }
    }

    private fun prepareMedia3Source(item: StreamItem, startPositionMs: Long, autoPlay: Boolean) {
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

    private fun prepareLibVlcSource(
        item: StreamItem,
        startPositionMs: Long,
        autoPlay: Boolean,
        useHardwareDecoder: Boolean,
    ) {
        libVlcWasUsingHardware = useHardwareDecoder
        val vlc = getOrCreateLibVlc()
        val local = item.localPath?.let { File(it) }
        val isCompletedLocal = item.isCompleted && local != null && local.exists()
        val mediaUri = if (isCompletedLocal) {
            Uri.fromFile(local!!)
        } else {
            loopbackServer.buildStreamUri(
                fileId = item.fileId,
                totalSize = item.sizeBytes,
                mimeType = item.mimeType,
            )
        }

        vlc.prepare(
            mediaUri = mediaUri,
            isLocalFile = isCompletedLocal,
            startPositionMs = startPositionMs,
            autoPlay = autoPlay,
            useHardwareDecoder = useHardwareDecoder,
            speed = _playbackSpeed.value,
            audioDelayMs = _audioDelayMs.value,
            subtitleDelayMs = _subtitleDelayMs.value,
            aspectMode = prefsStore.aspectRatioMode,
            subtitleStyle = prefsStore.subtitleStyle,
            externalSubtitleUri = _externalSubtitle.value?.uri,
            externalAudioUri = _externalAudio.value?.uri,
        )
    }

    private fun handleTrackEnded() {
        _currentItem.value?.let { item ->
            prefsStore.clearResumePosition(item.fileId)
        }
        if (_sleepAtEndOfTrack.value) {
            _sleepAtEndOfTrack.value = false
            pause()
        } else if (hasNext()) {
            playNext()
        }
    }

    private fun startTimers() {
        if (positionSaverJob?.isActive != true) {
            positionSaverJob = scope.launch {
                while (isActive) {
                    delay(3_000L)
                    if (_isPlaying.value) {
                        saveCurrentResumePosition()
                    }
                }
            }
        }
        if (positionTickerJob?.isActive != true) {
            positionTickerJob = scope.launch {
                while (isActive) {
                    if (_activeEngine.value == PlaybackEngine.MEDIA3) {
                        syncMedia3Timing()
                    }
                    delay(250L)
                }
            }
        }
    }

    private fun syncMedia3Timing() {
        val exo = player ?: return
        _currentPositionMs.value = exo.currentPosition.coerceAtLeast(0L)
        val dur = exo.duration
        if (dur > 0L) {
            _durationMs.value = dur
        }
        _bufferedPositionMs.value = exo.bufferedPosition.coerceAtLeast(0L)
    }

    fun saveCurrentResumePosition() {
        val item = _currentItem.value ?: return
        if (player == null && libVlcController == null) return
        prefsStore.saveResumePosition(
            fileId = item.fileId,
            positionMs = currentPositionMs(),
            durationMs = durationMs(),
        )
    }

    private fun stageExternalTrackUri(uri: Uri, prefix: String, ext: String): Uri {
        if (uri.scheme == "file") return uri
        return runCatching {
            val dir = File(appContext.cacheDir, "external_tracks").apply { mkdirs() }
            val safeExt = ext.filter { it.isLetterOrDigit() }.ifBlank { "srt" }
            val outFile = File(dir, "${prefix}_${System.currentTimeMillis()}.$safeExt")
            appContext.contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(outFile).use { output ->
                    input.copyTo(output)
                }
            } ?: return uri
            Uri.fromFile(outFile)
        }.getOrDefault(uri)
    }

    private fun cleanupStagedExternalTracks() {
        runCatching {
            File(appContext.cacheDir, "external_tracks").deleteRecursively()
        }
    }

    private fun resolveSubExt(name: String): String {
        return name.substringAfterLast('.', "srt").lowercase().ifBlank { "srt" }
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
