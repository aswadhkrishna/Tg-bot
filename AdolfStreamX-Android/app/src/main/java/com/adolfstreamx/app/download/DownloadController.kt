package com.adolfstreamx.app.download

import android.os.SystemClock
import android.util.Log
import com.adolfstreamx.app.data.StreamItem
import io.github.tdlibandroid.ktx.TdException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.drinkless.tdlib.TdApi
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

interface TdlibDownloadBackend {
    val isOnline: StateFlow<Boolean>
    suspend fun addFileToDownloads(fileId: Int, chatId: Long, messageId: Long, priority: Int): Result<TdApi.File>
    suspend fun downloadFileDirect(fileId: Int, priority: Int): Result<TdApi.File>
    suspend fun toggleDownloadPaused(fileId: Int, isPaused: Boolean): Result<Unit>
    suspend fun removeFileFromDownloads(fileId: Int, deleteFromCache: Boolean): Result<Unit>
    suspend fun cancelDownloadFile(fileId: Int): Result<Unit>
    suspend fun deleteFile(fileId: Int): Result<Unit>
    suspend fun getFile(fileId: Int): TdApi.File?
    suspend fun searchFileDownloads(onlyActive: Boolean, onlyCompleted: Boolean, limit: Int): List<TdApi.FileDownload>
    fun parseMessageToStreamItem(message: TdApi.Message): StreamItem?
}

enum class EnqueueOutcome {
    STARTED,
    RESUMED,
    ALREADY_DOWNLOADING,
    ALREADY_COMPLETED,
}

class DownloadController(
    private val backend: TdlibDownloadBackend,
    private val store: DownloadStore,
    private val speedTracker: DownloadSpeedTracker = DownloadSpeedTracker(),
    private val nanoClock: () -> Long = { SystemClock.elapsedRealtimeNanos() },
    private val wallClock: () -> Long = { System.currentTimeMillis() },
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val uiEmitIntervalMs: Long = 300L,
    private val onActiveDownloadsChanged: (Boolean) -> Unit = {},
) {
    private val tasksLock = Any()
    private val tasksMap = LinkedHashMap<Int, DownloadTask>()
    private val retryJobs = ConcurrentHashMap<Int, Job>()

    private val _downloads = MutableStateFlow<List<DownloadTask>>(emptyList())
    val downloads: StateFlow<List<DownloadTask>> = _downloads.asStateFlow()

    private val lastUiEmitMs = AtomicLong(0L)
    @Volatile private var pendingUiFlushJob: Job? = null
    @Volatile private var tdlibReady = false

    init {
        val loaded = store.loadTasks()
        if (loaded.isNotEmpty()) {
            synchronized(tasksLock) {
                loaded.forEach { task ->
                    val normalized = when {
                        task.status == DownloadStatus.COMPLETED && !isLocalFilePresent(task.localPath) -> {
                            task.copy(
                                status = DownloadStatus.PAUSED,
                                downloadedBytes = 0L,
                                localPath = null,
                            )
                        }
                        task.status == DownloadStatus.DOWNLOADING || task.status == DownloadStatus.WAITING_FOR_NETWORK -> {
                            task.copy(
                                status = DownloadStatus.QUEUED,
                                speedBytesPerSec = 0.0,
                                throughputMbps = 0.0,
                                etaSeconds = null,
                                hasEnoughSpeedSamples = false,
                            )
                        }
                        else -> task.copy(
                            speedBytesPerSec = 0.0,
                            throughputMbps = 0.0,
                            etaSeconds = null,
                            hasEnoughSpeedSamples = false,
                        )
                    }
                    tasksMap[normalized.fileId] = normalized
                }
            }
            emitAndPersist(forceImmediate = true, persist = false)
        }

        scope.launch {
            var wasOnline = backend.isOnline.value
            backend.isOnline.collect { online ->
                if (!online && wasOnline) {
                    handleNetworkLost()
                } else if (online && !wasOnline) {
                    handleNetworkRestored()
                }
                wasOnline = online
            }
        }
    }

    fun isDownloadTrackedActive(fileId: Int): Boolean {
        synchronized(tasksLock) {
            val status = tasksMap[fileId]?.status ?: return false
            return status == DownloadStatus.DOWNLOADING ||
                status == DownloadStatus.QUEUED ||
                status == DownloadStatus.WAITING_FOR_NETWORK
        }
    }

    fun getTask(fileId: Int): DownloadTask? = synchronized(tasksLock) { tasksMap[fileId] }

    suspend fun enqueueDownload(item: StreamItem): Result<EnqueueOutcome> {
        val existing = synchronized(tasksLock) { tasksMap[item.fileId] }
        if (existing != null) {
            when (existing.status) {
                DownloadStatus.DOWNLOADING,
                DownloadStatus.QUEUED -> {
                    return Result.success(EnqueueOutcome.ALREADY_DOWNLOADING)
                }
                DownloadStatus.COMPLETED -> {
                    if (isLocalFilePresent(existing.localPath)) {
                        return Result.success(EnqueueOutcome.ALREADY_COMPLETED)
                    }
                }
                DownloadStatus.PAUSED,
                DownloadStatus.WAITING_FOR_NETWORK,
                DownloadStatus.FAILED -> {
                    return resumeDownload(item.fileId).map { EnqueueOutcome.RESUMED }
                }
            }
        }

        if (item.isCompleted && isLocalFilePresent(item.localPath)) {
            val completedTask = DownloadTask(
                fileId = item.fileId,
                chatId = item.chatId,
                messageId = item.messageId,
                title = item.title,
                fileName = item.fileName,
                mimeType = item.mimeType,
                sizeBytes = item.sizeBytes,
                durationSec = item.durationSec,
                width = item.width,
                height = item.height,
                kind = item.kind,
                thumbnailPath = item.thumbnailPath,
                localPath = item.localPath,
                downloadedBytes = item.sizeBytes.coerceAtLeast(item.downloadedBytes),
                status = DownloadStatus.COMPLETED,
                createdAtMs = wallClock(),
            )
            synchronized(tasksLock) { tasksMap[item.fileId] = completedTask }
            emitAndPersist(forceImmediate = true, persist = true)
            return Result.success(EnqueueOutcome.ALREADY_COMPLETED)
        }

        val initialStatus = if (backend.isOnline.value) {
            DownloadStatus.QUEUED
        } else {
            DownloadStatus.WAITING_FOR_NETWORK
        }

        val task = DownloadTask(
            fileId = item.fileId,
            chatId = item.chatId,
            messageId = item.messageId,
            title = item.title,
            fileName = item.fileName,
            mimeType = item.mimeType,
            sizeBytes = item.sizeBytes,
            durationSec = item.durationSec,
            width = item.width,
            height = item.height,
            kind = item.kind,
            thumbnailPath = item.thumbnailPath,
            localPath = item.localPath,
            downloadedBytes = item.downloadedBytes,
            status = initialStatus,
            createdAtMs = wallClock(),
        )
        speedTracker.reset(item.fileId)
        synchronized(tasksLock) { tasksMap[item.fileId] = task }
        emitAndPersist(forceImmediate = true, persist = true)

        if (!backend.isOnline.value) {
            return Result.success(EnqueueOutcome.STARTED)
        }

        return startBackendDownload(task).map { EnqueueOutcome.STARTED }
    }

    suspend fun pauseDownload(fileId: Int): Result<Unit> {
        retryJobs.remove(fileId)?.cancel()
        speedTracker.reset(fileId)

        val current = synchronized(tasksLock) { tasksMap[fileId] }
            ?: return Result.success(Unit)
        if (current.status == DownloadStatus.COMPLETED) {
            return Result.success(Unit)
        }

        val result = if (current.chatId != 0L && current.messageId != 0L) {
            backend.toggleDownloadPaused(fileId, isPaused = true)
                .recoverCatching { backend.cancelDownloadFile(fileId).getOrThrow() }
        } else {
            backend.cancelDownloadFile(fileId)
        }

        val latestFile = backend.getFile(fileId)
        synchronized(tasksLock) {
            val latest = tasksMap[fileId] ?: return@synchronized
            tasksMap[fileId] = latest.copy(
                status = DownloadStatus.PAUSED,
                downloadedBytes = latestFile?.local?.downloadedSize ?: latest.downloadedBytes,
                localPath = latestFile?.local?.path?.takeIf { it.isNotBlank() } ?: latest.localPath,
                speedBytesPerSec = 0.0,
                throughputMbps = 0.0,
                etaSeconds = null,
                hasEnoughSpeedSamples = false,
                errorMessage = null,
            )
        }
        emitAndPersist(forceImmediate = true, persist = true)
        return result
    }

    suspend fun resumeDownload(fileId: Int): Result<Unit> {
        retryJobs.remove(fileId)?.cancel()
        speedTracker.reset(fileId)

        val current = synchronized(tasksLock) { tasksMap[fileId] }
            ?: return Result.failure(IllegalStateException("Download task not found"))

        if (!backend.isOnline.value) {
            synchronized(tasksLock) {
                tasksMap[fileId]?.let {
                    tasksMap[fileId] = it.copy(
                        status = DownloadStatus.WAITING_FOR_NETWORK,
                        errorMessage = null,
                        speedBytesPerSec = 0.0,
                        throughputMbps = 0.0,
                        etaSeconds = null,
                        hasEnoughSpeedSamples = false,
                    )
                }
            }
            emitAndPersist(forceImmediate = true, persist = true)
            return Result.success(Unit)
        }

        synchronized(tasksLock) {
            tasksMap[fileId]?.let {
                tasksMap[fileId] = it.copy(
                    status = DownloadStatus.QUEUED,
                    errorMessage = null,
                    retryCount = 0,
                    speedBytesPerSec = 0.0,
                    throughputMbps = 0.0,
                    etaSeconds = null,
                    hasEnoughSpeedSamples = false,
                )
            }
        }
        emitAndPersist(forceImmediate = true, persist = true)

        if (current.chatId != 0L && current.messageId != 0L) {
            val toggled = backend.toggleDownloadPaused(fileId, isPaused = false)
            if (toggled.isSuccess) {
                val file = backend.getFile(fileId)
                if (file != null) {
                    onFileUpdate(file)
                }
                return Result.success(Unit)
            }
        }
        return startBackendDownload(current)
    }

    suspend fun cancelAndRemoveDownload(fileId: Int, deleteFromCache: Boolean = true): Result<Unit> {
        retryJobs.remove(fileId)?.cancel()
        speedTracker.reset(fileId)

        val current = synchronized(tasksLock) { tasksMap.remove(fileId) }
        emitAndPersist(forceImmediate = true, persist = true)

        if (current == null) return Result.success(Unit)

        val removeResult = if (current.chatId != 0L && current.messageId != 0L) {
            backend.removeFileFromDownloads(fileId, deleteFromCache)
                .recoverCatching {
                    backend.cancelDownloadFile(fileId)
                    if (deleteFromCache) {
                        backend.deleteFile(fileId).getOrThrow()
                    }
                }
        } else {
            backend.cancelDownloadFile(fileId).let {
                if (deleteFromCache) backend.deleteFile(fileId) else it
            }
        }
        return removeResult
    }

    suspend fun onTdlibReady() {
        tdlibReady = true
        reconcileWithTdlibDownloads()
        recoverPendingDownloads()
    }

    suspend fun reconcileWithTdlibDownloads() {
        val tdDownloads = backend.searchFileDownloads(onlyActive = false, onlyCompleted = false, limit = 100)
        if (tdDownloads.isEmpty()) return

        synchronized(tasksLock) {
            for (fd in tdDownloads) {
                val parsed = backend.parseMessageToStreamItem(fd.message) ?: continue
                val existing = tasksMap[fd.fileId]
                val status = when {
                    parsed.isCompleted || fd.completeDate > 0 -> DownloadStatus.COMPLETED
                    fd.isPaused -> DownloadStatus.PAUSED
                    parsed.isDownloading -> DownloadStatus.DOWNLOADING
                    else -> existing?.status ?: DownloadStatus.QUEUED
                }
                if (existing == null) {
                    tasksMap[fd.fileId] = DownloadTask(
                        fileId = parsed.fileId,
                        chatId = parsed.chatId,
                        messageId = parsed.messageId,
                        title = parsed.title,
                        fileName = parsed.fileName,
                        mimeType = parsed.mimeType,
                        sizeBytes = parsed.sizeBytes,
                        durationSec = parsed.durationSec,
                        width = parsed.width,
                        height = parsed.height,
                        kind = parsed.kind,
                        thumbnailPath = parsed.thumbnailPath,
                        localPath = parsed.localPath,
                        downloadedBytes = parsed.downloadedBytes,
                        status = status,
                        createdAtMs = fd.addDate.toLong().takeIf { it > 0L }?.times(1000L) ?: wallClock(),
                    )
                } else {
                    tasksMap[fd.fileId] = existing.copy(
                        localPath = parsed.localPath ?: existing.localPath,
                        downloadedBytes = maxOf(existing.downloadedBytes, parsed.downloadedBytes),
                        sizeBytes = maxOf(existing.sizeBytes, parsed.sizeBytes),
                        status = status,
                    )
                }
            }
        }
        emitAndPersist(forceImmediate = true, persist = true)
    }

    suspend fun recoverPendingDownloads() {
        if (!tdlibReady) return
        val toResume = synchronized(tasksLock) {
            tasksMap.values.filter {
                it.status == DownloadStatus.QUEUED ||
                    (it.status == DownloadStatus.WAITING_FOR_NETWORK && backend.isOnline.value)
            }
        }
        for (task in toResume) {
            val file = backend.getFile(task.fileId)
            if (file != null && file.local.isDownloadingCompleted) {
                onFileUpdate(file)
                continue
            }
            if (!backend.isOnline.value) {
                synchronized(tasksLock) {
                    tasksMap[task.fileId]?.let {
                        tasksMap[task.fileId] = it.copy(status = DownloadStatus.WAITING_FOR_NETWORK)
                    }
                }
                continue
            }
            startBackendDownload(task)
        }
        emitAndPersist(forceImmediate = true, persist = true)
    }

    fun onFileUpdate(file: TdApi.File) {
        val local = file.local ?: return
        var transitionImmediate = false
        var shouldPersist = false

        synchronized(tasksLock) {
            val existing = tasksMap[file.id] ?: return
            val knownSize = maxOf(existing.sizeBytes, maxOf(file.size, file.expectedSize))
            val downloaded = local.downloadedSize.coerceAtLeast(0L)
            val resolvedPath = local.path.takeIf { it.isNotBlank() } ?: existing.localPath

            val updated = when {
                local.isDownloadingCompleted -> {
                    speedTracker.reset(file.id)
                    if (existing.status != DownloadStatus.COMPLETED) {
                        transitionImmediate = true
                        shouldPersist = true
                    }
                    existing.copy(
                        sizeBytes = knownSize,
                        downloadedBytes = if (knownSize > 0L) knownSize else downloaded,
                        localPath = resolvedPath,
                        status = DownloadStatus.COMPLETED,
                        errorMessage = null,
                        speedBytesPerSec = 0.0,
                        throughputMbps = 0.0,
                        etaSeconds = 0L,
                        hasEnoughSpeedSamples = true,
                    )
                }
                existing.status == DownloadStatus.PAUSED -> {
                    existing.copy(
                        sizeBytes = knownSize,
                        downloadedBytes = downloaded,
                        localPath = resolvedPath,
                    )
                }
                local.isDownloadingActive -> {
                    val estimate = speedTracker.recordSample(file.id, downloaded, knownSize)
                    if (existing.status != DownloadStatus.DOWNLOADING) {
                        transitionImmediate = true
                        shouldPersist = true
                    }
                    existing.copy(
                        sizeBytes = knownSize,
                        downloadedBytes = downloaded,
                        localPath = resolvedPath,
                        status = DownloadStatus.DOWNLOADING,
                        errorMessage = null,
                        speedBytesPerSec = estimate.speedBytesPerSec,
                        throughputMbps = estimate.throughputMbps,
                        etaSeconds = estimate.etaSeconds,
                        hasEnoughSpeedSamples = estimate.hasEnoughSamples,
                    )
                }
                else -> {
                    // Download stopped unexpectedly while marked DOWNLOADING/QUEUED.
                    if (existing.status == DownloadStatus.DOWNLOADING) {
                        speedTracker.reset(file.id)
                        val nextStatus = if (!backend.isOnline.value) {
                            DownloadStatus.WAITING_FOR_NETWORK
                        } else {
                            DownloadStatus.PAUSED
                        }
                        transitionImmediate = true
                        shouldPersist = true
                        existing.copy(
                            sizeBytes = knownSize,
                            downloadedBytes = downloaded,
                            localPath = resolvedPath,
                            status = nextStatus,
                            speedBytesPerSec = 0.0,
                            throughputMbps = 0.0,
                            etaSeconds = null,
                            hasEnoughSpeedSamples = false,
                        )
                    } else {
                        existing.copy(
                            sizeBytes = knownSize,
                            downloadedBytes = downloaded,
                            localPath = resolvedPath,
                        )
                    }
                }
            }
            tasksMap[file.id] = updated
        }

        emitAndPersist(forceImmediate = transitionImmediate, persist = shouldPersist)
    }

    fun onTdlibDownloadStatusChanged(fileId: Int, completeDate: Int, isPaused: Boolean) {
        synchronized(tasksLock) {
            val existing = tasksMap[fileId] ?: return
            if (existing.status == DownloadStatus.COMPLETED) return
            val nextStatus = when {
                completeDate > 0 -> DownloadStatus.COMPLETED
                isPaused -> {
                    speedTracker.reset(fileId)
                    DownloadStatus.PAUSED
                }
                !backend.isOnline.value -> DownloadStatus.WAITING_FOR_NETWORK
                else -> DownloadStatus.DOWNLOADING
            }
            if (nextStatus != existing.status) {
                tasksMap[fileId] = existing.copy(
                    status = nextStatus,
                    speedBytesPerSec = if (nextStatus == DownloadStatus.DOWNLOADING) existing.speedBytesPerSec else 0.0,
                    throughputMbps = if (nextStatus == DownloadStatus.DOWNLOADING) existing.throughputMbps else 0.0,
                    etaSeconds = if (nextStatus == DownloadStatus.DOWNLOADING) existing.etaSeconds else null,
                    hasEnoughSpeedSamples = if (nextStatus == DownloadStatus.DOWNLOADING) existing.hasEnoughSpeedSamples else false,
                )
            }
        }
        emitAndPersist(forceImmediate = true, persist = true)
    }

    fun pauseAllActive() {
        val activeIds = synchronized(tasksLock) {
            tasksMap.values.filter { it.isActive }.map { it.fileId }
        }
        scope.launch {
            activeIds.forEach { pauseDownload(it) }
        }
    }

    private suspend fun startBackendDownload(task: DownloadTask): Result<Unit> {
        val result = if (task.chatId != 0L && task.messageId != 0L) {
            val primary = backend.addFileToDownloads(task.fileId, task.chatId, task.messageId, PRIORITY_DOWNLOAD)
            val err = primary.exceptionOrNull()
            if (primary.isFailure && err is TdException && err.code == 404) {
                // Fallback to direct DownloadFile only if message isn't available in TDLib message cache.
                backend.downloadFileDirect(task.fileId, PRIORITY_DOWNLOAD)
            } else {
                primary
            }
        } else {
            backend.downloadFileDirect(task.fileId, PRIORITY_DOWNLOAD)
        }

        return result.fold(
            onSuccess = { file ->
                synchronized(tasksLock) {
                    val current = tasksMap[task.fileId] ?: return@fold Result.success(Unit)
                    val nextStatus = when {
                        file.local.isDownloadingCompleted -> DownloadStatus.COMPLETED
                        file.local.isDownloadingActive -> DownloadStatus.DOWNLOADING
                        !backend.isOnline.value -> DownloadStatus.WAITING_FOR_NETWORK
                        else -> DownloadStatus.QUEUED
                    }
                    tasksMap[task.fileId] = current.copy(
                        sizeBytes = maxOf(current.sizeBytes, maxOf(file.size, file.expectedSize)),
                        downloadedBytes = file.local.downloadedSize,
                        localPath = file.local.path.takeIf { it.isNotBlank() } ?: current.localPath,
                        status = nextStatus,
                        errorMessage = null,
                    )
                }
                emitAndPersist(forceImmediate = true, persist = true)
                Result.success(Unit)
            },
            onFailure = { error ->
                handleStartFailure(task.fileId, error)
                Result.failure(error)
            }
        )
    }

    private fun handleStartFailure(fileId: Int, error: Throwable) {
        Log.w(TAG, "Download error for fileId=$fileId: ${error.message}")
        val isRetryable = when (error) {
            is TdException -> error.isFloodWait || error.code in setOf(0, 408, 429, 500, 502, 503, 504)
            else -> true
        }
        var shouldScheduleRetry = false
        var retryAttempt = 0

        synchronized(tasksLock) {
            val current = tasksMap[fileId] ?: return
            if (current.status == DownloadStatus.PAUSED || current.status == DownloadStatus.COMPLETED) return
            if (!backend.isOnline.value) {
                tasksMap[fileId] = current.copy(
                    status = DownloadStatus.WAITING_FOR_NETWORK,
                    errorMessage = "Waiting for network connection",
                )
            } else if (isRetryable && current.retryCount < MAX_AUTO_RETRIES) {
                retryAttempt = current.retryCount + 1
                shouldScheduleRetry = true
                tasksMap[fileId] = current.copy(
                    status = DownloadStatus.QUEUED,
                    retryCount = retryAttempt,
                    errorMessage = "Retrying ($retryAttempt/$MAX_AUTO_RETRIES): ${error.message ?: "Temporary error"}",
                )
            } else {
                tasksMap[fileId] = current.copy(
                    status = DownloadStatus.FAILED,
                    errorMessage = error.message ?: "Download failed",
                )
            }
        }
        emitAndPersist(forceImmediate = true, persist = true)

        if (shouldScheduleRetry) {
            retryJobs.remove(fileId)?.cancel()
            retryJobs[fileId] = scope.launch {
                val backoffMs = 2_000L * retryAttempt
                delay(backoffMs)
                val latest = synchronized(tasksLock) { tasksMap[fileId] } ?: return@launch
                if (latest.status == DownloadStatus.QUEUED && backend.isOnline.value) {
                    startBackendDownload(latest)
                }
            }
        }
    }

    private fun handleNetworkLost() {
        var changed = false
        synchronized(tasksLock) {
            tasksMap.forEach { (id, task) ->
                if (task.status == DownloadStatus.DOWNLOADING || task.status == DownloadStatus.QUEUED) {
                    speedTracker.reset(id)
                    tasksMap[id] = task.copy(
                        status = DownloadStatus.WAITING_FOR_NETWORK,
                        speedBytesPerSec = 0.0,
                        throughputMbps = 0.0,
                        etaSeconds = null,
                        hasEnoughSpeedSamples = false,
                    )
                    changed = true
                }
            }
        }
        if (changed) {
            emitAndPersist(forceImmediate = true, persist = true)
        }
    }

    private fun handleNetworkRestored() {
        scope.launch {
            val waiting = synchronized(tasksLock) {
                tasksMap.values.filter { it.status == DownloadStatus.WAITING_FOR_NETWORK }
            }
            for (task in waiting) {
                speedTracker.reset(task.fileId)
                startBackendDownload(task)
            }
        }
    }

    private fun emitAndPersist(forceImmediate: Boolean, persist: Boolean) {
        val snapshot = synchronized(tasksLock) {
            tasksMap.values.sortedByDescending { it.createdAtMs }
        }
        if (persist) {
            store.saveTasks(snapshot)
        }

        val hasActive = snapshot.any { it.status == DownloadStatus.DOWNLOADING || it.status == DownloadStatus.QUEUED }
        onActiveDownloadsChanged(hasActive)

        val nowMs = nanoClock() / 1_000_000L
        val elapsed = nowMs - lastUiEmitMs.get()
        if (forceImmediate || elapsed >= uiEmitIntervalMs || uiEmitIntervalMs <= 0L) {
            pendingUiFlushJob?.cancel()
            lastUiEmitMs.set(nowMs)
            _downloads.value = snapshot
        } else if (pendingUiFlushJob?.isActive != true) {
            pendingUiFlushJob = scope.launch {
                delay((uiEmitIntervalMs - elapsed).coerceAtLeast(16L))
                val latest = synchronized(tasksLock) {
                    tasksMap.values.sortedByDescending { it.createdAtMs }
                }
                lastUiEmitMs.set(nanoClock() / 1_000_000L)
                _downloads.value = latest
            }
        }
    }

    private fun isLocalFilePresent(path: String?): Boolean {
        if (path.isNullOrBlank()) return false
        return runCatching { File(path).exists() }.getOrDefault(false)
    }

    fun shutdown() {
        retryJobs.values.forEach { it.cancel() }
        retryJobs.clear()
        pendingUiFlushJob?.cancel()
        scope.cancel()
    }

    companion object {
        private const val TAG = "DownloadController"
        private const val PRIORITY_DOWNLOAD = 16
        private const val MAX_AUTO_RETRIES = 3
    }
}
