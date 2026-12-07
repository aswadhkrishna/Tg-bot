package com.adolfstreamx.app.player

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.media3.common.C
import org.videolan.libvlc.LibVLC
import org.videolan.libvlc.Media
import org.videolan.libvlc.MediaPlayer
import org.videolan.libvlc.interfaces.IMedia
import org.videolan.libvlc.util.VLCVideoLayout

/**
 * Wraps VideoLAN LibVLC + [MediaPlayer] for codecs/containers unsupported by Media3/MediaCodec.
 * All calls into [attachVideoLayout] / [detachVideoLayout] / [prepare] should happen on the main thread.
 */
class LibVlcController(
    private val appContext: Context,
    private val callbacks: Callbacks,
) {
    interface Callbacks {
        fun onPlayingChanged(isPlaying: Boolean)
        fun onBufferingChanged(isBuffering: Boolean)
        fun onTimeAndDurationChanged(positionMs: Long, durationMs: Long, bufferedPositionMs: Long)
        fun onTracksChanged(tracks: ExtractedMediaTracks)
        fun onVideoSizeChanged(width: Int, height: Int)
        fun onEndReached()
        fun onError(message: String)
    }

    private var libVlc: LibVLC? = null
    private var mediaPlayer: MediaPlayer? = null
    private var attachedLayout: VLCVideoLayout? = null

    private var pendingStartPositionMs: Long = 0L
    private var pendingAutoPlay: Boolean = true
    private var pendingSpeed: Float = 1.0f
    private var pendingAudioDelayUs: Long = 0L
    private var pendingSpuDelayUs: Long = 0L
    private var pendingAspectMode: AspectRatioMode = AspectRatioMode.FIT
    private var lastKnownDurationMs: Long = 0L
    private var lastBufferingPercent: Float = 0f

    private val eventListener = MediaPlayer.EventListener { event ->
        val mp = mediaPlayer ?: return@EventListener
        when (event.type) {
            MediaPlayer.Event.Opening -> {
                callbacks.onBufferingChanged(true)
            }
            MediaPlayer.Event.Buffering -> {
                val pct = event.buffering
                lastBufferingPercent = pct
                callbacks.onBufferingChanged(pct < 100f && !mp.isPlaying)
                emitTiming(mp)
            }
            MediaPlayer.Event.Playing -> {
                callbacks.onBufferingChanged(false)
                callbacks.onPlayingChanged(true)
                if (pendingStartPositionMs > 0L) {
                    val target = pendingStartPositionMs
                    pendingStartPositionMs = 0L
                    if (mp.isSeekable) {
                        mp.time = target
                    }
                }
                if (mp.rate != pendingSpeed) {
                    mp.rate = pendingSpeed
                }
                if (pendingAudioDelayUs != 0L) {
                    mp.setAudioDelay(pendingAudioDelayUs)
                }
                if (pendingSpuDelayUs != 0L) {
                    mp.setSpuDelay(pendingSpuDelayUs)
                }
                applyAspectModeInternal(mp, pendingAspectMode)
                emitTracks(mp)
                emitVideoSize(mp)
                emitTiming(mp)
                if (!pendingAutoPlay) {
                    mp.pause()
                }
            }
            MediaPlayer.Event.Paused -> {
                callbacks.onBufferingChanged(false)
                callbacks.onPlayingChanged(false)
            }
            MediaPlayer.Event.Stopped -> {
                callbacks.onBufferingChanged(false)
                callbacks.onPlayingChanged(false)
            }
            MediaPlayer.Event.TimeChanged,
            MediaPlayer.Event.PositionChanged,
            MediaPlayer.Event.LengthChanged -> {
                emitTiming(mp)
            }
            MediaPlayer.Event.Vout -> {
                emitVideoSize(mp)
                applyAspectModeInternal(mp, pendingAspectMode)
            }
            MediaPlayer.Event.ESAdded,
            MediaPlayer.Event.ESDeleted,
            MediaPlayer.Event.ESSelected -> {
                emitTracks(mp)
            }
            MediaPlayer.Event.EndReached -> {
                callbacks.onBufferingChanged(false)
                callbacks.onPlayingChanged(false)
                callbacks.onEndReached()
            }
            MediaPlayer.Event.EncounteredError -> {
                callbacks.onBufferingChanged(false)
                callbacks.onPlayingChanged(false)
                callbacks.onError("LibVLC could not play this media stream or file.")
            }
        }
    }

    private fun ensurePlayer(subtitleStyle: SubtitleStyleConfig): MediaPlayer {
        mediaPlayer?.let { return it }

        val relSize = when (subtitleStyle.textSizeLabel) {
            "Small" -> "20"
            "Large" -> "13"
            "Extra Large" -> "10"
            else -> "16"
        }
        val textColor = subtitleStyle.textColor.argb and 0x00FFFFFF
        val bgOpacity = when (subtitleStyle.bgMode) {
            SubtitleBgMode.NONE -> "0"
            SubtitleBgMode.TRANSLUCENT -> "140"
            SubtitleBgMode.OPAQUE -> "255"
        }
        val outline = when (subtitleStyle.edgeMode) {
            SubtitleEdgeMode.NONE -> "0"
            SubtitleEdgeMode.OUTLINE -> "4"
            SubtitleEdgeMode.DROP_SHADOW -> "3"
        }

        val options = arrayListOf(
            "--network-caching=1500",
            "--file-caching=1000",
            "--http-reconnect",
            "--freetype-rel-fontsize=$relSize",
            "--freetype-color=$textColor",
            "--freetype-background-opacity=$bgOpacity",
            "--freetype-outline-thickness=$outline",
        )
        val vlc = LibVLC(appContext, options).also { libVlc = it }
        return MediaPlayer(vlc).also { mp ->
            mp.setEventListener(eventListener)
            attachedLayout?.let { layout ->
                runCatching { mp.attachViews(layout, null, true, false) }
                    .onFailure { Log.w(TAG, "attachViews failed: ${it.message}") }
            }
            mediaPlayer = mp
        }
    }

    fun attachVideoLayout(layout: VLCVideoLayout) {
        if (attachedLayout === layout) return
        val mp = mediaPlayer
        if (attachedLayout != null && mp != null) {
            runCatching { mp.detachViews() }
        }
        attachedLayout = layout
        if (mp != null) {
            runCatching {
                mp.attachViews(layout, null, true, false)
                applyAspectModeInternal(mp, pendingAspectMode)
            }.onFailure {
                Log.w(TAG, "attachVideoLayout failed: ${it.message}")
            }
        }
    }

    fun detachVideoLayout(layout: VLCVideoLayout) {
        if (attachedLayout !== layout) return
        attachedLayout = null
        mediaPlayer?.let { mp ->
            runCatching { mp.detachViews() }
        }
    }

    fun prepare(
        mediaUri: Uri,
        isLocalFile: Boolean,
        startPositionMs: Long,
        autoPlay: Boolean,
        useHardwareDecoder: Boolean,
        speed: Float,
        audioDelayMs: Long,
        subtitleDelayMs: Long,
        aspectMode: AspectRatioMode,
        subtitleStyle: SubtitleStyleConfig,
        externalSubtitleUri: Uri?,
        externalAudioUri: Uri?,
    ) {
        val mp = ensurePlayer(subtitleStyle)
        runCatching { mp.stop() }

        pendingStartPositionMs = startPositionMs.coerceAtLeast(0L)
        pendingAutoPlay = autoPlay
        pendingSpeed = speed
        pendingAudioDelayUs = audioDelayMs * 1_000L
        pendingSpuDelayUs = subtitleDelayMs * 1_000L
        pendingAspectMode = aspectMode
        lastKnownDurationMs = 0L
        lastBufferingPercent = 0f

        val vlc = libVlc ?: return
        val media = if (isLocalFile && mediaUri.scheme == "file" && mediaUri.path != null) {
            Media(vlc, mediaUri.path!!)
        } else {
            Media(vlc, mediaUri)
        }

        try {
            media.setHWDecoderEnabled(useHardwareDecoder, false)
            if (startPositionMs > 1_000L) {
                media.addOption(":start-time=${startPositionMs / 1000.0}")
            }
            externalSubtitleUri?.let { subUri ->
                media.addSlave(IMedia.Slave(IMedia.Slave.Type.Subtitle, 4, subUri.toString()))
            }
            externalAudioUri?.let { audUri ->
                media.addSlave(IMedia.Slave(IMedia.Slave.Type.Audio, 4, audUri.toString()))
            }
            mp.media = media
        } finally {
            media.release()
        }

        callbacks.onBufferingChanged(true)
        mp.play()
    }

    fun play() {
        pendingAutoPlay = true
        mediaPlayer?.let { mp ->
            if (!mp.isPlaying) mp.play()
        }
    }

    fun pause() {
        pendingAutoPlay = false
        mediaPlayer?.let { mp ->
            if (mp.isPlaying) mp.pause()
        }
    }

    fun seekTo(positionMs: Long) {
        val mp = mediaPlayer ?: return
        val clamped = positionMs.coerceAtLeast(0L)
        if (mp.isSeekable) {
            mp.time = clamped
        } else {
            pendingStartPositionMs = clamped
        }
        emitTiming(mp)
    }

    fun setPlaybackSpeed(speed: Float) {
        pendingSpeed = speed
        mediaPlayer?.let { mp ->
            runCatching { mp.rate = speed }
        }
    }

    fun setAudioDelayMs(delayMs: Long) {
        pendingAudioDelayUs = delayMs * 1_000L
        mediaPlayer?.setAudioDelay(pendingAudioDelayUs)
    }

    fun setSubtitleDelayMs(delayMs: Long) {
        pendingSpuDelayUs = delayMs * 1_000L
        mediaPlayer?.setSpuDelay(pendingSpuDelayUs)
    }

    fun setAspectRatioMode(mode: AspectRatioMode) {
        pendingAspectMode = mode
        mediaPlayer?.let { applyAspectModeInternal(it, mode) }
    }

    fun selectAudioTrack(option: MediaTrackOption) {
        val mp = mediaPlayer ?: return
        val id = option.libVlcTrackId ?: return
        mp.audioTrack = id
        emitTracks(mp)
    }

    fun selectSubtitleTrack(option: MediaTrackOption?) {
        val mp = mediaPlayer ?: return
        val id = option?.libVlcTrackId ?: -1
        mp.spuTrack = id
        emitTracks(mp)
    }

    fun addExternalSubtitle(uri: Uri) {
        val mp = mediaPlayer ?: return
        runCatching {
            mp.addSlave(IMedia.Slave.Type.Subtitle, uri, true)
        }
        emitTracks(mp)
    }

    fun currentPositionMs(): Long = mediaPlayer?.time?.coerceAtLeast(0L) ?: 0L

    fun durationMs(): Long = mediaPlayer?.length?.coerceAtLeast(0L) ?: lastKnownDurationMs

    fun isPlaying(): Boolean = mediaPlayer?.isPlaying == true

    fun stop() {
        pendingStartPositionMs = 0L
        mediaPlayer?.let { mp ->
            runCatching { mp.stop() }
            runCatching { mp.media = null }
        }
    }

    fun release() {
        val mp = mediaPlayer
        mediaPlayer = null
        if (mp != null) {
            mp.setEventListener(null)
            runCatching { mp.stop() }
            if (attachedLayout != null) {
                runCatching { mp.detachViews() }
            }
            runCatching { mp.release() }
        }
        attachedLayout = null
        libVlc?.let { runCatching { it.release() } }
        libVlc = null
    }

    private fun applyAspectModeInternal(mp: MediaPlayer, mode: AspectRatioMode) {
        runCatching {
            if (mode == AspectRatioMode.ZOOM) {
                mp.setVideoScale(MediaPlayer.ScaleType.SURFACE_FIT_SCREEN)
                mp.scale = 0f
                mp.aspectRatio = null
            } else {
                mp.setVideoScale(mode.toLibVlcScaleType())
            }
        }
    }

    private fun emitTiming(mp: MediaPlayer) {
        val pos = mp.time.coerceAtLeast(0L)
        val len = mp.length.coerceAtLeast(0L)
        if (len > 0L) lastKnownDurationMs = len
        val duration = if (len > 0L) len else lastKnownDurationMs
        val buffered = if (duration > 0L) {
            (pos + ((duration - pos) * (lastBufferingPercent / 100f)).toLong()).coerceIn(pos, duration)
        } else {
            pos
        }
        callbacks.onTimeAndDurationChanged(pos, duration, buffered)
    }

    private fun emitVideoSize(mp: MediaPlayer) {
        val track = runCatching { mp.currentVideoTrack }.getOrNull() ?: return
        if (track.width > 0 && track.height > 0) {
            callbacks.onVideoSizeChanged(track.width, track.height)
        }
    }

    private fun emitTracks(mp: MediaPlayer) {
        val activeAudio = mp.audioTrack
        val audioList = (mp.audioTracks ?: emptyArray())
            .filter { it.id >= 0 }
            .mapIndexed { idx, desc ->
                MediaTrackOption(
                    id = "vlc_audio_${desc.id}",
                    groupIndex = 0,
                    trackIndex = idx,
                    trackType = C.TRACK_TYPE_AUDIO,
                    label = desc.name?.takeIf { it.isNotBlank() } ?: "Audio ${idx + 1}",
                    language = null,
                    mimeType = null,
                    isSelected = desc.id == activeAudio,
                    isSupported = true,
                    libVlcTrackId = desc.id,
                )
            }

        val activeSpu = mp.spuTrack
        val subList = (mp.spuTracks ?: emptyArray())
            .filter { it.id >= 0 }
            .mapIndexed { idx, desc ->
                MediaTrackOption(
                    id = "vlc_spu_${desc.id}",
                    groupIndex = 1,
                    trackIndex = idx,
                    trackType = C.TRACK_TYPE_TEXT,
                    label = desc.name?.takeIf { it.isNotBlank() } ?: "Subtitle ${idx + 1}",
                    language = null,
                    mimeType = null,
                    isSelected = desc.id == activeSpu,
                    isSupported = true,
                    libVlcTrackId = desc.id,
                )
            }

        callbacks.onTracksChanged(ExtractedMediaTracks(audioTracks = audioList, subtitleTracks = subList))
    }

    companion object {
        private const val TAG = "LibVlcController"
    }
}
