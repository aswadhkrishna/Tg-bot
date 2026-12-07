package com.adolfstreamx.app.player

import android.os.Bundle
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.TrackGroup
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.Tracks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class PlayerSupportTest {

    @Test
    fun `classifies unsupported codec errors distinctly from network errors`() {
        val codecErr = PlaybackException(
            "Decoder init failed",
            null,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
            Bundle(),
        )
        val classifiedCodec = PlayerErrorClassifier.classify(codecErr)
        assertTrue(classifiedCodec.isCodecUnsupported)
        assertFalse(classifiedCodec.isNetworkOrStream)
        assertEquals("Unsupported Media Format", classifiedCodec.title)

        val ioErr = PlaybackException(
            "Stream timeout",
            IOException("Timed out waiting for Telegram bytes"),
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
            Bundle(),
        )
        val classifiedIo = PlayerErrorClassifier.classify(ioErr)
        assertFalse(classifiedIo.isCodecUnsupported)
        assertTrue(classifiedIo.isNetworkOrStream)
        assertTrue(classifiedIo.message.contains("Telegram"))
    }

    @Test
    fun `extracts and selects audio and subtitle tracks accurately`() {
        val audioEn = Format.Builder()
            .setId("a1")
            .setSampleMimeType(MimeTypes.AUDIO_AAC)
            .setLanguage("en")
            .setChannelCount(2)
            .build()
        val audioJa = Format.Builder()
            .setId("a2")
            .setSampleMimeType(MimeTypes.AUDIO_AC3)
            .setLanguage("ja")
            .setChannelCount(6)
            .build()
        val subEn = Format.Builder()
            .setId("s1")
            .setSampleMimeType(MimeTypes.APPLICATION_SUBRIP)
            .setLanguage("en")
            .setLabel("English SRT")
            .build()

        val audioGroupEn = Tracks.Group(
            TrackGroup("audioEn", audioEn),
            false,
            intArrayOf(C.FORMAT_HANDLED),
            booleanArrayOf(true),
        )
        val audioGroupJa = Tracks.Group(
            TrackGroup("audioJa", audioJa),
            false,
            intArrayOf(C.FORMAT_HANDLED),
            booleanArrayOf(false),
        )
        val subGroup = Tracks.Group(
            TrackGroup("sub", subEn),
            false,
            intArrayOf(C.FORMAT_HANDLED),
            booleanArrayOf(false),
        )
        val tracks = Tracks(listOf(audioGroupEn, audioGroupJa, subGroup))

        val extracted = TrackSelectionSupport.extractTracks(tracks)
        assertEquals(2, extracted.audioTracks.size)
        assertEquals(1, extracted.subtitleTracks.size)
        assertTrue(extracted.audioTracks[0].isSelected)
        assertFalse(extracted.audioTracks[1].isSelected)

        // Select Japanese audio track
        val baseParams = TrackSelectionParameters.Builder().build()
        val updatedAudioParams = TrackSelectionSupport.applyTrackSelection(
            baseParams,
            tracks,
            C.TRACK_TYPE_AUDIO,
            extracted.audioTracks[1],
        )
        assertTrue(updatedAudioParams.overrides.containsKey(audioGroupJa.mediaTrackGroup))
        assertEquals(listOf(0), updatedAudioParams.overrides[audioGroupJa.mediaTrackGroup]?.trackIndices)

        // Select subtitle track, then disable subtitles
        val subEnabledParams = TrackSelectionSupport.applyTrackSelection(
            updatedAudioParams,
            tracks,
            C.TRACK_TYPE_TEXT,
            extracted.subtitleTracks[0],
        )
        assertFalse(C.TRACK_TYPE_TEXT in subEnabledParams.disabledTrackTypes)
        assertTrue(subEnabledParams.overrides.containsKey(subGroup.mediaTrackGroup))

        val subDisabledParams = TrackSelectionSupport.applyTrackSelection(
            subEnabledParams,
            tracks,
            C.TRACK_TYPE_TEXT,
            null,
        )
        assertTrue(C.TRACK_TYPE_TEXT in subDisabledParams.disabledTrackTypes)
        assertFalse(subDisabledParams.overrides.containsKey(subGroup.mediaTrackGroup))
    }

    @Test
    fun `guesses subtitle mime types accurately`() {
        assertEquals(MimeTypes.APPLICATION_SUBRIP, guessSubtitleMimeType("movie.srt"))
        assertEquals(MimeTypes.TEXT_VTT, guessSubtitleMimeType("movie.VTT"))
        assertEquals(MimeTypes.TEXT_SSA, guessSubtitleMimeType("anime.ass"))
        assertEquals(MimeTypes.APPLICATION_TTML, guessSubtitleMimeType("stream.ttml"))
    }
}
