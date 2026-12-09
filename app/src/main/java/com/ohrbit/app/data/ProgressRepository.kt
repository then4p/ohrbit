package com.ohrbit.app.data

import kotlinx.coroutines.withTimeoutOrNull
import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.ohrbit.app.OhrbitApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import java.io.File
import java.io.IOException
import java.time.Instant
import java.util.UUID
import java.util.concurrent.TimeUnit

/** The listener's position in a book as this device knows it. */
@Serializable
data class LocalPosition(
    val bookId: Int,
    val assetId: String,
    /** Position inside [assetId]. */
    val positionMs: Long,
    /** Position on the whole-book timeline. */
    val globalMs: Long,
    val totalMs: Long,
    /** Epoch millis of when the listener was at this position. */
    val capturedAt: Long,
    val manifestRevision: String,
    /** The server's revision this position was based on; 0 means the server has none. */
    val serverRevision: Int = 0,
    /** Not yet confirmed by the server. */
    val dirty: Boolean = true,
    /** Reused across retries of one push so a request that did reach the server isn't applied twice. */
    val operationId: String = UUID.randomUUID().toString(),
) {
    val fraction: Float get() = if (totalMs > 0) (globalMs.toFloat() / totalMs).coerceIn(0f, 1f) else 0f
}

object ProgressMerge {
    enum class Winner { Local, Server, None }

    /** The most recent position wins, whichever device it came from. Ties keep the local one. */
    fun choose(local: LocalPosition?, server: PlaybackState?): Winner = when {
        local == null && server == null -> Winner.None
        server == null -> Winner.Local
        local == null -> Winner.Server
        parseInstant(server.capturedAt) > local.capturedAt -> Winner.Server
        else -> Winner.Local
    }

    fun parseInstant(iso: String): Long = runCatching { Instant.parse(iso).toEpochMilli() }.getOrDefault(0L)
}

/**
 * Local-first listening progress. Every position is saved on the device immediately and pushed to
 * the server when possible; anything that can't be pushed is retried by WorkManager as soon as a
 * network is available, so progress made offline is never lost.
 */
class ProgressRepository(
    private val context: Context,
    /** This provider's progress directory. */
    dir: File,
    private val api: BackendApi,
    private val library: LibraryRepository,
    scope: CoroutineScope,
    /** The signed-in account ([Session.accountKey]), or null when signed out. */
    private val account: () -> String? = { null },
) {
    private val dir = dir

    /**
     * Called after a position of a book kept in two formats reached the server, to move the book's
     * other versions (its read-along EPUB) along with it.
     */
    @Volatile var onVersionsPushed: (suspend (bookId: Int, position: LocalPosition, manifest: AudiobookManifest) -> Unit)? = null
    private val store = JsonFileStore(
        File(dir, "positions.json"),
        MapSerializer(Int.serializer(), LocalPosition.serializer()),
    ) { emptyMap() }

    private val _positions = MutableStateFlow<Map<Int, LocalPosition>>(emptyMap())
    val positions: StateFlow<Map<Int, LocalPosition>> = _positions.asStateFlow()
    private val pushLock = Mutex()
    private val versionsLock = Mutex()

    /**
     * Listening sessions not yet accepted by the server, one file per account. They stay through
     * offline spells and sign-outs, and are sent when that account is signed in again.
     */
    private val sessionStores = java.util.concurrent.ConcurrentHashMap<String, JsonFileStore<Map<String, ListeningSession>>>()
    private val sessionLock = Mutex()

    private fun sessionStore(account: String) = sessionStores.getOrPut(account) {
        JsonFileStore(File(dir, "sessions/$account.json"), MapSerializer(String.serializer(), ListeningSession.serializer())) { emptyMap() }
    }

    /** The signed-in account's sessions; null when signed out. Takes over 0.10.1's single file. */
    private suspend fun currentSessions(): JsonFileStore<Map<String, ListeningSession>>? {
        val store = sessionStore(account() ?: return null)
        val legacy = File(dir, "sessions.json")
        if (legacy.exists()) {
            val old = runCatching { AppJson.decodeFromString(MapSerializer(String.serializer(), ListeningSession.serializer()), legacy.readText()) }
                .getOrDefault(emptyMap())
            store.update { it + old.filterKeys { k -> k !in it } }
            legacy.delete()
        }
        return store
    }

    /**
     * Saves a listening session, or a longer checkpoint of one, under the signed-in account, to be
     * sent with [pushSessions]. Dropped when no one is signed in: it couldn't be credited to anyone.
     */
    suspend fun recordSession(session: ListeningSession) {
        val store = currentSessions() ?: return
        store.update { all ->
            val known = all[session.sessionId]
            if (known != null && known.durationSeconds >= session.durationSeconds) all else all + (session.sessionId to session)
        }
    }

    /** The signed-in account's sessions still waiting to be sent. */
    suspend fun pendingSessions(): List<ListeningSession> = currentSessions()?.read()?.values?.toList().orEmpty()

    /**
     * Sends the saved listening sessions. Returns false if some have to wait (offline, or signed
     * out: they go once the user is signed in again). A session the server refuses outright, for
     * example because its file is gone, is dropped.
     */
    suspend fun pushSessions(): Boolean = sessionLock.withLock {
        val sessionStore = currentSessions() ?: return@withLock false
        var ok = true
        for (s in sessionStore.read().values) {
            val sent = try {
                api.saveListeningSession(s)
                true
            } catch (e: ApiException) {
                if (e.code == 401 || e.code == 403 || e.code == 408 || e.code == 429 || e.code >= 500) false else true
            } catch (e: IOException) {
                false
            }
            if (sent) sessionStore.update { all -> if (all[s.sessionId] == s) all - s.sessionId else all }
            else ok = false
        }
        ok
    }

    /** Records [session] and tries to send it now; if that can't happen, background sync retries. */
    suspend fun recordAndPushSession(session: ListeningSession) {
        recordSession(session)
        if (!pushSessions()) scheduleSync(context)
    }

    init {
        scope.launch { _positions.value = store.read() }
    }

    suspend fun local(bookId: Int): LocalPosition? = store.read()[bookId]

    /** Record where the listener is now. Cheap; called every few seconds during playback. */
    suspend fun record(bookId: Int, timeline: BookTimeline, assetIndex: Int, positionMs: Long) {
        val asset = timeline.assets.getOrNull(assetIndex) ?: return
        val now = System.currentTimeMillis()
        _positions.value = store.update { all ->
            val prev = all[bookId]
            if (prev != null && prev.assetId == asset.assetId && prev.positionMs == positionMs && !prev.dirty) return@update all
            all + (bookId to LocalPosition(
                bookId = bookId,
                assetId = asset.assetId,
                positionMs = positionMs,
                globalMs = timeline.toGlobal(assetIndex, positionMs),
                totalMs = timeline.totalMs,
                capturedAt = now,
                manifestRevision = timeline.manifest.revision,
                serverRevision = prev?.serverRevision ?: 0,
                dirty = true,
            ))
        }
    }

    /**
     * Where to start a book: the newer of this device's position and the server's. Falls back to
     * the local position when offline. Adopts the server's revision so the next push won't conflict.
     */
    suspend fun resolveStart(bookId: Int, timeline: BookTimeline, timeoutMs: Long = 800): LocalPosition? {
        val local = local(bookId)
        // The server may know a newer position (another device), but don't hold up playback for
        // long: away from home a LAN-only server would otherwise stall until the connection times out.
        val server = try {
            withTimeoutOrNull(timeoutMs) { api.playbackState(bookId) } ?: return local
        } catch (e: IOException) {
            return local
        }
        return when (ProgressMerge.choose(local, server)) {
            ProgressMerge.Winner.None -> null
            ProgressMerge.Winner.Local -> {
                if (local != null && local.serverRevision != server.revision) {
                    val rebased = local.copy(serverRevision = server.revision)
                    _positions.value = store.update { it + (bookId to rebased) }
                    rebased
                } else local
            }
            ProgressMerge.Winner.Server -> {
                val idx = timeline.indexOfAsset(server.assetId)
                if (idx < 0) return local
                val adopted = LocalPosition(
                    bookId = bookId,
                    assetId = server.assetId,
                    positionMs = server.positionMs,
                    globalMs = timeline.toGlobal(idx, server.positionMs),
                    totalMs = timeline.totalMs,
                    capturedAt = ProgressMerge.parseInstant(server.capturedAt),
                    manifestRevision = server.manifestRevision,
                    serverRevision = server.revision,
                    dirty = false,
                )
                _positions.value = store.update { it + (bookId to adopted) }
                adopted
            }
        }
    }

    /** Push one book's position. Returns false when it should be retried later (offline). */
    suspend fun push(bookId: Int): Boolean {
        var versionsToSync: Pair<LocalPosition, AudiobookManifest>? = null
        val ok = pushLock.withLock {
            var p = local(bookId) ?: return@withLock true
            if (!p.dirty) return@withLock true
            var base = p.serverRevision
            repeat(3) {
                // A book kept in two formats: the server can't tell how far along it is, so it's told.
                val manifest = library.cachedManifest(bookId)?.takeIf { it.alternativesDropped && it.revision == p.manifestRevision }
                val percent = manifest?.let { p.fraction * 100.0 }
                val fileId = manifest?.assets?.firstOrNull { it.assetId == p.assetId }?.fileId
                try {
                    val saved = api.putPlaybackState(
                        bookId,
                        PutPlaybackState(
                            p.assetId, p.positionMs, Instant.ofEpochMilli(p.capturedAt).toString(), p.operationId, base, p.manifestRevision,
                            bookPercent = percent.takeIf { fileId != null }, fileId = fileId,
                        ),
                    )
                    markPushed(bookId, p, saved.revision)
                    if (manifest != null) versionsToSync = p to manifest
                    return@withLock true
                } catch (e: ApiException) {
                    when (e.code) {
                        409 -> {
                            // Someone else (another device) saved in between. Newest position wins.
                            val server = try { api.playbackState(bookId) } catch (_: IOException) { return@withLock false }
                            if (server == null) {
                                base = 0
                            } else if (ProgressMerge.parseInstant(server.capturedAt) > p.capturedAt) {
                                if (adoptServerPosition(bookId, p, server)) return@withLock true
                                // A newer local position was recorded while the 409 was in flight and
                                // rebased onto server.revision: reload it and retry with the new base.
                                val latest = local(bookId) ?: return@withLock true
                                if (!latest.dirty) return@withLock true
                                p = latest
                                base = latest.serverRevision
                            } else {
                                base = server.revision
                            }
                        }
                        412 -> {
                            // The book's files changed on the server; this position no longer applies.
                            library.manifest(bookId)
                            markPushed(bookId, p, p.serverRevision)
                            return@withLock true
                        }
                        401 -> return@withLock false
                        else -> {
                            if (e.code in 400..499) { markPushed(bookId, p, p.serverRevision); return@withLock true }
                            return@withLock false
                        }
                    }
                } catch (_: IOException) {
                    return@withLock false
                }
            }
            false
        }
        versionsToSync?.let { (p, manifest) ->
            versionsLock.withLock {
                runCatching { onVersionsPushed?.invoke(bookId, p, manifest) }
            }
        }
        return ok
    }

    /** Push now if possible, otherwise leave it to the background sync. */
    suspend fun pushOrSchedule(bookId: Int) {
        if (!push(bookId)) scheduleSync(context)
    }

    suspend fun pushAll(): Boolean {
        var ok = pushSessions()
        for (id in store.read().filterValues { it.dirty }.keys) ok = push(id) && ok
        return ok
    }

    /**
     * Adopts [server]'s position when nothing newer was recorded locally while the push was in flight.
     * Returns true when the stored position is now clean, or false when a newer local position was
     * rebased onto [server]'s revision and still needs to be pushed.
     */
    private suspend fun adoptServerPosition(bookId: Int, pushed: LocalPosition, server: PlaybackState): Boolean {
        val timeline = library.cachedManifest(bookId)?.let(::BookTimeline)
        val idx = timeline?.indexOfAsset(server.assetId) ?: -1
        var clean = true
        _positions.value = store.update { all ->
            val current = all[bookId] ?: return@update all
            val unchanged = current.capturedAt == pushed.capturedAt && current.positionMs == pushed.positionMs
            val next = if (unchanged) {
                if (timeline != null && idx >= 0) {
                    LocalPosition(
                        bookId = bookId,
                        assetId = server.assetId,
                        positionMs = server.positionMs,
                        globalMs = timeline.toGlobal(idx, server.positionMs),
                        totalMs = timeline.totalMs,
                        capturedAt = ProgressMerge.parseInstant(server.capturedAt),
                        manifestRevision = server.manifestRevision,
                        serverRevision = server.revision,
                        dirty = false,
                    )
                } else {
                    // Cached manifest is missing or doesn't include server.assetId: never mix
                    // server assetId/positionMs with old local globalMs/totalMs; keep local and mark clean.
                    current.copy(serverRevision = server.revision, dirty = false)
                }
            } else {
                // A newer local position was recorded while the 409 was in flight: keep it, rebase, and keep dirty.
                clean = false
                current.copy(
                    serverRevision = server.revision,
                    dirty = true,
                    operationId = UUID.randomUUID().toString(),
                )
            }
            all + (bookId to next)
        }
        return clean
    }

    private suspend fun markPushed(bookId: Int, pushed: LocalPosition, revision: Int) {
        _positions.value = store.update { all ->
            val current = all[bookId] ?: return@update all
            // Only clear the dirty flag if nothing newer was recorded while the request was in flight.
            val clean = current.capturedAt == pushed.capturedAt && current.positionMs == pushed.positionMs
            all + (bookId to current.copy(
                serverRevision = revision,
                dirty = if (clean) false else current.dirty,
                operationId = if (clean) current.operationId else UUID.randomUUID().toString(),
            ))
        }
    }

    /** Forgets this device's position for a book, so nothing gets pushed back after a reset. */
    suspend fun forget(bookId: Int) {
        _positions.value = store.update { it - bookId }
    }

    internal suspend fun restoreLocal(bookId: Int, position: LocalPosition?) {
        _positions.value = store.update { if (position == null) it - bookId else it + (bookId to position) }
    }

    suspend fun clear() {
        _positions.value = store.update { emptyMap() }
    }

    companion object {
        fun scheduleSync(context: Context) {
            val request = OneTimeWorkRequestBuilder<ProgressSyncWorker>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork("progress-sync", ExistingWorkPolicy.REPLACE, request)
        }
    }
}

class ProgressSyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val c = (applicationContext as OhrbitApp).container
        // Every signed-in provider, not just the shown one: positions saved before a switch still get pushed.
        var ok = true
        for (p in Provider.entries) {
            if (c.sessions.sessionFor(p) == null || c.sessions.needsReauthFor(p)) continue
            if (!c.spaceFor(p).progress.pushAll()) ok = false
        }
        return if (ok) Result.success() else Result.retry()
    }
}
