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
import com.ohrbit.app.DiagLog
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

/** A mismatch between this device's saved position and the server's, waiting for the user to choose. */
data class ProgressConflict(
    val bookId: Int,
    val bookTitle: String,
    val local: LocalPosition,
    val server: PlaybackState,
    val serverGlobalMs: Long,
    val localChapter: String?,
    val serverChapter: String?,
    val totalMs: Long,
)

enum class ConflictChoice { Local, Server }

object ProgressMerge {
    /** Positions within this tolerance are treated as matching rather than conflicting. */
    const val CONFLICT_TOLERANCE_MS = 10_000L

    enum class Decision {
        /** Same place, give or take [CONFLICT_TOLERANCE_MS]. */
        Match,
        /** The server hasn't changed since this device last synced: this device's position stands. */
        KeepLocal,
        /** Only the server moved, and forward: another device listened further. */
        AdoptServer,
        /** Both moved, or the server went back: the listener chooses. */
        Conflict,
    }

    /**
     * How to reconcile this device's position with the server's. Revisions, not timestamps, tell
     * who moved: the two sides' clocks can't be compared. Going back is never done silently.
     */
    fun decide(local: LocalPosition, server: PlaybackState, serverGlobalMs: Long): Decision = when {
        kotlin.math.abs(serverGlobalMs - local.globalMs) <= CONFLICT_TOLERANCE_MS -> Decision.Match
        server.revision == local.serverRevision -> Decision.KeepLocal
        !local.dirty && serverGlobalMs > local.globalMs -> Decision.AdoptServer
        else -> Decision.Conflict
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
    private val _conflicts = MutableStateFlow<Map<Int, ProgressConflict>>(emptyMap())
    val conflicts: StateFlow<Map<Int, ProgressConflict>> = _conflicts.asStateFlow()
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
     * Where to start a book, following [ProgressMerge.decide]. Keeps local when offline; records a
     * [ProgressConflict] for the user to settle instead of silently losing progress either way.
     */
    suspend fun resolveStart(bookId: Int, timeline: BookTimeline, timeoutMs: Long = 800): LocalPosition? {
        val local = local(bookId)
        // The server may know a newer position (another device), but don't hold up playback for
        // long: away from home a LAN-only server would otherwise stall until the connection times out.
        val server = try {
            withTimeoutOrNull(timeoutMs) { api.playbackState(bookId) } ?: run {
                DiagLog.i("Progress", "resolveStart book=$bookId server=null/timeout -> keep local=${local?.globalMs}")
                return local
            }
        } catch (e: IOException) {
            DiagLog.w("Progress", "resolveStart book=$bookId failed -> keep local=${local?.globalMs}", e)
            return local
        }
        if (local == null) {
            val idx = timeline.indexOfAsset(server.assetId)
            if (idx < 0) return null
            DiagLog.i("Progress", "resolveStart book=$bookId adopted server (no local) rev=${server.revision}")
            return adopt(bookId, server, timeline, idx)
        }
        val idx = timeline.indexOfAsset(server.assetId)
        if (idx < 0) {
            DiagLog.w("Progress", "resolveStart book=$bookId unknown server assetId=${server.assetId} -> keep local=${local.globalMs}")
            return local
        }
        val serverGlobalMs = timeline.toGlobal(idx, server.positionMs)
        val decision = ProgressMerge.decide(local, server, serverGlobalMs)
        val detail = "local=${local.globalMs}ms(dirty=${local.dirty},rev=${local.serverRevision}) server=${serverGlobalMs}ms(rev=${server.revision})"
        DiagLog.i("Progress", "resolveStart book=$bookId $decision $detail")
        return when (decision) {
            ProgressMerge.Decision.Conflict -> {
                _conflicts.value = _conflicts.value + (bookId to buildConflict(bookId, local, server, timeline, serverGlobalMs))
                local
            }
            ProgressMerge.Decision.AdoptServer -> adopt(bookId, server, timeline, idx)
            ProgressMerge.Decision.Match, ProgressMerge.Decision.KeepLocal -> {
                if (local.serverRevision == server.revision) local
                else local.copy(serverRevision = server.revision).also { rebased -> _positions.value = store.update { it + (bookId to rebased) } }
            }
        }
    }

    /** Takes the server's position as this device's, clean. */
    private suspend fun adopt(bookId: Int, server: PlaybackState, timeline: BookTimeline, idx: Int): LocalPosition {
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
        return adopted
    }

    private fun buildConflict(
        bookId: Int,
        local: LocalPosition,
        server: PlaybackState,
        timeline: BookTimeline,
        serverGlobalMs: Long,
    ): ProgressConflict {
        val localCh = timeline.chapters.getOrNull(timeline.chapterIndexAt(local.globalMs))?.title
        val serverCh = timeline.chapters.getOrNull(timeline.chapterIndexAt(serverGlobalMs))?.title
        val title = timeline.manifest.book.title.ifBlank { library.cachedCard(bookId)?.displayTitle.orEmpty() }
        return ProgressConflict(
            bookId = bookId,
            bookTitle = title,
            local = local,
            server = server,
            serverGlobalMs = serverGlobalMs,
            localChapter = localCh,
            serverChapter = serverCh,
            totalMs = timeline.totalMs,
        )
    }

    /** Applies the user's choice for a pending [ProgressConflict]. Returns the resulting position. */
    suspend fun resolveConflict(bookId: Int, choice: ConflictChoice): LocalPosition? {
        val conflict = _conflicts.value[bookId] ?: return local(bookId)
        // The conflict is cleared only once the chosen position is stored, so nothing sees it settled
        // with the old position still in place.
        return when (choice) {
            ConflictChoice.Server -> {
                val adopted = LocalPosition(
                    bookId = bookId,
                    assetId = conflict.server.assetId,
                    positionMs = conflict.server.positionMs,
                    globalMs = conflict.serverGlobalMs,
                    totalMs = conflict.totalMs,
                    capturedAt = ProgressMerge.parseInstant(conflict.server.capturedAt),
                    manifestRevision = conflict.server.manifestRevision,
                    serverRevision = conflict.server.revision,
                    dirty = false,
                )
                _positions.value = store.update { it + (bookId to adopted) }
                _conflicts.value = _conflicts.value - bookId
                DiagLog.i("Progress", "resolveConflict book=$bookId choice=Server globalMs=${adopted.globalMs} rev=${adopted.serverRevision}")
                adopted
            }
            ConflictChoice.Local -> {
                val serverAt = ProgressMerge.parseInstant(conflict.server.capturedAt)
                val now = maxOf(System.currentTimeMillis(), serverAt + 1_000L)
                var rebased: LocalPosition? = null
                _positions.value = store.update { all ->
                    val current = all[bookId] ?: conflict.local
                    val next = current.copy(
                        capturedAt = now,
                        serverRevision = conflict.server.revision,
                        dirty = true,
                        operationId = UUID.randomUUID().toString(),
                    )
                    rebased = next
                    all + (bookId to next)
                }
                _conflicts.value = _conflicts.value - bookId
                DiagLog.i("Progress", "resolveConflict book=$bookId choice=Local globalMs=${rebased?.globalMs} baseRev=${conflict.server.revision}")
                pushOrSchedule(bookId)
                rebased
            }
        }
    }

    fun dismissConflict(bookId: Int) {
        if (bookId in _conflicts.value) {
            _conflicts.value = _conflicts.value - bookId
            DiagLog.i("Progress", "dismissConflict book=$bookId")
        }
    }

    /** Push one book's position. Returns false when it should be retried later (offline). */
    suspend fun push(bookId: Int): Boolean {
        if (bookId in _conflicts.value) {
            DiagLog.i("Progress", "push book=$bookId skipped (conflict awaiting user choice)")
            return true
        }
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
                    DiagLog.i("Progress", "push book=$bookId ok globalMs=${p.globalMs} rev=${saved.revision}")
                    if (manifest != null) versionsToSync = p to manifest
                    return@withLock true
                } catch (e: ApiException) {
                    when (e.code) {
                        409 -> {
                            // Someone else (another device) saved in between.
                            val server = try { api.playbackState(bookId) } catch (io: IOException) {
                                DiagLog.w("Progress", "push book=$bookId 409 follow-up GET failed", io)
                                return@withLock false
                            }
                            if (server == null) {
                                base = 0
                            } else {
                                val latest = local(bookId) ?: return@withLock true
                                val timeline = library.cachedManifest(bookId)?.let(::BookTimeline)
                                val idx = timeline?.indexOfAsset(server.assetId) ?: -1
                                if (timeline != null && idx >= 0) {
                                    val serverGlobalMs = timeline.toGlobal(idx, server.positionMs)
                                    if (kotlin.math.abs(serverGlobalMs - latest.globalMs) > ProgressMerge.CONFLICT_TOLERANCE_MS) {
                                        val conflict = buildConflict(bookId, latest, server, timeline, serverGlobalMs)
                                        _conflicts.value = _conflicts.value + (bookId to conflict)
                                        DiagLog.i(
                                            "Progress",
                                            "push book=$bookId 409 CONFLICT local=${latest.globalMs}ms vs server=${serverGlobalMs}ms rev=${server.revision}",
                                        )
                                        return@withLock true
                                    } else {
                                        // Positions agree within tolerance: rebase and retry cleanly.
                                        p = latest
                                        base = server.revision
                                    }
                                } else {
                                    // Cached manifest missing or doesn't include server.assetId: keep local and mark clean.
                                    DiagLog.w("Progress", "push book=$bookId 409 unknown assetId=${server.assetId} or missing manifest -> keep local")
                                    markPushed(bookId, latest, server.revision)
                                    return@withLock true
                                }
                            }
                        }
                        412 -> {
                            // The book's files changed on the server; this position no longer applies.
                            DiagLog.w("Progress", "push book=$bookId 412 manifest changed -> refreshing manifest")
                            library.manifest(bookId)
                            markPushed(bookId, p, p.serverRevision)
                            return@withLock true
                        }
                        401 -> {
                            DiagLog.w("Progress", "push book=$bookId 401 unauthorized")
                            return@withLock false
                        }
                        else -> {
                            DiagLog.w("Progress", "push book=$bookId HTTP ${e.code}: ${e.message}")
                            if (e.code in 400..499) { markPushed(bookId, p, p.serverRevision); return@withLock true }
                            return@withLock false
                        }
                    }
                } catch (io: IOException) {
                    DiagLog.w("Progress", "push book=$bookId IO error", io)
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
        _conflicts.value = _conflicts.value - bookId
        _positions.value = store.update { it - bookId }
        DiagLog.i("Progress", "forget book=$bookId")
    }

    internal suspend fun restoreLocal(bookId: Int, position: LocalPosition?) {
        _positions.value = store.update { if (position == null) it - bookId else it + (bookId to position) }
    }

    suspend fun clear() {
        _conflicts.value = emptyMap()
        _positions.value = store.update { emptyMap() }
        DiagLog.i("Progress", "clear all local positions")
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
        DiagLog.i("SyncWorker", "doWork start")
        val c = (applicationContext as OhrbitApp).container
        // Every signed-in provider, not just the shown one: positions saved before a switch still get pushed.
        var ok = true
        for (p in Provider.entries) {
            if (c.sessions.sessionFor(p) == null || c.sessions.needsReauthFor(p)) continue
            if (!c.spaceFor(p).progress.pushAll()) ok = false
        }
        DiagLog.i("SyncWorker", "doWork done ok=$ok")
        return if (ok) Result.success() else Result.retry()
    }
}
