package com.adolfstreamx.app.player

import android.media.MediaCodecInfo
import android.os.Bundle
import androidx.annotation.OptIn
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.mediacodec.MediaCodecRenderer
import io.github.tdlibandroid.ktx.TdException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

@OptIn(UnstableApi::class)
class EngineFallbackPolicyTest {

    @Test
    fun `reproduces MKV HEVC 10-bit 1280x536 NO_EXCEEDS_CAPABILITIES and triggers LibVLC SW fallback`() {
        val hevc10BitFormat = Format.Builder()
            .setContainerMimeType(MimeTypes.VIDEO_MATROSKA)
            .setSampleMimeType(MimeTypes.VIDEO_H265)
            .setCodecs("hev1.2.4.L93.B0")
            .setWidth(1280)
            .setHeight(536)
            .setColorInfo(
                androidx.media3.common.ColorInfo.Builder()
                    .setColorSpace(androidx.media3.common.C.COLOR_SPACE_BT2020)
                    .setColorTransfer(androidx.media3.common.C.COLOR_TRANSFER_ST2084)
                    .setLumaBitdepth(10)
                    .setChromaBitdepth(10)
                    .build()
            )
            .build()

        val cause = MediaCodecRenderer.DecoderInitializationException(
            hevc10BitFormat,
            IllegalStateException("format_supported=NO_EXCEEDS_CAPABILITIES"),
            /* secureDecoderRequired = */ false,
            /* errorCode = */ -50001,
        )

        val playbackEx = PlaybackException(
            "Video decoder init failed: format_supported=NO_EXCEEDS_CAPABILITIES",
            cause,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
            Bundle(),
        )

        val classified = PlayerErrorClassifier.classify(playbackEx)
        assertTrue(classified.isCodecUnsupported)
        assertFalse(classified.isNetworkOrStream)
        assertTrue(classified.shouldFallbackToLibVlc)
        assertTrue(classified.preferSoftwareInFallback)
        assertEquals("ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES", classified.errorCodeName)

        val decision = EngineFallbackPolicy.decideOnMedia3Failure(
            classified = classified,
            decoderPreference = DecoderPreference.AUTO,
            alreadyAttemptedLibVlcFallback = false,
        )
        assertTrue(decision.shouldFallbackToLibVlc)
        assertFalse(
            "Exceeds capabilities must switch LibVLC directly to software decoding",
            decision.useHardwareDecoderInLibVlc,
        )
    }

    @Test
    fun `container unsupported triggers LibVLC fallback with HW allowed in AUTO mode`() {
        val ex = PlaybackException(
            "Unsupported container format",
            null,
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
            Bundle(),
        )
        val classified = PlayerErrorClassifier.classify(ex)
        assertTrue(classified.shouldFallbackToLibVlc)
        assertFalse(classified.preferSoftwareInFallback)

        val decision = EngineFallbackPolicy.decideOnMedia3Failure(
            classified = classified,
            decoderPreference = DecoderPreference.AUTO,
            alreadyAttemptedLibVlcFallback = false,
        )
        assertTrue(decision.shouldFallbackToLibVlc)
        assertTrue(decision.useHardwareDecoderInLibVlc)
    }

    @Test
    fun `network IO and TDLib auth errors never trigger silent LibVLC fallback`() {
        val tdErr = PlaybackException(
            "TDLib stream failure",
            TdException(401, "UNAUTHORIZED"),
            PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
            Bundle(),
        )
        val classifiedTd = PlayerErrorClassifier.classify(tdErr)
        assertFalse(classifiedTd.isCodecUnsupported)
        assertTrue(classifiedTd.isNetworkOrStream)
        assertFalse(classifiedTd.shouldFallbackToLibVlc)

        val decisionTd = EngineFallbackPolicy.decideOnMedia3Failure(
            classified = classifiedTd,
            decoderPreference = DecoderPreference.AUTO,
            alreadyAttemptedLibVlcFallback = false,
        )
        assertFalse(decisionTd.shouldFallbackToLibVlc)

        val wrappedIo = PlaybackException(
            "Read error",
            IllegalStateException("wrapper", IOException("Socket closed")),
            PlaybackException.ERROR_CODE_REMOTE_ERROR,
            Bundle(),
        )
        val classifiedIo = PlayerErrorClassifier.classify(wrappedIo)
        assertTrue(classifiedIo.isNetworkOrStream)
        assertFalse(classifiedIo.shouldFallbackToLibVlc)
    }

    @Test
    fun `fallback guard prevents duplicate LibVLC fallback loops and retries SW once`() {
        val codecEx = PlaybackException(
            "Decoding failed",
            null,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
            Bundle(),
        )
        val classified = PlayerErrorClassifier.classify(codecEx)
        val secondAttempt = EngineFallbackPolicy.decideOnMedia3Failure(
            classified = classified,
            decoderPreference = DecoderPreference.AUTO,
            alreadyAttemptedLibVlcFallback = true,
        )
        assertFalse(secondAttempt.shouldFallbackToLibVlc)

        assertTrue(
            EngineFallbackPolicy.shouldRetryLibVlcWithSoftware(
                decoderPreference = DecoderPreference.AUTO,
                wasUsingHardwareInLibVlc = true,
                alreadyRetriedLibVlcSoftware = false,
            )
        )
        assertFalse(
            EngineFallbackPolicy.shouldRetryLibVlcWithSoftware(
                decoderPreference = DecoderPreference.AUTO,
                wasUsingHardwareInLibVlc = true,
                alreadyRetriedLibVlcSoftware = true,
            )
        )
        assertFalse(
            EngineFallbackPolicy.shouldRetryLibVlcWithSoftware(
                decoderPreference = DecoderPreference.HARDWARE,
                wasUsingHardwareInLibVlc = true,
                alreadyRetriedLibVlcSoftware = false,
            )
        )
    }
}
