package com.adolfstreamx.app.data

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.adolfstreamx.app.BuildConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.security.KeyStore

sealed interface SecureStorageState {
    data object Healthy : SecureStorageState
    data class Error(val message: String) : SecureStorageState
}

class CredentialsStore(context: Context) {

    private val appContext = context.applicationContext

    @Volatile
    private var prefs: SharedPreferences? = null

    private val _storageState = MutableStateFlow<SecureStorageState>(SecureStorageState.Healthy)
    val storageState: StateFlow<SecureStorageState> = _storageState.asStateFlow()

    init {
        initializeEncryptedPrefs()
    }

    @Synchronized
    private fun initializeEncryptedPrefs() {
        try {
            prefs = createEncryptedPrefs(appContext)
            _storageState.value = SecureStorageState.Healthy
        } catch (e: Exception) {
            prefs = null
            Log.e(TAG, "Encrypted credential storage failed to initialize (${e.javaClass.simpleName})")
            _storageState.value = SecureStorageState.Error(
                "Secure credential storage unavailable (${e.javaClass.simpleName}). " +
                    "Use 'Reset Secure Storage' to recreate the Android Keystore key without deleting your TDLib session."
            )
        }
    }

    @Synchronized
    fun recoverSecureStorage(): Result<Unit> {
        return runCatching {
            val prefsFile = File(appContext.filesDir.parentFile, "shared_prefs/$PREFS_NAME.xml")
            if (prefsFile.exists()) {
                prefsFile.delete()
            }
            // Also clear potentially corrupted MasterKey alias before recreating.
            runCatching {
                val keyStore = KeyStore.getInstance("AndroidKeyStore")
                keyStore.load(null)
                if (keyStore.containsAlias(MasterKey.DEFAULT_MASTER_KEY_ALIAS)) {
                    keyStore.deleteEntry(MasterKey.DEFAULT_MASTER_KEY_ALIAS)
                }
            }
            prefs = createEncryptedPrefs(appContext)
            _storageState.value = SecureStorageState.Healthy
        }.onFailure { e ->
            prefs = null
            Log.e(TAG, "Secure storage recovery failed (${e.javaClass.simpleName})")
            _storageState.value = SecureStorageState.Error(
                "Secure storage recovery failed (${e.javaClass.simpleName}): ${e.message ?: "Keystore error"}"
            )
        }
    }

    val isSecureStorageHealthy: Boolean
        get() = prefs != null && _storageState.value is SecureStorageState.Healthy

    var apiId: Int
        get() {
            val stored = prefs?.getInt(KEY_API_ID, 0) ?: 0
            return if (stored > 0) stored else BuildConfig.DEFAULT_TG_API_ID
        }
        set(value) {
            prefs?.edit()?.putInt(KEY_API_ID, value)?.apply()
        }

    var apiHash: String
        get() {
            val stored = prefs?.getString(KEY_API_HASH, "").orEmpty().trim()
            return stored.ifBlank { BuildConfig.DEFAULT_TG_API_HASH.trim() }
        }
        set(value) {
            prefs?.edit()?.putString(KEY_API_HASH, value.trim())?.apply()
        }

    var selectedChatId: Long
        get() = prefs?.getLong(KEY_SELECTED_CHAT_ID, 0L) ?: 0L
        set(value) {
            prefs?.edit()?.putLong(KEY_SELECTED_CHAT_ID, value)?.apply()
        }

    var selectedChatTitle: String
        get() = prefs?.getString(KEY_SELECTED_CHAT_TITLE, "Saved Messages") ?: "Saved Messages"
        set(value) {
            prefs?.edit()?.putString(KEY_SELECTED_CHAT_TITLE, value)?.apply()
        }

    val hasValidApiCredentials: Boolean
        get() = apiId > 0 && apiHash.isNotBlank()

    fun saveApiCredentials(id: Int, hash: String): Result<Unit> {
        val securePrefs = prefs
            ?: return Result.failure(
                IllegalStateException("Encrypted storage is unavailable. Recover secure storage first.")
            )
        securePrefs.edit()
            .putInt(KEY_API_ID, id)
            .putString(KEY_API_HASH, hash.trim())
            .apply()
        return Result.success(Unit)
    }

    fun clearSelectedChat() {
        prefs?.edit()
            ?.remove(KEY_SELECTED_CHAT_ID)
            ?.remove(KEY_SELECTED_CHAT_TITLE)
            ?.apply()
    }

    companion object {
        private const val TAG = "CredentialsStore"
        private const val PREFS_NAME = "adolf_streamx_secure_prefs"
        private const val KEY_API_ID = "tg_api_id"
        private const val KEY_API_HASH = "tg_api_hash"
        private const val KEY_SELECTED_CHAT_ID = "selected_chat_id"
        private const val KEY_SELECTED_CHAT_TITLE = "selected_chat_title"

        private fun createEncryptedPrefs(context: Context): SharedPreferences {
            val masterKey = MasterKey.Builder(context)
                .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                .build()
            return EncryptedSharedPreferences.create(
                context,
                PREFS_NAME,
                masterKey,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
            )
        }
    }
}
