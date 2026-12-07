package com.adolfstreamx.app.player

import androidx.media3.common.C
import androidx.media3.datasource.DataSpec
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

private class FakeStreamBackend(
    private val backingFile: File? = null,
    private val totalSize: Long = 16L * 1024L * 1024L,
) : TdlibStreamBackend {

    override val fileUpdates = MutableSharedFlow<TdApi.File>(
        extraBufferCapacity = 64,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    override val isNetworkConnected = MutableStateFlow(true)

    val requestedRanges = CopyOnWriteArrayList<Pair<Long, Long>>()
    var prefixQueryCount = 0
    var cancelCalls = 0
    var fullDownloadActive = false
    var nextError: Throwable? = null

    // Simulates contiguous downloaded ranges as a single current TDLib download window [offset, offset + prefix)
    var currentOffset = 0L
    var currentPrefix = 0L
    var isActive = false
    var isCompleted = false

    fun emitProgress(offset: Long, prefix: Long, active: Boolean = true, completed: Boolean = false) {
        currentOffset = offset
        currentPrefix = prefix
        isActive = active
        isCompleted = completed
        val file = buildFile()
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

    override suspend fun getFile(fileId: Int): TdApi.File = buildFile()

    override suspend fun getDownloadedPrefixSize(fileId: Int, offset: Long): Long {
        prefixQueryCount++
        if (isCompleted) return (totalSize - offset).coerceAtLeast(0L)
        return if (offset >= currentOffset && offset < currentOffset + currentPrefix) {
            (currentOffset + currentPrefix) - offset
        } else {
            0L
        }
    }

    override suspend fun requestStreamChunk(fileId: Int, offset: Long, limit: Long): Result<TdApi.File> {
        requestedRanges.add(offset to limit)
        nextError?.let { err ->
            nextError = null
            return Result.failure(err)
        }
        currentOffset = offset
        isActive = true
        return Result.success(buildFile())
    }

    override fun cancelStreamDownloadIfNeeded(fileId: Int) {
        cancelCalls++
        isActive = false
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

        // Emit UpdateFile after 40ms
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

        // Subsequent sequential reads inside [0, 1_024_000) should hit cached UpdateFile without IPC!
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

        // Initial window at 0 -> say 256 KB downloaded so far
        coordinator.ensureWindowRequested(777, position = 0L, totalSize = tmp.length(), requestedLength = -1L)
        backend.emitProgress(offset = 0L, prefix = 262_144L, active = true)

        // Forward seek to 2 MB (beyond active 1 MB window)
        coordinator.ensureWindowRequested(777, position = 2L * 1024L * 1024L, totalSize = tmp.length(), requestedLength = -1L)
        assertEquals(2L * 1024L * 1024L, backend.requestedRanges.last().first)

        // Simulate TDLib now caching at 2 MB..2.5 MB; backward seek to 512 KB (now uncached!) MUST request 512 KB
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

        // Concurrent ensureWindowRequested for overlapping range deduplicates to <= 1 TDLib call
        listOf(
            async { coordinator.ensureWindowRequested(777, 0L, tmp.length(), -1L) },
            async { coordinator.ensureWindowRequested(777, 128_000L, tmp.length(), -1L) },
            async { coordinator.ensureWindowRequested(777, 256_000L, tmp.length(), -1L) },
        ).awaitAll()

        assertTrue(backend.requestedRanges.size <= 1)

        // Release first reader: must NOT cancel TDLib stream while second reader is open
        coordinator.releaseReader(777)
        assertEquals(0, backend.cancelCalls)

        // Release second reader: now cancels
        coordinator.releaseReader(777)
        assertEquals(1, backend.cancelCalls)

        coordinator.shutdown()
        scope.cancel()
    }

    @Test
    fun `bounded probe requests exact probe size instead of 4MB`() = runBlocking {
        val tmp = File.createTempFile("tdlib_probe_", ".mp4").apply {
            deleteOnExit()
            writeBytes(ByteArray(10 * 1024 * 1024))
        }
        val backend = FakeStreamBackend(backingFile = tmp, totalSize = tmp.length())
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val coordinator = TdlibStreamCoordinator(backend = backend, scope = scope)

        val ds = TdlibDataSource(coordinator)
        backend.emitProgress(offset = 0L, prefix = 65_536L, active = true)
        val spec = DataSpec.Builder()
            .setUri(TdlibDataSource.buildUri(777, tmp.length()))
            .setPosition(0L)
            .setLength(65_536L)
            .build()
        val openedLen = ds.open(spec)
        assertEquals(65_536L, openedLen)
        // Because 65_536L prefix was already present, zero unnecessary TDLib fetch was even sent!
        assertEquals(0, backend.requestedRanges.size)

        ds.close()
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

    @Test
    fun `TdlibDataSource reads sequential bytes and supports backward seek`() = runBlocking {
        val raw = ByteArray(1024 * 1024) { (it % 251).toByte() }
        val tmp = File.createTempFile("tdlib_ds_read_", ".mp4").apply {
            deleteOnExit()
            writeBytes(raw)
        }
        val backend = FakeStreamBackend(backingFile = tmp, totalSize = tmp.length())
        backend.emitProgress(offset = 0L, prefix = tmp.length(), active = false, completed = true)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val coordinator = TdlibStreamCoordinator(backend = backend, scope = scope)

        val ds = TdlibDataSource(coordinator)
        val uri = TdlibDataSource.buildUri(777, tmp.length())
        ds.open(DataSpec.Builder().setUri(uri).setPosition(1000L).setLength(4096L).build())

        val buf = ByteArray(1024)
        val readCount = ds.read(buf, 0, 1024)
        assertEquals(1024, readCount)
        assertEquals(raw[1000], buf[0])
        assertEquals(raw[2023], buf[1023])
        ds.close()

        // Re-open at earlier offset (backward seek)
        ds.open(DataSpec.Builder().setUri(uri).setPosition(100L).setLength(512L).build())
        val backBuf = ByteArray(512)
        val backRead = ds.read(backBuf, 0, 512)
        assertEquals(512, backRead)
        assertEquals(raw[100], backBuf[0])
        ds.close()

        coordinator.shutdown()
        scope.cancel()
    }
}
