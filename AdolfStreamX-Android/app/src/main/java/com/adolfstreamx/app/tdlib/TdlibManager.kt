package com.adolfstreamx.app.tdlib

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import com.adolfstreamx.app.data.AuthPhase
import com.adolfstreamx.app.data.ChatSource
import com.adolfstreamx.app.data.CredentialsStore
import com.adolfstreamx.app.data.MediaFilter
import com.adolfstreamx.app.data.MediaKind
import com.adolfstreamx.app.data.StreamItem
import com.adolfstreamx.app.data.UploadTaskState
import com.adolfstreamx.app.data.UserProfile
import io.github.tdlibandroid.ktx.TdClient
import io.github.tdlibandroid.ktx.TdException
import io.github.tdlibandroid.ktx.updatesOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.drinkless.tdlib.TdApi
import java.io.File
import java.io.FileInputStream
import java.util.concurrent.ConcurrentHashMap

class TdlibManager(
    private val appContext: Context,
    private val credentialsStore: CredentialsStore,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val tdlibDir: File = File(appContext.filesDir, "tdlib")
    private val uploadsCacheDir: File = File(appContext.cacheDir, "uploads")

    @Volatile
    private var client: TdClient? = null
    private var updatesJob: Job? = null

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

    private val _fileUpdates = MutableSharedFlow<TdApi.File>(
        extraBufferCapacity = 256,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    val fileUpdates: SharedFlow<TdApi.File> = _fileUpdates.asSharedFlow()

    private val fullDownloadFileIds = ConcurrentHashMap.newKeySet<Int>()
    private val pendingUploadTempFiles = ConcurrentHashMap<Long, File>()
    private val pendingUploadFileIds = ConcurrentHashMap<Int, String>()

    private var oldestMessageId: Long = 0L
    private var currentFilter: MediaFilter = MediaFilter.ALL
    private var currentQuery: String = ""

    init {
        if (credentialsStore.hasValidApiCredentials) {
            startClient()
        }
    }

    @Synchronized
    fun configureApiCredentials(apiId: Int, apiHash: String) {
        credentialsStore.saveApiCredentials(apiId, apiHash)
        restartClient()
    }

    @Synchronized
    fun startClient() {
        if (client != null) return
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
                newClient.updatesOf<TdApi.UpdateFile>().collect { update ->
                    handleFileUpdate(update.file)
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
                            error = update.error.message
                        )
                    }
                }
            }
            launch {
                newClient.errors.collect { err ->
                    _authPhase.value = AuthPhase.Error(err.message ?: "TDLib initialization failed")
                }
            }
        }

        newClient.init()
        scope.launch {
            try {
                newClient.awaitInit()
                val currentAuth = newClient.send(TdApi.GetAuthorizationState())
                handleAuthState(currentAuth)
            } catch (e: Exception) {
                if (client === newClient) {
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
        startClient()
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
                if (credentialsStore.hasValidApiCredentials) {
                    startClient()
                } else {
                    _authPhase.value = AuthPhase.NeedsApiKeys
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
                me.lastName.takeIf { it.isNotBlank() }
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
        } catch (e: Exception) {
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
        } catch (_: Exception) {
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
        } catch (_: Exception) {
        }

        try {
            try {
                td.send(TdApi.LoadChats(TdApi.ChatListMain(), 40))
            } catch (_: TdException) {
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
                } catch (_: Exception) {
                }
            }
        } catch (_: Exception) {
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
        } catch (e: Exception) {
            _authPhase.value = AuthPhase.Error(e.message ?: "Invalid phone number")
        }
    }

    fun submitCode(code: String): Job = scope.launch {
        val td = client ?: return@launch
        try {
            td.send(TdApi.CheckAuthenticationCode(code.trim()))
        } catch (e: Exception) {
            _authPhase.value = AuthPhase.Error(e.message ?: "Invalid verification code")
        }
    }

    fun submitPassword(password: String): Job = scope.launch {
        val td = client ?: return@launch
        try {
            td.send(TdApi.CheckAuthenticationPassword(password))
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
            } catch (_: Exception) {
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
            } catch (_: Exception) {
                restartClient()
            }
        }
    }

    fun refreshLibrary(filter: MediaFilter = currentFilter, query: String = currentQuery) {
        currentFilter = filter
        currentQuery = query
        oldestMessageId = 0L
        _hasMoreItems.value = true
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

        scope.launch {
            _isLoadingLibrary.value = true
            _libraryError.value = null
            try {
                val fromId = if (reset) 0L else oldestMessageId
                val collected = mutableListOf<StreamItem>()
                var cursorId = fromId
                var pagesScanned = 0

                // When showing ALL without query, scan up to 3 pages of chat history to gather media items.
                val maxScans = if (currentFilter == MediaFilter.ALL && currentQuery.isBlank()) 3 else 1
                while (pagesScanned < maxScans) {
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
                                searchFilter
                            )
                        )
                        messages = found.messages
                        nextFromId = found.nextFromMessageId.takeIf { it != 0L }
                    }

                    if (messages.isEmpty()) {
                        _hasMoreItems.value = false
                        break
                    }

                    for (msg in messages) {
                        parseMessageToStreamItem(msg)?.let { item ->
                            collected.add(item)
                            if (item.thumbnailFileId != null && item.thumbnailPath == null) {
                                launch {
                                    try {
                                        td.send(TdApi.DownloadFile(item.thumbnailFileId, 4, 0L, 0L, false))
                                    } catch (_: Exception) {
                                    }
                                }
                            }
                        }
                    }

                    if (nextFromId == null || nextFromId == cursorId) {
                        _hasMoreItems.value = false
                        break
                    }
                    cursorId = nextFromId
                    oldestMessageId = cursorId
                    if (collected.size >= 20) break
                }

                _items.update { existing ->
                    if (reset) collected.distinctBy { it.messageId }
                    else (existing + collected).distinctBy { it.messageId }
                }
            } catch (e: Exception) {
                _libraryError.value = e.message ?: "Could not fetch Telegram media"
            } finally {
                _isLoadingLibrary.value = false
            }
        }
    }

    private fun parseMessageToStreamItem(message: TdApi.Message): StreamItem? {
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
                    audio.title.takeIf { it.isNotBlank() }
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

        if (file.local.isDownloadingCompleted) {
            fullDownloadFileIds.remove(file.id)
        }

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

        _items.update { current ->
            var changed = false
            val updated = current.map { item ->
                when {
                    item.fileId == file.id -> {
                        changed = true
                        item.copy(
                            localPath = file.local.path.takeIf { it.isNotBlank() } ?: item.localPath,
                            downloadedBytes = file.local.downloadedSize,
                            isDownloading = file.local.isDownloadingActive,
                            isCompleted = file.local.isDownloadingCompleted,
                            sizeBytes = maxOf(item.sizeBytes, maxOf(file.size, file.expectedSize)),
                        )
                    }
                    item.thumbnailFileId == file.id && file.local.isDownloadingCompleted -> {
                        changed = true
                        item.copy(thumbnailPath = file.local.path.takeIf { it.isNotBlank() })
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
                                false
                            ),
                            TdApi.FormattedText("Uploaded via Adolf-StreamX", emptyArray())
                        )
                    )
                )
                pendingUploadTempFiles[sentMsg.id] = tempFile
                val docFileId = (sentMsg.content as? TdApi.MessageDocument)?.document?.document?.id
                if (docFileId != null) {
                    pendingUploadFileIds[docFileId] = fileName
                }
            } catch (e: Exception) {
                tempFile?.delete()
                _uploadState.value = UploadTaskState(
                    fileName = _uploadState.value?.fileName ?: "Upload",
                    totalBytes = _uploadState.value?.totalBytes ?: 0L,
                    uploadedBytes = 0L,
                    status = "Upload failed",
                    isActive = false,
                    error = e.message ?: "Failed to upload file"
                )
            }
        }
    }

    fun dismissUploadBanner() {
        if (_uploadState.value?.isActive == false) {
            _uploadState.value = null
        }
    }

    fun startFullDownload(item: StreamItem) {
        val td = client ?: return
        fullDownloadFileIds.add(item.fileId)
        scope.launch {
            try {
                val updated = td.send(TdApi.DownloadFile(item.fileId, 16, 0L, 0L, false))
                handleFileUpdate(updated)
            } catch (_: Exception) {
            }
        }
    }

    fun pauseDownload(fileId: Int) {
        val td = client ?: return
        fullDownloadFileIds.remove(fileId)
        scope.launch {
            try {
                td.send(TdApi.CancelDownloadFile(fileId, false))
                val latest = td.send(TdApi.GetFile(fileId))
                handleFileUpdate(latest)
            } catch (_: Exception) {
            }
        }
    }

    fun deleteLocalFile(fileId: Int) {
        val td = client ?: return
        fullDownloadFileIds.remove(fileId)
        scope.launch {
            try {
                td.send(TdApi.DeleteFile(fileId))
                val latest = td.send(TdApi.GetFile(fileId))
                handleFileUpdate(latest)
                refreshCacheSize()
            } catch (_: Exception) {
            }
        }
    }

    fun deleteRemoteMessage(item: StreamItem) {
        val td = client ?: return
        scope.launch {
            try {
                td.send(TdApi.DeleteMessages(item.chatId, longArrayOf(item.messageId), true))
                _items.update { list -> list.filterNot { it.messageId == item.messageId } }
            } catch (e: Exception) {
                _libraryError.value = e.message ?: "Failed to delete message"
            }
        }
    }

    suspend fun requestStreamChunk(fileId: Int, offset: Long, limit: Long): TdApi.File? {
        val td = client ?: return null
        return try {
            td.send(TdApi.DownloadFile(fileId, 32, offset, limit, false))
        } catch (_: Exception) {
            null
        }
    }

    suspend fun getFile(fileId: Int): TdApi.File? {
        val td = client ?: return null
        return try {
            td.send(TdApi.GetFile(fileId))
        } catch (_: Exception) {
            null
        }
    }

    suspend fun getDownloadedPrefixSize(fileId: Int, offset: Long): Long {
        val td = client ?: return 0L
        return try {
            td.send(TdApi.GetFileDownloadedPrefixSize(fileId, offset)).size
        } catch (_: Exception) {
            0L
        }
    }

    fun cancelStreamDownloadIfNeeded(fileId: Int) {
        if (fullDownloadFileIds.contains(fileId)) return
        val td = client ?: return
        scope.launch {
            try {
                td.send(TdApi.CancelDownloadFile(fileId, false))
            } catch (_: Exception) {
            }
        }
    }

    fun isFullDownloadActive(fileId: Int): Boolean = fullDownloadFileIds.contains(fileId)

    suspend fun exportToPublicDownloads(item: StreamItem): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val sourcePath = item.localPath ?: error("File is not downloaded yet")
            val source = File(sourcePath)
            if (!source.exists()) error("Cached file not found on disk")

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, item.fileName)
                    put(MediaStore.Downloads.MIME_TYPE, item.mimeType)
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
                "Saved to Downloads/${item.fileName}"
            } else {
                @Suppress("DEPRECATION")
                val downloadsDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                downloadsDir.mkdirs()
                val target = File(downloadsDir, item.fileName)
                source.copyTo(target, overwrite = true)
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
                    if (!fullDownloadFileIds.contains(item.fileId)) {
                        try {
                            td.send(TdApi.DeleteFile(item.fileId))
                        } catch (_: Exception) {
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
        updatesJob?.cancel()
        client?.close()
        client = null
    }
}
