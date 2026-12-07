package com.adolfstreamx.app.tdlib

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.util.Log
import com.adolfstreamx.app.data.AuthPhase
import com.adolfstreamx.app.data.ChatSource
import com.adolfstreamx.app.data.CredentialsStore
import com.adolfstreamx.app.data.MediaFilter
import com.adolfstreamx.app.data.MediaKind
import com.adolfstreamx.app.data.NetworkMonitor
import com.adolfstreamx.app.data.StreamItem
import com.adolfstreamx.app.data.UploadTaskState
import com.adolfstreamx.app.data.UserProfile
import com.adolfstreamx.app.download.DownloadController
import com.adolfstreamx.app.download.TdlibDownloadBackend
import com.adolfstreamx.app.player.TdlibStreamBackend
import io.github.tdlibandroid.ktx.TdClient
import io.github.tdlibandroid.ktx.TdException
import io.github.tdlibandroid.ktx.updatesOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.drinkless.tdlib.TdApi
import java.io.File
import java.io.FileInputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

class TdlibManager(
    private val appContext: Context,
    private val credentialsStore: CredentialsStore,
    private val networkMonitor: NetworkMonitor,
) : TdlibStreamBackend, TdlibDownloadBackend {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val tdlibDir: File = File(appContext.filesDir, "tdlib")
    private val uploadsCacheDir: File = File(appContext.cacheDir, "uploads")

    @Volatile
    private var client: TdClient? = null
    private var updatesJob: Job? = null
    private var libraryLoadJob: Job? = null
    private var thumbnailBatchJob: Job? = null
    private val libraryGeneration = AtomicLong(0L)

    @Volatile
    private var isShuttingDown = false

    @Volatile
    private var downloadController: DownloadController? = null

    private val _authPhase = MutableStateFlow<AuthPhase>(
        if (credentialsStore.hasValidApiCredentials) AuthPhase.Initializing else AuthPhase.NeedsApiKeys
    )
    val authPhase: StateFlow<AuthPhase> = _authPhase.asStateFlow()

    private val _userProfile = MutableStateFlow<UserProfile?>(null)
    val userProfile: StateFlow<UserProfile?> = _userProfile.asStateFlow()

    private val _chatSources = MutableStateFlow<List<ChatSource>>(emptyList())
    val chatSources: StateFlow<List<ChatSource>> = _chatSources.asStateFlow()

    private val _activeChatId = MutableStateFlow(credentialsStore.selectedChatId)
    val activeChatId: StateFlow<Long> = _activeChatId.asStateFlow()

    private val _activeChatTitle = MutableStateFlow(credentialsStore.selectedChatTitle)
    val activeChatTitle: StateFlow<String> = _activeChatTitle.asStateFlow()

    private val _items = MutableStateFlow<List<StreamItem>>(emptyList())
    val items: StateFlow<List<StreamItem>> = _items.asStateFlow()

    private val _isLoadingLibrary = MutableStateFlow(false)
    val isLoadingLibrary: StateFlow<Boolean> = _isLoadingLibrary.asStateFlow()

    private val _libraryError = MutableStateFlow<String?>(null)
    val libraryError: StateFlow<String?> = _libraryError.asStateFlow()

    private val _hasMoreItems = MutableStateFlow(true)
    val hasMoreItems: StateFlow<Boolean> = _hasMoreItems.asStateFlow()

    private val _uploadState = MutableStateFlow<UploadTaskState?>(null)
    val uploadState: StateFlow<UploadTaskState?> = _uploadState.asStateFlow()

    private val _cacheSizeBytes = MutableStateFlow(0L)
    val cacheSizeBytes: StateFlow<Long> = _cacheSizeBytes.asStateFlow()

    private val _connectionLabel = MutableStateFlow("Connecting...")
    val connectionLabel: StateFlow<String> = _connectionLabel.asStateFlow()

    private val _fileUpdates = MutableSharedFlow<TdApi.File>(
        extraBufferCapacity = 256,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    override val fileUpdates: SharedFlow<TdApi.File> = _fileUpdates.asSharedFlow()

    override val isNetworkConnected: StateFlow<Boolean>
        get() = networkMonitor.isOnline

    override val isOnline: StateFlow<Boolean>
        get() = networkMonitor.isOnline

    private val pendingUploadTempFiles = ConcurrentHashMap<Long, File>()
    private val pendingUploadFileIds = ConcurrentHashMap<Int, String>()

    // Thumbnail concurrency control & deduplication
    private val thumbnailSemaphore = Semaphore(MAX_CONCURRENT_THUMBNAILS)
    private val requestedThumbnails = ConcurrentHashMap.newKeySet<Int>()
    private val deduplicatedThumbnailRequests = AtomicLong(0L)

    // Throttled library-item file state updates
    private val pendingItemUpdates = ConcurrentHashMap<Int, TdApi.File>()
    @Volatile private var itemFlushJob: Job? = null

    private var oldestMessageId: Long = 0L
    private var currentFilter: MediaFilter = MediaFilter.ALL
    private var currentQuery: String = ""

    init {
        cleanupOrphanedUploadTempFiles()
        observeNetworkChanges()
        if (credentialsStore.hasValidApiCredentials) {
            startClient()
        }
    }

    fun attachDownloadController(controller: DownloadController) {
        this.downloadController = controller
    }

    private fun cleanupOrphanedUploadTempFiles() {
        scope.launch {
            try {
                if (!uploadsCacheDir.exists()) return@launch
                val activePaths = pendingUploadTempFiles.values.map { it.absolutePath }.toSet()
                uploadsCacheDir.listFiles()?.forEach { file ->
                    if (file.isFile && file.absolutePath !in activePaths) {
                        file.delete()
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Failed cleaning upload cache: ${e.message}")
            }
        }
    }

    private fun observeNetworkChanges() {
        scope.launch {
            var lastTypeName: String? = null
            networkMonitor.tdNetworkType.collect { netType ->
                val typeName = netType.javaClass.simpleName
                if (typeName != lastTypeName) {
                    lastTypeName = typeName
                    val td = client
                    if (td != null) {
                        try {
                            td.send(TdApi.SetNetworkType(netType))
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            Log.w(TAG, "SetNetworkType failed: ${e.message}")
                        }
                    }
                }
            }
        }
    }

    @Synchronized
    fun configureApiCredentials(apiId: Int, apiHash: String): Result<Unit> {
        val saved = credentialsStore.saveApiCredentials(apiId, apiHash)
        if (saved.isFailure) {
            return saved
        }
        restartClient()
        return Result.success(Unit)
    }

    @Synchronized
    fun startClient() {
        if (isShuttingDown || client != null) return
        if (!credentialsStore.hasValidApiCredentials) {
            _authPhase.value = AuthPhase.NeedsApiKeys
            return
        }
        tdlibDir.mkdirs()
        _authPhase.value = AuthPhase.Initializing

        val newClient = TdClient(
            filesDir = tdlibDir.absolutePath,
            verbosityLevel = 1,
            apiId = credentialsStore.apiId,
            apiHash = credentialsStore.apiHash,
        )
        client = newClient

        updatesJob?.cancel()
        updatesJob = scope.launch {
            launch {
                newClient.updatesOf<TdApi.UpdateAuthorizationState>().collect { update ->
                    handleAuthState(update.authorizationState)
                }
            }
            launch {
                newClient.updatesOf<TdApi.UpdateConnectionState>().collect { update ->
                    _connectionLabel.value = when (update.state) {
                        is TdApi.ConnectionStateWaitingForNetwork -> "Waiting for network"
                        is TdApi.ConnectionStateConnectingToProxy -> "Connecting to proxy..."
                        is TdApi.ConnectionStateConnecting -> "Connecting..."
                        is TdApi.ConnectionStateUpdating -> "Updating..."
                        is TdApi.ConnectionStateReady -> "Connected"
                        else -> "Connecting..."
                    }
                }
            }
            launch {
                newClient.updatesOf<TdApi.UpdateFile>().collect { update ->
                    handleFileUpdate(update.file)
                }
            }
            launch {
                newClient.updatesOf<TdApi.UpdateFileDownload>().collect { update ->
                    downloadController?.onTdlibDownloadStatusChanged(
                        fileId = update.fileId,
                        completeDate = update.completeDate,
                        isPaused = update.isPaused,
                    )
                }
            }
            launch {
                newClient.updatesOf<TdApi.UpdateFileAddedToDownloads>().collect { update ->
                    parseMessageToStreamItem(update.fileDownload.message)?.let {
                        downloadController?.onTdlibDownloadStatusChanged(
                            fileId = update.fileDownload.fileId,
                            completeDate = update.fileDownload.completeDate,
                            isPaused = update.fileDownload.isPaused,
                        )
                    }
                }
            }
            launch {
                newClient.updatesOf<TdApi.UpdateNewMessage>().collect { update ->
                    val msg = update.message
                    if (msg.chatId == _activeChatId.value && currentQuery.isBlank()) {
                        parseMessageToStreamItem(msg)?.let { newItem ->
                            _items.update { existing ->
                                if (existing.any { it.messageId == newItem.messageId }) existing
                                else listOf(newItem) + existing
                            }
                        }
                    }
                }
            }
            launch {
                newClient.updatesOf<TdApi.UpdateMessageSendSucceeded>().collect { update ->
                    pendingUploadTempFiles.remove(update.oldMessageId)?.delete()
                    val msg = update.message
                    val parsed = parseMessageToStreamItem(msg)
                    if (parsed != null) {
                        pendingUploadFileIds.remove(parsed.fileId)
                    }
                    _uploadState.value = UploadTaskState(
                        fileName = parsed?.fileName ?: (_uploadState.value?.fileName ?: "File"),
                        totalBytes = parsed?.sizeBytes ?: (_uploadState.value?.totalBytes ?: 0L),
                        uploadedBytes = parsed?.sizeBytes ?: (_uploadState.value?.totalBytes ?: 0L),
                        status = "Uploaded to Telegram",
                        isActive = false,
                    )
                    if (msg.chatId == _activeChatId.value && parsed != null) {
                        _items.update { existing ->
                            if (existing.any { it.messageId == parsed.messageId }) existing
                            else listOf(parsed) + existing
                        }
                    }
                }
            }
            launch {
                newClient.updatesOf<TdApi.UpdateMessageSendFailed>().collect { update ->
                    pendingUploadTempFiles.remove(update.oldMessageId)?.delete()
                    _uploadState.update { current ->
                        current?.copy(
                            status = "Upload failed",
                            isActive = false,
                            error = update.error.message,
                        )
                    }
                }
            }
            launch {
                newClient.errors.collect { err ->
                    Log.e(TAG, "TDLib client error: ${err.message}")
                    if (_authPhase.value != AuthPhase.Ready) {
                        _authPhase.value = AuthPhase.Error(err.message ?: "TDLib initialization failed")
                    } else {
                        _libraryError.value = err.message ?: "Telegram background error"
                    }
                }
            }
        }

        newClient.init()
        scope.launch {
            try {
                newClient.awaitInit()
                runCatching {
                    newClient.send(TdApi.SetNetworkType(networkMonitor.tdNetworkType.value))
                }
                val currentAuth = newClient.send(TdApi.GetAuthorizationState())
                handleAuthState(currentAuth)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (client === newClient) {
                    Log.e(TAG, "TDLib init failed: ${e.message}")
                    _authPhase.value = AuthPhase.Error(e.message ?: "Failed to initialize TDLib")
                }
            }
        }
    }

    @Synchronized
    fun restartClient() {
        updatesJob?.cancel()
        updatesJob = null
        client?.close()
        client = null
        if (!isShuttingDown) {
            startClient()
        }
    }

    private suspend fun handleAuthState(state: TdApi.AuthorizationState) {
        when (state) {
            is TdApi.AuthorizationStateWaitTdlibParameters -> {
                _authPhase.value = AuthPhase.Initializing
            }
            is TdApi.AuthorizationStateWaitPhoneNumber -> {
                _authPhase.value = AuthPhase.WaitPhone
            }
            is TdApi.AuthorizationStateWaitCode -> {
                val pattern = state.codeInfo?.type?.let { type ->
                    when (type) {
                        is TdApi.AuthenticationCodeTypeTelegramMessage -> "Sent via Telegram app"
                        is TdApi.AuthenticationCodeTypeSms -> "Sent via SMS"
                        else -> "Enter verification code"
                    }
                } ?: "Enter verification code"
                _authPhase.value = AuthPhase.WaitCode(pattern)
            }
            is TdApi.AuthorizationStateWaitPassword -> {
                _authPhase.value = AuthPhase.WaitPassword(state.passwordHint.orEmpty())
            }
            is TdApi.AuthorizationStateReady -> {
                _authPhase.value = AuthPhase.Ready
                onAuthorized()
            }
            is TdApi.AuthorizationStateLoggingOut,
            is TdApi.AuthorizationStateClosing -> {
                _authPhase.value = AuthPhase.Initializing
            }
            is TdApi.AuthorizationStateClosed -> {
                client = null
                _userProfile.value = null
                _items.value = emptyList()
                _chatSources.value = emptyList()
                if (!isShuttingDown) {
                    if (credentialsStore.hasValidApiCredentials) {
                        startClient()
                    } else {
                        _authPhase.value = AuthPhase.NeedsApiKeys
                    }
                }
            }
        }
    }

    private suspend fun onAuthorized() {
        val td = client ?: return
        try {
            val me = td.send(TdApi.GetMe())
            val fullName = listOfNotNull(
                me.firstName.takeIf { it.isNotBlank() },
                me.lastName.takeIf { it.isNotBlank() },
            ).joinToString(" ").ifBlank { "Telegram User" }

            val username = me.usernames?.editableUsername?.takeIf { it.isNotBlank() }
                ?: me.usernames?.activeUsernames?.firstOrNull()

            _userProfile.value = UserProfile(
                id = me.id,
                fullName = fullName,
                username = username,
                phoneNumber = me.phoneNumber.takeIf { it.isNotBlank() },
                isPremium = me.isPremium,
            )

            // Ensure Saved Messages private chat exists locally.
            val savedChat = td.send(TdApi.CreatePrivateChat(me.id, false))
            if (_activeChatId.value == 0L) {
                _activeChatId.value = savedChat.id
                _activeChatTitle.value = "Saved Messages"
                credentialsStore.selectedChatId = savedChat.id
                credentialsStore.selectedChatTitle = "Saved Messages"
            }

            loadChatSourcesInternal(me.id)
            refreshLibrary(currentFilter, currentQuery)
            refreshCacheSize()
            downloadController?.onTdlibReady()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Failed in onAuthorized: ${e.message}")
            _libraryError.value = e.message ?: "Failed to load Telegram account"
        }
    }

    private suspend fun loadChatSourcesInternal(myUserId: Long) {
        val td = client ?: return
        val sources = mutableListOf<ChatSource>()
        val seenIds = HashSet<Long>()

        try {
            val saved = td.send(TdApi.CreatePrivateChat(myUserId, false))
            seenIds.add(saved.id)
            sources.add(
                ChatSource(
                    chatId = saved.id,
                    title = "Saved Messages",
                    subtitle = "Your private Telegram cloud (0 server bandwidth)",
                    isSavedMessages = true,
                )
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "CreatePrivateChat failed: ${e.message}")
        }

        try {
            val adolfBotChat = td.send(TdApi.SearchPublicChat("AdolfFTLbot"))
            if (seenIds.add(adolfBotChat.id)) {
                sources.add(
                    ChatSource(
                        chatId = adolfBotChat.id,
                        title = adolfBotChat.title.ifBlank { "Adolf-StreamX Bot" },
                        subtitle = "@AdolfFTLbot chat media",
                        isBot = true,
                    )
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.d(TAG, "AdolfFTLbot lookup skipped: ${e.message}")
        }

        try {
            try {
                td.send(TdApi.LoadChats(TdApi.ChatListMain(), 40))
            } catch (_: TdException) {
                // LoadChats throws 404 when all chats are already loaded.
            }
            val chats = td.send(TdApi.GetChats(TdApi.ChatListMain(), 40))
            for (chatId in chats.chatIds) {
                if (!seenIds.add(chatId)) continue
                try {
                    val chat = td.send(TdApi.GetChat(chatId))
                    val type = chat.type
                    val isBot = (type as? TdApi.ChatTypePrivate)?.let { priv ->
                        try {
                            td.send(TdApi.GetUser(priv.userId)).type is TdApi.UserTypeBot
                        } catch (_: Exception) {
                            false
                        }
                    } ?: false
                    val subtitle = when (type) {
                        is TdApi.ChatTypeSupergroup -> if (type.isChannel) "Channel" else "Group"
                        is TdApi.ChatTypeBasicGroup -> "Group"
                        is TdApi.ChatTypePrivate -> if (isBot) "Telegram Bot" else "Private Chat"
                        else -> "Chat"
                    }
                    sources.add(
                        ChatSource(
                            chatId = chat.id,
                            title = chat.title.ifBlank { "Chat $chatId" },
                            subtitle = subtitle,
                            isBot = isBot,
                        )
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Skipping chatId=$chatId: ${e.message}")
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "GetChats failed: ${e.message}")
        }

        _chatSources.value = sources
    }

    fun selectChatSource(source: ChatSource) {
        _activeChatId.value = source.chatId
        _activeChatTitle.value = source.title
        credentialsStore.selectedChatId = source.chatId
        credentialsStore.selectedChatTitle = source.title
        refreshLibrary(currentFilter, currentQuery)
    }

    fun refreshChatSources() {
        val myId = _userProfile.value?.id ?: return
        scope.launch {
            loadChatSourcesInternal(myId)
        }
    }

    fun submitPhone(phone: String): Job = scope.launch {
        val td = client ?: return@launch
        try {
            val formatted = phone.trim().let { if (it.startsWith("+")) it else "+$it" }
            td.send(TdApi.SetAuthenticationPhoneNumber(formatted, null))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _authPhase.value = AuthPhase.Error(e.message ?: "Invalid phone number")
        }
    }

    fun submitCode(code: String): Job = scope.launch {
        val td = client ?: return@launch
        try {
            td.send(TdApi.CheckAuthenticationCode(code.trim()))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _authPhase.value = AuthPhase.Error(e.message ?: "Invalid verification code")
        }
    }

    fun submitPassword(password: String): Job = scope.launch {
        val td = client ?: return@launch
        try {
            td.send(TdApi.CheckAuthenticationPassword(password))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _authPhase.value = AuthPhase.Error(e.message ?: "Incorrect 2FA password")
        }
    }

    fun retryAuthFromError() {
        scope.launch {
            val td = client
            if (td == null) {
                startClient()
                return@launch
            }
            try {
                val state = td.send(TdApi.GetAuthorizationState())
                handleAuthState(state)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "retryAuthFromError restarting client: ${e.message}")
                restartClient()
            }
        }
    }

    fun logout() {
        scope.launch {
            try {
                credentialsStore.clearSelectedChat()
                _activeChatId.value = 0L
                _activeChatTitle.value = "Saved Messages"
                client?.send(TdApi.LogOut())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Logout error: ${e.message}")
                restartClient()
            }
        }
    }

    fun refreshLibrary(filter: MediaFilter = currentFilter, query: String = currentQuery) {
        currentFilter = filter
        currentQuery = query
        oldestMessageId = 0L
        _hasMoreItems.value = true
        libraryLoadJob?.cancel()
        thumbnailBatchJob?.cancel()
        requestedThumbnails.clear()
        loadLibraryPage(reset = true)
    }

    fun loadMoreLibrary() {
        if (_isLoadingLibrary.value || !_hasMoreItems.value || oldestMessageId == 0L) return
        loadLibraryPage(reset = false)
    }

    private fun loadLibraryPage(reset: Boolean) {
        val chatId = _activeChatId.value
        val td = client ?: return
        if (chatId == 0L) return

        val gen = libraryGeneration.incrementAndGet()
        libraryLoadJob = scope.launch {
            _isLoadingLibrary.value = true
            _libraryError.value = null
            try {
                val fromId = if (reset) 0L else oldestMessageId
                val collected = mutableListOf<StreamItem>()
                var cursorId = fromId
                var pagesScanned = 0

                val maxScans = if (currentFilter == MediaFilter.ALL && currentQuery.isBlank()) 3 else 1
                while (pagesScanned < maxScans) {
                    if (libraryGeneration.get() != gen) return@launch
                    pagesScanned++
                    val messages: Array<TdApi.Message>
                    val nextFromId: Long?

                    if (currentFilter == MediaFilter.ALL && currentQuery.isBlank()) {
                        val history = td.send(
                            TdApi.GetChatHistory(chatId, cursorId, 0, 50, false)
                        )
                        messages = history.messages
                        nextFromId = messages.lastOrNull()?.id
                    } else {
                        val searchFilter = when (currentFilter) {
                            MediaFilter.VIDEO -> TdApi.SearchMessagesFilterVideo()
                            MediaFilter.DOCUMENT -> TdApi.SearchMessagesFilterDocument()
                            MediaFilter.AUDIO -> TdApi.SearchMessagesFilterAudio()
                            MediaFilter.ALL -> null
                        }
                        val found = td.send(
                            TdApi.SearchChatMessages(
                                chatId,
                                null,
                                currentQuery.trim(),
                                null,
                                cursorId,
                                0,
                                50,
                                searchFilter,
                            )
                        )
                        messages = found.messages
                        nextFromId = found.nextFromMessageId.takeIf { it != 0L }
                    }

                    if (messages.isEmpty()) {
                        if (libraryGeneration.get() == gen) {
                            _hasMoreItems.value = false
                        }
                        break
                    }

                    for (msg in messages) {
                        parseMessageToStreamItem(msg)?.let { item ->
                            collected.add(item)
                        }
                    }

                    if (nextFromId == null || nextFromId == cursorId) {
                        if (libraryGeneration.get() == gen) {
                            _hasMoreItems.value = false
                        }
                        break
                    }
                    cursorId = nextFromId
                    if (libraryGeneration.get() == gen) {
                        oldestMessageId = cursorId
                    }
                    if (collected.size >= 20) break
                }

                if (libraryGeneration.get() != gen || _activeChatId.value != chatId) {
                    return@launch
                }

                _items.update { existing ->
                    if (reset) collected.distinctBy { it.messageId }
                    else (existing + collected).distinctBy { it.messageId }
                }

                scheduleThumbnailsBounded(td, collected, gen)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (libraryGeneration.get() == gen) {
                    Log.w(TAG, "Library load failed: ${e.message}")
                    _libraryError.value = e.message ?: "Could not fetch Telegram media"
                }
            } finally {
                if (libraryGeneration.get() == gen) {
                    _isLoadingLibrary.value = false
                }
            }
        }
    }

    private fun scheduleThumbnailsBounded(td: TdClient, items: List<StreamItem>, gen: Long) {
        val thumbIds = items
            .mapNotNull { item ->
                if (item.thumbnailPath == null) item.thumbnailFileId else null
            }
            .distinct()
        if (thumbIds.isEmpty()) return

        thumbnailBatchJob = scope.launch {
            for (thumbId in thumbIds) {
                if (libraryGeneration.get() != gen) break
                if (!requestedThumbnails.add(thumbId)) {
                    deduplicatedThumbnailRequests.incrementAndGet()
                    continue
                }
                launch {
                    thumbnailSemaphore.withPermit {
                        if (libraryGeneration.get() != gen) return@withPermit
                        try {
                            td.send(TdApi.DownloadFile(thumbId, 4, 0L, 0L, false))
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            requestedThumbnails.remove(thumbId)
                            Log.d(TAG, "Thumbnail download skipped id=$thumbId: ${e.message}")
                        }
                    }
                }
            }
        }
    }

    override fun parseMessageToStreamItem(message: TdApi.Message): StreamItem? {
        val dateSec = message.date.toLong()
        return when (val content = message.content) {
            is TdApi.MessageVideo -> {
                val video = content.video
                val file = video.video
                val caption = content.caption?.text.orEmpty()
                val rawName = video.fileName.ifBlank { "video_${message.id}.mp4" }
                val displayTitle = caption.lineSequence().firstOrNull()?.takeIf { it.isNotBlank() } ?: rawName
                StreamItem(
                    messageId = message.id,
                    chatId = message.chatId,
                    fileId = file.id,
                    title = displayTitle,
                    fileName = rawName,
                    mimeType = video.mimeType.ifBlank { "video/mp4" },
                    sizeBytes = maxOf(file.size, file.expectedSize),
                    durationSec = video.duration,
                    width = video.width,
                    height = video.height,
                    dateEpochSec = dateSec,
                    kind = MediaKind.VIDEO,
                    supportsStreaming = video.supportsStreaming,
                    thumbnailFileId = video.thumbnail?.file?.id,
                    thumbnailPath = video.thumbnail?.file?.local?.path?.takeIf {
                        it.isNotBlank() && video.thumbnail?.file?.local?.isDownloadingCompleted == true
                    },
                    localPath = file.local.path.takeIf { it.isNotBlank() },
                    downloadedBytes = file.local.downloadedSize,
                    isDownloading = file.local.isDownloadingActive,
                    isCompleted = file.local.isDownloadingCompleted,
                    caption = caption,
                )
            }
            is TdApi.MessageDocument -> {
                val doc = content.document
                val file = doc.document
                val caption = content.caption?.text.orEmpty()
                val rawName = doc.fileName.ifBlank { "file_${message.id}" }
                val displayTitle = caption.lineSequence().firstOrNull()?.takeIf { it.isNotBlank() } ?: rawName
                val mime = doc.mimeType.ifBlank { guessMimeFromName(rawName) }
                val kind = when {
                    mime.startsWith("video/", ignoreCase = true) -> MediaKind.VIDEO
                    mime.startsWith("audio/", ignoreCase = true) -> MediaKind.AUDIO
                    else -> MediaKind.DOCUMENT
                }
                StreamItem(
                    messageId = message.id,
                    chatId = message.chatId,
                    fileId = file.id,
                    title = displayTitle,
                    fileName = rawName,
                    mimeType = mime,
                    sizeBytes = maxOf(file.size, file.expectedSize),
                    dateEpochSec = dateSec,
                    kind = kind,
                    supportsStreaming = true,
                    thumbnailFileId = doc.thumbnail?.file?.id,
                    thumbnailPath = doc.thumbnail?.file?.local?.path?.takeIf {
                        it.isNotBlank() && doc.thumbnail?.file?.local?.isDownloadingCompleted == true
                    },
                    localPath = file.local.path.takeIf { it.isNotBlank() },
                    downloadedBytes = file.local.downloadedSize,
                    isDownloading = file.local.isDownloadingActive,
                    isCompleted = file.local.isDownloadingCompleted,
                    caption = caption,
                )
            }
            is TdApi.MessageAudio -> {
                val audio = content.audio
                val file = audio.audio
                val rawName = audio.fileName.ifBlank { "audio_${message.id}.mp3" }
                val title = listOfNotNull(
                    audio.performer.takeIf { it.isNotBlank() },
                    audio.title.takeIf { it.isNotBlank() },
                ).joinToString(" — ").ifBlank { rawName }
                StreamItem(
                    messageId = message.id,
                    chatId = message.chatId,
                    fileId = file.id,
                    title = title,
                    fileName = rawName,
                    mimeType = audio.mimeType.ifBlank { "audio/mpeg" },
                    sizeBytes = maxOf(file.size, file.expectedSize),
                    durationSec = audio.duration,
                    dateEpochSec = dateSec,
                    kind = MediaKind.AUDIO,
                    supportsStreaming = true,
                    thumbnailFileId = audio.albumCoverThumbnail?.file?.id,
                    thumbnailPath = audio.albumCoverThumbnail?.file?.local?.path?.takeIf {
                        it.isNotBlank() && audio.albumCoverThumbnail?.file?.local?.isDownloadingCompleted == true
                    },
                    localPath = file.local.path.takeIf { it.isNotBlank() },
                    downloadedBytes = file.local.downloadedSize,
                    isDownloading = file.local.isDownloadingActive,
                    isCompleted = file.local.isDownloadingCompleted,
                    caption = content.caption?.text.orEmpty(),
                )
            }
            is TdApi.MessageAnimation -> {
                val anim = content.animation
                val file = anim.animation
                val rawName = anim.fileName.ifBlank { "animation_${message.id}.mp4" }
                StreamItem(
                    messageId = message.id,
                    chatId = message.chatId,
                    fileId = file.id,
                    title = rawName,
                    fileName = rawName,
                    mimeType = anim.mimeType.ifBlank { "video/mp4" },
                    sizeBytes = maxOf(file.size, file.expectedSize),
                    durationSec = anim.duration,
                    width = anim.width,
                    height = anim.height,
                    dateEpochSec = dateSec,
                    kind = MediaKind.ANIMATION,
                    supportsStreaming = true,
                    thumbnailFileId = anim.thumbnail?.file?.id,
                    thumbnailPath = anim.thumbnail?.file?.local?.path?.takeIf {
                        it.isNotBlank() && anim.thumbnail?.file?.local?.isDownloadingCompleted == true
                    },
                    localPath = file.local.path.takeIf { it.isNotBlank() },
                    downloadedBytes = file.local.downloadedSize,
                    isDownloading = file.local.isDownloadingActive,
                    isCompleted = file.local.isDownloadingCompleted,
                    caption = content.caption?.text.orEmpty(),
                )
            }
            else -> null
        }
    }

    private fun handleFileUpdate(file: TdApi.File) {
        _fileUpdates.tryEmit(file)
        downloadController?.onFileUpdate(file)

        val uploadName = pendingUploadFileIds[file.id]
        if (uploadName != null) {
            val total = maxOf(file.size, file.expectedSize)
            _uploadState.value = UploadTaskState(
                fileName = uploadName,
                totalBytes = total,
                uploadedBytes = file.remote.uploadedSize,
                status = if (file.remote.isUploadingCompleted) "Finalizing message..." else "Uploading directly to Telegram...",
                isActive = !file.remote.isUploadingCompleted,
            )
        }

        // Batch non-terminal _items updates to prevent unnecessary recompositions on high-speed downloads.
        pendingItemUpdates[file.id] = file
        if (file.local.isDownloadingCompleted) {
            flushPendingItemUpdates()
        } else if (itemFlushJob?.isActive != true) {
            itemFlushJob = scope.launch {
                delay(250L)
                flushPendingItemUpdates()
            }
        }
    }

    private fun flushPendingItemUpdates() {
        if (pendingItemUpdates.isEmpty()) return
        val snapshot = HashMap<Int, TdApi.File>()
        val keys = pendingItemUpdates.keys.toList()
        for (k in keys) {
            pendingItemUpdates.remove(k)?.let { snapshot[k] = it }
        }
        if (snapshot.isEmpty()) return

        _items.update { current ->
            var changed = false
            val updated = current.map { item ->
                val f = snapshot[item.fileId]
                val thumb = item.thumbnailFileId?.let { snapshot[it] }
                when {
                    f != null -> {
                        changed = true
                        item.copy(
                            localPath = f.local.path.takeIf { it.isNotBlank() } ?: item.localPath,
                            downloadedBytes = f.local.downloadedSize,
                            isDownloading = f.local.isDownloadingActive,
                            isCompleted = f.local.isDownloadingCompleted,
                            sizeBytes = maxOf(item.sizeBytes, maxOf(f.size, f.expectedSize)),
                        )
                    }
                    thumb != null && thumb.local.isDownloadingCompleted -> {
                        changed = true
                        item.copy(thumbnailPath = thumb.local.path.takeIf { it.isNotBlank() })
                    }
                    else -> item
                }
            }
            if (changed) updated else current
        }
    }

    fun uploadUri(uri: Uri, targetChatId: Long = _activeChatId.value) {
        val td = client ?: return
        if (targetChatId == 0L) return

        scope.launch {
            var tempFile: File? = null
            try {
                val (fileName, fileSize) = resolveUriMeta(uri)
                _uploadState.value = UploadTaskState(
                    fileName = fileName,
                    totalBytes = fileSize,
                    uploadedBytes = 0L,
                    status = "Preparing file...",
                    isActive = true,
                )

                uploadsCacheDir.mkdirs()
                val safeName = fileName.replace(Regex("[^a-zA-Z0-9._-]"), "_")
                tempFile = File(uploadsCacheDir, "${System.currentTimeMillis()}_$safeName")

                appContext.contentResolver.openInputStream(uri)?.use { input ->
                    tempFile.outputStream().use { output ->
                        input.copyTo(output, bufferSize = 256 * 1024)
                    }
                } ?: throw IllegalStateException("Unable to read selected file")

                _uploadState.value = UploadTaskState(
                    fileName = fileName,
                    totalBytes = tempFile.length(),
                    uploadedBytes = 0L,
                    status = "Starting Telegram upload...",
                    isActive = true,
                )

                val sentMsg = td.send(
                    TdApi.SendMessage(
                        targetChatId,
                        null,
                        null,
                        null,
                        null,
                        TdApi.InputMessageDocument(
                            TdApi.InputDocument(
                                TdApi.InputFileLocal(tempFile.absolutePath),
                                null,
                                false,
                            ),
                            TdApi.FormattedText("Uploaded via Adolf-StreamX", emptyArray()),
                        ),
                    )
                )
                pendingUploadTempFiles[sentMsg.id] = tempFile
                val docFileId = (sentMsg.content as? TdApi.MessageDocument)?.document?.document?.id
                if (docFileId != null) {
                    pendingUploadFileIds[docFileId] = fileName
                }
            } catch (e: CancellationException) {
                tempFile?.delete()
                throw e
            } catch (e: Exception) {
                tempFile?.delete()
                _uploadState.value = UploadTaskState(
                    fileName = _uploadState.value?.fileName ?: "Upload",
                    totalBytes = _uploadState.value?.totalBytes ?: 0L,
                    uploadedBytes = 0L,
                    status = "Upload failed",
                    isActive = false,
                    error = e.message ?: "Failed to upload file",
                )
            }
        }
    }

    fun dismissUploadBanner() {
        if (_uploadState.value?.isActive == false) {
            _uploadState.value = null
        }
    }

    override suspend fun addFileToDownloads(
        fileId: Int,
        chatId: Long,
        messageId: Long,
        priority: Int,
    ): Result<TdApi.File> {
        val td = client ?: return Result.failure(IllegalStateException("Telegram client not initialized"))
        return try {
            val file = td.send(TdApi.AddFileToDownloads(fileId, chatId, messageId, priority))
            handleFileUpdate(file)
            Result.success(file)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "AddFileToDownloads failed id=$fileId: ${e.message}")
            Result.failure(e)
        }
    }

    override suspend fun downloadFileDirect(fileId: Int, priority: Int): Result<TdApi.File> {
        val td = client ?: return Result.failure(IllegalStateException("Telegram client not initialized"))
        return try {
            val file = td.send(TdApi.DownloadFile(fileId, priority, 0L, 0L, false))
            handleFileUpdate(file)
            Result.success(file)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "DownloadFile failed id=$fileId: ${e.message}")
            Result.failure(e)
        }
    }

    override suspend fun toggleDownloadPaused(fileId: Int, isPaused: Boolean): Result<Unit> {
        val td = client ?: return Result.failure(IllegalStateException("Telegram client not initialized"))
        return try {
            td.send(TdApi.ToggleDownloadIsPaused(fileId, isPaused))
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "ToggleDownloadIsPaused($isPaused) failed id=$fileId: ${e.message}")
            Result.failure(e)
        }
    }

    override suspend fun removeFileFromDownloads(fileId: Int, deleteFromCache: Boolean): Result<Unit> {
        val td = client ?: return Result.failure(IllegalStateException("Telegram client not initialized"))
        return try {
            td.send(TdApi.RemoveFileFromDownloads(fileId, deleteFromCache))
            getFile(fileId)?.let { handleFileUpdate(it) }
            refreshCacheSize()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "RemoveFileFromDownloads failed id=$fileId: ${e.message}")
            Result.failure(e)
        }
    }

    override suspend fun cancelDownloadFile(fileId: Int): Result<Unit> {
        val td = client ?: return Result.failure(IllegalStateException("Telegram client not initialized"))
        return try {
            td.send(TdApi.CancelDownloadFile(fileId, false))
            getFile(fileId)?.let { handleFileUpdate(it) }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "CancelDownloadFile failed id=$fileId: ${e.message}")
            Result.failure(e)
        }
    }

    override suspend fun deleteFile(fileId: Int): Result<Unit> {
        val td = client ?: return Result.failure(IllegalStateException("Telegram client not initialized"))
        return try {
            td.send(TdApi.DeleteFile(fileId))
            getFile(fileId)?.let { handleFileUpdate(it) }
            refreshCacheSize()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "DeleteFile failed id=$fileId: ${e.message}")
            Result.failure(e)
        }
    }

    override suspend fun searchFileDownloads(
        onlyActive: Boolean,
        onlyCompleted: Boolean,
        limit: Int,
    ): List<TdApi.FileDownload> {
        val td = client ?: return emptyList()
        return try {
            val found = td.send(TdApi.SearchFileDownloads("", onlyActive, onlyCompleted, "", limit))
            found.files.toList()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "SearchFileDownloads failed: ${e.message}")
            emptyList()
        }
    }

    fun deleteRemoteMessage(item: StreamItem, onResult: (Result<Unit>) -> Unit = {}) {
        val td = client ?: run {
            onResult(Result.failure(IllegalStateException("Telegram client not initialized")))
            return
        }
        scope.launch {
            try {
                td.send(TdApi.DeleteMessages(item.chatId, longArrayOf(item.messageId), true))
                _items.update { list -> list.filterNot { it.messageId == item.messageId } }
                onResult(Result.success(Unit))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "DeleteMessages failed: ${e.message}")
                _libraryError.value = e.message ?: "Failed to delete message"
                onResult(Result.failure(e))
            }
        }
    }

    override suspend fun requestStreamChunk(fileId: Int, offset: Long, limit: Long): Result<TdApi.File> {
        val td = client ?: return Result.failure(IllegalStateException("Telegram client not initialized"))
        return try {
            val file = td.send(TdApi.DownloadFile(fileId, 32, offset, limit, false))
            Result.success(file)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "requestStreamChunk failed id=$fileId offset=$offset: ${e.message}")
            Result.failure(e)
        }
    }

    override suspend fun getFile(fileId: Int): TdApi.File? {
        val td = client ?: return null
        return try {
            td.send(TdApi.GetFile(fileId))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "GetFile failed id=$fileId: ${e.message}")
            null
        }
    }

    override suspend fun getDownloadedPrefixSize(fileId: Int, offset: Long): Long {
        val td = client ?: return 0L
        return try {
            td.send(TdApi.GetFileDownloadedPrefixSize(fileId, offset)).size
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "GetFileDownloadedPrefixSize failed id=$fileId offset=$offset: ${e.message}")
            0L
        }
    }

    override fun cancelStreamDownloadIfNeeded(fileId: Int) {
        if (isFullDownloadActive(fileId)) return
        val td = client ?: return
        scope.launch {
            try {
                td.send(TdApi.CancelDownloadFile(fileId, false))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.d(TAG, "cancelStreamDownloadIfNeeded id=$fileId: ${e.message}")
            }
        }
    }

    override fun isFullDownloadActive(fileId: Int): Boolean {
        return downloadController?.isDownloadTrackedActive(fileId) == true
    }

    fun getDeduplicatedThumbnailCount(): Long = deduplicatedThumbnailRequests.get()

    suspend fun exportToPublicDownloads(
        localPath: String?,
        fileName: String,
        mimeType: String,
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val sourcePath = localPath ?: error("File is not downloaded yet")
            val source = File(sourcePath)
            if (!source.exists()) error("Cached file not found on disk")

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                    put(MediaStore.Downloads.MIME_TYPE, mimeType)
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
                val resolver = appContext.contentResolver
                val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    ?: error("Could not create file in Downloads")
                try {
                    resolver.openOutputStream(uri)?.use { out ->
                        FileInputStream(source).use { input ->
                            input.copyTo(out, bufferSize = 256 * 1024)
                        }
                    } ?: error("Unable to open Downloads output stream")
                    values.clear()
                    values.put(MediaStore.Downloads.IS_PENDING, 0)
                    resolver.update(uri, values, null, null)
                } catch (e: Exception) {
                    resolver.delete(uri, null, null)
                    throw e
                }
                "Saved to Downloads/$fileName"
            } else {
                @Suppress("DEPRECATION")
                val downloadsDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                downloadsDir.mkdirs()
                val target = File(downloadsDir, fileName)
                val tempTarget = File(downloadsDir, "$fileName.part")
                try {
                    FileInputStream(source).use { input ->
                        tempTarget.outputStream().use { out ->
                            input.copyTo(out, bufferSize = 256 * 1024)
                        }
                    }
                    if (!tempTarget.renameTo(target)) {
                        tempTarget.copyTo(target, overwrite = true)
                        tempTarget.delete()
                    }
                } catch (e: Exception) {
                    tempTarget.delete()
                    throw e
                }
                "Saved to ${target.absolutePath}"
            }
        }
    }

    fun refreshCacheSize() {
        scope.launch {
            val filesFolder = File(tdlibDir, "files")
            val size = if (filesFolder.exists()) {
                filesFolder.walkTopDown().filter { it.isFile }.sumOf { it.length() }
            } else {
                0L
            }
            _cacheSizeBytes.value = size
        }
    }

    fun clearStreamCache() {
        scope.launch {
            val td = client
            if (td != null) {
                _items.value.forEach { item ->
                    if (!isFullDownloadActive(item.fileId)) {
                        try {
                            td.send(TdApi.DeleteFile(item.fileId))
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            Log.d(TAG, "clearStreamCache skip id=${item.fileId}: ${e.message}")
                        }
                    }
                }
            }
            refreshCacheSize()
            refreshLibrary(currentFilter, currentQuery)
        }
    }

    private fun resolveUriMeta(uri: Uri): Pair<String, Long> {
        var name = "upload_${System.currentTimeMillis()}"
        var size = 0L
        appContext.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (nameIdx >= 0) {
                    cursor.getString(nameIdx)?.takeIf { it.isNotBlank() }?.let { name = it }
                }
                if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) {
                    size = cursor.getLong(sizeIdx)
                }
            }
        }
        return name to size
    }

    private fun guessMimeFromName(fileName: String): String {
        return when (fileName.substringAfterLast('.', "").lowercase()) {
            "mp4", "m4v" -> "video/mp4"
            "mkv" -> "video/x-matroska"
            "webm" -> "video/webm"
            "avi" -> "video/x-msvideo"
            "mov" -> "video/quicktime"
            "mp3" -> "audio/mpeg"
            "m4a" -> "audio/mp4"
            "flac" -> "audio/flac"
            "ogg", "opus" -> "audio/ogg"
            "wav" -> "audio/wav"
            "pdf" -> "application/pdf"
            "apk" -> "application/vnd.android.package-archive"
            "zip" -> "application/zip"
            else -> "application/octet-stream"
        }
    }

    fun shutdown() {
        isShuttingDown = true
        libraryLoadJob?.cancel()
        thumbnailBatchJob?.cancel()
        itemFlushJob?.cancel()
        updatesJob?.cancel()
        client?.close()
        client = null
        scope.cancel()
    }

    companion object {
        private const val TAG = "TdlibManager"
        private const val MAX_CONCURRENT_THUMBNAILS = 4
    }
}
