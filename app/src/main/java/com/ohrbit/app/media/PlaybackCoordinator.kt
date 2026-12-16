@file:androidx.annotation.OptIn(UnstableApi::class)

package com.ohrbit.app.media

import android.content.ComponentName
import android.content.Context
import android.os.SystemClock
import androidx.core.content.edit
import androidx.core.net.toUri
import androidx.media3.common.C
import com.ohrbit.app.data.ListeningSession
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaController
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionToken
import com.ohrbit.app.DiagLog
import com.ohrbit.app.ProviderSpace
import com.ohrbit.app.data.ConflictChoice
import com.ohrbit.app.data.ProgressConflict
import com.ohrbit.app.data.Session
import com.ohrbit.app.data.BookTimeline
import com.ohrbit.app.data.LibraryRepository
import com.ohrbit.app.data.ManifestChapter
import com.ohrbit.app.data.ProgressRepository
import com.ohrbit.app.data.SessionStore
import com.ohrbit.app.data.SettingsStore
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

sealed interface SleepTimer {
    data class At(val endsAtElapsed: Long) : SleepTimer
    data class EndOfChapter(val chapterIndex: Int) : SleepTimer
}

/** Everything the player UI shows, positions on the whole-book timeline. */
data class NowPlaying(
    val bookId: Int,
    val title: String,
    val author: String,
    val narrator: String,
    val hasCover: Boolean,
    val chapters: List<ManifestChapter>,
    val chapterIndex: Int,
    val chapterStartMs: Long,
    val chapterEndMs: Long,
    val positionMs: Long,
    val durationMs: Long,
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val isLoading: Boolean = false,
    val speed: Float = 1f,
    val sleepTimer: SleepTimer? = null,
    /** Audio available on disk after the playhead, in ms of listening. */
    val cachedAheadMs: Long = 0,
    val fullyOffline: Boolean = false,
    val waitingForNetwork: Boolean = false,
    val error: String? = null,
) {
    val chapterTitle: String? get() = chapters.getOrNull(chapterIndex)?.title
    val remainingMs: Long get() = (durationMs - positionMs).coerceAtLeast(0)
}

/**
 * The single owner of "what is playing". Loads books into the service's player, translates
 * between book time and file time, saves progress, drives read-ahead caching and the sleep timer,
 * and recovers from network loss.
 */
class PlaybackCoordinator(
    private val context: Context,
    private val sessions: SessionStore,
    /** The shown provider's data. Only one provider plays at a time: switching calls [reset] first. */
    private val space: () -> ProviderSpace,
    private val settings: SettingsStore,
    private val connectivity: Connectivity,
    private val scope: CoroutineScope,
) {
    private class Loaded(val bookId: Int, val timeline: BookTimeline)

    private val api get() = space().api
    private val library get() = space().library
    private val progress get() = space().progress
    private val caches get() = space().caches
    private val readAhead get() = space().readAhead
    /** The provider's own sign-in (a background provider's session never streams here). */
    private val signedIn: Session? get() = sessions.sessionFor(space().provider)

    /** The last book is per provider: each remembers what it was playing. */
    private val prefs get() = space().playbackPrefs
    private var exo: ExoPlayer? = null
    private var controller: ListenableFuture<MediaController>? = null
    private var loaded: Loaded? = null
    private var ticker: Job? = null
    private var lastRecord = 0L
    private var lastPush = 0L
    private var lastCheckpoint = 0L
    private val listening = ListeningTracker(elapsed = SystemClock::elapsedRealtime)

    /** Where the player is in [l]'s book, as a percentage. */
    private fun percentOf(l: Loaded, p: ExoPlayer): Double? {
        val total = l.timeline.totalMs.takeIf { it > 0 } ?: return null
        return l.timeline.toGlobal(p.currentMediaItemIndex, p.currentPosition) * 100.0 / total
    }

    /** Hands a finished (or checkpointed) listening session to the provider's progress, which sends it. */
    private fun saveSession(session: ListeningSession?) {
        session ?: return
        val progress = progress
        scope.launch { progress.recordAndPushSession(session) }
    }

    /** Ends the open listening session, if any. */
    private fun closeSession() {
        val l = loaded
        val p = exo
        saveSession(listening.stopped(if (l != null && p != null) percentOf(l, p) else null))
    }
    private var lastReadAhead = 0L
    private var pendingSeekMs: Long? = null

    private val _state = MutableStateFlow<NowPlaying?>(null)
    val state: StateFlow<NowPlaying?> = _state.asStateFlow()

    val skipBackMs: Long get() = settings.current.skipBackSec * 1000L
    val skipForwardMs: Long get() = settings.current.skipForwardSec * 1000L

    init {
        scope.launch { restoreLastBook() }
        scope.launch {
            connectivity.state.map { it.online }.distinctUntilChanged().drop(1).collect { online -> if (online) onNetworkBack() }
        }
        scope.launch {
            settings.settings.map { it.speed }.distinctUntilChanged().collect { speed ->
                exo?.setPlaybackSpeed(speed)
                update()
            }
        }
        scope.launch {
            settings.settings.map { it.readAhead }.distinctUntilChanged().drop(1).collect { restartReadAhead() }
        }
    }

    // --- Player lifecycle (called by PlaybackService) -------------------------------------------

    fun attach(player: ExoPlayer) {
        exo = player
        wakeMode = C.WAKE_MODE_NETWORK // what PlaybackService builds the player with
        player.addListener(listener)
        player.setPlaybackSpeed(settings.current.speed)
    }

    fun detach() {
        DiagLog.i("Playback", "detach loaded=${loaded?.bookId} pos=${globalPosition()}ms")
        saveNow()
        readAhead.stop()
        ticker?.cancel()
        preloadJob?.cancel()
        loadJob?.cancel()
        resumeJob?.cancel()
        cacheAheadJob?.cancel()
        pausedSeekPushJob?.cancel()
        cachedAheadMs = 0L
        fullyOffline = false
        exo?.removeListener(listener)
        exo = null
        loaded = null
        controller?.let { MediaController.releaseFuture(it) }
        controller = null
        _state.value = _state.value?.copy(isPlaying = false, isBuffering = false)
    }

    /** Binding a controller starts the service, which creates the player and calls [attach]. */
    private suspend fun ensurePlayer(): ExoPlayer {
        exo?.let { return it }
        val future = controller ?: MediaController.Builder(context, SessionToken(context, ComponentName(context, PlaybackService::class.java)))
            .buildAsync().also { controller = it }
        future.await()
        return exo ?: error("Player service did not start")
    }

    // --- Commands ---------------------------------------------------------------------------------

    fun play(bookId: Int, fromGlobalMs: Long? = null) {
        userStartedPlayback = true
        preloadJob?.cancel()
        resumeJob?.cancel()
        pausedSeekPushJob?.cancel()
        loadJob?.cancel()
        loadJob = scope.launch { load(bookId, fromGlobalMs, autoPlay = true) }
    }

    private var preloadJob: Job? = null
    private var loadJob: Job? = null
    private var resumeJob: Job? = null
    private var cacheAheadJob: Job? = null
    private var pausedSeekPushJob: Job? = null
    private var programmaticSeek = false

    private inline fun withProgrammaticSeek(block: () -> Unit) {
        programmaticSeek = true
        try {
            block()
        } finally {
            programmaticSeek = false
        }
    }

    /** False until the user plays something in this process; until then no media notification is shown. */
    @Volatile var userStartedPlayback = false

    /**
     * Prepares the last book (paused) as soon as the app's UI opens, so that pressing play is
     * instant: the file's index is already parsed and the first seconds of audio are buffered.
     */
    fun preloadLastBook() {
        if (exo?.mediaItemCount?.let { it > 0 } == true || preloadJob?.isActive == true) return
        val bookId = prefs.getInt(KEY_LAST_BOOK, -1).takeIf { it > 0 } ?: return
        preloadJob = scope.launch {
            if (library.cachedManifest(bookId) == null) return@launch
            load(bookId, fromGlobalMs = null, autoPlay = false, quiet = true)
        }
    }

    fun togglePlayPause() {
        val p = exo
        val current = _state.value ?: return
        userStartedPlayback = true
        // Pressed while the preload is still running: play as soon as it's ready.
        preloadJob?.takeIf { it.isActive }?.let { job ->
            scope.launch { job.join(); if (loaded?.bookId == current.bookId) exo?.play() else play(current.bookId) }
            return
        }
        if (p == null || loaded?.bookId != current.bookId || p.mediaItemCount == 0) {
            play(current.bookId, pendingSeekMs)
            pendingSeekMs = null
            return
        }
        if (resumeJob?.isActive == true) {
            resumeJob?.cancel()
            _state.value = current.copy(waitingForNetwork = false)
            p.pause()
            return
        }
        if (p.isPlaying || (p.playWhenReady && p.playbackState == Player.STATE_BUFFERING)) {
            resumeJob?.cancel()
            _state.value = current.copy(waitingForNetwork = false)
            p.pause()
        } else {
            resumePlayback()
        }
    }

    /**
     * Resumes playback (or prepares from IDLE), checking the server for a newer cross-device
     * position when online and paused. Used by both [togglePlayPause] and [BookPlayer.play].
     */
    internal fun resumePlayback(): Boolean {
        val p = exo ?: return false
        userStartedPlayback = true
        _state.value?.let { current ->
            if (current.waitingForNetwork || current.error != null) {
                _state.value = current.copy(waitingForNetwork = false, error = null)
            }
        }
        if (p.playbackState == Player.STATE_ENDED) {
            seekToGlobal(0)
            p.play()
            return true
        }
        val l = loaded
        if (l != null && connectivity.state.value.online && !p.isPlaying && !p.playWhenReady) {
            if (resumeJob?.isActive == true) return true
            resumeJob = scope.launch {
                val resolved = progress.resolveStart(l.bookId, l.timeline, timeoutMs = 800)
                if (loaded?.bookId != l.bookId || exo !== p) return@launch
                if (resolved != null && kotlin.math.abs(resolved.globalMs - globalPosition()) > RESUME_SEEK_TOLERANCE_MS && !p.isPlaying) {
                    seekToGlobal(resolved.globalMs, programmatic = true)
                }
                if (p.playbackState == Player.STATE_IDLE && p.mediaItemCount > 0) p.prepare()
                p.play()
            }
        } else {
            if (p.playbackState == Player.STATE_IDLE && p.mediaItemCount > 0) p.prepare()
            p.play()
        }
        return true
    }

    fun pause() {
        resumeJob?.cancel()
        _state.value = _state.value?.copy(waitingForNetwork = false)
        exo?.pause()
    }

    fun seekToGlobal(globalMs: Long) = seekToGlobal(globalMs, programmatic = false)

    private fun seekToGlobal(globalMs: Long, programmatic: Boolean) {
        val l = loaded ?: run { pendingSeek(globalMs); return }
        val p = exo ?: return
        val (idx, pos) = l.timeline.toLocal(globalMs.coerceIn(0, l.timeline.totalMs))
        if (programmatic) {
            withProgrammaticSeek { p.seekTo(idx, pos) }
        } else {
            p.seekTo(idx, pos)
        }
        if (p.playbackState == Player.STATE_IDLE) p.prepare()
        update()
    }

    /** Seek before the book is loaded into the player: remember it and show it. */
    private fun pendingSeek(globalMs: Long) {
        val s = _state.value ?: return
        val g = globalMs.coerceIn(0, s.durationMs)
        pendingSeekMs = g
        val ci = s.chapters.indexOfLast { it.startMs <= g }.coerceAtLeast(0)
        val ch = s.chapters.getOrNull(ci)
        _state.value = s.copy(positionMs = g, chapterIndex = ci, chapterStartMs = ch?.startMs ?: 0, chapterEndMs = ch?.endMs ?: s.durationMs)
    }

    fun skipBack() = seekToGlobal(globalPosition() - skipBackMs)
    fun skipForward() = seekToGlobal((globalPosition() + skipForwardMs).coerceAtMost((loaded?.timeline?.totalMs ?: 0) - 500))

    fun nextChapter() {
        val l = loaded ?: return
        val i = l.timeline.chapterIndexAt(globalPosition())
        l.timeline.chapters.getOrNull(i + 1)?.let { seekToGlobal(it.startMs) }
    }

    fun previousChapter() {
        val l = loaded ?: return
        val g = globalPosition()
        val i = l.timeline.chapterIndexAt(g)
        val ch = l.timeline.chapters.getOrNull(i) ?: return
        // Like a music player: first press restarts the chapter, a quick second press goes back one.
        if (g - ch.startMs > 3_000 || i == 0) seekToGlobal(ch.startMs)
        else seekToGlobal(l.timeline.chapters[i - 1].startMs)
    }

    fun setSpeed(speed: Float) = settings.update { it.copy(speed = speed) }

    fun setSleepTimer(minutes: Int?) {
        exo?.volume = 1f
        val timer = minutes?.let { SleepTimer.At(SystemClock.elapsedRealtime() + it * 60_000L) }
        _state.value = _state.value?.copy(sleepTimer = timer)
    }

    fun setSleepAtEndOfChapter() {
        val l = loaded ?: return
        _state.value = _state.value?.copy(sleepTimer = SleepTimer.EndOfChapter(l.timeline.chapterIndexAt(globalPosition())))
    }

    /** Persist the current position now (pause, app close, service teardown). */
    fun saveNow() {
        closeSession()
        val l = loaded ?: return
        val p = exo ?: return
        val idx = p.currentMediaItemIndex
        val pos = p.currentPosition
        val globalMs = l.timeline.toGlobal(idx, pos.coerceAtLeast(0))
        DiagLog.i("Playback", "saveNow book=${l.bookId} idx=$idx pos=${pos}ms global=${globalMs}ms")
        val progress = progress // this provider's, even if the shown one changes meanwhile
        scope.launch {
            progress.record(l.bookId, l.timeline, idx, pos)
            progress.pushOrSchedule(l.bookId)
        }
    }

    /**
     * Drops [bookId] from the player if it's loaded, without saving its position (its progress is
     * being reset). The bottom bar's player goes away with it.
     */
    fun unload(bookId: Int) {
        if (loaded?.bookId != bookId && _state.value?.bookId != bookId) return
        preloadJob?.cancel()
        loadJob?.cancel()
        resumeJob?.cancel()
        cacheAheadJob?.cancel()
        pausedSeekPushJob?.cancel()
        cachedAheadMs = 0L
        fullyOffline = false
        loaded = null // first, so the pause below doesn't save a position
        exo?.stop()
        exo?.clearMediaItems()
        readAhead.stop()
        _state.value = null
        if (prefs.getInt(KEY_LAST_BOOK, -1) == bookId) prefs.edit { remove(KEY_LAST_BOOK) }
    }

    /** Called on sign-out: stops and forgets the provider's last book. */
    /** Ends the open listening session and saves it before returning (used before signing out). */
    suspend fun finishListening() {
        val l = loaded
        val p = exo
        listening.stopped(if (l != null && p != null) percentOf(l, p) else null)?.let { progress.recordSession(it) }
    }

    fun reset() {
        closeSession()
        stop()
        prefs.edit { remove(KEY_LAST_BOOK) }
    }

    /**
     * Called before the shown provider changes: saves the position and stops, but keeps the
     * provider's last book so it can be resumed after switching back.
     */
    suspend fun stopForSwitch() = withContext(Dispatchers.Main.immediate) {
        // The player only takes calls on the main thread; switching providers can start anywhere.
        closeSession()
        val l = loaded
        val p = exo
        if (l != null && p != null) {
            val progress = progress
            progress.record(l.bookId, l.timeline, p.currentMediaItemIndex, p.currentPosition)
            scope.launch { progress.pushOrSchedule(l.bookId) }
        }
        stop()
    }

    private fun stop() {
        preloadJob?.cancel()
        loadJob?.cancel()
        resumeJob?.cancel()
        cacheAheadJob?.cancel()
        pausedSeekPushJob?.cancel()
        cachedAheadMs = 0L
        fullyOffline = false
        exo?.stop()
        exo?.clearMediaItems()
        readAhead.stop()
        loaded = null
        _state.value = null
    }

    // --- Loading ----------------------------------------------------------------------------------

    private suspend fun load(bookId: Int, fromGlobalMs: Long?, autoPlay: Boolean, quiet: Boolean = false) {
        val card = library.cachedCard(bookId)
        if (quiet) {
            // Preloading: leave the UI as it is.
        } else if (_state.value?.bookId != bookId) {
            _state.value = NowPlaying(
                bookId = bookId, title = card?.displayTitle ?: "", author = card?.authorLine.orEmpty(),
                narrator = card?.narrators?.joinToString(", ").orEmpty(), hasCover = card?.hasCover ?: false,
                chapters = emptyList(), chapterIndex = -1, chapterStartMs = 0, chapterEndMs = 0, positionMs = 0, durationMs = 0,
                isLoading = true, speed = settings.current.speed,
            )
        } else {
            _state.value = _state.value?.copy(isLoading = true, error = null)
        }
        // The copy on the phone is enough to start; refresh it from the server in the background.
        val manifest = library.manifest(bookId, preferCache = true)
        scope.launch { library.manifest(bookId) }
        if (manifest == null || manifest.assets.isEmpty()) {
            _state.value = _state.value?.copy(
                isLoading = false,
                error = if (manifest == null) "You're offline and this book hasn't been downloaded yet." else "This book has no audio files.",
            )
            return
        }
        val timeline = BookTimeline(manifest)
        var (idx, pos) = if (fromGlobalMs != null) timeline.toLocal(fromGlobalMs) else {
            val start = progress.resolveStart(bookId, timeline)
            start?.let { s -> timeline.indexOfAsset(s.assetId).takeIf { it >= 0 }?.let { it to s.positionMs } } ?: (0 to 0L)
        }
        // A finished book starts over.
        if (timeline.toGlobal(idx, pos) >= timeline.totalMs - 5_000) { idx = 0; pos = 0 }
        DiagLog.i("Playback", "load book=$bookId autoPlay=$autoPlay quiet=$quiet startIdx=$idx startPos=${pos}ms global=${timeline.toGlobal(idx, pos)}ms")

        val baseUrl = signedIn?.baseUrl
        if (baseUrl == null) {
            _state.value = _state.value?.copy(isLoading = false, error = "Sign in to play this book.")
            return
        }
        val player = ensurePlayer()
        if (loaded != null && loaded?.bookId != bookId) saveNow()
        cacheAheadJob?.cancel()
        pausedSeekPushJob?.cancel()
        cachedAheadMs = 0L
        fullyOffline = false
        val newLoaded = Loaded(bookId, timeline)
        loaded = newLoaded
        prefs.edit { putInt(KEY_LAST_BOOK, bookId) }

        withContext(Dispatchers.IO) { caches.rememberLengths(timeline.assets) }
        player.setMediaItems(mediaItems(baseUrl, bookId, timeline), idx, pos)
        player.setPlaybackSpeed(settings.current.speed)
        player.prepare()
        if (autoPlay) player.play()
        _state.value = _state.value?.copy(isLoading = false, error = null, waitingForNetwork = false)
        update(computeCache = false)
        // A paused preload (app just opened) doesn't fetch anything; the ticker tops up once playing.
        lastReadAhead = 0
        refreshCacheAhead(newLoaded, player, topUp = autoPlay, force = true)
    }

    private fun mediaItems(baseUrl: String, bookId: Int, timeline: BookTimeline): List<MediaItem> {
        val m = timeline.manifest
        val cover = when {
            m.book.hasCover -> api.coverUrl(bookId, library.cachedCard(bookId)?.coverVersion.orEmpty(), thumbnail = false)
            // No server cover: an Ogg file may carry its own, which the session's bitmap loader reads.
            timeline.assets.firstOrNull()?.let { ReadAheadPlanner.isOgg(it.format) } == true -> EmbeddedCover.uri(space().provider, bookId).toString()
            else -> null
        }
        return timeline.assets.mapIndexed { i, asset ->
            MediaItem.Builder()
                .setMediaId("$bookId/${asset.assetId}")
                .setUri(api.assetUrl(baseUrl, bookId, asset.assetId))
                .setCustomCacheKey(asset.cacheKey)
                .setMimeType(if (ReadAheadPlanner.isMp4(asset.format)) MimeTypes.AUDIO_MP4 else null)
                .setMediaMetadata(
                    MediaMetadata.Builder()
                        .setTitle(m.book.title)
                        .setArtist(m.book.authors.joinToString(", "))
                        .setAlbumTitle(m.book.title)
                        .setTrackNumber(i + 1)
                        .setTotalTrackCount(timeline.assets.size)
                        .setArtworkUri(cover?.toUri())
                        .setMediaType(MediaMetadata.MEDIA_TYPE_AUDIO_BOOK)
                        .setIsPlayable(true)
                        .setIsBrowsable(false)
                        .build()
                )
                .build()
        }
    }

    /** Show the last book (paused) in the mini player after the app restarts. */
    private suspend fun restoreLastBook() {
        val bookId = prefs.getInt(KEY_LAST_BOOK, -1).takeIf { it > 0 } ?: return
        if (signedIn == null) return
        val manifest = library.cachedManifest(bookId) ?: return
        val timeline = BookTimeline(manifest)
        val local = progress.local(bookId)
        val global = local?.globalMs ?: 0L
        if (_state.value == null) _state.value = snapshot(bookId, timeline, global, playing = false, buffering = false)
    }

    /** Items for the system "resume" button, adopting newer server progress when online. */
    suspend fun resumptionItems(): MediaSession.MediaItemsWithStartPosition? {
        val bookId = prefs.getInt(KEY_LAST_BOOK, -1).takeIf { it > 0 } ?: return null
        val baseUrl = signedIn?.baseUrl ?: return null
        val manifest = library.cachedManifest(bookId) ?: return null
        val timeline = BookTimeline(manifest)
        val start = progress.resolveStart(bookId, timeline)
        val finished = start != null && start.fraction >= 0.995
        val idx = if (finished) 0 else start?.let { timeline.indexOfAsset(it.assetId) }?.takeIf { it >= 0 } ?: 0
        val pos = if (!finished && start != null && idx >= 0) start.positionMs else 0L
        loaded = Loaded(bookId, timeline)
        withContext(Dispatchers.IO) { caches.rememberLengths(timeline.assets) }
        return MediaSession.MediaItemsWithStartPosition(mediaItems(baseUrl, bookId, timeline), idx, pos)
    }

    // --- Tracking ---------------------------------------------------------------------------------

    private fun globalPosition(): Long {
        val l = loaded ?: return _state.value?.positionMs ?: 0
        val p = exo ?: return _state.value?.positionMs ?: 0
        return l.timeline.toGlobal(p.currentMediaItemIndex, p.currentPosition.coerceAtLeast(0))
    }

    private val listener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            DiagLog.i("Playback", "onIsPlayingChanged isPlaying=$isPlaying book=${loaded?.bookId} pos=${globalPosition()}ms")
            if (isPlaying) {
                pausedSeekPushJob?.cancel()
                val l = loaded
                val p = exo
                if (l != null && p != null) {
                    val fileId = l.timeline.assets.getOrNull(p.currentMediaItemIndex)?.fileId ?: l.timeline.assets.first().fileId
                    saveSession(listening.started(l.bookId, fileId, percentOf(l, p)))
                    lastCheckpoint = SystemClock.elapsedRealtime()
                }
            }
            if (isPlaying) startTicker() else {
                ticker?.cancel()
                saveNow()
            }
            update()
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_ENDED) saveNow()
            if (playbackState == Player.STATE_READY) _state.value = _state.value?.copy(waitingForNetwork = false, error = null)
            update()
        }

        override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
            if (reason == Player.DISCONTINUITY_REASON_SEEK) {
                val l = loaded ?: return
                DiagLog.i("Playback", "seek book=${l.bookId} programmatic=$programmaticSeek old=${oldPosition.positionMs}ms new=${newPosition.positionMs}ms")
                if (!programmaticSeek) {
                    val repo = progress
                    val playing = exo?.isPlaying == true
                    val bookId = l.bookId
                    val timeline = l.timeline
                    val idx = newPosition.mediaItemIndex
                    val pos = newPosition.positionMs
                    scope.launch { repo.record(bookId, timeline, idx, pos) }
                    if (!playing) {
                        pausedSeekPushJob?.cancel()
                        pausedSeekPushJob = scope.launch {
                            delay(PAUSED_SEEK_PUSH_DEBOUNCE_MS)
                            repo.pushOrSchedule(bookId)
                        }
                    }
                }
                readAhead.stop()
                lastReadAhead = 0
                val p = exo
                if (p != null) {
                    update(computeCache = false)
                    refreshCacheAhead(l, p, topUp = p.playWhenReady, force = true)
                    return
                }
            }
            update()
        }

        override fun onPlayerError(error: PlaybackException) {
            val networkish = error.errorCode in PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED..PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ||
                error.errorCode == PlaybackException.ERROR_CODE_IO_UNSPECIFIED
            _state.value = _state.value?.copy(
                waitingForNetwork = networkish,
                error = when {
                    networkish -> null
                    error.errorCode == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS && sessions.needsReauth.value -> "Sign in again to keep streaming."
                    error.errorCode == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS -> "The server couldn't provide this audio file."
                    else -> "Playback failed (${error.errorCodeName})."
                },
            )
            if (networkish && connectivity.state.value.online) {
                // A blip rather than an outage: try again shortly.
                scope.launch { delay(3_000); retryAfterNetworkError() }
            }
        }
    }

    /** Applies the user's choice for a progress conflict, moving the player if they chose the server. */
    suspend fun resolveConflict(conflict: ProgressConflict, choice: ConflictChoice) {
        val chosen = progress.resolveConflict(conflict.bookId, choice) ?: return
        if (choice == ConflictChoice.Server) {
            if (loaded?.bookId == conflict.bookId && exo != null) {
                seekToGlobal(chosen.globalMs, programmatic = true)
            } else if (_state.value?.bookId == conflict.bookId) {
                val manifest = library.cachedManifest(conflict.bookId) ?: return
                val current = _state.value ?: return
                _state.value = snapshot(conflict.bookId, BookTimeline(manifest), chosen.globalMs, current.isPlaying, current.isBuffering)
            }
        }
    }

    fun dismissConflict(bookId: Int) = progress.dismissConflict(bookId)

    /**
     * Two-way progress sync: sends this phone's unsynced positions, then picks up newer positions
     * saved on other devices for every book listened to here. Returns false if the server
     * couldn't be reached.
     */
    suspend fun syncNow(): Boolean {
        DiagLog.i("Playback", "syncNow start loaded=${loaded?.bookId} playing=${exo?.isPlaying}")
        if (!progress.pushAll()) {
            DiagLog.w("Playback", "syncNow pushAll returned false")
            return false
        }
        for (id in progress.positions.value.keys) {
            val l = loaded
            val isLoaded = l?.bookId == id
            if (isLoaded && exo?.isPlaying == true) continue // this phone is the newest source
            val manifest = library.cachedManifest(id) ?: continue
            val after = progress.resolveStart(id, BookTimeline(manifest), timeoutMs = 10_000)
            // The paused book in the player moved on elsewhere: move the player along with it.
            if (isLoaded && after != null && kotlin.math.abs(after.globalMs - globalPosition()) > RESUME_SEEK_TOLERANCE_MS && exo?.isPlaying != true) {
                seekToGlobal(after.globalMs, programmatic = true)
            }
        }
        DiagLog.i("Playback", "syncNow done")
        return true
    }

    /** The player can't read what it needs and is retrying: show it instead of buffering with no explanation. */
    fun onStreamLoadFailing() {
        scope.launch {
            if (exo?.playWhenReady != true) return@launch
            val current = _state.value ?: return@launch
            if (current.bookId != loaded?.bookId || current.waitingForNetwork) return@launch
            _state.value = current.copy(waitingForNetwork = true)
        }
    }

    internal fun onNetworkBack() {
        val p = exo
        if (p != null && p.mediaItemCount > 0) {
            if (_state.value?.waitingForNetwork == true && p.playbackState == Player.STATE_IDLE) {
                retryAfterNetworkError()
            } else if (p.playWhenReady && p.playbackState == Player.STATE_BUFFERING) {
                kickBufferingLoad(p)
            }
        }
        if (p?.isPlaying == true) { lastReadAhead = 0; maybeTopUp() }
        scope.launch { progress.pushAll() }
    }

    private fun retryAfterNetworkError() {
        val p = exo ?: return
        if (_state.value?.waitingForNetwork != true) return
        if (p.playbackState == Player.STATE_IDLE && p.mediaItemCount > 0) {
            p.prepare()
            p.play()
        }
    }

    /** Restarts a stalled buffering load immediately instead of waiting on an offline retry backoff. */
    private fun kickBufferingLoad(p: ExoPlayer) {
        val idx = p.currentMediaItemIndex
        val pos = p.currentPosition.coerceAtLeast(0)
        withProgrammaticSeek {
            p.stop()
            p.seekTo(idx, pos)
            p.prepare()
        }
    }

    /**
     * Starts saving ahead only when the saved audio after the playhead has run low (see
     * [ReadAheadCacher.policy]); otherwise the server isn't contacted at all.
     */
    private fun maybeTopUp() {
        val l = loaded ?: return
        val now = SystemClock.elapsedRealtime()
        if (readAhead.active.value || !connectivity.state.value.online) return
        if (fullyOffline) return
        val remaining = l.timeline.totalMs - globalPosition()
        val policy = readAhead.policy()
        val low = cachedAheadMs < minOf(policy.refillBelowMs, remaining - 1_000)
        // Whole-book mode tops up whenever anything is missing, but at most every 5 minutes;
        // after a failed attempt, wait a minute before the next.
        val minGap = if (policy.refillBelowMs == ReadAheadPlanner.UNLIMITED) 5 * 60_000L else 60_000L
        if (low && now - lastReadAhead > minGap) restartReadAhead()
    }

    private fun restartReadAhead() {
        val l = loaded ?: return
        val p = exo ?: return
        val baseUrl = signedIn?.baseUrl ?: return
        lastReadAhead = SystemClock.elapsedRealtime()
        readAhead.start(l.timeline, p.currentMediaItemIndex, p.currentPosition.coerceAtLeast(0)) { i ->
            api.assetUrl(baseUrl, l.bookId, l.timeline.assets[i].assetId).toUri()
        }
    }

    private fun startTicker() {
        ticker?.cancel()
        val startedAt = SystemClock.elapsedRealtime()
        lastRecord = startedAt
        lastPush = startedAt
        ticker = scope.launch {
            var n = 0
            while (isActive) {
                val now = SystemClock.elapsedRealtime()
                val l = loaded
                val p = exo
                if (l != null && p != null) {
                    val shouldRecord = now - lastRecord > 10_000
                    val shouldPush = now - lastPush > 60_000
                    if (shouldRecord || shouldPush) {
                        val repo = progress
                        val idx = p.currentMediaItemIndex
                        val pos = p.currentPosition
                        if (shouldRecord) lastRecord = now
                        if (shouldPush) lastPush = now
                        launch {
                            if (shouldRecord) repo.record(l.bookId, l.timeline, idx, pos)
                            if (shouldPush) repo.pushOrSchedule(l.bookId)
                        }
                    }
                    if (listening.isOpen && now - lastCheckpoint > ListeningTracker.CHECKPOINT_MS) {
                        lastCheckpoint = now
                        saveSession(listening.checkpoint(percentOf(l, p)))
                    }
                    if (n % 4 == 0) refreshCacheAhead(l, p, topUp = p.isPlaying)
                    checkSleepTimer(l, p, now)
                }
                update(computeCache = false)
                n++
                delay(500)
            }
        }
    }

    private fun checkSleepTimer(l: Loaded, p: ExoPlayer, now: Long) {
        when (val t = _state.value?.sleepTimer) {
            is SleepTimer.At -> {
                val left = t.endsAtElapsed - now
                if (left <= 0) {
                    DiagLog.i("Playback", "sleepTimer At expired book=${l.bookId} pos=${globalPosition()}ms")
                    p.pause(); p.volume = 1f
                    _state.value = _state.value?.copy(sleepTimer = null)
                } else if (left < FADE_MS) {
                    p.volume = (left.toFloat() / FADE_MS).coerceIn(0.05f, 1f)
                }
            }
            is SleepTimer.EndOfChapter -> {
                val g = globalPosition()
                if (g >= l.timeline.chapterEnd(t.chapterIndex) - 400 || l.timeline.chapterIndexAt(g) > t.chapterIndex) {
                    DiagLog.i("Playback", "sleepTimer EndOfChapter reached book=${l.bookId} ch=${t.chapterIndex} pos=${g}ms")
                    p.pause()
                    _state.value = _state.value?.copy(sleepTimer = null)
                }
            }
            null -> {}
        }
    }

    private var cachedAheadMs = 0L
    private var fullyOffline = false

    private fun update(computeCache: Boolean = true) {
        val l = loaded ?: return
        val p = exo ?: return
        if (_state.value?.bookId != l.bookId && _state.value != null && _state.value?.isLoading == true) return
        val global = globalPosition()
        if (computeCache) refreshCacheAhead(l, p, topUp = false)
        val prev = _state.value
        _state.value = snapshot(l.bookId, l.timeline, global, p.isPlaying, p.playbackState == Player.STATE_BUFFERING && p.playWhenReady).copy(
            speed = settings.current.speed,
            sleepTimer = prev?.sleepTimer,
            cachedAheadMs = cachedAheadMs,
            fullyOffline = fullyOffline,
            // Stays set until the player is ready again (see onPlaybackStateChanged), also when the
            // phone is online but the server isn't reachable.
            waitingForNetwork = prev?.waitingForNetwork == true && prev.bookId == l.bookId ||
                p.playbackState == Player.STATE_BUFFERING && p.playWhenReady && !connectivity.state.value.online,
            error = prev?.error?.takeIf { prev.bookId == l.bookId },
            isLoading = prev?.isLoading == true && prev.bookId == l.bookId,
        )
    }

    private fun refreshCacheAhead(l: Loaded, p: ExoPlayer, topUp: Boolean, force: Boolean = false) {
        if (force) cacheAheadJob?.cancel()
        else if (cacheAheadJob?.isActive == true) return
        val startIdx = p.currentMediaItemIndex
        val startPosMs = p.currentPosition.coerceAtLeast(0)
        val cache = caches
        val t = l.timeline
        cacheAheadJob = scope.launch {
            val (ahead, offline) = withContext(Dispatchers.IO) {
                var idx = startIdx
                var acc = 0L
                var posMs = startPosMs
                var all = true
                while (idx < t.assets.size) {
                    val asset = t.assets[idx]
                    val size = asset.sizeBytes ?: break
                    val dur = t.durations[idx]
                    if (dur <= 0 || size <= 0) break
                    val startByte = (posMs.toDouble() / dur * size).toLong().coerceIn(0, size)
                    val bytes = cache.contiguousCached(asset, startByte)
                    val ms = (bytes.toDouble() / size * dur).toLong()
                    acc += ms
                    if (startByte + bytes < size) { all = false; break }
                    idx++; posMs = 0
                }
                acc to (all && t.assets.all { cache.isDownloaded(it) })
            }
            if (loaded?.bookId != l.bookId || exo !== p) return@launch
            cachedAheadMs = ahead
            fullyOffline = offline
            // Streaming needs a Wi-Fi lock so the radio doesn't doze mid-book with the screen off; a
            // downloaded book never touches the network, so it keeps the CPU awake and lets Wi-Fi sleep.
            val mode = if (fullyOffline) C.WAKE_MODE_LOCAL else C.WAKE_MODE_NETWORK
            if (mode != wakeMode) { wakeMode = mode; p.setWakeMode(mode) }
            val current = _state.value
            if (current != null && current.bookId == l.bookId && (current.cachedAheadMs != ahead || current.fullyOffline != offline)) {
                _state.value = current.copy(cachedAheadMs = ahead, fullyOffline = offline)
            }
            if (topUp && p.playWhenReady) maybeTopUp()
        }
    }

    private var wakeMode = C.WAKE_MODE_NETWORK

    private fun snapshot(bookId: Int, t: BookTimeline, global: Long, playing: Boolean, buffering: Boolean): NowPlaying {
        val m = t.manifest
        val ci = t.chapterIndexAt(global)
        val ch = t.chapters.getOrNull(ci)
        return NowPlaying(
            bookId = bookId,
            title = m.book.title,
            author = m.book.authors.joinToString(", "),
            narrator = m.book.narrators.joinToString(", "),
            hasCover = m.book.hasCover,
            chapters = t.chapters,
            chapterIndex = ci,
            chapterStartMs = ch?.startMs ?: 0,
            chapterEndMs = ch?.endMs ?: t.totalMs,
            positionMs = global,
            durationMs = t.totalMs,
            isPlaying = playing,
            isBuffering = buffering,
            speed = settings.current.speed,
        )
    }

    private companion object {
        const val KEY_LAST_BOOK = "last_book"
        const val FADE_MS = 10_000L
        const val RESUME_SEEK_TOLERANCE_MS = 1_000L
        const val PAUSED_SEEK_PUSH_DEBOUNCE_MS = 2_000L
    }
}
