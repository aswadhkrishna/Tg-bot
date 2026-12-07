package com.adolfstreamx.app.player

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.UnstableApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

@OptIn(UnstableApi::class)
class AudioDelayAudioProcessorTest {

    private fun pcmFormat16Stereo48k(): AudioProcessor.AudioFormat =
        AudioProcessor.AudioFormat(48_000, 2, C.ENCODING_PCM_16BIT)

    private fun filledInput(bytes: Int, marker: Byte): ByteBuffer {
        return ByteBuffer.allocateDirect(bytes).order(ByteOrder.nativeOrder()).apply {
            for (i in 0 until bytes) put(marker)
            flip()
        }
    }

    @Test
    fun `positive delay prepends silence frames before audio data`() {
        var delayMs = 100L // 100ms at 48kHz * 4 bytes/frame = 4800 * 4 = 19200 bytes
        val processor = AudioDelayAudioProcessor { delayMs }
        val configured = processor.configure(pcmFormat16Stereo48k())
        assertEquals(4, configured.bytesPerFrame)
        processor.flush(AudioProcessor.StreamMetadata.DEFAULT)

        val input = filledInput(4096, 0x2A)
        var silenceBytes = 0
        var audioBytes = 0

        // Drain silence first, then input data
        while (input.hasRemaining() || silenceBytes < 19_200) {
            processor.queueInput(input)
            val out = processor.getOutput()
            if (!out.hasRemaining()) break
            while (out.hasRemaining()) {
                val b = out.get()
                if (b == 0.toByte()) silenceBytes++ else audioBytes++
            }
        }

        assertEquals(19_200, silenceBytes)
        assertEquals(4096, audioBytes)
    }

    @Test
    fun `negative delay skips leading frames before forwarding audio`() {
        val processor = AudioDelayAudioProcessor { -50L } // 50ms = 2400 * 4 = 9600 bytes
        processor.configure(pcmFormat16Stereo48k())
        processor.flush(AudioProcessor.StreamMetadata.DEFAULT)

        val input = filledInput(12_000, 0x55)
        processor.queueInput(input)
        val out = processor.getOutput()
        assertEquals(12_000 - 9_600, out.remaining())
        while (out.hasRemaining()) {
            assertEquals(0x55.toByte(), out.get())
        }
    }

    @Test
    fun `zero delay passes frames through unmodified`() {
        val processor = AudioDelayAudioProcessor { 0L }
        processor.configure(pcmFormat16Stereo48k())
        processor.flush(AudioProcessor.StreamMetadata.DEFAULT)

        val input = filledInput(1024, 0x1F)
        processor.queueInput(input)
        val out = processor.getOutput()
        assertTrue(processor.isActive)
        assertEquals(1024, out.remaining())
    }
}
