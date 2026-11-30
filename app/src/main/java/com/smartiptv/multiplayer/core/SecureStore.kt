package com.smartiptv.multiplayer.core

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKeys

/**
 * Encrypted storage (Android Keystore AES-256) for provider credentials such
 * as Xtream passwords. Nothing secret is written to Room or plain prefs.
 * If the keystore is broken on a device, secrets are kept in memory only for
 * the session and the user is asked again later - never stored in plaintext.
 */
class SecureStore(context: Context) {
    private val prefs: SharedPreferences? = try {
        EncryptedSharedPreferences.create(
            "secure_credentials",
            MasterKeys.getOrCreate(MasterKeys.AES256_GCM_SPEC),
            context,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
    } catch (t: Throwable) {
        DiagLog.e("secure", "Keystore unavailable; credentials kept in memory only", t)
        null
    }
    private val memory = HashMap<String, String>()

    val persistent: Boolean get() = prefs != null

    fun put(key: String, value: String) {
        if (prefs != null) prefs.edit().putString(key, value).apply() else memory[key] = value
    }

    fun get(key: String): String? = prefs?.getString(key, null) ?: memory[key]

    fun remove(key: String) {
        prefs?.edit()?.remove(key)?.apply()
        memory.remove(key)
    }

    companion object {
        fun xtreamPasswordKey(playlistId: Long) = "xtream.password.$playlistId"
    }
}
