package com.adolfstreamx.app.download

import com.adolfstreamx.app.data.MediaKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadSpeedTrackerTest {

    @Test
    fun `shows calculating until minimum sample duration elapses`() {
        var nowNs = 1_000_000_000L
        val tracker = DownloadSpeedTracker(nanoClock = { nowNs })

        val first = tracker.recordSample(fileId = 1, downloadedBytes = 0L, totalBytes = 10_000_000L)
        assertFalse(first.hasEnoughSamples)
        assertEquals(0.0, first.speedBytesPerSec, 0.001)
        assertNull(first.etaSeconds)

        nowNs += 300_000_000L // 0.3s < 0.7s min duration
        val early = tracker.recordSample(fileId = 1, downloadedBytes = 1_000_000L, totalBytes = 10_000_000L)
        assertFalse(early.hasEnoughSamples)

        nowNs += 500_000_000L // total 0.8s >= 0.7s
        val ready = tracker.recordSample(fileId = 1, downloadedBytes = 3_500_000L, totalBytes = 10_000_000L)
        assertTrue(ready.hasEnoughSamples)
        assertTrue(ready.speedBytesPerSec > 0.0)
        assertTrue(ready.throughputMbps > 0.0)
        assertNotNull(ready.etaSeconds)
    }

    @Test
    fun `calculates accurate smoothed speed mbps and eta`() {
        var nowNs = 1_000_000_000L
        val tracker = DownloadSpeedTracker(nanoClock = { nowNs }, ewmaAlpha = 0.5)
        val totalBytes = 100_000_000L // 100 MB decimal

        tracker.recordSample(1, 0L, totalBytes)

        // Advance 1s, +5 MB
        nowNs += 1_000_000_000L
        val s1 = tracker.recordSample(1, 5_000_000L, totalBytes)
        assertTrue(s1.hasEnoughSamples)
        assertEquals(5_000_000.0, s1.speedBytesPerSec, 1_000.0)
        assertEquals(40.0, s1.throughputMbps, 0.1)
        // Remaining = 95 MB at 5 MB/s = 19s
        assertEquals(19L, s1.etaSeconds)

        // Advance 1s, +5 MB more -> steady 5 MB/s, 90 MB remaining = 18s
        nowNs += 1_000_000_000L
        val s2 = tracker.recordSample(1, 10_000_000L, totalBytes)
        assertEquals(5_000_000.0, s2.speedBytesPerSec, 1_000.0)
        assertEquals(18L, s2.etaSeconds)
    }

    @Test
    fun `handles unknown file size cleanly without negative or infinite values`() {
        var nowNs = 1_000_000_000L
        val tracker = DownloadSpeedTracker(nanoClock = { nowNs })

        tracker.recordSample(2, 0L, totalBytes = 0L)
        nowNs += 1_000_000_000L
        val estimate = tracker.recordSample(2, 2_000_000L, totalBytes = 0L)

        assertTrue(estimate.hasEnoughSamples)
        assertTrue(estimate.speedBytesPerSec.isFinite() && estimate.speedBytesPerSec > 0.0)
        assertTrue(estimate.throughputMbps.isFinite() && estimate.throughputMbps > 0.0)
        assertNull(estimate.etaSeconds)

        val task = DownloadTask(
            fileId = 2,
            chatId = 10L,
            messageId = 20L,
            title = "unknown.bin",
            fileName = "unknown.bin",
            mimeType = "application/octet-stream",
            sizeBytes = 0L,
            kind = MediaKind.DOCUMENT,
            downloadedBytes = 2_000_000L,
            status = DownloadStatus.DOWNLOADING,
            speedBytesPerSec = estimate.speedBytesPerSec,
            throughputMbps = estimate.throughputMbps,
            etaSeconds = estimate.etaSeconds,
            hasEnoughSpeedSamples = estimate.hasEnoughSamples,
        )
        assertEquals("Unknown", DownloadFormatters.formatPercent(task))
        assertEquals("Unknown", DownloadFormatters.formatEta(task))
    }

    @Test
    fun `zero throughput stall decays speed to zero and eta to unknown`() {
        var nowNs = 1_000_000_000L
        val tracker = DownloadSpeedTracker(nanoClock = { nowNs }, stallTimeoutNs = 5_000_000_000L)

        tracker.recordSample(3, 0L, 50_000_000L)
        nowNs += 1_000_000_000L
        val active = tracker.recordSample(3, 5_000_000L, 50_000_000L)
        assertTrue(active.speedBytesPerSec > 0.0)
        assertNotNull(active.etaSeconds)

        // Stall for 5.5s with zero new bytes
        nowNs += 5_500_000_000L
        val stalled = tracker.recordSample(3, 5_000_000L, 50_000_000L)
        assertTrue(stalled.hasEnoughSamples)
        assertEquals(0.0, stalled.speedBytesPerSec, 0.0001)
        assertEquals(0.0, stalled.throughputMbps, 0.0001)
        assertNull(stalled.etaSeconds)
    }

    @Test
    fun `formatters cover paused waiting and eta formatting`() {
        val base = DownloadTask(
            fileId = 9,
            chatId = 1L,
            messageId = 2L,
            title = "movie.mkv",
            fileName = "movie.mkv",
            mimeType = "video/x-matroska",
            sizeBytes = 1_000_000_000L,
            downloadedBytes = 426_000_000L,
            status = DownloadStatus.PAUSED,
        )
        assertEquals("Paused", DownloadFormatters.formatSpeed(base))
        assertEquals("Paused", DownloadFormatters.formatEta(base))
        assertEquals("42.6%", DownloadFormatters.formatPercent(base))

        val waiting = base.copy(status = DownloadStatus.WAITING_FOR_NETWORK)
        assertEquals("Waiting for network", DownloadFormatters.formatSpeed(waiting))
        assertEquals("Waiting for network", DownloadFormatters.formatThroughputMbps(waiting))

        assertEquals("1m 52s", DownloadFormatters.formatEtaSeconds(112L))
        assertEquals("5.20 MB/s", DownloadFormatters.formatBytesPerSec(5_200_000.0))
    }
}
