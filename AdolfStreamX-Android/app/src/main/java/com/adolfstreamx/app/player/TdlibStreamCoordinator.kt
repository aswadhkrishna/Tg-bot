package com.adolfstreamx.app.player

import android.os.SystemClock
import io.github.tdlibandroid.ktx.TdException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import org.drinkless.tdlib.TdApi
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.max
import kotlin.math.min

interface TdlibStreamBackend {
    val fileUpdates: SharedFlow<TdApi.File>
    val isNetworkConnected: StateFlow<Boolean>
    suspend fun getFile(fileId: Int): TdApi.File?
    suspend fun getDownloadedPrefixSize(fileId: Int, offset: Long): Long
    suspend fun requestStreamChunk(fileId: Int, offset: Long, limit: Long): Result<TdApi.File>
    fun cancelStreamDownloadIfNeeded(fileId: Int)
    fun isFullDownloadActive(fileId: Int): Boolean
}

data class StreamingMetricsSnapshot(
    val streamBytesRead: Long = 0L,
    val tdlibRequestsSent: Long = 0L,
    val deduplicatedRequests: Long = 0L,
    val ipcPrefixQueries: Long = 0L,
    val ipcPrefixQueriesSaved: Long = 0L,
    val lastAdaptiveWindowBytes: Long = TdlibStreamCoordinator.INITIAL_WINDOW_BYTES,
    val measuredThroughputBps: Double = 0.0,
)

class TdlibStreamCoordinator(
    private val backend: TdlibStreamBackend,
    private val nanoClock: () -> Long = { SystemClock.elapsedRealtimeNanos() },
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) {
    private class FileSession {
        val mutex = Mutex()
        val activeReaders = AtomicInteger(0)
        val wakeupSeq = MutableStateFlow(0L)

        @Volatile var latestFile: TdApi.File? = null
        @Volatile var activeRequestOffset: Long = -1L
        @Volatile var activeRequestEnd: Long = -1L
        @Volatile var lastRequestedAtMs: Long = 0L
        @Volatile var lastError: Throwable? = null
        @Volatile var consecutiveFailures: Int = 0

        // Throughput & consumption estimators (EWMA in bytes/sec)
        @Volatile var lastSampleTimeNs: Long = 0L
        @Volatile var lastSampleDownloadedBytes: Long = 0L
        @Volatile var downloadThroughputBps: Double = 0.0

        @Volatile var lastReadTimeNs: Long = 0L
        @Volatile var accumulatedReadBytes: Long = 0L
        @Volatile var playbackConsumptionBps: Double = 0.0

        fun notifyWakeup() {
            wakeupSeq.value = wakeupSeq.value + 1L
        }
    }

    private val sessions = ConcurrentHashMap<Int, FileSession>()

    private val totalStreamBytesRead = AtomicLong(0L)
    private val totalTdlibRequestsSent = AtomicLong(0L)
    private val totalDeduplicatedRequests = AtomicLong(0L)
    private val totalIpcPrefixQueries = AtomicLong(0L)
    private val totalIpcPrefixQueriesSaved = AtomicLong(0L)
    @Volatile private var lastWindowBytes: Long = INITIAL_WINDOW_BYTES
    @Volatile private var lastThroughputBps: Double = 0.0

    private val updatesCollectorJob: Job = scope.launch {
        launch {
            backend.fileUpdates.collect { file ->
                onFileUpdate(file)
            }
        }
        launch {
            var wasOnline = backend.isNetworkConnected.value
            backend.isNetworkConnected.collect { online ->
                if (online && !wasOnline) {
                    sessions.forEach { (_, session) ->
                        if (session.activeReaders.get() > 0) {
                            session.consecutiveFailures = 0
                            session.lastError = null
                            session.notifyWakeup()
                        }
                    }
                } else if (!online) {
                    sessions.forEach { (_, session) ->
                        if (session.activeReaders.get() > 0) {
                            session.notifyWakeup()
                        }
                    }
                }
                wasOnline = online
            }
        }
    }

    private fun sessionFor(fileId: Int): FileSession =
        sessions.computeIfAbsent(fileId) { FileSession() }

    private fun onFileUpdate(file: TdApi.File) {
        val session = sessions[file.id] ?: return
        val nowNs = nanoClock()
        val downloaded = file.local?.downloadedSize ?: 0L
        val prevDownloaded = session.lastSampleDownloadedBytes
        val prevTimeNs = session.lastSampleTimeNs

        if (prevTimeNs > 0L && nowNs > prevTimeNs && downloaded > prevDownloaded) {
            val elapsedSec = (nowNs - prevTimeNs) / 1_000_000_000.0
            if (elapsedSec >= 0.05) {
                val instantBps = (downloaded - prevDownloaded) / elapsedSec
                session.downloadThroughputBps = if (session.downloadThroughputBps <= 0.0) {
                    instantBps
                } else {
                    0.3 * instantBps + 0.7 * session.downloadThroughputBps
                }
                lastThroughputBps = session.downloadThroughputBps
                session.lastSampleTimeNs = nowNs
                session.lastSampleDownloadedBytes = downloaded
            }
        } else if (prevTimeNs == 0L || downloaded < prevDownloaded) {
            session.lastSampleTimeNs = nowNs
            session.lastSampleDownloadedBytes = downloaded
        }

        session.latestFile = file
        if (file.local?.isDownloadingActive == true || file.local?.isDownloadingCompleted == true) {
            session.lastError = null
            session.consecutiveFailures = 0
        }
        session.notifyWakeup()
    }

    fun acquireReader(fileId: Int): Int {
        val session = sessionFor(fileId)
        return session.activeReaders.incrementAndGet()
    }

    fun releaseReader(fileId: Int) {
        sessions.computeIfPresent(fileId) { _, session ->
            val remaining = session.activeReaders.decrementAndGet().coerceAtLeast(0)
            if (remaining == 0) {
                session.activeRequestOffset = -1L
                session.activeRequestEnd = -1L
                if (!backend.isFullDownloadActive(fileId)) {
                    backend.cancelStreamDownloadIfNeeded(fileId)
                }
                null
            } else {
                session
            }
        }
    }

    fun recordBytesRead(fileId: Int, bytesRead: Int) {
        if (bytesRead <= 0) return
        totalStreamBytesRead.addAndGet(bytesRead.toLong())
        val session = sessions[fileId] ?: return
        val nowNs = nanoClock()
        if (session.lastReadTimeNs == 0L) {
            session.lastReadTimeNs = nowNs
            session.accumulatedReadBytes = bytesRead.toLong()
            return
        }
        session.accumulatedReadBytes += bytesRead.toLong()
        val elapsedNs = nowNs - session.lastReadTimeNs
        if (elapsedNs >= 500_000_000L) {
            val instantBps = session.accumulatedReadBytes / (elapsedNs / 1_000_000_000.0)
            session.playbackConsumptionBps = if (session.playbackConsumptionBps <= 0.0) {
                instantBps
            } else {
                0.35 * instantBps + 0.65 * session.playbackConsumptionBps
            }
            session.lastReadTimeNs = nowNs
            session.accumulatedReadBytes = 0L
        }
    }

    fun currentLocalPath(fileId: Int): String? =
        sessions[fileId]?.latestFile?.local?.path?.takeIf { it.isNotBlank() }

    suspend fun getFileInfo(fileId: Int): TdApi.File? {
        val session = sessionFor(fileId)
        session.latestFile?.let { return it }
        return backend.getFile(fileId)?.also { file ->
            session.latestFile = file
        }
    }

    fun computeAdaptiveWindowBytes(
        fileId: Int,
        requestedLength: Long,
        remainingInFile: Long,
    ): Long {
        if (remainingInFile <= 0L) return 0L
        if (requestedLength > 0L && requestedLength <= MAX_BOUNDED_PROBE_BYTES) {
            val bounded = min(requestedLength, remainingInFile)
            lastWindowBytes = bounded
            return bounded
        }
        val session = sessions[fileId]
        val throughput = session?.downloadThroughputBps ?: 0.0
        val consumption = session?.playbackConsumptionBps ?: 0.0

        val targetBytes = when {
            consumption > 0.0 && throughput > 0.0 -> {
                val base = max(consumption, min(throughput, consumption * 2.0)) * TARGET_BUFFER_SECONDS
                if (throughput < LOW_THROUGHPUT_THRESHOLD_BPS) {
                    min(base, SLOW_NET_MAX_WINDOW_BYTES.toDouble()).toLong()
                } else {
                    base.toLong()
                }
            }
            throughput > 0.0 -> {
                if (throughput < LOW_THROUGHPUT_THRESHOLD_BPS) {
                    SLOW_NET_MAX_WINDOW_BYTES
                } else {
                    (throughput * 4.0).toLong()
                }
            }
            else -> INITIAL_WINDOW_BYTES
        }
        val clamped = targetBytes.coerceIn(MIN_WINDOW_BYTES, MAX_WINDOW_BYTES)
        val result = min(clamped, remainingInFile)
        lastWindowBytes = result
        return result
    }

    fun computePrefetchTriggerBytes(windowBytes: Long): Long {
        return (windowBytes / 3L).coerceIn(MIN_PREFETCH_TRIGGER_BYTES, MAX_PREFETCH_TRIGGER_BYTES)
    }

    suspend fun ensureWindowRequested(
        fileId: Int,
        position: Long,
        totalSize: Long,
        requestedLength: Long,
    ): TdApi.File? {
        val session = sessionFor(fileId)
        val remaining = totalSize - position
        if (remaining <= 0L) return session.latestFile

        return session.mutex.withLock {
            val prefix = queryPrefixLocked(session, fileId, position, totalSize)
            val windowBytes = computeAdaptiveWindowBytes(fileId, requestedLength, remaining)
            val triggerBytes = computePrefetchTriggerBytes(windowBytes)

            // If enough contiguous bytes ahead of position are already available, skip request.
            if (prefix >= min(windowBytes, remaining) || (requestedLength > 0L && prefix >= requestedLength)) {
                totalDeduplicatedRequests.incrementAndGet()
                return@withLock session.latestFile
            }

            // Never jump past undownloaded bytes! Start next request right at the contiguous frontier.
            val frontier = (position + prefix).coerceAtMost(totalSize)
            if (frontier >= totalSize) {
                totalDeduplicatedRequests.incrementAndGet()
                return@withLock session.latestFile
            }

            val latest = session.latestFile
            val isActive = latest?.local?.isDownloadingActive == true
            val isCoveredByActiveRequest = isActive &&
                session.activeRequestOffset >= 0L &&
                position >= session.activeRequestOffset &&
                frontier < session.activeRequestEnd &&
                (session.activeRequestEnd - position) > triggerBytes

            if (isCoveredByActiveRequest) {
                totalDeduplicatedRequests.incrementAndGet()
                return@withLock latest
            }

            val limit = min(windowBytes, totalSize - frontier)
            if (limit <= 0L) return@withLock latest

            // Avoid rapid duplicate identical requests within 150ms.
            val nowMs = nanoClock() / 1_000_000L
            if (isActive &&
                session.activeRequestOffset == frontier &&
                session.activeRequestEnd >= frontier + limit &&
                (nowMs - session.lastRequestedAtMs) < 150L
            ) {
                totalDeduplicatedRequests.incrementAndGet()
                return@withLock latest
            }

            val result = backend.requestStreamChunk(fileId, frontier, limit)
            totalTdlibRequestsSent.incrementAndGet()
            session.lastRequestedAtMs = nowMs

            result.fold(
                onSuccess = { updated ->
                    session.latestFile = updated
                    session.activeRequestOffset = frontier
                    session.activeRequestEnd = frontier + limit
                    session.lastError = null
                    session.consecutiveFailures = 0
                    updated
                },
                onFailure = { error ->
                    session.lastError = error
                    session.consecutiveFailures += 1
                    session.latestFile
                }
            )
        }
    }

    fun triggerPrefetchIfNeededAsync(
        fileId: Int,
        currentPosition: Long,
        availableAhead: Long,
        totalSize: Long,
    ) {
        val remaining = totalSize - currentPosition
        if (remaining <= 0L) return
        val windowBytes = computeAdaptiveWindowBytes(fileId, -1L, remaining)
        val triggerBytes = computePrefetchTriggerBytes(windowBytes)
        if (availableAhead > triggerBytes) return
        val frontier = currentPosition + availableAhead
        if (frontier >= totalSize) return

        val session = sessions[fileId] ?: return
        if (session.activeReaders.get() <= 0) return
        if (session.mutex.isLocked) return

        scope.launch {
            ensureWindowRequested(
                fileId = fileId,
                position = currentPosition,
                totalSize = totalSize,
                requestedLength = -1L,
            )
        }
    }

    suspend fun waitForAvailableBytes(
        fileId: Int,
        position: Long,
        totalSize: Long,
        requestedLength: Long,
        timeoutMs: Long = DEFAULT_READ_TIMEOUT_MS,
    ): Long {
        val session = sessionFor(fileId)
        val startMs = nanoClock() / 1_000_000L
        val deadlineMs = startMs + timeoutMs

        while (true) {
            val seqBefore = session.wakeupSeq.value
            val prefix = queryPrefix(session, fileId, position, totalSize)
            if (prefix > 0L) {
                val path = session.latestFile?.local?.path?.takeIf { it.isNotBlank() }
                    ?: backend.getFile(fileId)?.also { session.latestFile = it }?.local?.path?.takeIf { it.isNotBlank() }
                if (path != null) {
                    return prefix
                }
            }

            val lastErr = session.lastError
            if (lastErr is TdException && !isRetryableTdError(lastErr)) {
                throw IOException("Telegram stream error (${lastErr.code}): ${lastErr.message}", lastErr)
            }
            if (session.consecutiveFailures >= MAX_STREAM_RETRIES) {
                throw IOException(
                    lastErr?.message ?: "Telegram media stream failed after $MAX_STREAM_RETRIES attempts",
                    lastErr
                )
            }

            val remainingTimeout = deadlineMs - (nanoClock() / 1_000_000L)
            if (remainingTimeout <= 0L) {
                return 0L
            }

            if (!backend.isNetworkConnected.value) {
                withTimeoutOrNull(min(remainingTimeout, NETWORK_WAIT_SLICE_MS)) {
                    backend.isNetworkConnected.first { it }
                }
                continue
            }

            // Ensure TDLib has an active download covering this offset.
            ensureWindowRequested(
                fileId = fileId,
                position = position,
                totalSize = totalSize,
                requestedLength = requestedLength,
            )

            if (session.consecutiveFailures > 0) {
                val backoffMs = min(1500L, 250L * (1L shl (session.consecutiveFailures - 1)))
                delay(min(backoffMs, remainingTimeout))
                continue
            }

            // Re-check before suspending to avoid lost wakeups.
            val quickPrefix = queryPrefix(session, fileId, position, totalSize)
            if (quickPrefix > 0L && !session.latestFile?.local?.path.isNullOrBlank()) {
                return quickPrefix
            }

            val waitMs = min(remainingTimeout, UPDATE_SAFETY_WAIT_MS)
            withTimeoutOrNull(waitMs) {
                session.wakeupSeq.first { it != seqBefore }
            }
        }
    }

    private suspend fun queryPrefix(
        session: FileSession,
        fileId: Int,
        position: Long,
        totalSize: Long,
    ): Long = session.mutex.withLock {
        queryPrefixLocked(session, fileId, position, totalSize)
    }

    private suspend fun queryPrefixLocked(
        session: FileSession,
        fileId: Int,
        position: Long,
        totalSize: Long,
    ): Long {
        val cached = session.latestFile
        val local = cached?.local
        if (local != null) {
            if (local.isDownloadingCompleted && local.path.isNotBlank()) {
                totalIpcPrefixQueriesSaved.incrementAndGet()
                return (totalSize - position).coerceAtLeast(0L)
            }
            if (local.path.isNotBlank() &&
                local.downloadedPrefixSize > 0L &&
                position >= local.downloadOffset &&
                position < (local.downloadOffset + local.downloadedPrefixSize)
            ) {
                totalIpcPrefixQueriesSaved.incrementAndGet()
                return ((local.downloadOffset + local.downloadedPrefixSize) - position).coerceAtLeast(0L)
            }
        }

        totalIpcPrefixQueries.incrementAndGet()
        val queried = backend.getDownloadedPrefixSize(fileId, position)
        if (queried > 0L && cached == null) {
            session.latestFile = backend.getFile(fileId)
        }
        return queried
    }

    fun metricsSnapshot(): StreamingMetricsSnapshot {
        return StreamingMetricsSnapshot(
            streamBytesRead = totalStreamBytesRead.get(),
            tdlibRequestsSent = totalTdlibRequestsSent.get(),
            deduplicatedRequests = totalDeduplicatedRequests.get(),
            ipcPrefixQueries = totalIpcPrefixQueries.get(),
            ipcPrefixQueriesSaved = totalIpcPrefixQueriesSaved.get(),
            lastAdaptiveWindowBytes = lastWindowBytes,
            measuredThroughputBps = lastThroughputBps,
        )
    }

    fun shutdown() {
        updatesCollectorJob.cancel()
        scope.cancel()
        sessions.clear()
    }

    companion object {
        const val INITIAL_WINDOW_BYTES = 1L * 1024L * 1024L
        const val MIN_WINDOW_BYTES = 1L * 1024L * 1024L
        const val MAX_WINDOW_BYTES = 8L * 1024L * 1024L
        const val SLOW_NET_MAX_WINDOW_BYTES = 2L * 1024L * 1024L
        const val MAX_BOUNDED_PROBE_BYTES = 512L * 1024L
        const val MIN_PREFETCH_TRIGGER_BYTES = 512L * 1024L
        const val MAX_PREFETCH_TRIGGER_BYTES = 2L * 1024L * 1024L
        const val TARGET_BUFFER_SECONDS = 8.0
        const val LOW_THROUGHPUT_THRESHOLD_BPS = 256.0 * 1024.0
        const val DEFAULT_READ_TIMEOUT_MS = 30_000L
        const val UPDATE_SAFETY_WAIT_MS = 2_500L
        const val NETWORK_WAIT_SLICE_MS = 3_000L
        const val MAX_STREAM_RETRIES = 4

        fun isRetryableTdError(error: TdException): Boolean {
            if (error.isFloodWait) return true
            return error.code in setOf(0, 408, 429, 500, 502, 503, 504) ||
                error.message.contains("timeout", ignoreCase = true) ||
                error.message.contains("network", ignoreCase = true) ||
                error.message.contains("connection", ignoreCase = true)
        }
    }
}
