package com.adolfstreamx.app

import android.Manifest
import android.app.PictureInPictureParams
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.util.Rational
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.adolfstreamx.app.data.AuthPhase
import com.adolfstreamx.app.data.StreamItem
import com.adolfstreamx.app.ui.MainViewModel
import com.adolfstreamx.app.ui.screens.AuthScreen
import com.adolfstreamx.app.ui.screens.DownloadsScreen
import com.adolfstreamx.app.ui.screens.LibraryScreen
import com.adolfstreamx.app.ui.screens.PlayerScreen
import com.adolfstreamx.app.ui.screens.SettingsScreen
import com.adolfstreamx.app.ui.theme.AdolfStreamXTheme
import com.adolfstreamx.app.ui.theme.StreamXColors
import kotlinx.coroutines.flow.MutableStateFlow

class MainActivity : ComponentActivity() {

    private val viewModel: MainViewModel by viewModels()
    private val isInPipModeFlow = MutableStateFlow(false)
    private var hasActiveVideoScreen = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(StreamXColors.VoidBlack.toArgb()),
            navigationBarStyle = SystemBarStyle.dark(StreamXColors.ObsidianSurface.toArgb()),
        )

        setContent {
            AdolfStreamXTheme {
                val isInPipMode by isInPipModeFlow.collectAsStateWithLifecycle()
                AdolfStreamXRoot(
                    viewModel = viewModel,
                    isInPipMode = isInPipMode,
                    onEnterPip = ::enterPictureInPictureIfSupported,
                    onPlayerScreenActiveChanged = { hasActiveVideoScreen = it },
                )
            }
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (hasActiveVideoScreen && viewModel.playerSessionHost.isPlaying.value) {
            enterPictureInPictureIfSupported()
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onPictureInPictureModeChanged(
        isInPictureInPictureMode: Boolean,
        newConfig: Configuration,
    ) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        isInPipModeFlow.value = isInPictureInPictureMode
    }

    private fun enterPictureInPictureIfSupported() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        if (!packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)) return
        val (w, h) = viewModel.playerSessionHost.videoSize.value
        val aspect = if (w > 0 && h > 0) Rational(w, h) else Rational(16, 9)
        runCatching {
            enterPictureInPictureMode(
                PictureInPictureParams.Builder()
                    .setAspectRatio(aspect)
                    .build()
            )
        }
    }
}

@Composable
private fun AdolfStreamXRoot(
    viewModel: MainViewModel,
    isInPipMode: Boolean,
    onEnterPip: () -> Unit,
    onPlayerScreenActiveChanged: (Boolean) -> Unit,
) {
    val authPhase by viewModel.authPhase.collectAsStateWithLifecycle()
    val isOnline by viewModel.isOnline.collectAsStateWithLifecycle()
    val secureStorageState by viewModel.secureStorageState.collectAsStateWithLifecycle()
    val userProfile by viewModel.userProfile.collectAsStateWithLifecycle()
    val chatSources by viewModel.chatSources.collectAsStateWithLifecycle()
    val activeChatId by viewModel.activeChatId.collectAsStateWithLifecycle()
    val activeChatTitle by viewModel.activeChatTitle.collectAsStateWithLifecycle()
    val items by viewModel.items.collectAsStateWithLifecycle()
    val downloadTasks by viewModel.downloadTasks.collectAsStateWithLifecycle()
    val selectedFilter by viewModel.selectedFilter.collectAsStateWithLifecycle()
    val searchQuery by viewModel.searchQuery.collectAsStateWithLifecycle()
    val isLoading by viewModel.isLoadingLibrary.collectAsStateWithLifecycle()
    val libraryError by viewModel.libraryError.collectAsStateWithLifecycle()
    val hasMore by viewModel.hasMoreItems.collectAsStateWithLifecycle()
    val uploadState by viewModel.uploadState.collectAsStateWithLifecycle()
    val cacheSizeBytes by viewModel.cacheSizeBytes.collectAsStateWithLifecycle()

    val snackbarHostState = remember { SnackbarHostState() }
    var selectedTab by remember { mutableIntStateOf(0) }
    var activePlayerItem by remember { mutableStateOf<StreamItem?>(null) }

    val context = androidx.compose.ui.platform.LocalContext.current
    val notifPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { }

    LaunchedEffect(authPhase) {
        if (authPhase == AuthPhase.Ready && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    LaunchedEffect(Unit) {
        viewModel.toastMessages.collect { msg ->
            snackbarHostState.showSnackbar(msg)
        }
    }

    if (authPhase != AuthPhase.Ready) {
        onPlayerScreenActiveChanged(false)
        Scaffold(
            containerColor = StreamXColors.VoidBlack,
            snackbarHost = { SnackbarHost(snackbarHostState) },
        ) { inner ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(inner)
            ) {
                AuthScreen(
                    authPhase = authPhase,
                    isOnline = isOnline,
                    secureStorageState = secureStorageState,
                    onRecoverSecureStorage = viewModel::recoverSecureStorage,
                    onSaveApiCredentials = viewModel::saveApiCredentials,
                    onSubmitPhone = viewModel::submitPhone,
                    onSubmitCode = viewModel::submitCode,
                    onSubmitPassword = viewModel::submitPassword,
                    onRetry = viewModel::retryAuth,
                )
            }
        }
        return
    }

    val currentPlaying = activePlayerItem?.let { current ->
        items.find { it.messageId == current.messageId }
            ?: downloadTasks.find { it.fileId == current.fileId }?.toStreamItem()
            ?: current
    }

    LaunchedEffect(currentPlaying != null) {
        onPlayerScreenActiveChanged(currentPlaying != null)
    }

    if (currentPlaying != null) {
        val queuePool = remember(items, downloadTasks, selectedTab) {
            if (selectedTab == 1) {
                downloadTasks.map { it.toStreamItem() }.filter { it.isPlayableMedia }
            } else {
                items.filter { it.isPlayableMedia }
            }
        }
        if (isInPipMode) {
            PlayerScreen(
                initialItem = currentPlaying,
                queueItems = queuePool,
                downloadTasks = downloadTasks,
                sessionHost = viewModel.playerSessionHost,
                isInPipMode = true,
                onEnterPip = onEnterPip,
                onBack = { activePlayerItem = null },
                onStartDownload = viewModel::startDownload,
                onPauseDownload = viewModel::pauseDownload,
                onExportDownloads = viewModel::exportToDownloads,
            )
        } else {
            Scaffold(
                containerColor = StreamXColors.VoidBlack,
                snackbarHost = { SnackbarHost(snackbarHostState) },
            ) { inner ->
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(inner)
                ) {
                    PlayerScreen(
                        initialItem = currentPlaying,
                        queueItems = queuePool,
                        downloadTasks = downloadTasks,
                        sessionHost = viewModel.playerSessionHost,
                        isInPipMode = false,
                        onEnterPip = onEnterPip,
                        onBack = { activePlayerItem = null },
                        onStartDownload = viewModel::startDownload,
                        onPauseDownload = viewModel::pauseDownload,
                        onExportDownloads = viewModel::exportToDownloads,
                    )
                }
            }
        }
        return
    }

    Scaffold(
        containerColor = StreamXColors.VoidBlack,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        bottomBar = {
            NavigationBar(
                containerColor = StreamXColors.ObsidianSurface,
                contentColor = StreamXColors.TextPrimary,
            ) {
                NavigationBarItem(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    icon = { Icon(Icons.Rounded.Folder, contentDescription = "Library") },
                    label = { Text("Library") },
                    colors = navItemColors(),
                )
                NavigationBarItem(
                    selected = selectedTab == 1,
                    onClick = {
                        viewModel.refreshCacheSize()
                        selectedTab = 1
                    },
                    icon = { Icon(Icons.Rounded.Download, contentDescription = "Downloads") },
                    label = { Text("Downloads") },
                    colors = navItemColors(),
                )
                NavigationBarItem(
                    selected = selectedTab == 2,
                    onClick = { selectedTab = 2 },
                    icon = { Icon(Icons.Rounded.Person, contentDescription = "Account") },
                    label = { Text("Account") },
                    colors = navItemColors(),
                )
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            when (selectedTab) {
                0 -> LibraryScreen(
                    activeChatId = activeChatId,
                    activeChatTitle = activeChatTitle,
                    chatSources = chatSources,
                    items = items,
                    downloadTasks = downloadTasks,
                    selectedFilter = selectedFilter,
                    searchQuery = searchQuery,
                    isLoading = isLoading,
                    error = libraryError,
                    hasMore = hasMore,
                    isOnline = isOnline,
                    uploadState = uploadState,
                    onSelectFilter = viewModel::setFilter,
                    onSearchQueryChange = viewModel::setSearchQuery,
                    onSearchSubmit = viewModel::triggerSearch,
                    onRefresh = viewModel::refreshLibrary,
                    onLoadMore = viewModel::loadMore,
                    onSelectSource = viewModel::selectChatSource,
                    onRefreshSources = viewModel::refreshChatSources,
                    onUploadUri = viewModel::uploadFile,
                    onDismissUpload = viewModel::dismissUploadBanner,
                    onPlayItem = { activePlayerItem = it },
                    onStartDownload = viewModel::startDownload,
                    onPauseDownload = viewModel::pauseDownload,
                    onExportDownloads = viewModel::exportToDownloads,
                    onDeleteLocal = viewModel::cancelAndDeleteDownload,
                    onDeleteRemote = viewModel::deleteMessage,
                )

                1 -> DownloadsScreen(
                    downloads = downloadTasks,
                    cacheSizeBytes = cacheSizeBytes,
                    onPlayItem = { activePlayerItem = it },
                    onPauseDownload = viewModel::pauseDownload,
                    onResumeDownload = viewModel::resumeDownload,
                    onExportDownloads = viewModel::exportTaskToDownloads,
                    onCancelAndDelete = viewModel::cancelAndDeleteDownload,
                )

                2 -> SettingsScreen(
                    userProfile = userProfile,
                    activeChatTitle = activeChatTitle,
                    cacheSizeBytes = cacheSizeBytes,
                    secureStorageState = secureStorageState,
                    onRecoverSecureStorage = viewModel::recoverSecureStorage,
                    onRefreshCacheSize = viewModel::refreshCacheSize,
                    onClearCache = viewModel::clearCache,
                    onLogout = viewModel::logout,
                )
            }
        }
    }
}

@Composable
private fun navItemColors() = NavigationBarItemDefaults.colors(
    selectedIconColor = StreamXColors.VoidBlack,
    selectedTextColor = StreamXColors.NeonEmerald,
    indicatorColor = StreamXColors.NeonEmerald,
    unselectedIconColor = StreamXColors.TextSecondary,
    unselectedTextColor = StreamXColors.TextSecondary,
)
