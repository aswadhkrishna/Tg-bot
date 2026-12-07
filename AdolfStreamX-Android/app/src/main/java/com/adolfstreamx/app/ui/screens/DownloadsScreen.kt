package com.adolfstreamx.app.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.SaveAlt
import androidx.compose.material.icons.rounded.WifiOff
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.adolfstreamx.app.data.StreamItem
import com.adolfstreamx.app.download.DownloadFormatters
import com.adolfstreamx.app.download.DownloadStatus
import com.adolfstreamx.app.download.DownloadTask
import com.adolfstreamx.app.ui.formatBytes
import com.adolfstreamx.app.ui.theme.StreamXColors

@Composable
fun DownloadsScreen(
    downloads: List<DownloadTask>,
    cacheSizeBytes: Long,
    onPlayItem: (StreamItem) -> Unit,
    onPauseDownload: (Int) -> Unit,
    onResumeDownload: (Int) -> Unit,
    onExportDownloads: (DownloadTask) -> Unit,
    onCancelAndDelete: (Int) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(StreamXColors.VoidBlack)
            .padding(horizontal = 16.dp)
    ) {
        Spacer(modifier = Modifier.height(14.dp))
        Text(
            text = "Offline Vault",
            style = MaterialTheme.typography.headlineMedium,
        )
        Spacer(modifier = Modifier.height(4.dp))
        val activeCount = downloads.count { it.isActive }
        Text(
            text = "Local TDLib cache: ${formatBytes(cacheSizeBytes)} • ${downloads.size} task(s) ($activeCount active)",
            style = MaterialTheme.typography.bodyMedium,
            color = StreamXColors.MintGlow,
        )
        Spacer(modifier = Modifier.height(14.dp))

        if (downloads.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(
                        modifier = Modifier
                            .size(62.dp)
                            .clip(RoundedCornerShape(18.dp))
                            .background(StreamXColors.DeepEmerald)
                            .border(1.dp, StreamXColors.EmeraldBorder, RoundedCornerShape(18.dp)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Download,
                            contentDescription = null,
                            tint = StreamXColors.NeonEmerald,
                            modifier = Modifier.size(30.dp),
                        )
                    }
                    Spacer(modifier = Modifier.height(14.dp))
                    Text("No Offline Downloads", style = MaterialTheme.typography.titleMedium)
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "Tap the download button on any video or file in Library.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
        } else {
            LazyColumn(
                contentPadding = PaddingValues(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(downloads, key = { it.fileId }) { task ->
                    DownloadTaskCard(
                        task = task,
                        onPlayItem = { onPlayItem(task.toStreamItem()) },
                        onPause = { onPauseDownload(task.fileId) },
                        onResume = { onResumeDownload(task.fileId) },
                        onExport = { onExportDownloads(task) },
                        onDelete = { onCancelAndDelete(task.fileId) },
                    )
                }
            }
        }
    }
}

@Composable
private fun DownloadTaskCard(
    task: DownloadTask,
    onPlayItem: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onExport: () -> Unit,
    onDelete: () -> Unit,
) {
    val statusColor = when (task.status) {
        DownloadStatus.COMPLETED, DownloadStatus.DOWNLOADING -> StreamXColors.NeonEmerald
        DownloadStatus.QUEUED -> StreamXColors.MintGlow
        DownloadStatus.PAUSED, DownloadStatus.WAITING_FOR_NETWORK -> StreamXColors.WarningAmber
        DownloadStatus.FAILED -> StreamXColors.DangerRed
    }

    val statusIcon = when (task.status) {
        DownloadStatus.COMPLETED -> Icons.Rounded.CheckCircle
        DownloadStatus.WAITING_FOR_NETWORK -> Icons.Rounded.WifiOff
        DownloadStatus.FAILED -> Icons.Rounded.ErrorOutline
        DownloadStatus.PAUSED -> Icons.Rounded.Pause
        else -> Icons.Rounded.Download
    }

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = StreamXColors.CardSurface,
        border = BorderStroke(1.dp, StreamXColors.EmeraldBorder),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = statusIcon,
                    contentDescription = task.status.label,
                    tint = statusColor,
                    modifier = Modifier.size(22.dp),
                )
                Spacer(modifier = Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "${task.status.label}: ${task.fileName}",
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (task.title != task.fileName && task.title.isNotBlank()) {
                        Text(
                            text = task.title,
                            style = MaterialTheme.typography.labelMedium,
                            color = StreamXColors.TextMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                if (task.isPlayableMedia) {
                    IconButton(onClick = onPlayItem) {
                        Icon(
                            imageVector = Icons.Rounded.PlayArrow,
                            contentDescription = "Play",
                            tint = StreamXColors.NeonEmerald,
                        )
                    }
                }

                when (task.status) {
                    DownloadStatus.DOWNLOADING,
                    DownloadStatus.QUEUED,
                    DownloadStatus.WAITING_FOR_NETWORK -> {
                        IconButton(onClick = onPause) {
                            Icon(
                                imageVector = Icons.Rounded.Pause,
                                contentDescription = "Pause",
                                tint = StreamXColors.WarningAmber,
                            )
                        }
                    }
                    DownloadStatus.PAUSED -> {
                        IconButton(onClick = onResume) {
                            Icon(
                                imageVector = Icons.Rounded.Download,
                                contentDescription = "Resume",
                                tint = StreamXColors.NeonEmerald,
                            )
                        }
                    }
                    DownloadStatus.FAILED -> {
                        IconButton(onClick = onResume) {
                            Icon(
                                imageVector = Icons.Rounded.Refresh,
                                contentDescription = "Retry",
                                tint = StreamXColors.NeonEmerald,
                            )
                        }
                    }
                    DownloadStatus.COMPLETED -> {
                        IconButton(onClick = onExport) {
                            Icon(
                                imageVector = Icons.Rounded.SaveAlt,
                                contentDescription = "Save to Downloads",
                                tint = StreamXColors.MintGlow,
                            )
                        }
                    }
                }

                IconButton(onClick = onDelete) {
                    Icon(
                        imageVector = Icons.Rounded.DeleteOutline,
                        contentDescription = "Cancel and delete",
                        tint = StreamXColors.DangerRed,
                    )
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            val totalText = if (task.hasKnownSize) formatBytes(task.sizeBytes) else "Unknown size"
            MetricLine(
                label = "Progress",
                value = "${formatBytes(task.downloadedBytes)} / $totalText",
                valueColor = StreamXColors.TextPrimary,
            )
            MetricLine(
                label = "Completed",
                value = DownloadFormatters.formatPercent(task),
                valueColor = statusColor,
            )

            if (task.status != DownloadStatus.COMPLETED) {
                MetricLine(
                    label = "Speed",
                    value = DownloadFormatters.formatSpeed(task),
                    valueColor = statusColor,
                )
                MetricLine(
                    label = "Network throughput",
                    value = DownloadFormatters.formatThroughputMbps(task),
                    valueColor = StreamXColors.MintGlow,
                )
                MetricLine(
                    label = "Estimated remaining",
                    value = DownloadFormatters.formatEta(task),
                    valueColor = StreamXColors.TextSecondary,
                )
            }

            if (!task.errorMessage.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = task.errorMessage,
                    style = MaterialTheme.typography.labelMedium,
                    color = if (task.status == DownloadStatus.FAILED) StreamXColors.DangerRed else StreamXColors.WarningAmber,
                )
            }

            if (task.status != DownloadStatus.COMPLETED) {
                Spacer(modifier = Modifier.height(8.dp))
                if (task.hasKnownSize) {
                    LinearProgressIndicator(
                        progress = { task.progressFraction },
                        color = statusColor,
                        trackColor = StreamXColors.ObsidianSurface,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(5.dp)
                            .clip(CircleShape),
                    )
                } else if (task.status == DownloadStatus.DOWNLOADING || task.status == DownloadStatus.QUEUED) {
                    LinearProgressIndicator(
                        color = statusColor,
                        trackColor = StreamXColors.ObsidianSurface,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(5.dp)
                            .clip(CircleShape),
                    )
                }
            }
        }
    }
}

@Composable
private fun MetricLine(
    label: String,
    value: String,
    valueColor: androidx.compose.ui.graphics.Color,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 1.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = StreamXColors.TextMuted,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            color = valueColor,
        )
    }
}
