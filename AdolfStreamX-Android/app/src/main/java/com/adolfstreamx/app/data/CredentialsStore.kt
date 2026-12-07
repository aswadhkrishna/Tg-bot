package com.adolfstreamx.app.data

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.adolfstreamx.app.BuildConfig

class CredentialsStore(context: Context) {

    private val prefs: SharedPreferences = createEncryptedPrefs(context.applicationContext)

    var apiId: Int
        get() {
            val stored = prefs.getInt(KEY_API_ID, 0)
            return if (stored > 0) stored else BuildConfig.DEFAULT_TG_API_ID
        }
        set(value) {
            prefs.edit().putInt(KEY_API_ID, value).apply()
        }

    var apiHash: String
        get() {
            val stored = prefs.getString(KEY_API_HASH, "").orEmpty().trim()
            return stored.ifBlank { BuildConfig.DEFAULT_TG_API_HASH.trim() }
        }
        set(value) {
            prefs.edit().putString(KEY_API_HASH, value.trim()).apply()
        }

    var selectedChatId: Long
        get() = prefs.getLong(KEY_SELECTED_CHAT_ID, 0L)
        set(value) {
            prefs.edit().putLong(KEY_SELECTED_CHAT_ID, value).apply()
        }

    var selectedChatTitle: String
        get() = prefs.getString(KEY_SELECTED_CHAT_TITLE, "Saved Messages") ?: "Saved Messages"
        set(value) {
            prefs.edit().putString(KEY_SELECTED_CHAT_TITLE, value).apply()
        }

    val hasValidApiCredentials: Boolean
        get() = apiId > 0 && apiHash.isNotBlank()

    fun saveApiCredentials(id: Int, hash: String) {
        prefs.edit()
            .putInt(KEY_API_ID, id)
            .putString(KEY_API_HASH, hash.trim())
            .apply()
    }

    fun clearSelectedChat() {
        prefs.edit()
            .remove(KEY_SELECTED_CHAT_ID)
            .remove(KEY_SELECTED_CHAT_TITLE)
            .apply()
    }

    companion object {
        private const val PREFS_NAME = "adolf_streamx_secure_prefs"
        private const val KEY_API_ID = "tg_api_id"
        private const val KEY_API_HASH = "tg_api_hash"
        private const val KEY_SELECTED_CHAT_ID = "selected_chat_id"
        private const val KEY_SELECTED_CHAT_TITLE = "selected_chat_title"

        private fun createEncryptedPrefs(context: Context): SharedPreferences {
            return try {
                val masterKey = MasterKey.Builder(context)
                    .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                    .build()
                EncryptedSharedPreferences.create(
                    context,
                    PREFS_NAME,
                    masterKey,
                    EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                    EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
                )
            } catch (_: Exception) {
                context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            }
        }
    }
}
