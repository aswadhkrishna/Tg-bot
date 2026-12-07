package com.adolfstreamx.app.download

import com.adolfstreamx.app.data.MediaKind
import com.adolfstreamx.app.data.StreamItem
import java.util.Locale
import kotlin.math.roundToInt

enum class DownloadStatus(val label: String) {
    QUEUED("Queued"),
    DOWNLOADING("Downloading"),
    PAUSED("Paused"),
    WAITING_FOR_NETWORK("Waiting for network"),
    FAILED("Failed"),
    COMPLETED("Completed"),
}

data class DownloadTask(
    val fileId: Int,
    val chatId: Long,
    val messageId: Long,
    val title: String,
    val fileName: String,
    val mimeType: String,
    val sizeBytes: Long,
    val durationSec: Int = 0,
    val width: Int = 0,
    val height: Int = 0,
    val kind: MediaKind = MediaKind.DOCUMENT,
    val thumbnailPath: String? = null,
    val localPath: String? = null,
    val downloadedBytes: Long = 0L,
    val status: DownloadStatus = DownloadStatus.QUEUED,
    val errorMessage: String? = null,
    val createdAtMs: Long = System.currentTimeMillis(),
    val speedBytesPerSec: Double = 0.0,
    val throughputMbps: Double = 0.0,
    val etaSeconds: Long? = null,
    val hasEnoughSpeedSamples: Boolean = false,
    val retryCount: Int = 0,
) {
    val hasKnownSize: Boolean
        get() = sizeBytes > 0L

    val progressFraction: Float
        get() = if (sizeBytes > 0L) {
            (downloadedBytes.toDouble() / sizeBytes.toDouble()).toFloat().coerceIn(0f, 1f)
        } else {
            0f
        }

    val progressPercent: Double
        get() = if (sizeBytes > 0L) {
            ((downloadedBytes.toDouble() / sizeBytes.toDouble()) * 100.0).coerceIn(0.0, 100.0)
        } else {
            0.0
        }

    val isActive: Boolean
        get() = status == DownloadStatus.DOWNLOADING ||
            status == DownloadStatus.QUEUED ||
            status == DownloadStatus.WAITING_FOR_NETWORK

    val isPlayableMedia: Boolean
        get() = kind == MediaKind.VIDEO ||
            kind == MediaKind.AUDIO ||
            kind == MediaKind.ANIMATION ||
            mimeType.startsWith("video/", ignoreCase = true) ||
            mimeType.startsWith("audio/", ignoreCase = true)

    fun toStreamItem(): StreamItem = StreamItem(
        messageId = messageId,
        chatId = chatId,
        fileId = fileId,
        title = title,
        fileName = fileName,
        mimeType = mimeType,
        sizeBytes = sizeBytes,
        durationSec = durationSec,
        width = width,
        height = height,
        kind = kind,
        supportsStreaming = true,
        thumbnailPath = thumbnailPath,
        localPath = localPath,
        downloadedBytes = downloadedBytes,
        isDownloading = status == DownloadStatus.DOWNLOADING,
        isCompleted = status == DownloadStatus.COMPLETED,
    )
}

object DownloadFormatters {

    fun formatPercent(task: DownloadTask): String {
        if (!task.hasKnownSize) return "Unknown"
        return String.format(Locale.US, "%.1f%%", task.progressPercent)
    }

    fun formatSpeed(task: DownloadTask): String {
        return when (task.status) {
            DownloadStatus.PAUSED -> "Paused"
            DownloadStatus.WAITING_FOR_NETWORK -> "Waiting for network"
            DownloadStatus.FAILED -> "Failed"
            DownloadStatus.COMPLETED -> "Completed"
            DownloadStatus.QUEUED -> "Calculating..."
            DownloadStatus.DOWNLOADING -> {
                if (!task.hasEnoughSpeedSamples) {
                    "Calculating..."
                } else {
                    formatBytesPerSec(task.speedBytesPerSec)
                }
            }
        }
    }

    fun formatThroughputMbps(task: DownloadTask): String {
        return when (task.status) {
            DownloadStatus.PAUSED -> "Paused"
            DownloadStatus.WAITING_FOR_NETWORK -> "Waiting for network"
            DownloadStatus.FAILED -> "Unavailable"
            DownloadStatus.COMPLETED -> "0.0 Mbps"
            DownloadStatus.QUEUED -> "Calculating..."
            DownloadStatus.DOWNLOADING -> {
                if (!task.hasEnoughSpeedSamples) {
                    "Calculating..."
                } else {
                    val safe = if (task.throughputMbps.isFinite()) task.throughputMbps.coerceAtLeast(0.0) else 0.0
                    String.format(Locale.US, "%.1f Mbps", safe)
                }
            }
        }
    }

    fun formatEta(task: DownloadTask): String {
        return when (task.status) {
            DownloadStatus.PAUSED -> "Paused"
            DownloadStatus.WAITING_FOR_NETWORK -> "Waiting for network"
            DownloadStatus.FAILED -> "Unknown"
            DownloadStatus.COMPLETED -> "0s"
            DownloadStatus.QUEUED -> "Calculating..."
            DownloadStatus.DOWNLOADING -> {
                if (!task.hasEnoughSpeedSamples) {
                    "Calculating..."
                } else {
                    val eta = task.etaSeconds
                    if (eta == null || !task.hasKnownSize || eta < 0L) {
                        "Unknown"
                    } else {
                        formatEtaSeconds(eta)
                    }
                }
            }
        }
    }

    fun formatBytesPerSec(bytesPerSec: Double): String {
        val safe = if (bytesPerSec.isFinite()) bytesPerSec.coerceAtLeast(0.0) else 0.0
        return when {
            safe >= 1_000_000.0 -> String.format(Locale.US, "%.2f MB/s", safe / 1_000_000.0)
            safe >= 1_000.0 -> String.format(Locale.US, "%.1f KB/s", safe / 1_000.0)
            else -> "${safe.roundToInt()} B/s"
        }
    }

    fun formatEtaSeconds(seconds: Long): String {
        if (seconds < 0L) return "Unknown"
        if (seconds == 0L) return "< 1s"
        val days = seconds / 86_400L
        val hrs = (seconds % 86_400L) / 3_600L
        val mins = (seconds % 3_600L) / 60L
        val secs = seconds % 60L
        return when {
            days > 0L -> "${days}d ${hrs}h"
            hrs > 0L -> "${hrs}h ${mins}m"
            mins > 0L -> "${mins}m ${secs}s"
            else -> "${secs}s"
        }
    }
}
