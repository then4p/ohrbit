package com.example.audiobookorbit.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** A signed-in connection to one BookOrbit server. */
data class Session(
    val baseUrl: String,
    val username: String,
    val displayName: String,
    val accessToken: String,
    val refreshToken: String,
)

/**
 * Persists the server address and credentials. Tokens are encrypted with an AES-GCM key that lives
 * in the Android Keystore and never leaves it, so a copied prefs file is useless on its own.
 */
class SessionStore(context: Context) {
    private val prefs = context.getSharedPreferences("session", Context.MODE_PRIVATE)
    private val cipher = TokenCipher()

    private val _session = MutableStateFlow(load())
    val session: StateFlow<Session?> = _session.asStateFlow()

    /** True once a refresh was rejected: the user has to sign in again (playback of downloads still works). */
    private val _needsReauth = MutableStateFlow(prefs.getBoolean(KEY_NEEDS_REAUTH, false))
    val needsReauth: StateFlow<Boolean> = _needsReauth.asStateFlow()

    val current: Session? get() = _session.value

    fun save(session: Session) {
        prefs.edit {
            putString(KEY_URL, session.baseUrl)
            putString(KEY_USER, session.username)
            putString(KEY_NAME, session.displayName)
            putString(KEY_ACCESS, cipher.encrypt(session.accessToken))
            putString(KEY_REFRESH, cipher.encrypt(session.refreshToken))
            putBoolean(KEY_NEEDS_REAUTH, false)
        }
        _session.value = session
        _needsReauth.value = false
    }

    fun updateTokens(access: String, refresh: String?) {
        val s = _session.value ?: return
        save(s.copy(accessToken = access, refreshToken = refresh ?: s.refreshToken))
    }

    fun markNeedsReauth() {
        prefs.edit { putBoolean(KEY_NEEDS_REAUTH, true) }
        _needsReauth.value = true
    }

    fun clear() {
        prefs.edit { clear() }
        _session.value = null
        _needsReauth.value = false
    }

    private fun load(): Session? {
        val url = prefs.getString(KEY_URL, null) ?: return null
        val access = prefs.getString(KEY_ACCESS, null)?.let(cipher::decrypt) ?: return null
        val refresh = prefs.getString(KEY_REFRESH, null)?.let(cipher::decrypt) ?: return null
        return Session(
            baseUrl = url,
            username = prefs.getString(KEY_USER, "").orEmpty(),
            displayName = prefs.getString(KEY_NAME, "").orEmpty(),
            accessToken = access,
            refreshToken = refresh,
        )
    }

    private companion object {
        const val KEY_URL = "base_url"
        const val KEY_USER = "username"
        const val KEY_NAME = "display_name"
        const val KEY_ACCESS = "access_token"
        const val KEY_REFRESH = "refresh_token"
        const val KEY_NEEDS_REAUTH = "needs_reauth"
    }
}

private class TokenCipher {
    private val alias = "audiobookorbit.session"

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getEntry(alias, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build()
        )
        return gen.generateKey()
    }

    fun encrypt(plain: String): String {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, key())
        val out = c.iv + c.doFinal(plain.toByteArray())
        return Base64.encodeToString(out, Base64.NO_WRAP)
    }

    fun decrypt(encoded: String): String? = runCatching {
        val bytes = Base64.decode(encoded, Base64.NO_WRAP)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes, 0, 12))
        String(c.doFinal(bytes, 12, bytes.size - 12))
    }.getOrNull()
}
