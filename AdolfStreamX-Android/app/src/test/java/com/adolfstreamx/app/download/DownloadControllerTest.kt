package com.adolfstreamx.app.download

import com.adolfstreamx.app.data.MediaKind
import com.adolfstreamx.app.data.StreamItem
import io.github.tdlibandroid.ktx.TdException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import org.drinkless.tdlib.TdApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

private class InMemoryDownloadStore : DownloadStore {
    var saved: List<DownloadTask> = emptyList()
    override fun loadTasks(): List<DownloadTask> = saved
    override fun saveTasks(tasks: List<DownloadTask>) {
        saved = tasks
    }
}

private class FakeDownloadBackend : TdlibDownloadBackend {
    override val isOnline = MutableStateFlow(true)
    var failNextStartWith: Throwable? = null
    var addCalls = 0
    var pauseCalls = 0
    var removeCalls = 0
    val tdlibDownloads = mutableListOf<TdApi.FileDownload>()
    val files = mutableMapOf<Int, TdApi.File>()

    override suspend fun addFileToDownloads(
        fileId: Int,
        chatId: Long,
        messageId: Long,
        priority: Int,
    ): Result<TdApi.File> {
        addCalls++
        failNextStartWith?.let { err ->
            failNextStartWith = null
            return Result.failure(err)
        }
        val f = files.getOrPut(fileId) {
            makeFile(fileId, size = 10_000_000L, downloaded = 0L, active = true, completed = false)
        }
        f.local.isDownloadingActive = true
        return Result.success(f)
    }

    override suspend fun downloadFileDirect(fileId: Int, priority: Int): Result<TdApi.File> =
        addFileToDownloads(fileId, 0L, 0L, priority)

    override suspend fun toggleDownloadPaused(fileId: Int, isPaused: Boolean): Result<Unit> {
        pauseCalls++
        files[fileId]?.local?.isDownloadingActive = !isPaused
        return Result.success(Unit)
    }

    override suspend fun removeFileFromDownloads(fileId: Int, deleteFromCache: Boolean): Result<Unit> {
        removeCalls++
        if (deleteFromCache) files.remove(fileId)
        return Result.success(Unit)
    }

    override suspend fun cancelDownloadFile(fileId: Int): Result<Unit> {
        files[fileId]?.local?.isDownloadingActive = false
        return Result.success(Unit)
    }

    override suspend fun deleteFile(fileId: Int): Result<Unit> {
        files.remove(fileId)
        return Result.success(Unit)
    }

    override suspend fun getFile(fileId: Int): TdApi.File? = files[fileId]

    override suspend fun searchFileDownloads(
        onlyActive: Boolean,
        onlyCompleted: Boolean,
        limit: Int,
    ): List<TdApi.FileDownload> = tdlibDownloads.toList()

    override fun parseMessageToStreamItem(message: TdApi.Message): StreamItem? = null

    companion object {
        fun makeFile(
            id: Int,
            size: Long,
            downloaded: Long,
            active: Boolean,
            completed: Boolean,
            path: String = "/tmp/td_$id.mp4",
        ): TdApi.File {
            val local = TdApi.LocalFile(path, true, true, active, completed, 0L, downloaded, downloaded)
            val remote = TdApi.RemoteFile("", "", false, true, 0L)
            return TdApi.File(id, size, size, local, remote)
        }
    }
}

class DownloadControllerTest {

    private fun sampleItem(fileId: Int = 101) = StreamItem(
        messageId = 1000L + fileId,
        chatId = 55L,
        fileId = fileId,
        title = "Example Video",
        fileName = "example_$fileId.mp4",
        mimeType = "video/mp4",
        sizeBytes = 10_000_000L,
        kind = MediaKind.VIDEO,
    )

    @Test
    fun `prevents duplicate downloads and supports pause resume and cancel`() = runBlocking {
        var nowNs = 1_000_000_000L
        val backend = FakeDownloadBackend()
        val store = InMemoryDownloadStore()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val controller = DownloadController(
            backend = backend,
            store = store,
            speedTracker = DownloadSpeedTracker(nanoClock = { nowNs }),
            nanoClock = { nowNs },
            scope = scope,
            uiEmitIntervalMs = 0L,
        )

        val item = sampleItem(101)
        val first = controller.enqueueDownload(item).getOrThrow()
        assertEquals(EnqueueOutcome.STARTED, first)
        assertEquals(1, backend.addCalls)

        // Second enqueue while active must be deduplicated
        val duplicate = controller.enqueueDownload(item).getOrThrow()
        assertEquals(EnqueueOutcome.ALREADY_DOWNLOADING, duplicate)
        assertEquals(1, backend.addCalls)

        // Simulate progress update
        nowNs += 1_000_000_000L
        controller.onFileUpdate(
            FakeDownloadBackend.makeFile(101, 10_000_000L, 4_000_000L, active = true, completed = false)
        )
        val midTask = controller.getTask(101)!!
        assertEquals(DownloadStatus.DOWNLOADING, midTask.status)
        assertEquals(4_000_000L, midTask.downloadedBytes)

        // Pause
        controller.pauseDownload(101).getOrThrow()
        assertEquals(DownloadStatus.PAUSED, controller.getTask(101)!!.status)
        assertEquals(0.0, controller.getTask(101)!!.speedBytesPerSec, 0.001)

        // Resume via enqueue or resumeDownload
        val resumed = controller.enqueueDownload(item).getOrThrow()
        assertEquals(EnqueueOutcome.RESUMED, resumed)
        assertEquals(DownloadStatus.DOWNLOADING, controller.getTask(101)!!.status)

        // Cancel & delete removes from both controller and persisted store
        controller.cancelAndRemoveDownload(101, deleteFromCache = true).getOrThrow()
        assertNull(controller.getTask(101))
        assertTrue(store.saved.isEmpty())
        assertEquals(1, backend.removeCalls)

        scope.cancel()
    }

    @Test
    fun `persists across restart and recovers queued downloads when tdlib becomes ready`() = runBlocking {
        val store = InMemoryDownloadStore()
        val backend1 = FakeDownloadBackend()
        val scope1 = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val controller1 = DownloadController(
            backend = backend1,
            store = store,
            scope = scope1,
            uiEmitIntervalMs = 0L,
        )
        controller1.enqueueDownload(sampleItem(202)).getOrThrow()
        assertEquals(1, store.saved.size)
        scope1.cancel()

        // Simulate process restart with same persisted store
        val backend2 = FakeDownloadBackend()
        val scope2 = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val controller2 = DownloadController(
            backend = backend2,
            store = store,
            scope = scope2,
            uiEmitIntervalMs = 0L,
        )
        val restored = controller2.getTask(202)
        assertNotNull(restored)
        assertEquals(DownloadStatus.QUEUED, restored!!.status)

        controller2.onTdlibReady()
        assertEquals(1, backend2.addCalls)
        assertEquals(DownloadStatus.DOWNLOADING, controller2.getTask(202)!!.status)
        scope2.cancel()
    }

    @Test
    fun `handles network interruption and auto-resumes on reconnect`() = runBlocking {
        val backend = FakeDownloadBackend()
        val store = InMemoryDownloadStore()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val controller = DownloadController(
            backend = backend,
            store = store,
            scope = scope,
            uiEmitIntervalMs = 0L,
        )
        controller.enqueueDownload(sampleItem(303)).getOrThrow()
        assertEquals(DownloadStatus.DOWNLOADING, controller.getTask(303)!!.status)

        backend.isOnline.value = false
        assertEquals(DownloadStatus.WAITING_FOR_NETWORK, controller.getTask(303)!!.status)

        backend.isOnline.value = true
        assertEquals(DownloadStatus.DOWNLOADING, controller.getTask(303)!!.status)
        assertEquals(2, backend.addCalls)
        scope.cancel()
    }

    @Test
    fun `marks task failed with actionable error on non-retryable tdlib failure`() = runBlocking {
        val backend = FakeDownloadBackend().apply {
            failNextStartWith = TdException(400, "FILE_REFERENCE_EXPIRED")
        }
        val store = InMemoryDownloadStore()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val controller = DownloadController(
            backend = backend,
            store = store,
            scope = scope,
            uiEmitIntervalMs = 0L,
        )

        val result = controller.enqueueDownload(sampleItem(404))
        assertTrue(result.isFailure)
        val task = controller.getTask(404)!!
        assertEquals(DownloadStatus.FAILED, task.status)
        assertEquals("FILE_REFERENCE_EXPIRED", task.errorMessage)
        scope.cancel()
    }
}
