package com.adolfstreamx.app.data

sealed interface AuthPhase {
    data object NeedsApiKeys : AuthPhase
    data object Initializing : AuthPhase
    data object WaitPhone : AuthPhase
    data class WaitCode(val codeHint: String = "") : AuthPhase
    data class WaitPassword(val passwordHint: String = "") : AuthPhase
    data object Ready : AuthPhase
    data class Error(val message: String) : AuthPhase
}

enum class MediaKind(val label: String) {
    VIDEO("Video"),
    AUDIO("Audio"),
    DOCUMENT("File"),
    ANIMATION("GIF"),
}

enum class MediaFilter(val label: String) {
    ALL("All"),
    VIDEO("Videos"),
    DOCUMENT("Files"),
    AUDIO("Audio"),
}

data class StreamItem(
    val messageId: Long,
    val chatId: Long,
    val fileId: Int,
    val title: String,
    val fileName: String,
    val mimeType: String,
    val sizeBytes: Long,
    val durationSec: Int = 0,
    val width: Int = 0,
    val height: Int = 0,
    val dateEpochSec: Long = 0L,
    val kind: MediaKind,
    val supportsStreaming: Boolean = true,
    val thumbnailFileId: Int? = null,
    val thumbnailPath: String? = null,
    val localPath: String? = null,
    val downloadedBytes: Long = 0L,
    val isDownloading: Boolean = false,
    val isCompleted: Boolean = false,
    val caption: String = "",
) {
    val progressFraction: Float
        get() = if (sizeBytes > 0L) {
            (downloadedBytes.toFloat() / sizeBytes.toFloat()).coerceIn(0f, 1f)
        } else {
            0f
        }

    val isPlayableMedia: Boolean
        get() = kind == MediaKind.VIDEO ||
            kind == MediaKind.AUDIO ||
            kind == MediaKind.ANIMATION ||
            mimeType.startsWith("video/", ignoreCase = true) ||
            mimeType.startsWith("audio/", ignoreCase = true) ||
            hasVideoOrAudioExtension(fileName)

    val extensionBadge: String
        get() {
            val ext = fileName.substringAfterLast('.', "").uppercase()
            return if (ext.isNotBlank() && ext.length <= 5) ext else kind.label.uppercase()
        }
}

private val MEDIA_EXTENSIONS = setOf(
    "mp4", "mkv", "webm", "avi", "mov", "m4v", "ts", "3gp",
    "mp3", "m4a", "flac", "ogg", "wav", "aac", "opus"
)

fun hasVideoOrAudioExtension(fileName: String): Boolean {
    val ext = fileName.substringAfterLast('.', "").lowercase()
    return ext in MEDIA_EXTENSIONS
}

data class ChatSource(
    val chatId: Long,
    val title: String,
    val subtitle: String,
    val isSavedMessages: Boolean = false,
    val isBot: Boolean = false,
)

data class UserProfile(
    val id: Long,
    val fullName: String,
    val username: String?,
    val phoneNumber: String?,
    val isPremium: Boolean,
)

data class UploadTaskState(
    val fileName: String,
    val totalBytes: Long,
    val uploadedBytes: Long,
    val status: String,
    val isActive: Boolean,
    val error: String? = null,
) {
    val progressFraction: Float
        get() = if (totalBytes > 0L) {
            (uploadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
        } else {
            0f
        }
}
