package com.adolfstreamx.app.player

import androidx.media3.common.C
import io.github.tdlibandroid.ktx.TdException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.drinkless.tdlib.TdApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList

internal class FakeStreamBackend(
    private val backingFile: File? = null,
    private val totalSize: Long = 16L * 1024L * 1024L,
) : TdlibStreamBackend {

    override val fileUpdates = MutableSharedFlow<TdApi.File>(
        extraBufferCapacity = 64,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    override val isNetworkConnected = MutableStateFlow(true)

    val requestedRanges = CopyOnWriteArrayList<Pair<Long, Long>>()
    @Volatile var prefixQueryCount = 0
    @Volatile var cancelCalls = 0
    var fullDownloadActive = false
    var nextError: Throwable? = null

    private val rangeLock = Any()
    private val downloadedRanges = mutableListOf<Pair<Long, Long>>()

    @Volatile var currentOffset = 0L
    @Volatile var currentPrefix = 0L
    @Volatile var isActive = false
    @Volatile var isCompleted = false

    private fun recordDownloadedSpanLocked(start: Long, length: Long) {
        if (length <= 0L) return
        downloadedRanges.add(start to (start + length))
        downloadedRanges.sortBy { it.first }
        val merged = mutableListOf<Pair<Long, Long>>()
        for (span in downloadedRanges) {
            if (merged.isEmpty() || span.first > merged.last().second) {
                merged.add(span)
            } else {
                val last = merged.removeAt(merged.lastIndex)
                merged.add(last.first to maxOf(last.second, span.second))
            }
        }
        downloadedRanges.clear()
        downloadedRanges.addAll(merged)
    }

    private fun prefixAtLocked(offset: Long): Long {
        if (isCompleted) return (totalSize - offset).coerceAtLeast(0L)
        for ((start, end) in downloadedRanges) {
            if (offset >= start && offset < end) {
                return end - offset
            }
        }
        return 0L
    }

    fun emitProgress(offset: Long, prefix: Long, active: Boolean = true, completed: Boolean = false) {
        val file = synchronized(rangeLock) {
            recordDownloadedSpanLocked(offset, prefix)
            currentOffset = offset
            currentPrefix = prefix
            isActive = active
            isCompleted = completed
            buildFile()
        }
        fileUpdates.tryEmit(file)
    }

    private fun buildFile(): TdApi.File {
        val path = backingFile?.absolutePath ?: "/tmp/fake.mp4"
        val local = TdApi.LocalFile(
            path,
            true,
            true,
            isActive,
            isCompleted,
            currentOffset,
            currentPrefix,
            currentPrefix,
        )
        return TdApi.File(777, totalSize, totalSize, local, TdApi.RemoteFile("", "", false, true, 0L))
    }

    override suspend fun getFile(fileId: Int): TdApi.File = synchronized(rangeLock) { buildFile() }

    override suspend fun getDownloadedPrefixSize(fileId: Int, offset: Long): Long {
        return synchronized(rangeLock) {
            prefixQueryCount++
            prefixAtLocked(offset)
        }
    }

    override suspend fun requestStreamChunk(fileId: Int, offset: Long, limit: Long): Result<TdApi.File> {
        requestedRanges.add(offset to limit)
        nextError?.let { err ->
            nextError = null
            return Result.failure(err)
        }
        val file = synchronized(rangeLock) {
            currentOffset = offset
            currentPrefix = prefixAtLocked(offset)
            isActive = true
            buildFile()
        }
        return Result.success(file)
    }

    override fun cancelStreamDownloadIfNeeded(fileId: Int) {
        synchronized(rangeLock) {
            cancelCalls++
            isActive = false
        }
    }

    override fun isFullDownloadActive(fileId: Int): Boolean = fullDownloadActive
}

class TdlibStreamCoordinatorTest {

    @Test
    fun `update-driven wait wakes on UpdateFile and avoids redundant IPC prefix queries`() = runBlocking {
        val tmp = File.createTempFile("tdlib_stream_", ".mp4").apply {
            deleteOnExit()
            writeBytes(ByteArray(2 * 1024 * 1024) { (it % 127).toByte() })
        }
        val backend = FakeStreamBackend(backingFile = tmp, totalSize = tmp.length())
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val coordinator = TdlibStreamCoordinator(backend = backend, scope = scope)

        coordinator.acquireReader(777)

        launch {
            delay(40L)
            backend.emitProgress(offset = 0L, prefix = 1_024_000L, active = true)
        }

        val avail = coordinator.waitForAvailableBytes(
            fileId = 777,
            position = 0L,
            totalSize = tmp.length(),
            requestedLength = C.LENGTH_UNSET.toLong(),
            timeoutMs = 2_000L,
        )
        assertEquals(1_024_000L, avail)

        val prefixBefore = backend.prefixQueryCount
        val avail2 = coordinator.waitForAvailableBytes(
            fileId = 777,
            position = 256_000L,
            totalSize = tmp.length(),
            requestedLength = C.LENGTH_UNSET.toLong(),
            timeoutMs = 1_000L,
        )
        assertEquals(1_024_000L - 256_000L, avail2)
        assertEquals(prefixBefore, backend.prefixQueryCount)
        assertTrue(coordinator.metricsSnapshot().ipcPrefixQueriesSaved > 0L)

        coordinator.releaseReader(777)
        coordinator.shutdown()
        scope.cancel()
    }

    @Test
    fun `backward and forward seeking issues new request without hole-skipping`() = runBlocking {
        val tmp = File.createTempFile("tdlib_seek_", ".mp4").apply {
            deleteOnExit()
            writeBytes(ByteArray(4 * 1024 * 1024))
        }
        val backend = FakeStreamBackend(backingFile = tmp, totalSize = tmp.length())
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val coordinator = TdlibStreamCoordinator(backend = backend, scope = scope)
        coordinator.acquireReader(777)

        coordinator.ensureWindowRequested(777, position = 0L, totalSize = tmp.length(), requestedLength = -1L)
        backend.emitProgress(offset = 0L, prefix = 262_144L, active = true)

        coordinator.ensureWindowRequested(777, position = 2L * 1024L * 1024L, totalSize = tmp.length(), requestedLength = -1L)
        assertEquals(2L * 1024L * 1024L, backend.requestedRanges.last().first)

        backend.emitProgress(offset = 2L * 1024L * 1024L, prefix = 524_288L, active = true)
        coordinator.ensureWindowRequested(777, position = 512L * 1024L, totalSize = tmp.length(), requestedLength = -1L)
        assertEquals(512L * 1024L, backend.requestedRanges.last().first)

        coordinator.releaseReader(777)
        coordinator.shutdown()
        scope.cancel()
    }

    @Test
    fun `concurrent readers deduplicate requests and reference-count close`() = runBlocking {
        val tmp = File.createTempFile("tdlib_conc_", ".mp4").apply {
            deleteOnExit()
            writeBytes(ByteArray(2 * 1024 * 1024))
        }
        val backend = FakeStreamBackend(backingFile = tmp, totalSize = tmp.length())
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val coordinator = TdlibStreamCoordinator(backend = backend, scope = scope)

        coordinator.acquireReader(777)
        coordinator.acquireReader(777)
        backend.emitProgress(offset = 0L, prefix = 512_000L, active = true)
        delay(20L)

        listOf(
            async { coordinator.ensureWindowRequested(777, 0L, tmp.length(), -1L) },
            async { coordinator.ensureWindowRequested(777, 128_000L, tmp.length(), -1L) },
            async { coordinator.ensureWindowRequested(777, 256_000L, tmp.length(), -1L) },
        ).awaitAll()

        assertTrue(
            "Expected <= 1 TDLib request due to deduplication, got ${backend.requestedRanges}",
            backend.requestedRanges.size <= 1
        )

        coordinator.releaseReader(777)
        assertEquals(0, backend.cancelCalls)

        coordinator.releaseReader(777)
        assertEquals(1, backend.cancelCalls)

        coordinator.shutdown()
        scope.cancel()
    }

    @Test
    fun `non-retryable tdlib failure throws IOException promptly`() = runBlocking {
        val backend = FakeStreamBackend().apply {
            nextError = TdException(404, "FILE_DELETED")
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val coordinator = TdlibStreamCoordinator(backend = backend, scope = scope)
        coordinator.acquireReader(777)

        var caught: IOException? = null
        try {
            coordinator.waitForAvailableBytes(777, 0L, 10_000_000L, -1L, timeoutMs = 5_000L)
        } catch (e: IOException) {
            caught = e
        }
        assertFalse(caught == null)
        assertTrue(caught!!.message!!.contains("FILE_DELETED"))

        coordinator.releaseReader(777)
        coordinator.shutdown()
        scope.cancel()
    }

    @Test
    fun `recovers wait cleanly after network interruption`() = runBlocking {
        val tmp = File.createTempFile("tdlib_net_", ".mp4").apply {
            deleteOnExit()
            writeBytes(ByteArray(2 * 1024 * 1024))
        }
        val backend = FakeStreamBackend(backingFile = tmp, totalSize = tmp.length())
        backend.isNetworkConnected.value = false
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val coordinator = TdlibStreamCoordinator(backend = backend, scope = scope)
        coordinator.acquireReader(777)

        launch {
            delay(80L)
            backend.isNetworkConnected.value = true
            delay(40L)
            backend.emitProgress(offset = 0L, prefix = 512_000L, active = true)
        }

        val avail = coordinator.waitForAvailableBytes(777, 0L, tmp.length(), -1L, timeoutMs = 3_000L)
        assertEquals(512_000L, avail)

        coordinator.releaseReader(777)
        coordinator.shutdown()
        scope.cancel()
    }

    @Test(timeout = 5_000L)
    fun `waitForAvailableBytes times out promptly when no bytes arrive`() = runBlocking {
        val backend = FakeStreamBackend(totalSize = 2 * 1024 * 1024)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val coordinator = TdlibStreamCoordinator(backend = backend, scope = scope)
        coordinator.acquireReader(777)

        val avail = coordinator.waitForAvailableBytes(
            fileId = 777,
            position = 0L,
            totalSize = 2 * 1024 * 1024L,
            requestedLength = 65_536L,
            timeoutMs = 150L,
        )
        assertEquals(0L, avail)

        coordinator.releaseReader(777)
        coordinator.shutdown()
        scope.cancel()
    }
}
