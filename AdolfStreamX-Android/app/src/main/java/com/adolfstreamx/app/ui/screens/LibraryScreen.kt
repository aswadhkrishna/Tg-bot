package com.adolfstreamx.app.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AudioFile
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CloudDone
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.CloudUpload
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.SaveAlt
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SmartToy
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.adolfstreamx.app.data.ChatSource
import com.adolfstreamx.app.data.MediaFilter
import com.adolfstreamx.app.data.MediaKind
import com.adolfstreamx.app.data.StreamItem
import com.adolfstreamx.app.data.UploadTaskState
import com.adolfstreamx.app.download.DownloadFormatters
import com.adolfstreamx.app.download.DownloadStatus
import com.adolfstreamx.app.download.DownloadTask
import com.adolfstreamx.app.ui.formatBytes
import com.adolfstreamx.app.ui.formatDuration
import com.adolfstreamx.app.ui.formatEpochDate
import com.adolfstreamx.app.ui.theme.StreamXColors
import java.io.File

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(
    activeChatId: Long,
    activeChatTitle: String,
    chatSources: List<ChatSource>,
    items: List<StreamItem>,
    downloadTasks: List<DownloadTask>,
    selectedFilter: MediaFilter,
    searchQuery: String,
    isLoading: Boolean,
    error: String?,
    hasMore: Boolean,
    isOnline: Boolean,
    uploadState: UploadTaskState?,
    onSelectFilter: (MediaFilter) -> Unit,
    onSearchQueryChange: (String) -> Unit,
    onSearchSubmit: () -> Unit,
    onRefresh: () -> Unit,
    onLoadMore: () -> Unit,
    onSelectSource: (ChatSource) -> Unit,
    onRefreshSources: () -> Unit,
    onUploadUri: (android.net.Uri) -> Unit,
    onDismissUpload: () -> Unit,
    onPlayItem: (StreamItem) -> Unit,
    onStartDownload: (StreamItem) -> Unit,
    onPauseDownload: (Int) -> Unit,
    onExportDownloads: (StreamItem) -> Unit,
    onDeleteLocal: (Int) -> Unit,
    onDeleteRemote: (StreamItem) -> Unit,
) {
    var showSourceSheet by remember { mutableStateOf(false) }
    var selectedDetailItem by remember { mutableStateOf<StreamItem?>(null) }
    val taskByFileId = remember(downloadTasks) { downloadTasks.associateBy { it.fileId } }

    val filePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            onUploadUri(uri)
        }
    }

    Scaffold(
        containerColor = StreamXColors.VoidBlack,
        floatingActionButton = {
            FloatingActionButton(
                onClick = { filePicker.launch(arrayOf("*/*")) },
                containerColor = StreamXColors.NeonEmerald,
                contentColor = StreamXColors.VoidBlack,
                shape = RoundedCornerShape(18.dp),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = "Upload")
                    Text("Upload", fontWeight = FontWeight.Bold)
                }
            }
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(bottom = innerPadding.calculateBottomPadding())
                .background(StreamXColors.VoidBlack)
        ) {
            // Top bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Adolf-StreamX",
                        style = MaterialTheme.typography.titleLarge,
                        color = StreamXColors.TextPrimary,
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Surface(
                        shape = CircleShape,
                        color = StreamXColors.DeepEmerald,
                        border = BorderStroke(1.dp, StreamXColors.NeonEmerald.copy(alpha = 0.4f)),
                        modifier = Modifier.clickable {
                            onRefreshSources()
                            showSourceSheet = true
                        },
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.FolderOpen,
                                contentDescription = null,
                                tint = StreamXColors.NeonEmerald,
                                modifier = Modifier.size(14.dp),
                            )
                            Text(
                                text = activeChatTitle,
                                style = MaterialTheme.typography.labelMedium,
                                color = StreamXColors.MintGlow,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Icon(
                                imageVector = Icons.Rounded.ExpandMore,
                                contentDescription = "Switch source",
                                tint = StreamXColors.MintGlow,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                }

                IconButton(onClick = onRefresh) {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = "Refresh",
                        tint = StreamXColors.NeonEmerald,
                    )
                }
            }

            if (!isOnline) {
                Surface(
                    color = StreamXColors.WarningAmber.copy(alpha = 0.14f),
                    border = BorderStroke(1.dp, StreamXColors.WarningAmber.copy(alpha = 0.35f)),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.CloudOff,
                            contentDescription = null,
                            tint = StreamXColors.WarningAmber,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = "Offline — cached downloads remain playable",
                            style = MaterialTheme.typography.labelMedium,
                            color = StreamXColors.WarningAmber,
                        )
                    }
                }
            }

            if (uploadState != null) {
                UploadProgressBanner(
                    state = uploadState,
                    onDismiss = onDismissUpload,
                )
            }

            // Search bar
            OutlinedTextField(
                value = searchQuery,
                onValueChange = onSearchQueryChange,
                placeholder = {
                    Text("Search files in $activeChatTitle...", color = StreamXColors.TextMuted)
                },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Rounded.Search,
                        contentDescription = null,
                        tint = StreamXColors.TextSecondary,
                    )
                },
                trailingIcon = {
                    if (searchQuery.isNotEmpty()) {
                        IconButton(onClick = {
                            onSearchQueryChange("")
                            onSearchSubmit()
                        }) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = "Clear",
                                tint = StreamXColors.TextSecondary,
                            )
                        }
                    }
                },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { onSearchSubmit() }),
                shape = RoundedCornerShape(16.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = StreamXColors.NeonEmerald,
                    unfocusedBorderColor = StreamXColors.EmeraldBorder,
                    focusedContainerColor = StreamXColors.CardSurface,
                    unfocusedContainerColor = StreamXColors.CardSurface,
                    focusedTextColor = StreamXColors.TextPrimary,
                    unfocusedTextColor = StreamXColors.TextPrimary,
                    cursorColor = StreamXColors.NeonEmerald,
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp),
            )

            // Filter chips
            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(MediaFilter.entries) { filter ->
                    val selected = filter == selectedFilter
                    FilterChip(
                        selected = selected,
                        onClick = { onSelectFilter(filter) },
                        label = {
                            Text(
                                text = filter.label,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                            )
                        },
                        colors = FilterChipDefaults.filterChipColors(
                            containerColor = StreamXColors.CardSurface,
                            labelColor = StreamXColors.TextSecondary,
                            selectedContainerColor = StreamXColors.NeonEmerald,
                            selectedLabelColor = StreamXColors.VoidBlack,
                        ),
                        border = FilterChipDefaults.filterChipBorder(
                            enabled = true,
                            selected = selected,
                            borderColor = StreamXColors.EmeraldBorder,
                            selectedBorderColor = StreamXColors.NeonEmerald,
                        ),
                    )
                }
            }

            // Content
            when {
                isLoading && items.isEmpty() -> {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            CircularProgressIndicator(
                                color = StreamXColors.NeonEmerald,
                                trackColor = StreamXColors.DeepEmerald,
                            )
                            Spacer(modifier = Modifier.height(14.dp))
                            Text(
                                text = "Loading Telegram media...",
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                    }
                }

                error != null && items.isEmpty() -> {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Column(
                            modifier = Modifier.padding(24.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Text(
                                text = "Could not load library",
                                style = MaterialTheme.typography.titleMedium,
                                color = StreamXColors.DangerRed,
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = error,
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            Spacer(modifier = Modifier.height(14.dp))
                            Button(
                                onClick = onRefresh,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = StreamXColors.NeonEmerald,
                                    contentColor = StreamXColors.VoidBlack,
                                ),
                            ) {
                                Text("Retry", fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }

                items.isEmpty() -> {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Column(
                            modifier = Modifier.padding(28.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(64.dp)
                                    .clip(RoundedCornerShape(18.dp))
                                    .background(StreamXColors.DeepEmerald)
                                    .border(1.dp, StreamXColors.EmeraldBorder, RoundedCornerShape(18.dp)),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.CloudUpload,
                                    contentDescription = null,
                                    tint = StreamXColors.NeonEmerald,
                                    modifier = Modifier.size(32.dp),
                                )
                            }
                            Spacer(modifier = Modifier.height(14.dp))
                            Text(
                                text = "No media in $activeChatTitle",
                                style = MaterialTheme.typography.titleMedium,
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = "Tap Upload to send files directly to Telegram, or switch chat source above.",
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                    }
                }

                else -> {
                    LazyColumn(
                        contentPadding = PaddingValues(
                            start = 16.dp,
                            end = 16.dp,
                            top = 6.dp,
                            bottom = 92.dp,
                        ),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        items(items, key = { it.messageId }) { item ->
                            val task = taskByFileId[item.fileId]
                            MediaItemCard(
                                item = item,
                                task = task,
                                onPrimaryClick = {
                                    if (item.isPlayableMedia) onPlayItem(item)
                                    else selectedDetailItem = item
                                },
                                onDownloadClick = {
                                    val isActivelyDownloading = task?.isActive == true || item.isDownloading
                                    val isDone = task?.status == DownloadStatus.COMPLETED || item.isCompleted
                                    if (isActivelyDownloading) onPauseDownload(item.fileId)
                                    else if (isDone) selectedDetailItem = item
                                    else onStartDownload(item)
                                },
                                onMoreClick = { selectedDetailItem = item },
                            )
                        }

                        if (hasMore) {
                            item(key = "load_more") {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 8.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    if (isLoading) {
                                        CircularProgressIndicator(
                                            color = StreamXColors.NeonEmerald,
                                            modifier = Modifier.size(26.dp),
                                        )
                                    } else {
                                        OutlinedButton(
                                            onClick = onLoadMore,
                                            border = BorderStroke(1.dp, StreamXColors.EmeraldBorder),
                                            shape = RoundedCornerShape(12.dp),
                                        ) {
                                            Text(
                                                text = "Load Older Files",
                                                color = StreamXColors.MintGlow,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showSourceSheet) {
        ModalBottomSheet(
            onDismissRequest = { showSourceSheet = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = StreamXColors.ObsidianSurface,
            contentColor = StreamXColors.TextPrimary,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp)
                    .padding(bottom = 26.dp)
            ) {
                Text(
                    text = "Select Telegram Source",
                    style = MaterialTheme.typography.titleLarge,
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "Files stream directly from Telegram to your phone with 0 server bandwidth.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Spacer(modifier = Modifier.height(14.dp))

                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.height(340.dp),
                ) {
                    items(chatSources, key = { it.chatId }) { source ->
                        val selected = source.chatId == activeChatId
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = if (selected) StreamXColors.DeepEmerald else StreamXColors.CardSurface,
                            border = BorderStroke(
                                1.dp,
                                if (selected) StreamXColors.NeonEmerald else StreamXColors.EmeraldBorder
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    onSelectSource(source)
                                    showSourceSheet = false
                                },
                        ) {
                            Row(
                                modifier = Modifier.padding(14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    imageVector = when {
                                        source.isSavedMessages -> Icons.Rounded.Bookmark
                                        source.isBot -> Icons.Rounded.SmartToy
                                        else -> Icons.Rounded.FolderOpen
                                    },
                                    contentDescription = null,
                                    tint = if (selected) StreamXColors.NeonEmerald else StreamXColors.TextSecondary,
                                    modifier = Modifier.size(22.dp),
                                )
                                Spacer(modifier = Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = source.title,
                                        style = MaterialTheme.typography.titleMedium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = source.subtitle,
                                        style = MaterialTheme.typography.labelMedium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                if (selected) {
                                    Icon(
                                        imageVector = Icons.Rounded.CheckCircle,
                                        contentDescription = null,
                                        tint = StreamXColors.NeonEmerald,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    selectedDetailItem?.let { current ->
        val freshItem = items.find { it.messageId == current.messageId } ?: current
        ModalBottomSheet(
            onDismissRequest = { selectedDetailItem = null },
            containerColor = StreamXColors.ObsidianSurface,
            contentColor = StreamXColors.TextPrimary,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = freshItem.title,
                    style = MaterialTheme.typography.titleLarge,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "${freshItem.fileName} • ${formatBytes(freshItem.sizeBytes)} • ${freshItem.mimeType}",
                    style = MaterialTheme.typography.bodyMedium,
                )

                if (freshItem.isPlayableMedia) {
                    Button(
                        onClick = {
                            selectedDetailItem = null
                            onPlayItem(freshItem)
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = StreamXColors.NeonEmerald,
                            contentColor = StreamXColors.VoidBlack,
                        ),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp),
                    ) {
                        Icon(Icons.Rounded.PlayArrow, contentDescription = null)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Stream Now", fontWeight = FontWeight.Bold)
                    }
                }

                if (!freshItem.isCompleted) {
                    OutlinedButton(
                        onClick = {
                            if (freshItem.isDownloading) onPauseDownload(freshItem.fileId)
                            else onStartDownload(freshItem)
                        },
                        border = BorderStroke(1.dp, StreamXColors.NeonEmerald),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp),
                    ) {
                        Icon(
                            imageVector = if (freshItem.isDownloading) Icons.Rounded.Pause else Icons.Rounded.Download,
                            contentDescription = null,
                            tint = StreamXColors.NeonEmerald,
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = if (freshItem.isDownloading) "Pause Download (${(freshItem.progressFraction * 100).toInt()}%)" else "Download Offline",
                            color = StreamXColors.NeonEmerald,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                } else {
                    OutlinedButton(
                        onClick = {
                            onExportDownloads(freshItem)
                            selectedDetailItem = null
                        },
                        border = BorderStroke(1.dp, StreamXColors.NeonEmerald),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp),
                    ) {
                        Icon(Icons.Rounded.SaveAlt, contentDescription = null, tint = StreamXColors.NeonEmerald)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Save to Phone Downloads", color = StreamXColors.NeonEmerald)
                    }

                    TextButton(
                        onClick = {
                            onDeleteLocal(freshItem.fileId)
                            selectedDetailItem = null
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Remove Local Cache Copy", color = StreamXColors.WarningAmber)
                    }
                }

                TextButton(
                    onClick = {
                        onDeleteRemote(freshItem)
                        selectedDetailItem = null
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.Rounded.DeleteOutline, contentDescription = null, tint = StreamXColors.DangerRed)
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Delete from Telegram", color = StreamXColors.DangerRed)
                }
            }
        }
    }
}

@Composable
private fun UploadProgressBanner(
    state: UploadTaskState,
    onDismiss: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = StreamXColors.DeepEmerald,
        border = BorderStroke(1.dp, StreamXColors.NeonEmerald.copy(alpha = 0.45f)),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp),
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(
                        imageVector = if (state.isActive) Icons.Rounded.CloudUpload else Icons.Rounded.CloudDone,
                        contentDescription = null,
                        tint = if (state.error != null) StreamXColors.DangerRed else StreamXColors.NeonEmerald,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = state.fileName,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (!state.isActive) {
                    IconButton(onClick = onDismiss, modifier = Modifier.size(24.dp)) {
                        Icon(Icons.Rounded.Close, contentDescription = "Dismiss", tint = StreamXColors.TextSecondary)
                    }
                }
            }
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = state.error ?: "${state.status} • ${formatBytes(state.uploadedBytes)} / ${formatBytes(state.totalBytes)}",
                style = MaterialTheme.typography.labelMedium,
                color = if (state.error != null) StreamXColors.DangerRed else StreamXColors.MintGlow,
            )
            if (state.isActive) {
                Spacer(modifier = Modifier.height(6.dp))
                LinearProgressIndicator(
                    progress = { state.progressFraction },
                    color = StreamXColors.NeonEmerald,
                    trackColor = StreamXColors.VoidBlack,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(5.dp)
                        .clip(CircleShape),
                )
            }
        }
    }
}

@Composable
private fun MediaItemCard(
    item: StreamItem,
    task: DownloadTask?,
    onPrimaryClick: () -> Unit,
    onDownloadClick: () -> Unit,
    onMoreClick: () -> Unit,
) {
    val isCompleted = task?.status == DownloadStatus.COMPLETED || item.isCompleted
    val isActiveDownload = task?.isActive == true || item.isDownloading
    val progress = task?.progressFraction ?: item.progressFraction
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = StreamXColors.CardSurface,
        border = BorderStroke(1.dp, StreamXColors.EmeraldBorder),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onPrimaryClick),
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                // Thumbnail / Type Icon
                Box(
                    modifier = Modifier
                        .size(62.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(StreamXColors.ObsidianSurface)
                        .border(1.dp, StreamXColors.EmeraldBorder, RoundedCornerShape(12.dp)),
                    contentAlignment = Alignment.Center,
                ) {
                    if (item.thumbnailPath != null) {
                        AsyncImage(
                            model = File(item.thumbnailPath),
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                        )
                    } else {
                        Icon(
                            imageVector = when (item.kind) {
                                MediaKind.VIDEO, MediaKind.ANIMATION -> Icons.Rounded.Movie
                                MediaKind.AUDIO -> Icons.Rounded.AudioFile
                                MediaKind.DOCUMENT -> Icons.Rounded.Description
                            },
                            contentDescription = null,
                            tint = StreamXColors.NeonEmerald,
                            modifier = Modifier.size(28.dp),
                        )
                    }
                    Surface(
                        color = Color(0xCC040705),
                        shape = RoundedCornerShape(6.dp),
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(3.dp),
                    ) {
                        Text(
                            text = item.extensionBadge,
                            style = MaterialTheme.typography.labelSmall,
                            color = StreamXColors.NeonEmerald,
                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp),
                        )
                    }
                }

                Spacer(modifier = Modifier.width(12.dp))

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = item.title,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    val durationText = formatDuration(item.durationSec)
                    val dateText = formatEpochDate(item.dateEpochSec)
                    val meta = listOfNotNull(
                        formatBytes(item.sizeBytes),
                        durationText.takeIf { it.isNotBlank() },
                        dateText.takeIf { it.isNotBlank() },
                    ).joinToString(" • ")

                    Text(
                        text = meta,
                        style = MaterialTheme.typography.labelMedium,
                        color = StreamXColors.TextSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )

                    if (isCompleted) {
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "Offline Ready",
                            style = MaterialTheme.typography.labelSmall,
                            color = StreamXColors.NeonEmerald,
                        )
                    } else if (task != null && task.isActive) {
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "${DownloadFormatters.formatPercent(task)} • ${DownloadFormatters.formatSpeed(task)} • ETA ${DownloadFormatters.formatEta(task)}",
                            style = MaterialTheme.typography.labelSmall,
                            color = StreamXColors.MintGlow,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                IconButton(onClick = onDownloadClick) {
                    Icon(
                        imageVector = when {
                            isActiveDownload -> Icons.Rounded.Pause
                            isCompleted -> Icons.Rounded.CheckCircle
                            else -> Icons.Rounded.Download
                        },
                        contentDescription = "Download",
                        tint = if (isCompleted || isActiveDownload) {
                            StreamXColors.NeonEmerald
                        } else {
                            StreamXColors.TextSecondary
                        },
                    )
                }

                IconButton(onClick = onMoreClick) {
                    Icon(
                        imageVector = Icons.Rounded.MoreVert,
                        contentDescription = "More options",
                        tint = StreamXColors.TextSecondary,
                    )
                }
            }

            if (isActiveDownload) {
                Spacer(modifier = Modifier.height(8.dp))
                LinearProgressIndicator(
                    progress = { progress },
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
