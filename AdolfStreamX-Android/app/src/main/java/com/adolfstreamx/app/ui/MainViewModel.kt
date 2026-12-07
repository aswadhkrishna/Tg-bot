package com.adolfstreamx.app.ui

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.adolfstreamx.app.AdolfStreamXApp
import com.adolfstreamx.app.data.ChatSource
import com.adolfstreamx.app.data.MediaFilter
import com.adolfstreamx.app.data.StreamItem
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as AdolfStreamXApp
    val tdlib = app.tdlibManager
    val isOnline = app.networkMonitor.isOnline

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

    val downloadItems: StateFlow<List<StreamItem>> = items
        .map { list ->
            list.filter { it.isDownloading || it.isCompleted || it.downloadedBytes > 0L }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _selectedFilter = MutableStateFlow(MediaFilter.ALL)
    val selectedFilter: StateFlow<MediaFilter> = _selectedFilter.asStateFlow()

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    private val _toastMessages = MutableSharedFlow<String>(extraBufferCapacity = 16)
    val toastMessages: SharedFlow<String> = _toastMessages.asSharedFlow()

    fun saveApiCredentials(apiIdText: String, apiHash: String) {
        val parsedId = apiIdText.trim().toIntOrNull()
        if (parsedId == null || parsedId <= 0 || apiHash.trim().length < 16) {
            _toastMessages.tryEmit("Enter a valid Telegram API ID and API Hash")
            return
        }
        tdlib.configureApiCredentials(parsedId, apiHash.trim())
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
        tdlib.startFullDownload(item)
        _toastMessages.tryEmit("Downloading ${item.fileName} directly from Telegram")
    }

    fun pauseDownload(fileId: Int) = tdlib.pauseDownload(fileId)

    fun deleteLocalFile(fileId: Int) {
        tdlib.deleteLocalFile(fileId)
        _toastMessages.tryEmit("Removed local copy")
    }

    fun deleteMessage(item: StreamItem) {
        tdlib.deleteRemoteMessage(item)
        _toastMessages.tryEmit("Deleted from Telegram")
    }

    fun exportToDownloads(item: StreamItem) {
        viewModelScope.launch {
            val result = tdlib.exportToPublicDownloads(item)
            _toastMessages.tryEmit(
                result.getOrElse { it.message ?: "Export failed" }
            )
        }
    }

    fun refreshCacheSize() = tdlib.refreshCacheSize()

    fun clearCache() {
        tdlib.clearStreamCache()
        _toastMessages.tryEmit("Stream cache cleared")
    }

    fun logout() = tdlib.logout()
}
