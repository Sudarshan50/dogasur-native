package com.anonymous.bleunlock.data.auth

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.anonymous.bleunlock.domain.interfaces.Logger

class StoredToken(
    val token: String,
    val expiresAt: String,
)

private const val FILE_NAME = "dogesh-session"
private const val KEY_TOKEN = "token"
private const val KEY_EXPIRES_AT = "expiresAt"

/**
 * The signed-in token for this phone, in EncryptedSharedPreferences.
 * The password is never written here; the server expires tokens after seven days.
 */
class TokenStore(context: Context, logger: Logger?) {

    private val prefs: SharedPreferences = try {
        EncryptedSharedPreferences.create(
            context,
            FILE_NAME,
            MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build(),
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
    } catch (error: Exception) {
        // Keystore corruption on some devices must not break sign-in — fall back
        // to plain private prefs rather than crashing the auth flow.
        logger?.warn("auth: encrypted prefs unavailable (${error.message}) — using private prefs")
        context.getSharedPreferences(FILE_NAME, Context.MODE_PRIVATE)
    }

    fun read(): StoredToken? {
        val token = prefs.getString(KEY_TOKEN, null) ?: return null
        val expiresAt = prefs.getString(KEY_EXPIRES_AT, null) ?: return null
        return StoredToken(token, expiresAt)
    }

    fun write(session: StoredToken) {
        prefs.edit().putString(KEY_TOKEN, session.token).putString(KEY_EXPIRES_AT, session.expiresAt).apply()
    }

    fun clear() {
        prefs.edit().clear().apply()
    }
}
