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
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SaveAlt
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.adolfstreamx.app.data.StreamItem
import com.adolfstreamx.app.ui.formatBytes
import com.adolfstreamx.app.ui.theme.StreamXColors

@Composable
fun DownloadsScreen(
    downloads: List<StreamItem>,
    cacheSizeBytes: Long,
    onPlayItem: (StreamItem) -> Unit,
    onStartDownload: (StreamItem) -> Unit,
    onPauseDownload: (Int) -> Unit,
    onExportDownloads: (StreamItem) -> Unit,
    onDeleteLocal: (Int) -> Unit,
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
        Text(
            text = "Local TDLib cache: ${formatBytes(cacheSizeBytes)}",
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
                items(downloads, key = { it.fileId }) { item ->
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = StreamXColors.CardSurface,
                        border = BorderStroke(1.dp, StreamXColors.EmeraldBorder),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.padding(14.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    imageVector = if (item.isCompleted) Icons.Rounded.CheckCircle else Icons.Rounded.Download,
                                    contentDescription = null,
                                    tint = StreamXColors.NeonEmerald,
                                    modifier = Modifier.size(22.dp),
                                )
                                Spacer(modifier = Modifier.width(10.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = item.title,
                                        style = MaterialTheme.typography.titleMedium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = "${formatBytes(item.downloadedBytes)} / ${formatBytes(item.sizeBytes)}",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = StreamXColors.TextSecondary,
                                    )
                                }

                                if (item.isPlayableMedia) {
                                    IconButton(onClick = { onPlayItem(item) }) {
                                        Icon(
                                            imageVector = Icons.Rounded.PlayArrow,
                                            contentDescription = "Play",
                                            tint = StreamXColors.NeonEmerald,
                                        )
                                    }
                                }

                                if (item.isDownloading) {
                                    IconButton(onClick = { onPauseDownload(item.fileId) }) {
                                        Icon(
                                            imageVector = Icons.Rounded.Pause,
                                            contentDescription = "Pause",
                                            tint = StreamXColors.WarningAmber,
                                        )
                                    }
                                } else if (!item.isCompleted) {
                                    IconButton(onClick = { onStartDownload(item) }) {
                                        Icon(
                                            imageVector = Icons.Rounded.Download,
                                            contentDescription = "Resume",
                                            tint = StreamXColors.NeonEmerald,
                                        )
                                    }
                                } else {
                                    IconButton(onClick = { onExportDownloads(item) }) {
                                        Icon(
                                            imageVector = Icons.Rounded.SaveAlt,
                                            contentDescription = "Save to Downloads",
                                            tint = StreamXColors.MintGlow,
                                        )
                                    }
                                }

                                IconButton(onClick = { onDeleteLocal(item.fileId) }) {
                                    Icon(
                                        imageVector = Icons.Rounded.DeleteOutline,
                                        contentDescription = "Delete local copy",
                                        tint = StreamXColors.DangerRed,
                                    )
                                }
                            }

                            if (!item.isCompleted) {
                                Spacer(modifier = Modifier.height(8.dp))
                                LinearProgressIndicator(
                                    progress = { item.progressFraction },
                                    color = StreamXColors.NeonEmerald,
                                    trackColor = StreamXColors.ObsidianSurface,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(4.dp)
                                        .clip(CircleShape),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
