package com.adolfstreamx.app.player

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import com.adolfstreamx.app.tdlib.TdlibManager
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import java.io.EOFException
import java.io.IOException
import java.io.RandomAccessFile
import kotlin.math.min

@UnstableApi
class TdlibDataSource(
    private val tdlibManager: TdlibManager,
) : BaseDataSource(/* isNetwork = */ true) {

    class Factory(private val tdlibManager: TdlibManager) : DataSource.Factory {
        override fun createDataSource(): DataSource = TdlibDataSource(tdlibManager)
    }

    private var dataSpec: DataSpec? = null
    private var fileId: Int = 0
    private var totalSize: Long = 0L
    private var currentPosition: Long = 0L
    private var bytesRemaining: Long = 0L
    private var opened = false
    private var randomAccessFile: RandomAccessFile? = null
    private var localPath: String? = null
    private var requestedUntil: Long = 0L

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

        val initialFile = runBlocking { tdlibManager.getFile(fileId) }
        if (totalSize <= 0L && initialFile != null) {
            totalSize = maxOf(initialFile.size, initialFile.expectedSize)
        }
        if (totalSize <= 0L) {
            throw IOException("Unknown file size for TDLib file $fileId")
        }

        currentPosition = dataSpec.position
        if (currentPosition > totalSize) {
            throw IOException("Position $currentPosition exceeds size $totalSize")
        }

        bytesRemaining = if (dataSpec.length != C.LENGTH_UNSET.toLong()) {
            dataSpec.length
        } else {
            totalSize - currentPosition
        }

        val initialPath = initialFile?.local?.path?.takeIf { it.isNotBlank() }
        if (initialPath != null) {
            localPath = initialPath
        }

        // Request initial 4 MB progressive window starting at seek offset.
        val windowLimit = min(STREAM_WINDOW_BYTES, totalSize - currentPosition)
        if (windowLimit > 0L) {
            requestedUntil = currentPosition + windowLimit
            runBlocking {
                val updated = tdlibManager.requestStreamChunk(fileId, currentPosition, windowLimit)
                val updatedPath = updated?.local?.path?.takeIf { it.isNotBlank() }
                if (updatedPath != null) {
                    localPath = updatedPath
                }
            }
        }

        opened = true
        transferStarted(dataSpec)
        return bytesRemaining
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (bytesRemaining == 0L) return C.RESULT_END_OF_INPUT

        val targetRead = min(length.toLong(), bytesRemaining).toInt()
        val available = waitForAvailableBytes(currentPosition)
        if (available <= 0L) {
            throw EOFException("Timed out waiting for Telegram media bytes at $currentPosition")
        }

        // Prefetch next 4 MB window before playback catches up to requestedUntil.
        if (currentPosition + PREFETCH_TRIGGER_BYTES >= requestedUntil && requestedUntil < totalSize) {
            val nextStart = requestedUntil
            val nextLimit = min(STREAM_WINDOW_BYTES, totalSize - nextStart)
            if (nextLimit > 0L) {
                requestedUntil = nextStart + nextLimit
                runBlocking {
                    tdlibManager.requestStreamChunk(fileId, nextStart, nextLimit)
                }
            }
        }

        val raf = ensureRandomAccessFile()
        raf.seek(currentPosition)
        val toRead = min(targetRead.toLong(), available).toInt()
        val bytesRead = raf.read(buffer, offset, toRead)
        if (bytesRead <= 0) {
            return C.RESULT_END_OF_INPUT
        }

        currentPosition += bytesRead
        bytesRemaining -= bytesRead
        bytesTransferred(bytesRead)
        return bytesRead
    }

    private fun waitForAvailableBytes(position: Long): Long = runBlocking {
        val deadline = System.currentTimeMillis() + READ_TIMEOUT_MS
        while (System.currentTimeMillis() < deadline) {
            val prefix = tdlibManager.getDownloadedPrefixSize(fileId, position)
            if (prefix > 0L) {
                if (localPath == null) {
                    localPath = tdlibManager.getFile(fileId)?.local?.path?.takeIf { it.isNotBlank() }
                }
                if (localPath != null) {
                    return@runBlocking prefix
                }
            }

            // Ensure TDLib has an active download covering this offset.
            val window = min(STREAM_WINDOW_BYTES, totalSize - position)
            if (window > 0L && position >= requestedUntil) {
                requestedUntil = position + window
                tdlibManager.requestStreamChunk(fileId, position, window)
            }

            withTimeoutOrNull(600L) {
                tdlibManager.fileUpdates
                    .filter { it.id == fileId }
                    .first()
            } ?: delay(120L)
        }
        0L
    }

    private fun ensureRandomAccessFile(): RandomAccessFile {
        randomAccessFile?.let { return it }
        val path = localPath
            ?: runBlocking { tdlibManager.getFile(fileId)?.local?.path?.takeIf { it.isNotBlank() } }
            ?: throw IOException("Local TDLib file path not yet initialized")
        localPath = path
        return RandomAccessFile(path, "r").also { randomAccessFile = it }
    }

    override fun getUri(): Uri? = dataSpec?.uri

    override fun close() {
        try {
            randomAccessFile?.close()
        } catch (_: IOException) {
        } finally {
            randomAccessFile = null
        }
        if (opened) {
            opened = false
            tdlibManager.cancelStreamDownloadIfNeeded(fileId)
            transferEnded()
        }
        dataSpec = null
    }

    companion object {
        const val SCHEME_TDLIB = "tdlib"
        private const val STREAM_WINDOW_BYTES = 4L * 1024L * 1024L
        private const val PREFETCH_TRIGGER_BYTES = 1536L * 1024L
        private const val READ_TIMEOUT_MS = 30_000L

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
