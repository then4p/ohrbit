package com.ohrbit.app.data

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

/** A signed-in connection to one server. */
data class Session(
    val baseUrl: String,
    val username: String,
    val displayName: String,
    val accessToken: String,
    /** Empty when the server issued a single long-lived token (older Audiobookshelf). */
    val refreshToken: String,
    val provider: Provider = Provider.BookOrbit,
)

/**
 * Persists one sign-in per [Provider] and which provider is active. Tokens are encrypted with an
 * AES-GCM key that lives in the Android Keystore and never leaves it, so a copied prefs file is
 * useless on its own.
 *
 * BookOrbit keeps the keys it had before providers existed, so existing sign-ins carry over.
 */
/**
 * Names this sign-in's account (server and user) for files kept per account, such as listening
 * sessions waiting to be sent. Stable across sign-ins; contains no readable personal data.
 */
fun Session.accountKey(): String {
    val id = "${baseUrl.trimEnd('/').lowercase()}|${username.lowercase()}"
    val digest = java.security.MessageDigest.getInstance("SHA-256").digest(id.toByteArray())
    return digest.take(12).joinToString("") { "%02x".format(it) }
}

/** What the HTTP layer needs from the stored sign-ins (an interface, so it can be tested off-device). */
interface AuthSessions {
    /** The shown provider's sign-in. */
    val current: Session?
    fun all(): Collection<Session>
    fun updateTokens(access: String, refresh: String?, provider: Provider)
    /** The server refused [provider]'s sign-in for good: the user has to sign in again. */
    fun markNeedsReauth(provider: Provider)
    fun needsReauthFor(provider: Provider): Boolean = false
}

class SessionStore(context: Context) : AuthSessions {
    private val prefs = context.getSharedPreferences("session", Context.MODE_PRIVATE)
    private val cipher = TokenCipher()

    private val _active = MutableStateFlow(Provider.of(prefs.getString(KEY_ACTIVE, null)) ?: Provider.DEFAULT)
    /** The provider the app is showing. Switching doesn't sign out of the other one. */
    val activeProvider: StateFlow<Provider> = _active.asStateFlow()

    private val sessions = java.util.concurrent.ConcurrentHashMap<Provider, Session>().apply {
        Provider.entries.forEach { p -> load(p)?.let { put(p, it) } }
    }

    private val _session = MutableStateFlow(sessions[_active.value])
    /** The active provider's sign-in. */
    val session: StateFlow<Session?> = _session.asStateFlow()

    /** True once a refresh was rejected: the user has to sign in again (playback of downloads still works). */
    private val _needsReauth = MutableStateFlow(needsReauth(_active.value))
    val needsReauth: StateFlow<Boolean> = _needsReauth.asStateFlow()

    override val current: Session? get() = _session.value

    fun sessionFor(provider: Provider): Session? = sessions[provider]

    /** Every stored sign-in (for matching a request to its server). */
    override fun all(): Collection<Session> = sessions.values

    fun setActive(provider: Provider) {
        prefs.edit { putString(KEY_ACTIVE, provider.id) }
        _active.value = provider
        publish()
    }

    /** Saves [session] in its provider's slot; it doesn't change which provider is active. */
    fun save(session: Session) {
        val k = Keys(session.provider)
        val wasSignedOut = prefs.getBoolean(k.reauth, false)
        // Written straight to disk: BookOrbit rotates the refresh token on every use and treats a
        // replayed old one as stolen, revoking the sign-in. A new token lost to the process dying
        // before a background write finished would sign the user out at the next refresh.
        prefs.edit(commit = true) {
            putString(k.url, session.baseUrl)
            putString(k.user, session.username)
            putString(k.name, session.displayName)
            putString(k.access, cipher.encrypt(session.accessToken))
            putString(k.refresh, cipher.encrypt(session.refreshToken))
            putBoolean(k.reauth, false)
        }
        sessions[session.provider] = session
        publish()
        if (wasSignedOut) onSignedIn(session.provider)
    }

    override fun updateTokens(access: String, refresh: String?, provider: Provider) {
        val s = sessions[provider] ?: return
        save(s.copy(accessToken = access, refreshToken = refresh ?: s.refreshToken))
    }

    /**
     * Records that [provider]'s server refused the sign-in. The first time, [onSignedOut] tells
     * the user (a notification); repeats until they sign in again stay quiet.
     */
    @Synchronized
    override fun markNeedsReauth(provider: Provider) {
        if (sessions[provider] == null || prefs.getBoolean(Keys(provider).reauth, false)) return
        prefs.edit(commit = true) { putBoolean(Keys(provider).reauth, true) }
        publish()
        onSignedOut(provider)
    }

    override fun needsReauthFor(provider: Provider) = needsReauth(provider)

    /** Called when a provider's sign-in is refused, and when that no longer needs the user (signed in again, or out). Set by the container. */
    @Volatile var onSignedOut: (Provider) -> Unit = {}
    @Volatile var onSignedIn: (Provider) -> Unit = {}

    /** Forgets the sign-in of [provider] (the active one by default). */
    fun clear(provider: Provider = _active.value) {
        val k = Keys(provider)
        prefs.edit { listOf(k.url, k.user, k.name, k.access, k.refresh, k.reauth).forEach(::remove) }
        sessions.remove(provider)
        publish()
        onSignedIn(provider) // signed out on purpose: nothing left to ask the user
    }

    private fun publish() {
        _session.value = sessions[_active.value]
        _needsReauth.value = needsReauth(_active.value)
    }

    private fun needsReauth(p: Provider) = prefs.getBoolean(Keys(p).reauth, false)

    private fun load(provider: Provider): Session? {
        val k = Keys(provider)
        val url = prefs.getString(k.url, null) ?: return null
        val access = prefs.getString(k.access, null)?.let(cipher::decrypt) ?: return null
        val refresh = prefs.getString(k.refresh, null)?.let(cipher::decrypt) ?: return null
        return Session(
            baseUrl = url,
            username = prefs.getString(k.user, "").orEmpty(),
            displayName = prefs.getString(k.name, "").orEmpty(),
            accessToken = access,
            refreshToken = refresh,
            provider = provider,
        )
    }

    /** The original provider keeps the keys from before providers existed; others are prefixed with their id. */
    private class Keys(p: Provider) {
        private val pre = if (p.legacyStorage) "" else p.id + "."
        val url = pre + "base_url"
        val user = pre + "username"
        val name = pre + "display_name"
        val access = pre + "access_token"
        val refresh = pre + "refresh_token"
        val reauth = pre + "needs_reauth"
    }

    private companion object {
        const val KEY_ACTIVE = "active_provider"
    }
}

private class TokenCipher {
    private val alias = "ohrbit.session"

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
