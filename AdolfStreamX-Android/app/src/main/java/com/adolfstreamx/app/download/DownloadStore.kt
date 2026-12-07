package com.adolfstreamx.app.download

import android.util.Log
import com.adolfstreamx.app.data.MediaKind
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

interface DownloadStore {
    fun loadTasks(): List<DownloadTask>
    fun saveTasks(tasks: List<DownloadTask>)
}

class JsonFileDownloadStore(
    private val file: File,
) : DownloadStore {

    @Synchronized
    override fun loadTasks(): List<DownloadTask> {
        if (!file.exists()) return emptyList()
        return try {
            val raw = file.readText(Charsets.UTF_8)
            if (raw.isBlank()) return emptyList()
            val array = JSONArray(raw)
            buildList(array.length()) {
                for (i in 0 until array.length()) {
                    val obj = array.optJSONObject(i) ?: continue
                    parseTask(obj)?.let { add(it) }
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to load persisted download tasks: ${e.message}")
            emptyList()
        }
    }

    @Synchronized
    override fun saveTasks(tasks: List<DownloadTask>) {
        try {
            file.parentFile?.mkdirs()
            val array = JSONArray()
            tasks.forEach { array.put(serializeTask(it)) }
            val tempFile = File(file.parentFile, "${file.name}.tmp")
            tempFile.writeText(array.toString(), Charsets.UTF_8)
            if (!tempFile.renameTo(file)) {
                file.writeText(array.toString(), Charsets.UTF_8)
                tempFile.delete()
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to persist download tasks: ${e.message}")
        }
    }

    private fun serializeTask(task: DownloadTask): JSONObject {
        return JSONObject().apply {
            put("fileId", task.fileId)
            put("chatId", task.chatId)
            put("messageId", task.messageId)
            put("title", task.title)
            put("fileName", task.fileName)
            put("mimeType", task.mimeType)
            put("sizeBytes", task.sizeBytes)
            put("durationSec", task.durationSec)
            put("width", task.width)
            put("height", task.height)
            put("kind", task.kind.name)
            put("thumbnailPath", task.thumbnailPath ?: JSONObject.NULL)
            put("localPath", task.localPath ?: JSONObject.NULL)
            put("downloadedBytes", task.downloadedBytes)
            put("status", task.status.name)
            put("errorMessage", task.errorMessage ?: JSONObject.NULL)
            put("createdAtMs", task.createdAtMs)
            put("retryCount", task.retryCount)
        }
    }

    private fun parseTask(obj: JSONObject): DownloadTask? {
        val fileId = obj.optInt("fileId", 0)
        if (fileId <= 0) return null
        val kindName = obj.optString("kind", MediaKind.DOCUMENT.name)
        val statusName = obj.optString("status", DownloadStatus.PAUSED.name)
        val kind = runCatching { MediaKind.valueOf(kindName) }.getOrDefault(MediaKind.DOCUMENT)
        val status = runCatching { DownloadStatus.valueOf(statusName) }.getOrDefault(DownloadStatus.PAUSED)
        return DownloadTask(
            fileId = fileId,
            chatId = obj.optLong("chatId", 0L),
            messageId = obj.optLong("messageId", 0L),
            title = obj.optString("title", "File $fileId"),
            fileName = obj.optString("fileName", "file_$fileId"),
            mimeType = obj.optString("mimeType", "application/octet-stream"),
            sizeBytes = obj.optLong("sizeBytes", 0L),
            durationSec = obj.optInt("durationSec", 0),
            width = obj.optInt("width", 0),
            height = obj.optInt("height", 0),
            kind = kind,
            thumbnailPath = obj.optString("thumbnailPath").takeIf { it.isNotBlank() && it != "null" },
            localPath = obj.optString("localPath").takeIf { it.isNotBlank() && it != "null" },
            downloadedBytes = obj.optLong("downloadedBytes", 0L),
            status = status,
            errorMessage = obj.optString("errorMessage").takeIf { it.isNotBlank() && it != "null" },
            createdAtMs = obj.optLong("createdAtMs", System.currentTimeMillis()),
            retryCount = obj.optInt("retryCount", 0),
        )
    }

    companion object {
        private const val TAG = "JsonFileDownloadStore"
    }
}
