package com.adolfstreamx.app.ui

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.adolfstreamx.app.AdolfStreamXApp
import com.adolfstreamx.app.data.ChatSource
import com.adolfstreamx.app.data.MediaFilter
import com.adolfstreamx.app.data.StreamItem
import com.adolfstreamx.app.download.DownloadTask
import com.adolfstreamx.app.download.EnqueueOutcome
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as AdolfStreamXApp
    val tdlib = app.tdlibManager
    val downloadController = app.downloadController
    val playerSessionHost = app.playerSessionHost
    val streamCoordinator = app.streamCoordinator
    val isOnline = app.networkMonitor.isOnline
    val secureStorageState = app.credentialsStore.storageState

    val authPhase = tdlib.authPhase
    val userProfile = tdlib.userProfile
    val chatSources = tdlib.chatSources
    val activeChatId = tdlib.activeChatId
    val activeChatTitle = tdlib.activeChatTitle
    val items = tdlib.items
    val isLoadingLibrary = tdlib.isLoadingLibrary
    val libraryError = tdlib.libraryError
    val hasMoreItems = tdlib.hasMoreItems
    val uploadState = tdlib.uploadState
    val cacheSizeBytes = tdlib.cacheSizeBytes
    val connectionLabel = tdlib.connectionLabel

    val downloadTasks: StateFlow<List<DownloadTask>> = downloadController.downloads

    private val _selectedFilter = MutableStateFlow(MediaFilter.ALL)
    val selectedFilter: StateFlow<MediaFilter> = _selectedFilter.asStateFlow()

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    private val _toastMessages = MutableSharedFlow<String>(extraBufferCapacity = 16)
    val toastMessages: SharedFlow<String> = _toastMessages.asSharedFlow()

    fun recoverSecureStorage() {
        app.credentialsStore.recoverSecureStorage()
            .onSuccess {
                _toastMessages.tryEmit("Encrypted storage recovered")
                tdlib.startClient()
            }
            .onFailure { err ->
                _toastMessages.tryEmit(err.message ?: "Secure storage recovery failed")
            }
    }

    fun saveApiCredentials(apiIdText: String, apiHash: String) {
        val parsedId = apiIdText.trim().toIntOrNull()
        if (parsedId == null || parsedId <= 0 || apiHash.trim().length < 16) {
            _toastMessages.tryEmit("Enter a valid Telegram API ID and API Hash")
            return
        }
        tdlib.configureApiCredentials(parsedId, apiHash.trim())
            .onFailure { err ->
                _toastMessages.tryEmit(err.message ?: "Unable to save encrypted credentials")
            }
    }

    fun submitPhone(phone: String) {
        if (phone.trim().length < 7) {
            _toastMessages.tryEmit("Enter phone number with country code (e.g. +91...)")
            return
        }
        tdlib.submitPhone(phone)
    }

    fun submitCode(code: String) {
        if (code.trim().isEmpty()) {
            _toastMessages.tryEmit("Enter the verification code")
            return
        }
        tdlib.submitCode(code)
    }

    fun submitPassword(password: String) {
        if (password.isEmpty()) {
            _toastMessages.tryEmit("Enter your 2FA password")
            return
        }
        tdlib.submitPassword(password)
    }

    fun retryAuth() = tdlib.retryAuthFromError()

    fun setFilter(filter: MediaFilter) {
        _selectedFilter.value = filter
        tdlib.refreshLibrary(filter, _searchQuery.value)
    }

    fun setSearchQuery(query: String) {
        _searchQuery.value = query
    }

    fun triggerSearch() {
        tdlib.refreshLibrary(_selectedFilter.value, _searchQuery.value)
    }

    fun refreshLibrary() {
        tdlib.refreshLibrary(_selectedFilter.value, _searchQuery.value)
    }

    fun loadMore() = tdlib.loadMoreLibrary()

    fun selectChatSource(source: ChatSource) {
        tdlib.selectChatSource(source)
    }

    fun refreshChatSources() = tdlib.refreshChatSources()

    fun uploadFile(uri: Uri) = tdlib.uploadUri(uri)

    fun dismissUploadBanner() = tdlib.dismissUploadBanner()

    fun startDownload(item: StreamItem) {
        viewModelScope.launch {
            val result = downloadController.enqueueDownload(item)
            result.onSuccess { outcome ->
                val msg = when (outcome) {
                    EnqueueOutcome.STARTED -> "Downloading ${item.fileName} directly from Telegram"
                    EnqueueOutcome.RESUMED -> "Resumed ${item.fileName}"
                    EnqueueOutcome.ALREADY_DOWNLOADING -> "${item.fileName} is already downloading"
                    EnqueueOutcome.ALREADY_COMPLETED -> "${item.fileName} is already downloaded"
                }
                _toastMessages.tryEmit(msg)
            }.onFailure { err ->
                _toastMessages.tryEmit(err.message ?: "Failed to start download")
            }
        }
    }

    fun pauseDownload(fileId: Int) {
        viewModelScope.launch {
            downloadController.pauseDownload(fileId).onFailure { err ->
                _toastMessages.tryEmit(err.message ?: "Failed to pause download")
            }
        }
    }

    fun resumeDownload(fileId: Int) {
        viewModelScope.launch {
            downloadController.resumeDownload(fileId).onFailure { err ->
                _toastMessages.tryEmit(err.message ?: "Failed to resume download")
            }
        }
    }

    fun cancelAndDeleteDownload(fileId: Int) {
        viewModelScope.launch {
            downloadController.cancelAndRemoveDownload(fileId, deleteFromCache = true)
                .onSuccess {
                    tdlib.refreshCacheSize()
                    _toastMessages.tryEmit("Removed download & local copy")
                }
                .onFailure { err ->
                    _toastMessages.tryEmit(err.message ?: "Failed to remove download")
                }
        }
    }

    fun deleteMessage(item: StreamItem) {
        tdlib.deleteRemoteMessage(item) { result ->
            result.onSuccess {
                _toastMessages.tryEmit("Deleted from Telegram")
            }.onFailure { err ->
                _toastMessages.tryEmit(err.message ?: "Failed to delete message")
            }
        }
    }

    fun exportToDownloads(item: StreamItem) {
        viewModelScope.launch {
            val result = tdlib.exportToPublicDownloads(item.localPath, item.fileName, item.mimeType)
            _toastMessages.tryEmit(result.getOrElse { it.message ?: "Export failed" })
        }
    }

    fun exportTaskToDownloads(task: DownloadTask) {
        viewModelScope.launch {
            val result = tdlib.exportToPublicDownloads(task.localPath, task.fileName, task.mimeType)
            _toastMessages.tryEmit(result.getOrElse { it.message ?: "Export failed" })
        }
    }

    fun refreshCacheSize() = tdlib.refreshCacheSize()

    fun clearCache() {
        tdlib.clearStreamCache()
        _toastMessages.tryEmit("Stream cache cleared")
    }

    fun logout() = tdlib.logout()
}
