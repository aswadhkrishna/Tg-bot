package com.adolfstreamx.app.download

import android.os.SystemClock
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.ceil

data class SpeedEstimate(
    val speedBytesPerSec: Double,
    val throughputMbps: Double,
    val etaSeconds: Long?,
    val hasEnoughSamples: Boolean,
)

class DownloadSpeedTracker(
    private val nanoClock: () -> Long = { SystemClock.elapsedRealtimeNanos() },
    private val minSampleDurationNs: Long = DEFAULT_MIN_SAMPLE_DURATION_NS,
    private val stallTimeoutNs: Long = DEFAULT_STALL_TIMEOUT_NS,
    private val ewmaAlpha: Double = DEFAULT_EWMA_ALPHA,
) {
    private data class TrackerState(
        var firstSampleTimeNs: Long = 0L,
        var lastSampleTimeNs: Long = 0L,
        var lastProgressTimeNs: Long = 0L,
        var lastBytes: Long = 0L,
        var smoothedBps: Double = 0.0,
        var progressUpdates: Int = 0,
        var hasEstablishedRate: Boolean = false,
    )

    private val states = ConcurrentHashMap<Int, TrackerState>()

    @Synchronized
    fun recordSample(fileId: Int, downloadedBytes: Long, totalBytes: Long): SpeedEstimate {
        val safeDownloaded = downloadedBytes.coerceAtLeast(0L)
        val nowNs = nanoClock()
        val state = states.computeIfAbsent(fileId) {
            TrackerState(
                firstSampleTimeNs = nowNs,
                lastSampleTimeNs = nowNs,
                lastProgressTimeNs = nowNs,
                lastBytes = safeDownloaded,
            )
        }

        // Handle file reset or backward byte jump safely.
        if (safeDownloaded < state.lastBytes) {
            state.firstSampleTimeNs = nowNs
            state.lastSampleTimeNs = nowNs
            state.lastProgressTimeNs = nowNs
            state.lastBytes = safeDownloaded
            state.smoothedBps = 0.0
            state.progressUpdates = 0
            state.hasEstablishedRate = false
            return SpeedEstimate(0.0, 0.0, null, hasEnoughSamples = false)
        }

        val deltaBytes = safeDownloaded - state.lastBytes
        val elapsedSinceLastNs = (nowNs - state.lastSampleTimeNs).coerceAtLeast(0L)
        val totalElapsedNs = (nowNs - state.firstSampleTimeNs).coerceAtLeast(0L)

        if (deltaBytes > 0L) {
            state.progressUpdates += 1
            state.lastProgressTimeNs = nowNs
            if (elapsedSinceLastNs >= MIN_DELTA_WINDOW_NS) {
                val instantBps = deltaBytes.toDouble() / (elapsedSinceLastNs.toDouble() / 1_000_000_000.0)
                if (instantBps.isFinite() && instantBps >= 0.0) {
                    state.smoothedBps = if (!state.hasEstablishedRate) {
                        instantBps
                    } else {
                        ewmaAlpha * instantBps + (1.0 - ewmaAlpha) * state.smoothedBps
                    }
                    state.hasEstablishedRate = true
                    state.lastSampleTimeNs = nowNs
                    state.lastBytes = safeDownloaded
                }
            } else if (totalElapsedNs >= minSampleDurationNs && !state.hasEstablishedRate) {
                val avgBps = safeDownloaded.toDouble() / (totalElapsedNs.toDouble() / 1_000_000_000.0)
                if (avgBps.isFinite() && avgBps >= 0.0) {
                    state.smoothedBps = avgBps
                    state.hasEstablishedRate = true
                    state.lastSampleTimeNs = nowNs
                    state.lastBytes = safeDownloaded
                }
            }
        } else {
            val idleNs = (nowNs - state.lastProgressTimeNs).coerceAtLeast(0L)
            if (idleNs >= stallTimeoutNs) {
                state.smoothedBps = 0.0
                state.lastSampleTimeNs = nowNs
            }
        }

        val hasEnough = state.hasEstablishedRate &&
            totalElapsedNs >= minSampleDurationNs &&
            state.progressUpdates >= 1

        if (!hasEnough) {
            return SpeedEstimate(
                speedBytesPerSec = 0.0,
                throughputMbps = 0.0,
                etaSeconds = null,
                hasEnoughSamples = false,
            )
        }

        val safeBps = if (state.smoothedBps.isFinite()) state.smoothedBps.coerceAtLeast(0.0) else 0.0
        val mbps = (safeBps * 8.0) / 1_000_000.0
        val etaSeconds = computeEtaSeconds(safeDownloaded, totalBytes, safeBps)

        return SpeedEstimate(
            speedBytesPerSec = safeBps,
            throughputMbps = if (mbps.isFinite()) mbps.coerceAtLeast(0.0) else 0.0,
            etaSeconds = etaSeconds,
            hasEnoughSamples = true,
        )
    }

    @Synchronized
    fun reset(fileId: Int) {
        states.remove(fileId)
    }

    @Synchronized
    fun clear() {
        states.clear()
    }

    companion object {
        const val DEFAULT_MIN_SAMPLE_DURATION_NS = 700_000_000L
        const val MIN_DELTA_WINDOW_NS = 250_000_000L
        const val DEFAULT_STALL_TIMEOUT_NS = 5_000_000_000L
        const val DEFAULT_EWMA_ALPHA = 0.32
        private const val MIN_THROUGHPUT_FOR_ETA_BPS = 1.0

        fun computeEtaSeconds(downloadedBytes: Long, totalBytes: Long, bytesPerSec: Double): Long? {
            if (totalBytes <= 0L) return null
            if (!bytesPerSec.isFinite() || bytesPerSec < MIN_THROUGHPUT_FOR_ETA_BPS) return null
            val remaining = (totalBytes - downloadedBytes).coerceAtLeast(0L)
            if (remaining == 0L) return 0L
            val rawSec = ceil(remaining.toDouble() / bytesPerSec)
            if (!rawSec.isFinite() || rawSec < 0.0 || rawSec > Long.MAX_VALUE.toDouble()) {
                return null
            }
            return rawSec.toLong().coerceAtLeast(1L)
        }
    }
}
