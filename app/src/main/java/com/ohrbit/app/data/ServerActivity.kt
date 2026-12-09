package com.ohrbit.app.data

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.Interceptor
import java.io.IOException

/**
 * Tracks whether the app is talking to the BookOrbit server (library, progress sync, book
 * details), so the UI can show it. Audio streaming, cover images and read-along text are left out: they run
 * constantly in the background and aren't "syncing".
 */
class ServerActivity {
    private val lock = Any()
    private var inFlight = 0
    private var failedThisRound = false

    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    /** Whether the last request reached the server: null until one has been made. */
    private val _reachable = MutableStateFlow<Boolean?>(null)
    val reachable: StateFlow<Boolean?> = _reachable.asStateFlow()

    /** Emits once each time activity settles: true if every request in that round succeeded. */
    private val _settled = MutableSharedFlow<Boolean>(extraBufferCapacity = 8)
    val settled: SharedFlow<Boolean> = _settled.asSharedFlow()

    val interceptor = Interceptor { chain ->
        val path = chain.request().url.encodedPath
        if (isBackgroundMediaPath(path)) {
            return@Interceptor chain.proceed(chain.request())
        }
        begin()
        var ok = false
        try {
            chain.proceed(chain.request()).also {
                ok = it.code < 500
                _reachable.value = ok
            }
        } catch (e: IOException) {
            if (!(e.message ?: "").contains("Canceled", ignoreCase = true)) _reachable.value = false
            throw e
        } finally {
            end(ok = ok)
        }
    }

    internal fun isBackgroundMediaPath(path: String): Boolean =
        path.contains("/epub/") ||
            path.contains("/file/") ||
            path.endsWith("/content") ||
            path.endsWith("/stream") ||
            path.endsWith("/cover") ||
            path.endsWith("/thumbnail") ||
            path.endsWith("/audiobook-cover") ||
            path.endsWith("/audiobook-thumbnail")

    private fun begin() = synchronized(lock) {
        if (inFlight++ == 0) { failedThisRound = false; _busy.value = true }
    }

    private fun end(ok: Boolean) = synchronized(lock) {
        if (!ok) failedThisRound = true
        if (--inFlight == 0) { _busy.value = false; _settled.tryEmit(!failedThisRound) }
    }
}
