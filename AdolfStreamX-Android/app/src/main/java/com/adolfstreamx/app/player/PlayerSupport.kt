package com.adolfstreamx.app.player

import android.graphics.Color
import android.os.Handler
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.Tracks
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.RendererConfiguration
import androidx.media3.exoplayer.mediacodec.MediaCodecRenderer
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.SampleStream
import androidx.media3.exoplayer.text.TextRenderer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.CaptionStyleCompat
import io.github.tdlibandroid.ktx.TdException
import org.videolan.libvlc.MediaPlayer as VlcMediaPlayer
import java.io.IOException
import java.nio.ByteBuffer
import java.util.Locale
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToLong

@OptIn(UnstableApi::class)
enum class AspectRatioMode(
    val label: String,
    val resizeMode: Int,
    val scaleMultiplier: Float = 1.0f,
) {
    FIT("Fit", AspectRatioFrameLayout.RESIZE_MODE_FIT),
    FILL("Fill", AspectRatioFrameLayout.RESIZE_MODE_ZOOM),
    ZOOM("Zoom", AspectRatioFrameLayout.RESIZE_MODE_ZOOM, scaleMultiplier = 1.25f),
    STRETCH("Stretch", AspectRatioFrameLayout.RESIZE_MODE_FILL),
    ORIGINAL("Original", AspectRatioFrameLayout.RESIZE_MODE_FIT),
    ;

    fun next(): AspectRatioMode {
        val all = entries
        return all[(ordinal + 1) % all.size]
    }

    fun toLibVlcScaleType(): VlcMediaPlayer.ScaleType = when (this) {
        FIT -> VlcMediaPlayer.ScaleType.SURFACE_BEST_FIT
        FILL -> VlcMediaPlayer.ScaleType.SURFACE_FIT_SCREEN
        ZOOM -> VlcMediaPlayer.ScaleType.SURFACE_FIT_SCREEN
        STRETCH -> VlcMediaPlayer.ScaleType.SURFACE_FILL
        ORIGINAL -> VlcMediaPlayer.ScaleType.SURFACE_ORIGINAL
    }
}

data class MediaTrackOption(
    val id: String,
    val groupIndex: Int,
    val trackIndex: Int,
    val trackType: Int,
    val label: String,
    val language: String?,
    val mimeType: String?,
    val isSelected: Boolean,
    val isSupported: Boolean,
    val libVlcTrackId: Int? = null,
)

data class ExtractedMediaTracks(
    val audioTracks: List<MediaTrackOption>,
    val subtitleTracks: List<MediaTrackOption>,
)

data class ClassifiedPlaybackError(
    val title: String,
    val message: String,
    val isCodecUnsupported: Boolean,
    val isNetworkOrStream: Boolean,
    val errorCodeName: String,
    val shouldFallbackToLibVlc: Boolean = false,
    val preferSoftwareInFallback: Boolean = false,
)

@OptIn(UnstableApi::class)
object PlayerErrorClassifier {

    fun classify(error: PlaybackException): ClassifiedPlaybackError {
        val code = error.errorCode
        val codeName = error.errorCodeName
        val cause = error.cause
        val causeChain = generateSequence<Throwable>(error) { it.cause }.toList()
        val combinedMessage = causeChain.mapNotNull { it.message }.joinToString(" | ")

        // Never treat network, TDLib stream, or auth errors as codec failures or fallback triggers.
        val isIoOrNetworkError = code == PlaybackException.ERROR_CODE_IO_UNSPECIFIED ||
            code == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
            code == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ||
            code == PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE ||
            code == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS ||
            code == PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND ||
            code == PlaybackException.ERROR_CODE_TIMEOUT ||
            code == PlaybackException.ERROR_CODE_REMOTE_ERROR ||
            causeChain.any { it is IOException || it is TdException }

        if (isIoOrNetworkError) {
            return ClassifiedPlaybackError(
                title = "Telegram Stream Interrupted",
                message = cause?.message ?: error.localizedMessage ?: "Network or TDLib stream read failed.",
                isCodecUnsupported = false,
                isNetworkOrStream = true,
                errorCodeName = codeName,
                shouldFallbackToLibVlc = false,
                preferSoftwareInFallback = false,
            )
        }

        val decoderInitCause = causeChain.filterIsInstance<MediaCodecRenderer.DecoderInitializationException>().firstOrNull()
        val exceedsCapabilities = code == PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES ||
            combinedMessage.contains("NO_EXCEEDS_CAPABILITIES", ignoreCase = true) ||
            combinedMessage.contains("EXCEEDS_CAPABILITIES", ignoreCase = true)

        val isDecoderError = code == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED ||
            code == PlaybackException.ERROR_CODE_DECODING_FAILED ||
            code == PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED ||
            exceedsCapabilities ||
            decoderInitCause != null ||
            combinedMessage.contains("NO_UNSUPPORTED_TYPE", ignoreCase = true)

        if (isDecoderError) {
            val detail = when {
                decoderInitCause != null -> {
                    "Device decoder unsupported (${decoderInitCause.mimeType ?: "unknown"}${if (exceedsCapabilities) ", exceeds capabilities" else ""})."
                }
                else -> "Device decoder could not decode this media format (${error.localizedMessage ?: codeName})."
            }
            return ClassifiedPlaybackError(
                title = "Unsupported Media Format",
                message = detail,
                isCodecUnsupported = true,
                isNetworkOrStream = false,
                errorCodeName = codeName,
                shouldFallbackToLibVlc = true,
                preferSoftwareInFallback = exceedsCapabilities || decoderInitCause != null ||
                    code == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
            )
        }

        val isContainerError = code == PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED ||
            code == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED

        if (isContainerError) {
            return ClassifiedPlaybackError(
                title = "Container Format Unsupported",
                message = "This container format could not be parsed by Media3 ($codeName).",
                isCodecUnsupported = true,
                isNetworkOrStream = false,
                errorCodeName = codeName,
                shouldFallbackToLibVlc = true,
                preferSoftwareInFallback = false,
            )
        }

        return ClassifiedPlaybackError(
            title = "Playback Error",
            message = error.localizedMessage ?: "Playback failed ($codeName)",
            isCodecUnsupported = false,
            isNetworkOrStream = false,
            errorCodeName = codeName,
            shouldFallbackToLibVlc = false,
            preferSoftwareInFallback = false,
        )
    }
}

object TrackSelectionSupport {

    fun extractTracks(tracks: Tracks): ExtractedMediaTracks {
        val audio = mutableListOf<MediaTrackOption>()
        val subtitles = mutableListOf<MediaTrackOption>()

        tracks.groups.forEachIndexed { groupIdx, group ->
            val type = group.type
            if (type != C.TRACK_TYPE_AUDIO && type != C.TRACK_TYPE_TEXT) return@forEachIndexed
            for (trackIdx in 0 until group.length) {
                val format = group.getTrackFormat(trackIdx)
                val option = MediaTrackOption(
                    id = "${type}_${groupIdx}_$trackIdx",
                    groupIndex = groupIdx,
                    trackIndex = trackIdx,
                    trackType = type,
                    label = buildTrackLabel(format, type, trackIdx + 1),
                    language = format.language,
                    mimeType = format.sampleMimeType,
                    isSelected = group.isTrackSelected(trackIdx),
                    isSupported = group.isTrackSupported(trackIdx),
                )
                if (type == C.TRACK_TYPE_AUDIO) {
                    audio.add(option)
                } else {
                    subtitles.add(option)
                }
            }
        }
        return ExtractedMediaTracks(audioTracks = audio, subtitleTracks = subtitles)
    }

    fun buildTrackLabel(format: Format, trackType: Int, fallbackIndex: Int): String {
        val label = format.label?.takeIf { it.isNotBlank() }
        val lang = format.language?.takeIf { it.isNotBlank() && it != C.LANGUAGE_UNDETERMINED }
            ?.let { Locale.forLanguageTag(it).displayLanguage.takeIf { d -> d.isNotBlank() } ?: it.uppercase() }
        val codec = format.sampleMimeType?.substringAfter('/')?.uppercase()
        val channels = if (trackType == C.TRACK_TYPE_AUDIO && format.channelCount > 0) {
            when (format.channelCount) {
                1 -> "Mono"
                2 -> "Stereo"
                6 -> "5.1"
                8 -> "7.1"
                else -> "${format.channelCount}ch"
            }
        } else null

        val primary = label ?: lang ?: if (trackType == C.TRACK_TYPE_AUDIO) "Audio $fallbackIndex" else "Subtitle $fallbackIndex"
        val extras = listOfNotNull(
            if (label != null && lang != null && !label.contains(lang, ignoreCase = true)) lang else null,
            channels,
            codec,
        )
        return if (extras.isEmpty()) primary else "$primary (${extras.joinToString(" • ")})"
    }

    fun applyTrackSelection(
        currentParams: TrackSelectionParameters,
        tracks: Tracks,
        trackType: Int,
        selectedOption: MediaTrackOption?,
    ): TrackSelectionParameters {
        val builder = currentParams.buildUpon()
        if (selectedOption == null) {
            builder.setTrackTypeDisabled(trackType, true)
            builder.clearOverridesOfType(trackType)
            return builder.build()
        }
        val group = tracks.groups.getOrNull(selectedOption.groupIndex) ?: return currentParams
        builder.setTrackTypeDisabled(trackType, false)
        builder.clearOverridesOfType(trackType)
        builder.addOverride(TrackSelectionOverride(group.mediaTrackGroup, selectedOption.trackIndex))
        return builder.build()
    }
}

fun guessSubtitleMimeType(fileNameOrUri: String): String {
    return when (fileNameOrUri.substringAfterLast('.', "").lowercase()) {
        "vtt" -> MimeTypes.TEXT_VTT
        "ass", "ssa" -> MimeTypes.TEXT_SSA
        "ttml", "xml" -> MimeTypes.APPLICATION_TTML
        else -> MimeTypes.APPLICATION_SUBRIP
    }
}

@OptIn(UnstableApi::class)
fun SubtitleStyleConfig.toCaptionStyleCompat(): CaptionStyleCompat {
    val edgeType = when (edgeMode) {
        SubtitleEdgeMode.NONE -> CaptionStyleCompat.EDGE_TYPE_NONE
        SubtitleEdgeMode.OUTLINE -> CaptionStyleCompat.EDGE_TYPE_OUTLINE
        SubtitleEdgeMode.DROP_SHADOW -> CaptionStyleCompat.EDGE_TYPE_DROP_SHADOW
    }
    return CaptionStyleCompat(
        textColor.argb,
        bgMode.bgArgb,
        Color.TRANSPARENT,
        edgeType,
        Color.BLACK,
        null,
    )
}

/**
 * Wraps Media3's final [TextRenderer] to shift subtitle rendering timestamps by a live user-configured
 * delay in microseconds (positive = subtitles appear later; negative = subtitles appear earlier).
 */
@OptIn(UnstableApi::class)
class SubtitleDelayRenderer(
    private val delegate: TextRenderer,
    private val delayUsProvider: () -> Long,
) : Renderer by delegate {

    override fun enable(
        configuration: RendererConfiguration,
        formats: Array<out Format>,
        stream: SampleStream,
        positionUs: Long,
        joining: Boolean,
        mayRenderStartOfStream: Boolean,
        startPositionUs: Long,
        offsetUs: Long,
        mediaPeriodId: MediaSource.MediaPeriodId,
    ) {
        delegate.enable(
            configuration,
            formats,
            stream,
            shiftPositionUs(positionUs),
            joining,
            mayRenderStartOfStream,
            startPositionUs,
            offsetUs,
            mediaPeriodId,
        )
    }

    override fun resetPosition(positionUs: Long, sampleStreamIsResetToKeyFrame: Boolean) {
        delegate.resetPosition(shiftPositionUs(positionUs), sampleStreamIsResetToKeyFrame)
    }

    override fun render(positionUs: Long, elapsedRealtimeUs: Long) {
        delegate.render(shiftPositionUs(positionUs), elapsedRealtimeUs)
    }

    private fun shiftPositionUs(positionUs: Long): Long {
        val delayUs = delayUsProvider()
        return (positionUs - delayUs).coerceAtLeast(0L)
    }
}

/**
 * Live PCM audio-delay processor for Media3. Positive [delayMsProvider] values pad leading silence
 * (delaying audio relative to video); negative values drop leading PCM frames (advancing audio).
 */
@OptIn(UnstableApi::class)
class AudioDelayAudioProcessor(
    private val delayMsProvider: () -> Long,
) : BaseAudioProcessor() {

    private var pendingSilenceBytes: Long = 0L
    private var pendingSkipBytes: Long = 0L

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (inputAudioFormat.bytesPerFrame <= 0 || inputAudioFormat.sampleRate <= 0) {
            return AudioProcessor.AudioFormat.NOT_SET
        }
        return inputAudioFormat
    }

    override fun onFlush(streamMetadata: AudioProcessor.StreamMetadata) {
        recomputeOffsets()
    }

    override fun onReset() {
        pendingSilenceBytes = 0L
        pendingSkipBytes = 0L
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining == 0 && pendingSilenceBytes <= 0L) return

        val frameSize = outputAudioFormat.bytesPerFrame.coerceAtLeast(1)

        if (pendingSilenceBytes > 0L) {
            val silenceChunk = min(pendingSilenceBytes, MAX_SILENCE_CHUNK_BYTES.toLong())
            val alignedSilence = ((silenceChunk / frameSize) * frameSize).toInt()
            if (alignedSilence > 0) {
                val out = replaceOutputBuffer(alignedSilence)
                for (i in 0 until alignedSilence) {
                    out.put(0)
                }
                out.flip()
                pendingSilenceBytes -= alignedSilence
                return
            } else {
                pendingSilenceBytes = 0L
            }
        }

        if (pendingSkipBytes > 0L && remaining > 0) {
            val toSkip = min(pendingSkipBytes, remaining.toLong())
            val alignedSkip = ((toSkip / frameSize) * frameSize).toInt().coerceAtMost(remaining)
            if (alignedSkip > 0) {
                inputBuffer.position(inputBuffer.position() + alignedSkip)
                pendingSkipBytes -= alignedSkip
            } else {
                pendingSkipBytes = 0L
            }
        }

        val left = inputBuffer.remaining()
        if (left <= 0) return

        val out = replaceOutputBuffer(left)
        out.put(inputBuffer)
        out.flip()
    }

    private fun recomputeOffsets() {
        val fmt = inputAudioFormat
        if (fmt.sampleRate <= 0 || fmt.bytesPerFrame <= 0) {
            pendingSilenceBytes = 0L
            pendingSkipBytes = 0L
            return
        }
        val delayMs = delayMsProvider()
        val frames = ((abs(delayMs) / 1000.0) * fmt.sampleRate).roundToLong()
        val totalBytes = frames * fmt.bytesPerFrame.toLong()
        if (delayMs > 0L) {
            pendingSilenceBytes = totalBytes
            pendingSkipBytes = 0L
        } else if (delayMs < 0L) {
            pendingSilenceBytes = 0L
            pendingSkipBytes = totalBytes
        } else {
            pendingSilenceBytes = 0L
            pendingSkipBytes = 0L
        }
    }

    companion object {
        private const val MAX_SILENCE_CHUNK_BYTES = 16 * 1024
    }
}
