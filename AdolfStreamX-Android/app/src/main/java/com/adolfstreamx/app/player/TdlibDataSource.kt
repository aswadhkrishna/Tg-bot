package com.adolfstreamx.app.player

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import kotlinx.coroutines.runBlocking
import java.io.EOFException
import java.io.IOException
import java.io.RandomAccessFile
import kotlin.math.min

@UnstableApi
class TdlibDataSource(
    private val coordinator: TdlibStreamCoordinator,
) : BaseDataSource(/* isNetwork = */ true) {

    class Factory(private val coordinator: TdlibStreamCoordinator) : DataSource.Factory {
        override fun createDataSource(): DataSource = TdlibDataSource(coordinator)
    }

    private var dataSpec: DataSpec? = null
    private var fileId: Int = 0
    private var totalSize: Long = 0L
    private var currentPosition: Long = 0L
    private var bytesRemaining: Long = 0L
    private var requestedLength: Long = C.LENGTH_UNSET.toLong()
    private var opened = false
    private var readerAcquired = false
    private var randomAccessFile: RandomAccessFile? = null
    private var localPath: String? = null

    override fun open(dataSpec: DataSpec): Long {
        this.dataSpec = dataSpec
        val uri = dataSpec.uri
        if (uri.scheme != SCHEME_TDLIB) {
            throw IOException("Unsupported URI scheme: ${uri.scheme}")
        }
        fileId = uri.lastPathSegment?.toIntOrNull()
            ?: throw IOException("Invalid TDLib fileId in URI: $uri")
        totalSize = uri.getQueryParameter("size")?.toLongOrNull() ?: 0L

        transferInitializing(dataSpec)

        val initialFile = runBlocking { coordinator.getFileInfo(fileId) }
        if (totalSize <= 0L && initialFile != null) {
            totalSize = maxOf(initialFile.size, initialFile.expectedSize)
        }
        if (totalSize <= 0L) {
            throw IOException("Unknown file size for TDLib file $fileId")
        }

        currentPosition = dataSpec.position
        if (currentPosition < 0L || currentPosition > totalSize) {
            throw IOException("Position $currentPosition out of range 0..$totalSize")
        }

        requestedLength = dataSpec.length
        bytesRemaining = if (requestedLength != C.LENGTH_UNSET.toLong()) {
            min(requestedLength, totalSize - currentPosition)
        } else {
            totalSize - currentPosition
        }

        val initialPath = initialFile?.local?.path?.takeIf { it.isNotBlank() }
        if (initialPath != null) {
            localPath = initialPath
        }

        coordinator.acquireReader(fileId)
        readerAcquired = true

        try {
            if (bytesRemaining > 0L) {
                runBlocking {
                    val updated = coordinator.ensureWindowRequested(
                        fileId = fileId,
                        position = currentPosition,
                        totalSize = totalSize,
                        requestedLength = bytesRemaining,
                    )
                    val updatedPath = updated?.local?.path?.takeIf { it.isNotBlank() }
                    if (updatedPath != null) {
                        localPath = updatedPath
                    }
                }
            }
        } catch (t: Throwable) {
            releaseReaderIfNeeded()
            throw t
        }

        opened = true
        transferStarted(dataSpec)
        return bytesRemaining
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (bytesRemaining == 0L) return C.RESULT_END_OF_INPUT

        val targetRead = min(length.toLong(), bytesRemaining).toInt()
        val available = runBlocking {
            coordinator.waitForAvailableBytes(
                fileId = fileId,
                position = currentPosition,
                totalSize = totalSize,
                requestedLength = bytesRemaining,
            )
        }
        if (available <= 0L) {
            throw EOFException("Timed out waiting for Telegram media bytes at $currentPosition")
        }

        // Non-blocking adaptive prefetch when approaching the contiguous downloaded frontier.
        coordinator.triggerPrefetchIfNeededAsync(
            fileId = fileId,
            currentPosition = currentPosition,
            availableAhead = available,
            totalSize = totalSize,
        )

        val raf = ensureRandomAccessFile()
        raf.seek(currentPosition)
        val toRead = min(targetRead.toLong(), available).toInt()
        val bytesRead = raf.read(buffer, offset, toRead)
        if (bytesRead <= 0) {
            // File may have been rotated/re-opened or TDLib hasn't flushed yet; refresh handle once.
            closeRafQuietly()
            val refreshedRaf = ensureRandomAccessFile()
            refreshedRaf.seek(currentPosition)
            val retryRead = refreshedRaf.read(buffer, offset, toRead)
            if (retryRead <= 0) {
                return C.RESULT_END_OF_INPUT
            }
            currentPosition += retryRead
            bytesRemaining -= retryRead
            coordinator.recordBytesRead(fileId, retryRead)
            bytesTransferred(retryRead)
            return retryRead
        }

        currentPosition += bytesRead
        bytesRemaining -= bytesRead
        coordinator.recordBytesRead(fileId, bytesRead)
        bytesTransferred(bytesRead)
        return bytesRead
    }

    private fun ensureRandomAccessFile(): RandomAccessFile {
        val currentPath = coordinator.currentLocalPath(fileId) ?: localPath
        if (currentPath != null && currentPath != localPath) {
            closeRafQuietly()
            localPath = currentPath
        }
        randomAccessFile?.let { return it }

        val path = currentPath
            ?: runBlocking { coordinator.getFileInfo(fileId)?.local?.path?.takeIf { it.isNotBlank() } }
            ?: throw IOException("Local TDLib file path not yet initialized for fileId=$fileId")
        localPath = path
        return RandomAccessFile(path, "r").also { randomAccessFile = it }
    }

    private fun closeRafQuietly() {
        try {
            randomAccessFile?.close()
        } catch (_: IOException) {
        } finally {
            randomAccessFile = null
        }
    }

    private fun releaseReaderIfNeeded() {
        if (readerAcquired) {
            readerAcquired = false
            coordinator.releaseReader(fileId)
        }
    }

    override fun getUri(): Uri? = dataSpec?.uri

    override fun close() {
        closeRafQuietly()
        releaseReaderIfNeeded()
        if (opened) {
            opened = false
            transferEnded()
        }
        dataSpec = null
    }

    companion object {
        const val SCHEME_TDLIB = "tdlib"

        fun buildUri(fileId: Int, sizeBytes: Long): Uri {
            return Uri.Builder()
                .scheme(SCHEME_TDLIB)
                .authority("file")
                .appendPath(fileId.toString())
                .appendQueryParameter("size", sizeBytes.toString())
                .build()
        }
    }
}
