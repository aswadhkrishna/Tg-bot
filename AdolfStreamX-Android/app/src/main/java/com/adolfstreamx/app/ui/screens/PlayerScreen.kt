package com.adolfstreamx.app.ui.screens

import android.app.Activity
import android.content.Intent
import android.content.pm.ActivityInfo
import android.net.Uri
import android.view.ViewGroup
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.FullscreenExit
import androidx.compose.material.icons.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.SaveAlt
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.FileProvider
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import com.adolfstreamx.app.data.StreamItem
import com.adolfstreamx.app.player.TdlibDataSource
import com.adolfstreamx.app.tdlib.TdlibManager
import com.adolfstreamx.app.ui.formatBytes
import com.adolfstreamx.app.ui.formatDuration
import com.adolfstreamx.app.ui.theme.StreamXColors
import java.io.File

@OptIn(UnstableApi::class)
@Composable
fun PlayerScreen(
    item: StreamItem,
    tdlibManager: TdlibManager,
    onBack: () -> Unit,
    onStartDownload: (StreamItem) -> Unit,
    onPauseDownload: (Int) -> Unit,
    onExportDownloads: (StreamItem) -> Unit,
) {
    val context = LocalContext.current
    val activity = context as? Activity

    var isFullscreen by remember { mutableStateOf(false) }
    var isBuffering by remember { mutableStateOf(true) }
    var playerError by remember { mutableStateOf<String?>(null) }
    var playbackSpeed by remember { mutableFloatStateOf(1.0f) }
    var showSpeedMenu by remember { mutableStateOf(false) }

    val playbackUri = remember(item.fileId, item.isCompleted, item.localPath) {
        val local = item.localPath?.let { File(it) }
        if (item.isCompleted && local != null && local.exists()) {
            Uri.fromFile(local)
        } else {
            TdlibDataSource.buildUri(item.fileId, item.sizeBytes)
        }
    }

    val exoPlayer = remember(item.fileId) {
        val tdlibFactory = TdlibDataSource.Factory(tdlibManager)
        val upstreamFactory = DefaultDataSource.Factory(context, tdlibFactory)
        val mediaSourceFactory = DefaultMediaSourceFactory(context)
            .setDataSourceFactory(upstreamFactory)

        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                8_000,   // min buffer
                25_000,  // max buffer (saves mobile data)
                1_500,   // buffer for playback
                3_000    // buffer after rebuffer
            )
            .build()

        ExoPlayer.Builder(context)
            .setMediaSourceFactory(mediaSourceFactory)
            .setLoadControl(loadControl)
            .build()
            .apply {
                val mediaBuilder = MediaItem.Builder().setUri(playbackUri)
                if (item.mimeType.startsWith("video/") || item.mimeType.startsWith("audio/")) {
                    mediaBuilder.setMimeType(item.mimeType)
                }
                setMediaItem(mediaBuilder.build())
                playWhenReady = true
                prepare()
            }
    }

    DisposableEffect(exoPlayer) {
        val listener = object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                isBuffering = playbackState == Player.STATE_BUFFERING
                if (playbackState == Player.STATE_READY) {
                    playerError = null
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                isBuffering = false
                playerError = error.localizedMessage ?: "Playback failed"
            }
        }
        exoPlayer.addListener(listener)
        onDispose {
            exoPlayer.removeListener(listener)
            exoPlayer.release()
        }
    }

    DisposableEffect(isFullscreen) {
        if (activity != null) {
            val controller = WindowCompat.getInsetsController(activity.window, activity.window.decorView)
            if (isFullscreen) {
                activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                controller.hide(WindowInsetsCompat.Type.systemBars())
                controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            } else {
                activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                controller.show(WindowInsetsCompat.Type.systemBars())
            }
        }
        onDispose {
            if (activity != null && isFullscreen) {
                activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                WindowCompat.getInsetsController(activity.window, activity.window.decorView)
                    .show(WindowInsetsCompat.Type.systemBars())
            }
        }
    }

    BackHandler {
        if (isFullscreen) {
            isFullscreen = false
        } else {
            onBack()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(StreamXColors.VoidBlack)
    ) {
        if (!isFullscreen) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onBack) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = "Back",
                        tint = StreamXColors.TextPrimary,
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = item.title,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = if (item.isCompleted) "Offline File • ${formatBytes(item.sizeBytes)}"
                        else "Direct TDLib Stream • ${formatBytes(item.sizeBytes)}",
                        style = MaterialTheme.typography.labelMedium,
                        color = StreamXColors.MintGlow,
                    )
                }

                Box {
                    IconButton(onClick = { showSpeedMenu = true }) {
                        Icon(
                            imageVector = Icons.Rounded.Speed,
                            contentDescription = "Playback Speed",
                            tint = StreamXColors.NeonEmerald,
                        )
                    }
                    DropdownMenu(
                        expanded = showSpeedMenu,
                        onDismissRequest = { showSpeedMenu = false },
                        containerColor = StreamXColors.CardElevated,
                    ) {
                        listOf(0.75f, 1.0f, 1.25f, 1.5f, 2.0f).forEach { speed ->
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = "${speed}x",
                                        color = if (playbackSpeed == speed) StreamXColors.NeonEmerald else StreamXColors.TextPrimary,
                                        fontWeight = if (playbackSpeed == speed) FontWeight.Bold else FontWeight.Normal,
                                    )
                                },
                                onClick = {
                                    playbackSpeed = speed
                                    exoPlayer.setPlaybackSpeed(speed)
                                    showSpeedMenu = false
                                },
                            )
                        }
                    }
                }
            }
        }

        // Video Player Surface
        Box(
            modifier = if (isFullscreen) {
                Modifier
                    .fillMaxSize()
                    .background(Color.Black)
            } else {
                Modifier
                    .fillMaxWidth()
                    .aspectRatio(16f / 9f)
                    .background(Color.Black)
            }
        ) {
            AndroidView(
                factory = { ctx ->
                    PlayerView(ctx).apply {
                        layoutParams = ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT
                        )
                        useController = true
                        setShowBuffering(PlayerView.SHOW_BUFFERING_NEVER)
                        player = exoPlayer
                    }
                },
                update = { view ->
                    if (view.player !== exoPlayer) {
                        view.player = exoPlayer
                    }
                },
                modifier = Modifier.fillMaxSize(),
            )

            if (isBuffering && playerError == null) {
                CircularProgressIndicator(
                    color = StreamXColors.NeonEmerald,
                    trackColor = StreamXColors.DeepEmerald,
                    modifier = Modifier.align(Alignment.Center),
                )
            }

            if (playerError != null) {
                Surface(
                    color = Color(0xDD040705),
                    shape = RoundedCornerShape(16.dp),
                    border = BorderStroke(1.dp, StreamXColors.DangerRed.copy(alpha = 0.6f)),
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(24.dp),
                ) {
                    Column(
                        modifier = Modifier.padding(18.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(
                            text = "Playback Error",
                            style = MaterialTheme.typography.titleMedium,
                            color = StreamXColors.DangerRed,
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = playerError.orEmpty(),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        Button(
                            onClick = {
                                playerError = null
                                isBuffering = true
                                exoPlayer.prepare()
                                exoPlayer.play()
                            },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = StreamXColors.NeonEmerald,
                                contentColor = StreamXColors.VoidBlack,
                            ),
                        ) {
                            Icon(Icons.Rounded.Refresh, contentDescription = null)
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Retry Stream", fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }

            IconButton(
                onClick = { isFullscreen = !isFullscreen },
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(8.dp)
                    .clip(CircleShape)
                    .background(Color(0x88040705)),
            ) {
                Icon(
                    imageVector = if (isFullscreen) Icons.Rounded.FullscreenExit else Icons.Rounded.Fullscreen,
                    contentDescription = "Fullscreen",
                    tint = StreamXColors.NeonEmerald,
                )
            }
        }

        if (!isFullscreen) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                // Zero-bandwidth badge
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = StreamXColors.DeepEmerald,
                    border = BorderStroke(1.dp, StreamXColors.NeonEmerald.copy(alpha = 0.35f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Bolt,
                            contentDescription = null,
                            tint = StreamXColors.NeonEmerald,
                        )
                        Column {
                            Text(
                                text = "Direct Telegram MTProto Stream",
                                style = MaterialTheme.typography.titleMedium,
                                color = StreamXColors.MintGlow,
                            )
                            Text(
                                text = "Streaming straight to your device — 0 server proxy bandwidth used.",
                                style = MaterialTheme.typography.labelMedium,
                            )
                        }
                    }
                }

                // Details card
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = StreamXColors.CardSurface,
                    border = BorderStroke(1.dp, StreamXColors.EmeraldBorder),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text("Media Details", style = MaterialTheme.typography.titleMedium)
                        DetailLine("Filename", item.fileName)
                        DetailLine("Size", formatBytes(item.sizeBytes))
                        DetailLine("Format", "${item.extensionBadge} (${item.mimeType})")
                        if (item.durationSec > 0) {
                            DetailLine("Duration", formatDuration(item.durationSec))
                        }
                        if (item.width > 0 && item.height > 0) {
                            DetailLine("Resolution", "${item.width} × ${item.height}")
                        }
                        if (item.caption.isNotBlank()) {
                            Text(
                                text = item.caption,
                                style = MaterialTheme.typography.bodyMedium,
                                color = StreamXColors.TextPrimary,
                                modifier = Modifier.padding(top = 4.dp),
                            )
                        }
                    }
                }

                // Download / Export controls
                if (item.isDownloading) {
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = StreamXColors.CardSurface,
                        border = BorderStroke(1.dp, StreamXColors.EmeraldBorder),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.padding(14.dp)) {
                            Text(
                                text = "Downloading Offline • ${(item.progressFraction * 100).toInt()}%",
                                style = MaterialTheme.typography.titleMedium,
                                color = StreamXColors.NeonEmerald,
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            LinearProgressIndicator(
                                progress = { item.progressFraction },
                                color = StreamXColors.NeonEmerald,
                                trackColor = StreamXColors.ObsidianSurface,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(5.dp)
                                    .clip(CircleShape),
                            )
                            Spacer(modifier = Modifier.height(10.dp))
                            OutlinedButton(
                                onClick = { onPauseDownload(item.fileId) },
                                border = BorderStroke(1.dp, StreamXColors.EmeraldBorder),
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Icon(Icons.Rounded.Pause, contentDescription = null, tint = StreamXColors.TextPrimary)
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Pause Download", color = StreamXColors.TextPrimary)
                            }
                        }
                    }
                } else if (!item.isCompleted) {
                    Button(
                        onClick = { onStartDownload(item) },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = StreamXColors.NeonEmerald,
                            contentColor = StreamXColors.VoidBlack,
                        ),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(50.dp),
                    ) {
                        Icon(Icons.Rounded.Download, contentDescription = null)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Download Full File Offline", fontWeight = FontWeight.Bold)
                    }
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Button(
                            onClick = { onExportDownloads(item) },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = StreamXColors.NeonEmerald,
                                contentColor = StreamXColors.VoidBlack,
                            ),
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp),
                        ) {
                            Icon(Icons.Rounded.SaveAlt, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Save Copy", fontWeight = FontWeight.Bold)
                        }

                        OutlinedButton(
                            onClick = {
                                val path = item.localPath ?: return@OutlinedButton
                                val file = File(path)
                                if (!file.exists()) return@OutlinedButton
                                val contentUri = FileProvider.getUriForFile(
                                    context,
                                    "${context.packageName}.fileprovider",
                                    file
                                )
                                val intent = Intent(Intent.ACTION_VIEW).apply {
                                    setDataAndType(contentUri, item.mimeType)
                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                }
                                runCatching { context.startActivity(Intent.createChooser(intent, "Open with")) }
                            },
                            border = BorderStroke(1.dp, StreamXColors.NeonEmerald),
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp),
                        ) {
                            Icon(Icons.Rounded.OpenInNew, contentDescription = null, tint = StreamXColors.NeonEmerald, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("External", color = StreamXColors.NeonEmerald)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DetailLine(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = StreamXColors.TextMuted,
        )
        Spacer(modifier = Modifier.width(12.dp))
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            color = StreamXColors.TextPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
