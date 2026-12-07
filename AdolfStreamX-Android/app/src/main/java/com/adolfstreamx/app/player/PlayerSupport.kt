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
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.RendererConfiguration
import androidx.media3.exoplayer.mediacodec.MediaCodecRenderer
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.SampleStream
import androidx.media3.exoplayer.text.TextRenderer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.CaptionStyleCompat
import java.io.IOException
import java.util.Locale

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
)

@OptIn(UnstableApi::class)
object PlayerErrorClassifier {

    fun classify(error: PlaybackException): ClassifiedPlaybackError {
        val code = error.errorCode
        val codeName = error.errorCodeName
        val cause = error.cause

        val isDecoderError = code == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED ||
            code == PlaybackException.ERROR_CODE_DECODING_FAILED ||
            code == PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED ||
            code == PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES ||
            cause is MediaCodecRenderer.DecoderInitializationException

        if (isDecoderError) {
            val detail = when (cause) {
                is MediaCodecRenderer.DecoderInitializationException -> {
                    "Unsupported codec/format (${cause.mimeType ?: "unknown"}). Try an external player like VLC or MX Player."
                }
                else -> "Device decoder could not decode this media format (${error.localizedMessage ?: codeName}). Try an external player."
            }
            return ClassifiedPlaybackError(
                title = "Unsupported Media Format",
                message = detail,
                isCodecUnsupported = true,
                isNetworkOrStream = false,
                errorCodeName = codeName,
            )
        }

        val isIoError = code == PlaybackException.ERROR_CODE_IO_UNSPECIFIED ||
            code == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
            code == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ||
            code == PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE ||
            cause is IOException

        if (isIoError) {
            return ClassifiedPlaybackError(
                title = "Telegram Stream Interrupted",
                message = cause?.message ?: error.localizedMessage ?: "Network or TDLib stream read failed.",
                isCodecUnsupported = false,
                isNetworkOrStream = true,
                errorCodeName = codeName,
            )
        }

        val isContainerError = code == PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED ||
            code == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED

        if (isContainerError) {
            return ClassifiedPlaybackError(
                title = "Container Format Unsupported",
                message = "This container format could not be parsed by the built-in player. Try opening in an external player.",
                isCodecUnsupported = true,
                isNetworkOrStream = false,
                errorCodeName = codeName,
            )
        }

        return ClassifiedPlaybackError(
            title = "Playback Error",
            message = error.localizedMessage ?: "Playback failed ($codeName)",
            isCodecUnsupported = false,
            isNetworkOrStream = false,
            errorCodeName = codeName,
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
