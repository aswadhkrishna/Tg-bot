package com.adolfstreamx.app.ui.screens

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import android.view.LayoutInflater
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.AspectRatio
import androidx.compose.material.icons.rounded.Audiotrack
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.BrightnessHigh
import androidx.compose.material.icons.rounded.ClosedCaption
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Forward10
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.FullscreenExit
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PictureInPictureAlt
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Replay10
import androidx.compose.material.icons.rounded.SaveAlt
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.FileProvider
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerView
import com.adolfstreamx.app.R
import com.adolfstreamx.app.data.StreamItem
import com.adolfstreamx.app.download.DownloadFormatters
import com.adolfstreamx.app.download.DownloadStatus
import com.adolfstreamx.app.download.DownloadTask
import com.adolfstreamx.app.player.AspectRatioMode
import com.adolfstreamx.app.player.DecoderPreference
import com.adolfstreamx.app.player.PlaybackEngine
import com.adolfstreamx.app.player.PlayerSessionHost
import com.adolfstreamx.app.player.SubtitleBgMode
import com.adolfstreamx.app.player.SubtitleColorPreset
import com.adolfstreamx.app.player.SubtitleEdgeMode
import com.adolfstreamx.app.player.SubtitleStyleConfig
import com.adolfstreamx.app.player.guessSubtitleMimeType
import com.adolfstreamx.app.player.toCaptionStyleCompat
import org.videolan.libvlc.util.VLCVideoLayout
import com.adolfstreamx.app.ui.formatBytes
import com.adolfstreamx.app.ui.formatDuration
import com.adolfstreamx.app.ui.theme.StreamXColors
import kotlinx.coroutines.delay
import java.io.File
import java.util.Locale
import kotlin.math.roundToInt

private enum class PlayerSheet {
    NONE,
    AUDIO_AND_SUBTITLES,
    QUEUE,
    SLEEP_TIMER,
}

@OptIn(UnstableApi::class)
@kotlin.OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlayerScreen(
    initialItem: StreamItem,
    queueItems: List<StreamItem>,
    downloadTasks: List<DownloadTask>,
    sessionHost: PlayerSessionHost,
    isInPipMode: Boolean,
    onEnterPip: () -> Unit,
    onBack: () -> Unit,
    onStartDownload: (StreamItem) -> Unit,
    onPauseDownload: (Int) -> Unit,
    onExportDownloads: (StreamItem) -> Unit,
) {
    val context = LocalContext.current
    val activity = context as? Activity
    val audioManager = remember(context) {
        context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    }

    val currentItem by sessionHost.currentItem.collectAsStateWithLifecycle()
    val queue by sessionHost.queue.collectAsStateWithLifecycle()
    val activeEngine by sessionHost.activeEngine.collectAsStateWithLifecycle()
    val decoderPreference by sessionHost.decoderPreference.collectAsStateWithLifecycle()
    val fallbackReason by sessionHost.fallbackReason.collectAsStateWithLifecycle()
    val isPlaying by sessionHost.isPlaying.collectAsStateWithLifecycle()
    val isBuffering by sessionHost.isBuffering.collectAsStateWithLifecycle()
    val currentPosMs by sessionHost.currentPositionMs.collectAsStateWithLifecycle()
    val durationMs by sessionHost.durationMs.collectAsStateWithLifecycle()
    val bufferedPosMs by sessionHost.bufferedPositionMs.collectAsStateWithLifecycle()
    val playbackError by sessionHost.playbackError.collectAsStateWithLifecycle()
    val tracks by sessionHost.tracks.collectAsStateWithLifecycle()
    val externalSub by sessionHost.externalSubtitle.collectAsStateWithLifecycle()
    val externalAudio by sessionHost.externalAudio.collectAsStateWithLifecycle()
    val subtitleDelayMs by sessionHost.subtitleDelayMs.collectAsStateWithLifecycle()
    val audioDelayMs by sessionHost.audioDelayMs.collectAsStateWithLifecycle()
    val backgroundAudioEnabled by sessionHost.backgroundAudioEnabled.collectAsStateWithLifecycle()
    val sleepRemainingSec by sessionHost.sleepTimerRemainingSec.collectAsStateWithLifecycle()
    val sleepAtEndOfTrack by sessionHost.sleepAtEndOfTrack.collectAsStateWithLifecycle()
    val playbackSpeed by sessionHost.playbackSpeed.collectAsStateWithLifecycle()
    val videoSize by sessionHost.videoSize.collectAsStateWithLifecycle()

    val activeItem = currentItem ?: initialItem
    val activeDownloadTask = remember(downloadTasks, activeItem.fileId) {
        downloadTasks.find { it.fileId == activeItem.fileId }
    }

    val exoPlayer = remember(activeEngine) {
        if (activeEngine == PlaybackEngine.MEDIA3) sessionHost.getOrCreatePlayer() else null
    }

    LaunchedEffect(initialItem.messageId) {
        sessionHost.onPlayerScreenForegrounded()
        sessionHost.playItem(initialItem, queueItems)
    }

    DisposableEffect(Unit) {
        onDispose {
            val changingConfigs = activity?.isChangingConfigurations == true
            if (!changingConfigs) {
                sessionHost.onPlayerScreenClosed(keepInBackgroundIfPlaying = true)
            }
        }
    }

    var isFullscreen by remember { mutableStateOf(false) }
    var isLocked by remember { mutableStateOf(false) }
    var controlsVisible by remember { mutableStateOf(true) }
    var interactionTick by remember { mutableLongStateOf(0L) }
    var activeSheet by remember { mutableStateOf(PlayerSheet.NONE) }
    var showSpeedMenu by remember { mutableStateOf(false) }
    var aspectMode by remember { mutableStateOf(sessionHost.prefsStore.aspectRatioMode) }
    var subtitleStyle by remember { mutableStateOf(sessionHost.prefsStore.subtitleStyle) }

    // Seek bar state
    var isScrubbing by remember { mutableStateOf(false) }
    var scrubPositionMs by remember { mutableLongStateOf(0L) }
    var volumeDragAccumulator by remember { mutableFloatStateOf(0f) }

    // Gesture HUD state
    var doubleTapIndicator by remember { mutableStateOf<String?>(null) }
    var gestureHudText by remember { mutableStateOf<String?>(null) }
    var playerContainerSize by remember { mutableStateOf(IntSize.Zero) }
    var currentBrightness by remember {
        mutableFloatStateOf(
            activity?.window?.attributes?.screenBrightness?.takeIf { it >= 0f } ?: 0.5f
        )
    }

    val subtitlePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            val name = resolveDisplayName(context, uri) ?: "External Subtitle"
            sessionHost.setExternalSubtitle(uri, name, guessSubtitleMimeType(name))
        }
    }

    val audioPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            val name = resolveDisplayName(context, uri) ?: "External Audio"
            sessionHost.setExternalAudio(uri, name)
        }
    }

    // Auto-hide controls after 3.5s when playing
    LaunchedEffect(controlsVisible, isPlaying, interactionTick, isLocked, activeSheet) {
        if (controlsVisible && isPlaying && !isLocked && activeSheet == PlayerSheet.NONE) {
            delay(3_500L)
            controlsVisible = false
        }
    }

    // Clear transient gesture HUDs
    LaunchedEffect(doubleTapIndicator) {
        if (doubleTapIndicator != null) {
            delay(750L)
            doubleTapIndicator = null
        }
    }
    LaunchedEffect(gestureHudText) {
        if (gestureHudText != null) {
            delay(900L)
            gestureHudText = null
        }
    }

    DisposableEffect(isFullscreen, videoSize) {
        if (activity != null) {
            val controller = WindowCompat.getInsetsController(activity.window, activity.window.decorView)
            if (isFullscreen) {
                val (vw, vh) = videoSize
                val isPortraitVideo = vh > vw && vw > 0
                activity.requestedOrientation = if (isPortraitVideo) {
                    ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
                } else {
                    ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                }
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
            sessionHost.onPlayerScreenClosed(keepInBackgroundIfPlaying = true)
            onBack()
        }
    }

    val pipSupported = remember(context) {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            context.packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)
    }

    fun launchExternalPlayer(): Boolean {
        val localPath = activeDownloadTask?.localPath ?: activeItem.localPath
        val file = localPath?.let { File(it) }?.takeIf { it.exists() && it.length() > 0L } ?: return false
        val contentUri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(contentUri, activeItem.mimeType)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return runCatching {
            context.startActivity(Intent.createChooser(intent, "Open with external player"))
        }.isSuccess
    }

    val showFullscreenContainer = isFullscreen || isInPipMode

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(StreamXColors.VoidBlack)
    ) {
        if (!showFullscreenContainer) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = {
                    sessionHost.onPlayerScreenClosed(keepInBackgroundIfPlaying = true)
                    onBack()
                }) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = "Back",
                        tint = StreamXColors.TextPrimary,
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = activeItem.title,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val modeTag = if (activeDownloadTask?.status == DownloadStatus.COMPLETED || activeItem.isCompleted) {
                        "Offline File"
                    } else {
                        "Direct TDLib Stream"
                    }
                    Text(
                        text = "$modeTag • ${activeEngine.label} • ${formatBytes(activeItem.sizeBytes)}",
                        style = MaterialTheme.typography.labelMedium,
                        color = StreamXColors.MintGlow,
                    )
                }

                if (pipSupported) {
                    IconButton(onClick = onEnterPip) {
                        Icon(
                            imageVector = Icons.Rounded.PictureInPictureAlt,
                            contentDescription = "Picture in Picture",
                            tint = StreamXColors.MintGlow,
                        )
                    }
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
                        listOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 1.75f, 2.0f).forEach { speed ->
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = "${speed}x",
                                        color = if (playbackSpeed == speed) StreamXColors.NeonEmerald else StreamXColors.TextPrimary,
                                        fontWeight = if (playbackSpeed == speed) FontWeight.Bold else FontWeight.Normal,
                                    )
                                },
                                onClick = {
                                    sessionHost.setPlaybackSpeed(speed)
                                    showSpeedMenu = false
                                },
                            )
                        }
                    }
                }
            }
        }

        // Video Player Surface + VLC-style Gestures & Controls
        Box(
            modifier = (if (showFullscreenContainer) {
                Modifier.fillMaxSize()
            } else {
                Modifier
                    .fillMaxWidth()
                    .aspectRatio(16f / 9f)
            })
                .background(Color.Black)
                .clipToBounds()
                .onSizeChanged { playerContainerSize = it }
                .pointerInput(isLocked, isInPipMode) {
                    if (isInPipMode) return@pointerInput
                    detectTapGestures(
                        onTap = {
                            if (isLocked) {
                                controlsVisible = true
                                interactionTick++
                            } else {
                                controlsVisible = !controlsVisible
                                interactionTick++
                            }
                        },
                        onDoubleTap = { offset ->
                            if (isLocked) return@detectTapGestures
                            val halfWidth = (playerContainerSize.width / 2f).coerceAtLeast(1f)
                            if (offset.x < halfWidth) {
                                sessionHost.seekBy(-10_000L)
                                doubleTapIndicator = "-10s"
                            } else {
                                sessionHost.seekBy(10_000L)
                                doubleTapIndicator = "+10s"
                            }
                            interactionTick++
                        },
                    )
                }
                .pointerInput(isLocked, isInPipMode) {
                    if (isLocked || isInPipMode) return@pointerInput
                    detectVerticalDragGestures { change, dragAmount ->
                        change.consume()
                        val width = playerContainerSize.width.toFloat().coerceAtLeast(1f)
                        val height = playerContainerSize.height.toFloat().coerceAtLeast(1f)
                        val deltaFraction = -dragAmount / height

                        if (change.position.x < width / 2f) {
                            // Left half: Brightness gesture
                            currentBrightness = (currentBrightness + deltaFraction).coerceIn(0.02f, 1.0f)
                            activity?.window?.let { win ->
                                val lp = win.attributes
                                lp.screenBrightness = currentBrightness
                                win.attributes = lp
                            }
                            gestureHudText = "Brightness: ${(currentBrightness * 100).roundToInt()}%"
                        } else {
                            // Right half: Media Volume gesture
                            val maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                            val curVol = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
                            volumeDragAccumulator += deltaFraction * maxVol
                            val step = volumeDragAccumulator.toInt()
                            if (step != 0) {
                                volumeDragAccumulator -= step
                                val target = (curVol + step).coerceIn(0, maxVol)
                                audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0)
                                val pct = ((target.toFloat() / maxVol.toFloat()) * 100f).roundToInt()
                                gestureHudText = "Volume: $pct%"
                            }
                        }
                    }
                }
        ) {
            val scaleFactor = if (aspectMode == AspectRatioMode.ORIGINAL) {
                val (vw, vh) = videoSize
                val cw = playerContainerSize.width.toFloat()
                val ch = playerContainerSize.height.toFloat()
                if (vw > 0 && vh > 0 && cw > 0f && ch > 0f) {
                    minOf(1f, minOf(vw / cw, vh / ch))
                } else 1f
            } else {
                aspectMode.scaleMultiplier
            }

            if (activeEngine == PlaybackEngine.MEDIA3 && exoPlayer != null) {
                AndroidView(
                    factory = { ctx ->
                        (LayoutInflater.from(ctx).inflate(R.layout.streamx_player_view, null) as PlayerView).apply {
                            useController = false
                            setShowBuffering(PlayerView.SHOW_BUFFERING_NEVER)
                            player = exoPlayer
                        }
                    },
                    update = { view ->
                        if (view.player !== exoPlayer) {
                            view.player = exoPlayer
                        }
                        view.resizeMode = aspectMode.resizeMode
                        view.subtitleView?.apply {
                            setStyle(subtitleStyle.toCaptionStyleCompat())
                            setFractionalTextSize(subtitleStyle.textSizeFraction)
                            setApplyEmbeddedStyles(false)
                            setApplyEmbeddedFontSizes(false)
                        }
                    },
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer(
                            scaleX = scaleFactor,
                            scaleY = scaleFactor,
                        ),
                )
            } else {
                var vlcLayoutRef by remember { mutableStateOf<VLCVideoLayout?>(null) }
                AndroidView(
                    factory = { ctx ->
                        VLCVideoLayout(ctx).also { layout ->
                            vlcLayoutRef = layout
                            sessionHost.attachLibVlcView(layout)
                        }
                    },
                    update = { layout ->
                        sessionHost.attachLibVlcView(layout)
                    },
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer(
                            scaleX = if (aspectMode == AspectRatioMode.ZOOM) aspectMode.scaleMultiplier else 1f,
                            scaleY = if (aspectMode == AspectRatioMode.ZOOM) aspectMode.scaleMultiplier else 1f,
                        ),
                )
                DisposableEffect(Unit) {
                    onDispose {
                        vlcLayoutRef?.let { sessionHost.detachLibVlcView(it) }
                    }
                }
            }

            if (isBuffering && playbackError == null && !isInPipMode) {
                CircularProgressIndicator(
                    color = StreamXColors.NeonEmerald,
                    trackColor = StreamXColors.DeepEmerald,
                    modifier = Modifier.align(Alignment.Center),
                )
            }

            // Double-tap seek HUD
            doubleTapIndicator?.let { label ->
                Surface(
                    color = Color(0xCC040705),
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, StreamXColors.NeonEmerald.copy(alpha = 0.6f)),
                    modifier = Modifier
                        .align(if (label.startsWith("-")) Alignment.CenterStart else Alignment.CenterEnd)
                        .padding(horizontal = 32.dp),
                ) {
                    Text(
                        text = label,
                        style = MaterialTheme.typography.titleLarge,
                        color = StreamXColors.NeonEmerald,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                    )
                }
            }

            // Brightness / Volume HUD
            gestureHudText?.let { text ->
                Surface(
                    color = Color(0xCC040705),
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, StreamXColors.EmeraldBorder),
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 18.dp),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = if (text.startsWith("Brightness")) Icons.Rounded.BrightnessHigh else Icons.Rounded.VolumeUp,
                            contentDescription = null,
                            tint = StreamXColors.NeonEmerald,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(text = text, style = MaterialTheme.typography.labelMedium, color = StreamXColors.TextPrimary)
                    }
                }
            }

            // Lock pill when locked
            if (isLocked && !isInPipMode) {
                androidx.compose.animation.AnimatedVisibility(
                    visible = controlsVisible,
                    enter = fadeIn(),
                    exit = fadeOut(),
                    modifier = Modifier
                        .align(Alignment.CenterStart)
                        .padding(14.dp),
                ) {
                    Surface(
                        color = Color(0xCC040705),
                        shape = CircleShape,
                        border = BorderStroke(1.dp, StreamXColors.NeonEmerald),
                    ) {
                        IconButton(onClick = {
                            isLocked = false
                            controlsVisible = true
                            interactionTick++
                        }) {
                            Icon(
                                imageVector = Icons.Rounded.Lock,
                                contentDescription = "Unlock Controls",
                                tint = StreamXColors.NeonEmerald,
                            )
                        }
                    }
                }
            }

            // Full custom VLC-style controls overlay
            if (!isLocked && !isInPipMode && playbackError == null) {
                androidx.compose.animation.AnimatedVisibility(
                    visible = controlsVisible,
                    enter = fadeIn(),
                    exit = fadeOut(),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Color(0x66000000))
                            .padding(10.dp)
                    ) {
                        // Top bar
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .align(Alignment.TopCenter),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.weight(1f),
                            ) {
                                if (isFullscreen) {
                                    IconButton(onClick = { isFullscreen = false }) {
                                        Icon(
                                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                                            contentDescription = "Exit Fullscreen",
                                            tint = StreamXColors.TextPrimary,
                                        )
                                    }
                                    Text(
                                        text = activeItem.title,
                                        style = MaterialTheme.typography.titleMedium,
                                        color = StreamXColors.TextPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                } else {
                                    Surface(
                                        color = Color(0x99040705),
                                        shape = CircleShape,
                                        modifier = Modifier.clickable {
                                            aspectMode = aspectMode.next()
                                            sessionHost.setAspectRatioMode(aspectMode)
                                            interactionTick++
                                        },
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.AspectRatio,
                                                contentDescription = "Aspect Ratio",
                                                tint = StreamXColors.NeonEmerald,
                                                modifier = Modifier.size(16.dp),
                                            )
                                            Text(
                                                text = aspectMode.label,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = StreamXColors.TextPrimary,
                                            )
                                        }
                                    }
                                }
                            }

                            Row(verticalAlignment = Alignment.CenterVertically) {
                                if (isFullscreen) {
                                    IconButton(onClick = {
                                        aspectMode = aspectMode.next()
                                        sessionHost.setAspectRatioMode(aspectMode)
                                        interactionTick++
                                    }) {
                                        Icon(
                                            imageVector = Icons.Rounded.AspectRatio,
                                            contentDescription = "Aspect ${aspectMode.label}",
                                            tint = StreamXColors.NeonEmerald,
                                        )
                                    }
                                }
                                IconButton(onClick = {
                                    activeSheet = PlayerSheet.AUDIO_AND_SUBTITLES
                                    interactionTick++
                                }) {
                                    Icon(
                                        imageVector = Icons.Rounded.ClosedCaption,
                                        contentDescription = "Audio & Subtitles",
                                        tint = StreamXColors.TextPrimary,
                                    )
                                }
                                IconButton(onClick = {
                                    activeSheet = PlayerSheet.SLEEP_TIMER
                                    interactionTick++
                                }) {
                                    Icon(
                                        imageVector = Icons.Rounded.Bedtime,
                                        contentDescription = "Sleep Timer",
                                        tint = if (sleepRemainingSec != null || sleepAtEndOfTrack) {
                                            StreamXColors.NeonEmerald
                                        } else {
                                            StreamXColors.TextPrimary
                                        },
                                    )
                                }
                                IconButton(onClick = {
                                    activeSheet = PlayerSheet.QUEUE
                                    interactionTick++
                                }) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Rounded.QueueMusic,
                                        contentDescription = "Queue",
                                        tint = StreamXColors.TextPrimary,
                                    )
                                }
                                IconButton(onClick = {
                                    isLocked = true
                                    interactionTick++
                                }) {
                                    Icon(
                                        imageVector = Icons.Rounded.LockOpen,
                                        contentDescription = "Lock Controls",
                                        tint = StreamXColors.TextPrimary,
                                    )
                                }
                                IconButton(onClick = {
                                    isFullscreen = !isFullscreen
                                    interactionTick++
                                }) {
                                    Icon(
                                        imageVector = if (isFullscreen) Icons.Rounded.FullscreenExit else Icons.Rounded.Fullscreen,
                                        contentDescription = "Fullscreen",
                                        tint = StreamXColors.NeonEmerald,
                                    )
                                }
                            }
                        }

                        // Center transport row
                        Row(
                            modifier = Modifier.align(Alignment.Center),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            IconButton(
                                onClick = {
                                    sessionHost.playPrevious()
                                    interactionTick++
                                },
                                enabled = sessionHost.hasPrevious(),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.SkipPrevious,
                                    contentDescription = "Previous",
                                    tint = if (sessionHost.hasPrevious()) StreamXColors.TextPrimary else StreamXColors.TextMuted,
                                    modifier = Modifier.size(30.dp),
                                )
                            }

                            IconButton(onClick = {
                                sessionHost.seekBy(-10_000L)
                                interactionTick++
                            }) {
                                Icon(
                                    imageVector = Icons.Rounded.Replay10,
                                    contentDescription = "Rewind 10s",
                                    tint = StreamXColors.TextPrimary,
                                    modifier = Modifier.size(34.dp),
                                )
                            }

                            Surface(
                                shape = CircleShape,
                                color = StreamXColors.NeonEmerald,
                                modifier = Modifier.size(54.dp),
                            ) {
                                IconButton(onClick = {
                                    sessionHost.togglePlayPause()
                                    interactionTick++
                                }) {
                                    Icon(
                                        imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                        contentDescription = if (isPlaying) "Pause" else "Play",
                                        tint = StreamXColors.VoidBlack,
                                        modifier = Modifier.size(34.dp),
                                    )
                                }
                            }

                            IconButton(onClick = {
                                sessionHost.seekBy(10_000L)
                                interactionTick++
                            }) {
                                Icon(
                                    imageVector = Icons.Rounded.Forward10,
                                    contentDescription = "Forward 10s",
                                    tint = StreamXColors.TextPrimary,
                                    modifier = Modifier.size(34.dp),
                                )
                            }

                            IconButton(
                                onClick = {
                                    sessionHost.playNext()
                                    interactionTick++
                                },
                                enabled = sessionHost.hasNext(),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.SkipNext,
                                    contentDescription = "Next",
                                    tint = if (sessionHost.hasNext()) StreamXColors.TextPrimary else StreamXColors.TextMuted,
                                    modifier = Modifier.size(30.dp),
                                )
                            }
                        }

                        // Bottom seek bar + timestamps
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .align(Alignment.BottomCenter)
                        ) {
                            val displayPos = if (isScrubbing) scrubPositionMs else currentPosMs
                            val safeDuration = durationMs.coerceAtLeast(1L)
                            val sliderFraction = (displayPos.toFloat() / safeDuration.toFloat()).coerceIn(0f, 1f)

                            Slider(
                                value = if (durationMs > 0L) sliderFraction else 0f,
                                onValueChange = { fraction ->
                                    if (durationMs > 0L) {
                                        isScrubbing = true
                                        scrubPositionMs = (fraction * durationMs).toLong()
                                        interactionTick++
                                    }
                                },
                                onValueChangeFinished = {
                                    if (durationMs > 0L) {
                                        sessionHost.seekTo(scrubPositionMs)
                                    }
                                    isScrubbing = false
                                    interactionTick++
                                },
                                colors = SliderDefaults.colors(
                                    thumbColor = StreamXColors.NeonEmerald,
                                    activeTrackColor = StreamXColors.NeonEmerald,
                                    inactiveTrackColor = Color.White.copy(alpha = 0.25f),
                                ),
                                modifier = Modifier.fillMaxWidth(),
                            )

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = formatDuration((displayPos / 1000L).toInt()).ifBlank { "00:00" },
                                    style = MaterialTheme.typography.labelMedium,
                                    color = StreamXColors.TextPrimary,
                                )
                                val bufText = if (durationMs > 0L && bufferedPosMs > displayPos) {
                                    "Buffered ${formatDuration((bufferedPosMs / 1000L).toInt())}"
                                } else {
                                    "${playbackSpeed}x • ${aspectMode.label}"
                                }
                                Text(
                                    text = bufText,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = StreamXColors.MintGlow,
                                )
                                Text(
                                    text = if (durationMs > 0L) {
                                        formatDuration((durationMs / 1000L).toInt()).ifBlank { "00:00" }
                                    } else "--:--",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = StreamXColors.TextPrimary,
                                )
                            }
                        }
                    }
                }
            }

            // Playback Error Overlay with Codec Diagnostics & External Player Fallback
            playbackError?.let { err ->
                Surface(
                    color = Color(0xEE040705),
                    shape = RoundedCornerShape(16.dp),
                    border = BorderStroke(1.dp, StreamXColors.DangerRed.copy(alpha = 0.7f)),
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(20.dp),
                ) {
                    Column(
                        modifier = Modifier.padding(18.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(
                            text = err.title,
                            style = MaterialTheme.typography.titleMedium,
                            color = StreamXColors.DangerRed,
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = err.message,
                            style = MaterialTheme.typography.bodyMedium,
                            color = StreamXColors.TextPrimary,
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                        ) {
                            Button(
                                onClick = { sessionHost.retryPlayback() },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = StreamXColors.NeonEmerald,
                                    contentColor = StreamXColors.VoidBlack,
                                ),
                            ) {
                                Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Retry", fontWeight = FontWeight.Bold)
                            }
                            if (activeEngine == PlaybackEngine.MEDIA3 && !err.isNetworkOrStream) {
                                OutlinedButton(
                                    onClick = { sessionHost.switchEngine(PlaybackEngine.LIBVLC) },
                                    border = BorderStroke(1.dp, StreamXColors.NeonEmerald),
                                ) {
                                    Text("Try LibVLC", color = StreamXColors.NeonEmerald)
                                }
                            }
                            OutlinedButton(
                                onClick = {
                                    if (!launchExternalPlayer()) {
                                        onStartDownload(activeItem)
                                    }
                                },
                                border = BorderStroke(1.dp, StreamXColors.NeonEmerald),
                            ) {
                                Icon(Icons.Rounded.OpenInNew, contentDescription = null, tint = StreamXColors.NeonEmerald, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                val hasLocal = (activeDownloadTask?.localPath ?: activeItem.localPath)?.let { File(it).exists() } == true
                                Text(
                                    text = if (hasLocal) "Open External" else "Download & External",
                                    color = StreamXColors.NeonEmerald,
                                )
                            }
                        }
                    }
                }
            }
        }

        if (!showFullscreenContainer) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                // Quick feature strip (Audio/Subtitles, Aspect, Background Audio, Sleep Timer, Queue)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    QuickActionPill(
                        icon = Icons.Rounded.ClosedCaption,
                        label = "Tracks",
                        onClick = { activeSheet = PlayerSheet.AUDIO_AND_SUBTITLES },
                        modifier = Modifier.weight(1f),
                    )
                    QuickActionPill(
                        icon = Icons.Rounded.AspectRatio,
                        label = aspectMode.label,
                        onClick = {
                            aspectMode = aspectMode.next()
                            sessionHost.setAspectRatioMode(aspectMode)
                        },
                        modifier = Modifier.weight(1f),
                    )
                    QuickActionPill(
                        icon = Icons.Rounded.Bedtime,
                        label = sleepRemainingSec?.let { DownloadFormatters.formatEtaSeconds(it) }
                            ?: if (sleepAtEndOfTrack) "Track End" else "Sleep",
                        onClick = { activeSheet = PlayerSheet.SLEEP_TIMER },
                        modifier = Modifier.weight(1f),
                    )
                    QuickActionPill(
                        icon = Icons.AutoMirrored.Rounded.QueueMusic,
                        label = "Queue (${queue.size})",
                        onClick = { activeSheet = PlayerSheet.QUEUE },
                        modifier = Modifier.weight(1f),
                    )
                }

                // Background Audio toggle card
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = StreamXColors.CardSurface,
                    border = BorderStroke(1.dp, StreamXColors.EmeraldBorder),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.Rounded.Headphones, contentDescription = null, tint = StreamXColors.NeonEmerald)
                            Column {
                                Text("Background Audio Playback", style = MaterialTheme.typography.titleMedium)
                                Text(
                                    text = "Keep audio playing with notification controls when leaving player",
                                    style = MaterialTheme.typography.labelMedium,
                                )
                            }
                        }
                        Switch(
                            checked = backgroundAudioEnabled,
                            onCheckedChange = sessionHost::setBackgroundAudioEnabled,
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = StreamXColors.VoidBlack,
                                checkedTrackColor = StreamXColors.NeonEmerald,
                            ),
                        )
                    }
                }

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
                                text = "Adaptive TDLib MTProto Stream • ${activeEngine.label}",
                                style = MaterialTheme.typography.titleMedium,
                                color = StreamXColors.MintGlow,
                            )
                            Text(
                                text = fallbackReason
                                    ?: "Update-driven streaming with adaptive prefetch — 0 server proxy bandwidth.",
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
                        DetailLine("Filename", activeItem.fileName)
                        DetailLine("Size", formatBytes(activeItem.sizeBytes))
                        DetailLine("Format", "${activeItem.extensionBadge} (${activeItem.mimeType})")
                        if (activeItem.durationSec > 0) {
                            DetailLine("Duration", formatDuration(activeItem.durationSec))
                        }
                        if (activeItem.width > 0 && activeItem.height > 0) {
                            DetailLine("Resolution", "${activeItem.width} × ${activeItem.height}")
                        }
                        if (activeItem.caption.isNotBlank()) {
                            Text(
                                text = activeItem.caption,
                                style = MaterialTheme.typography.bodyMedium,
                                color = StreamXColors.TextPrimary,
                                modifier = Modifier.padding(top = 4.dp),
                            )
                        }
                    }
                }

                // Download / Export / External player controls
                val task = activeDownloadTask
                val isCompleted = task?.status == DownloadStatus.COMPLETED || activeItem.isCompleted
                val isActivelyDownloading = task?.isActive == true

                if (isActivelyDownloading && task != null) {
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = StreamXColors.CardSurface,
                        border = BorderStroke(1.dp, StreamXColors.EmeraldBorder),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.padding(14.dp)) {
                            Text(
                                text = "${task.status.label} • ${DownloadFormatters.formatPercent(task)} • ${DownloadFormatters.formatSpeed(task)}",
                                style = MaterialTheme.typography.titleMedium,
                                color = StreamXColors.NeonEmerald,
                            )
                            Text(
                                text = "${DownloadFormatters.formatThroughputMbps(task)} • ETA ${DownloadFormatters.formatEta(task)}",
                                style = MaterialTheme.typography.labelMedium,
                                color = StreamXColors.MintGlow,
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            LinearProgressIndicator(
                                progress = { task.progressFraction },
                                color = StreamXColors.NeonEmerald,
                                trackColor = StreamXColors.ObsidianSurface,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(5.dp)
                                    .clip(CircleShape),
                            )
                            Spacer(modifier = Modifier.height(10.dp))
                            OutlinedButton(
                                onClick = { onPauseDownload(activeItem.fileId) },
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
                } else if (!isCompleted) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Button(
                            onClick = { onStartDownload(activeItem) },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = StreamXColors.NeonEmerald,
                                contentColor = StreamXColors.VoidBlack,
                            ),
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier
                                .weight(1f)
                                .height(50.dp),
                        ) {
                            Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Download", fontWeight = FontWeight.Bold)
                        }
                        if ((task?.localPath ?: activeItem.localPath)?.let { File(it).exists() } == true) {
                            OutlinedButton(
                                onClick = { launchExternalPlayer() },
                                border = BorderStroke(1.dp, StreamXColors.NeonEmerald),
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier.height(50.dp),
                            ) {
                                Icon(Icons.Rounded.OpenInNew, contentDescription = null, tint = StreamXColors.NeonEmerald)
                            }
                        }
                    }
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Button(
                            onClick = { onExportDownloads(task?.toStreamItem() ?: activeItem) },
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
                            onClick = { launchExternalPlayer() },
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

    // Bottom Sheets for Audio/Subtitles, Queue, and Sleep Timer
    when (activeSheet) {
        PlayerSheet.AUDIO_AND_SUBTITLES -> {
            ModalBottomSheet(
                onDismissRequest = { activeSheet = PlayerSheet.NONE },
                containerColor = StreamXColors.ObsidianSurface,
                contentColor = StreamXColors.TextPrimary,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 20.dp)
                        .padding(bottom = 28.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text("Audio & Subtitles", style = MaterialTheme.typography.titleLarge)

                    // Audio Tracks
                    Text("Audio Tracks", style = MaterialTheme.typography.titleMedium, color = StreamXColors.MintGlow)
                    if (tracks.audioTracks.isEmpty()) {
                        Text("No embedded audio tracks detected.", style = MaterialTheme.typography.bodyMedium)
                    } else {
                        tracks.audioTracks.forEach { track ->
                            TrackOptionRow(
                                label = track.label,
                                selected = track.isSelected,
                                onClick = { sessionHost.selectAudioTrack(track) },
                            )
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedButton(
                            onClick = { audioPicker.launch(arrayOf("audio/*")) },
                            border = BorderStroke(1.dp, StreamXColors.NeonEmerald),
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.Rounded.Audiotrack, contentDescription = null, tint = StreamXColors.NeonEmerald, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(externalAudio?.label ?: "Load External Audio", color = StreamXColors.NeonEmerald, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        if (externalAudio != null) {
                            TextButton(onClick = { sessionHost.setExternalAudio(null, null) }) {
                                Text("Clear", color = StreamXColors.DangerRed)
                            }
                        }
                    }

                    // Subtitle Tracks
                    Text("Subtitles", style = MaterialTheme.typography.titleMedium, color = StreamXColors.MintGlow)
                    val anySubSelected = tracks.subtitleTracks.any { it.isSelected }
                    TrackOptionRow(
                        label = "Off",
                        selected = !anySubSelected,
                        onClick = { sessionHost.selectSubtitleTrack(null) },
                    )
                    tracks.subtitleTracks.forEach { sub ->
                        TrackOptionRow(
                            label = sub.label,
                            selected = sub.isSelected,
                            onClick = { sessionHost.selectSubtitleTrack(sub) },
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedButton(
                            onClick = { subtitlePicker.launch(arrayOf("*/*")) },
                            border = BorderStroke(1.dp, StreamXColors.NeonEmerald),
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.Rounded.ClosedCaption, contentDescription = null, tint = StreamXColors.NeonEmerald, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(externalSub?.label ?: "Load External (.srt/.vtt/.ass)", color = StreamXColors.NeonEmerald, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        if (externalSub != null) {
                            TextButton(onClick = { sessionHost.setExternalSubtitle(null, null, null) }) {
                                Text("Clear", color = StreamXColors.DangerRed)
                            }
                        }
                    }

                    // Audio Sync / Delay
                    Text(
                        text = "Audio Delay: ${String.format(Locale.US, "%+.1fs", audioDelayMs / 1000.0)}",
                        style = MaterialTheme.typography.titleMedium,
                        color = StreamXColors.MintGlow,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        listOf(-500L to "-0.5s", -100L to "-0.1s", 100L to "+0.1s", 500L to "+0.5s").forEach { (delta, lbl) ->
                            OutlinedButton(
                                onClick = { sessionHost.adjustAudioDelayMs(delta) },
                                border = BorderStroke(1.dp, StreamXColors.EmeraldBorder),
                                modifier = Modifier.weight(1f),
                            ) {
                                Text(lbl, color = StreamXColors.TextPrimary)
                            }
                        }
                        TextButton(onClick = { sessionHost.resetAudioDelay() }) {
                            Text("Reset", color = StreamXColors.NeonEmerald)
                        }
                    }

                    // Decoder & Playback Engine
                    Text("Decoder Preference", style = MaterialTheme.typography.titleMedium, color = StreamXColors.MintGlow)
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                    ) {
                        DecoderPreference.entries.forEach { pref ->
                            FilterChip(
                                selected = decoderPreference == pref,
                                onClick = { sessionHost.setDecoderPreference(pref) },
                                label = { Text(pref.label) },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = StreamXColors.NeonEmerald,
                                    selectedLabelColor = StreamXColors.VoidBlack,
                                ),
                            )
                        }
                    }

                    Text("Playback Engine", style = MaterialTheme.typography.titleMedium, color = StreamXColors.MintGlow)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        PlaybackEngine.entries.forEach { eng ->
                            FilterChip(
                                selected = activeEngine == eng,
                                onClick = { sessionHost.switchEngine(eng) },
                                label = { Text(eng.label) },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = StreamXColors.NeonEmerald,
                                    selectedLabelColor = StreamXColors.VoidBlack,
                                ),
                            )
                        }
                    }

                    // Subtitle Sync / Delay
                    Text(
                        text = "Subtitle Delay: ${String.format(Locale.US, "%+.1fs", subtitleDelayMs / 1000.0)}",
                        style = MaterialTheme.typography.titleMedium,
                        color = StreamXColors.MintGlow,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        listOf(-500L to "-0.5s", -100L to "-0.1s", 100L to "+0.1s", 500L to "+0.5s").forEach { (delta, lbl) ->
                            OutlinedButton(
                                onClick = { sessionHost.adjustSubtitleDelayMs(delta) },
                                border = BorderStroke(1.dp, StreamXColors.EmeraldBorder),
                                modifier = Modifier.weight(1f),
                            ) {
                                Text(lbl, color = StreamXColors.TextPrimary)
                            }
                        }
                        TextButton(onClick = { sessionHost.resetSubtitleDelay() }) {
                            Text("Reset", color = StreamXColors.NeonEmerald)
                        }
                    }

                    // Subtitle Appearance
                    Text("Subtitle Size", style = MaterialTheme.typography.titleMedium, color = StreamXColors.MintGlow)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("Small" to 0.040f, "Normal" to 0.0533f, "Large" to 0.068f, "Extra Large" to 0.085f).forEach { (lbl, frac) ->
                            FilterChip(
                                selected = subtitleStyle.textSizeLabel == lbl,
                                onClick = {
                                    subtitleStyle = subtitleStyle.copy(textSizeLabel = lbl, textSizeFraction = frac)
                                    sessionHost.prefsStore.subtitleStyle = subtitleStyle
                                },
                                label = { Text(lbl) },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = StreamXColors.NeonEmerald,
                                    selectedLabelColor = StreamXColors.VoidBlack,
                                ),
                            )
                        }
                    }

                    Text("Subtitle Color & Background", style = MaterialTheme.typography.titleMedium, color = StreamXColors.MintGlow)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        SubtitleColorPreset.entries.forEach { preset ->
                            FilterChip(
                                selected = subtitleStyle.textColor == preset,
                                onClick = {
                                    subtitleStyle = subtitleStyle.copy(textColor = preset)
                                    sessionHost.prefsStore.subtitleStyle = subtitleStyle
                                },
                                label = { Text(preset.label) },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = StreamXColors.NeonEmerald,
                                    selectedLabelColor = StreamXColors.VoidBlack,
                                ),
                            )
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        SubtitleBgMode.entries.forEach { bg ->
                            FilterChip(
                                selected = subtitleStyle.bgMode == bg,
                                onClick = {
                                    subtitleStyle = subtitleStyle.copy(bgMode = bg)
                                    sessionHost.prefsStore.subtitleStyle = subtitleStyle
                                },
                                label = { Text(bg.label) },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = StreamXColors.NeonEmerald,
                                    selectedLabelColor = StreamXColors.VoidBlack,
                                ),
                            )
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        SubtitleEdgeMode.entries.forEach { edge ->
                            FilterChip(
                                selected = subtitleStyle.edgeMode == edge,
                                onClick = {
                                    subtitleStyle = subtitleStyle.copy(edgeMode = edge)
                                    sessionHost.prefsStore.subtitleStyle = subtitleStyle
                                },
                                label = { Text(edge.label) },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = StreamXColors.NeonEmerald,
                                    selectedLabelColor = StreamXColors.VoidBlack,
                                ),
                            )
                        }
                    }
                }
            }
        }

        PlayerSheet.QUEUE -> {
            ModalBottomSheet(
                onDismissRequest = { activeSheet = PlayerSheet.NONE },
                containerColor = StreamXColors.ObsidianSurface,
                contentColor = StreamXColors.TextPrimary,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp)
                        .padding(bottom = 24.dp),
                ) {
                    Text("Playback Queue (${queue.size})", style = MaterialTheme.typography.titleLarge)
                    Spacer(modifier = Modifier.height(10.dp))
                    LazyColumn(
                        modifier = Modifier.height(320.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(queue, key = { it.messageId }) { qItem ->
                            val isCurrent = qItem.messageId == activeItem.messageId
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = if (isCurrent) StreamXColors.DeepEmerald else StreamXColors.CardSurface,
                                border = BorderStroke(
                                    1.dp,
                                    if (isCurrent) StreamXColors.NeonEmerald else StreamXColors.EmeraldBorder
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        sessionHost.playItem(qItem, queue)
                                        activeSheet = PlayerSheet.NONE
                                    },
                            ) {
                                Row(
                                    modifier = Modifier.padding(12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Icon(
                                        imageVector = if (isCurrent) Icons.Rounded.PlayArrow else Icons.AutoMirrored.Rounded.QueueMusic,
                                        contentDescription = null,
                                        tint = if (isCurrent) StreamXColors.NeonEmerald else StreamXColors.TextSecondary,
                                    )
                                    Spacer(modifier = Modifier.width(10.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = qItem.title,
                                            style = MaterialTheme.typography.titleMedium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            text = "${formatBytes(qItem.sizeBytes)} • ${qItem.extensionBadge}",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = StreamXColors.TextSecondary,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        PlayerSheet.SLEEP_TIMER -> {
            ModalBottomSheet(
                onDismissRequest = { activeSheet = PlayerSheet.NONE },
                containerColor = StreamXColors.ObsidianSurface,
                contentColor = StreamXColors.TextPrimary,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp)
                        .padding(bottom = 26.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text("Sleep Timer", style = MaterialTheme.typography.titleLarge)
                    sleepRemainingSec?.let { rem ->
                        Text(
                            text = "Pausing in ${DownloadFormatters.formatEtaSeconds(rem)}",
                            style = MaterialTheme.typography.bodyMedium,
                            color = StreamXColors.NeonEmerald,
                        )
                    }
                    listOf(15, 30, 45, 60).forEach { mins ->
                        TrackOptionRow(
                            label = "$mins minutes",
                            selected = false,
                            onClick = {
                                sessionHost.startSleepTimerMinutes(mins)
                                activeSheet = PlayerSheet.NONE
                            },
                        )
                    }
                    TrackOptionRow(
                        label = "End of current track",
                        selected = sleepAtEndOfTrack,
                        onClick = {
                            sessionHost.setSleepAtEndOfTrack(true)
                            activeSheet = PlayerSheet.NONE
                        },
                    )
                    TrackOptionRow(
                        label = "Turn Off Sleep Timer",
                        selected = sleepRemainingSec == null && !sleepAtEndOfTrack,
                        onClick = {
                            sessionHost.cancelSleepTimer()
                            activeSheet = PlayerSheet.NONE
                        },
                    )
                }
            }
        }

        PlayerSheet.NONE -> Unit
    }
}

@Composable
private fun QuickActionPill(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = StreamXColors.CardSurface,
        border = BorderStroke(1.dp, StreamXColors.EmeraldBorder),
        modifier = modifier.clickable(onClick = onClick),
    ) {
        Column(
            modifier = Modifier.padding(vertical = 8.dp, horizontal = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(icon, contentDescription = label, tint = StreamXColors.NeonEmerald, modifier = Modifier.size(18.dp))
            Spacer(modifier = Modifier.height(3.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = StreamXColors.TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun TrackOptionRow(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = if (selected) StreamXColors.DeepEmerald else StreamXColors.CardSurface,
        border = BorderStroke(1.dp, if (selected) StreamXColors.NeonEmerald else StreamXColors.EmeraldBorder),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
            color = if (selected) StreamXColors.NeonEmerald else StreamXColors.TextPrimary,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
        )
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

private fun resolveDisplayName(context: Context, uri: Uri): String? {
    return runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull() ?: uri.lastPathSegment
}
