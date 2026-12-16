@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.ohrbit.app

import com.ohrbit.app.data.ServerActivity
import android.app.Application
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.disk.DiskCache
import coil3.disk.directory
import coil3.memory.MemoryCache
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.crossfade
import android.content.Context
import android.content.SharedPreferences
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.exoplayer.offline.DownloadService
import com.ohrbit.app.data.AudiobookshelfApi
import com.ohrbit.app.data.BackendApi
import com.ohrbit.app.data.BookOrbitApi
import com.ohrbit.app.data.GrimmoryApi
import com.ohrbit.app.data.IdMap
import com.ohrbit.app.data.Provider
import com.ohrbit.app.data.Session
import com.ohrbit.app.data.SignIn
import com.ohrbit.app.media.AbsDownloadService
import com.ohrbit.app.media.AppDownloadService
import com.ohrbit.app.media.GrimmoryDownloadService
import kotlinx.coroutines.flow.StateFlow
import okio.FileSystem
import okio.Path
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import com.ohrbit.app.data.HttpClients
import com.ohrbit.app.data.LibraryRepository
import com.ohrbit.app.data.ProgressRepository
import com.ohrbit.app.data.accountKey
import com.ohrbit.app.data.ReadAlongRepository
import com.ohrbit.app.data.ServerProbe
import com.ohrbit.app.data.SessionStore
import com.ohrbit.app.data.SettingsStore
import com.ohrbit.app.media.Connectivity
import com.ohrbit.app.media.DownloadTracker
import com.ohrbit.app.media.MediaCaches
import com.ohrbit.app.media.PlaybackCoordinator
import com.ohrbit.app.media.ReadAheadCacher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okio.Path.Companion.toOkioPath

/**
 * Where each provider's code lives. The only place that lists providers by name: adding one means
 * an entry in [Provider], a [BackendApi], a download service subclass and its manifest entry.
 */
object ProviderRegistry {
    fun createApi(p: Provider, http: HttpClients, sessions: SessionStore, root: File): BackendApi = when (p) {
        Provider.BookOrbit -> BookOrbitApi(http, sessions)
        Provider.Audiobookshelf -> AudiobookshelfApi(http, sessions, IdMap(File(root, "ids.json")))
        Provider.Grimmory -> GrimmoryApi(http, sessions)
    }

    fun downloadService(p: Provider): Class<out DownloadService> = when (p) {
        Provider.BookOrbit -> AppDownloadService::class.java
        Provider.Audiobookshelf -> AbsDownloadService::class.java
        Provider.Grimmory -> GrimmoryDownloadService::class.java
    }
}

/**
 * One provider's local world: its API, catalogue, progress, read-alongs, stream cache (with its
 * own size limit), downloads and cover cache, all in its own directories. Created on first use
 * and kept for the life of the process, so a provider's downloads keep running in the background
 * while another is shown.
 */
class ProviderSpace internal constructor(
    val provider: Provider,
    app: Application,
    http: HttpClients,
    sessions: SessionStore,
    database: StandaloneDatabaseProvider,
    settings: SettingsStore,
    connectivity: Connectivity,
    scope: CoroutineScope,
    conflictNotifications: ConflictNotifications,
) {
    /** Files root. The original provider keeps its top-level dirs, so updating loses nothing. */
    val filesRoot: File = if (provider.legacyStorage) app.filesDir else File(app.filesDir, "providers/${provider.id}")
    val cacheRoot: File = if (provider.legacyStorage) app.cacheDir else File(app.cacheDir, "providers/${provider.id}")

    val api: BackendApi = ProviderRegistry.createApi(provider, http, sessions, filesRoot)
    val library = LibraryRepository(File(filesRoot, "library"), api, scope)
    val progress = ProgressRepository(app, File(filesRoot, "progress"), api, library, scope) {
        sessions.sessionFor(provider)?.accountKey()
    }
    val readAlong = ReadAlongRepository(File(filesRoot, "readalong"), api, library, scope)

    init {
        scope.launch { progress.conflicts.collect { conflictNotifications.update(provider, it) } }
        // A book kept in two formats: the server can't move its read-along EPUB from the audio
        // position (it counts the audio twice), so the sentence being narrated is sent directly.
        progress.onVersionsPushed = { bookId, p, manifest ->
            val book = readAlong.open(bookId, manifest.totalDurationMs, manifest.chapters, preferCachedDetail = true)
            val at = book?.timeline?.narrationAt(p.globalMs, p.totalMs)
            if (book != null && at != null) api.saveNarrationPosition(book.fileId, at)
        }
    }
    val caches = MediaCaches(File(filesRoot, "media"), database, http.authed, settings.current.streamCacheMb * 1024L * 1024L)
    val downloads = DownloadTracker(
        app, caches, scope, settings.current.downloadOnWifiOnly,
        indexName = if (provider.legacyStorage) "" else provider.id,
        service = ProviderRegistry.downloadService(provider),
    )
    val readAhead = ReadAheadCacher(caches, settings, connectivity, scope)
    val playbackPrefs: SharedPreferences =
        app.getSharedPreferences(if (provider.legacyStorage) "playback" else "playback.${provider.id}", Context.MODE_PRIVATE)
    val coverCache: DiskCache = DiskCache.Builder().directory(File(cacheRoot, "covers").toOkioPath()).maxSizeBytes(150L * 1024 * 1024).build()
}

/**
 * Manual dependency graph; one instance per process, owned by [OhrbitApp]. Per-provider parts
 * ([library], [progress], [caches], ...) are the shown provider's ([activeProvider]); use
 * [spaceFor] to reach another one.
 */
class AppContainer(private val app: Application) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    val versionName: String = runCatching { app.packageManager.getPackageInfo(app.packageName, 0).versionName }.getOrNull() ?: "1.0"
    val sessions = SessionStore(app)
    val settings = SettingsStore(app)
    val serverActivity = ServerActivity()
    val http = HttpClients(sessions, serverActivity)
    val connectivity = Connectivity(app)
    private val database = StandaloneDatabaseProvider(app)

    private val conflictNotifications = ConflictNotifications(app)
    private val spaces = ConcurrentHashMap<Provider, ProviderSpace>()

    fun spaceFor(p: Provider): ProviderSpace = spaces[p] ?: synchronized(spaces) {
        spaces.getOrPut(p) { ProviderSpace(p, app, http, sessions, database, settings, connectivity, scope, conflictNotifications) }
    }

    fun apiFor(p: Provider): BackendApi = spaceFor(p).api

    /** The provider the app shows. Change it with [switchProvider]. */
    val activeProvider: StateFlow<Provider> get() = sessions.activeProvider
    private val active: ProviderSpace get() = spaceFor(activeProvider.value)

    /** A provider's saved sign-in, if any (signed in or needing to sign in again). */
    fun sessionFor(p: Provider): Session? = sessions.sessionFor(p)

    // The shown provider's parts. Getters, so they follow [switchProvider].
    val api: BackendApi get() = active.api
    val library: LibraryRepository get() = active.library
    val progress: ProgressRepository get() = active.progress
    val readAlong: ReadAlongRepository get() = active.readAlong
    val caches: MediaCaches get() = active.caches
    val downloads: DownloadTracker get() = active.downloads

    val probe = ServerProbe(::apiFor)
    val playback = PlaybackCoordinator(app, sessions, { active }, settings, connectivity, scope)

    val imageLoader: ImageLoader = ImageLoader.Builder(app)
        .components {
            add(OkHttpNetworkFetcherFactory(callFactory = { http.authed }))
            add(com.ohrbit.app.media.EmbeddedCoverFetcher.Factory(this@AppContainer))
            add(com.ohrbit.app.media.EmbeddedCoverFetcher.Keyer())
        }
        .memoryCache { MemoryCache.Builder().maxSizePercent(app, 0.15).build() }
        // Each provider's covers are cached in its own directory.
        .diskCache { SwitchingDiskCache { active.coverCache } }
        .crossfade(true)
        .build()

    /** Restarts every provider's unfinished downloads; see [DownloadTracker.resumeIfPending]. */
    fun resumePendingDownloads() = spaces.values.forEach { it.downloads.resumeIfPending() }

    val signInNotifications = SignInNotifications(app)

    /** Updates from GitHub releases, for release and dev builds. */
    val updates = com.ohrbit.app.update.AppUpdater(app, http.plain, scope)

    init {
        // A server that stops accepting the sign-in says so in a notification that leads to signing in again.
        sessions.onSignedOut = signInNotifications::show
        sessions.onSignedIn = { p ->
            signInNotifications.dismiss(p)
            // Positions and listening time saved while signed out can go now.
            com.ohrbit.app.data.ProgressRepository.scheduleSync(app)
        }
        http.backendFor = ::apiFor
        // Bring up every signed-in provider, so its unfinished downloads and progress pushes resume.
        Provider.entries.filter { sessions.sessionFor(it) != null }.forEach(::spaceFor)
        spaceFor(activeProvider.value)
        scope.launch {
            settings.settings.map { it.streamCacheMb }.distinctUntilChanged().drop(1).collect { mb ->
                launch(Dispatchers.IO) { spaces.values.forEach { it.caches.setStreamCacheLimit(mb * 1024L * 1024L) } }
            }
        }
        scope.launch {
            settings.settings.map { it.downloadOnWifiOnly }.distinctUntilChanged().drop(1).collect { wifi ->
                spaces.values.forEach { it.downloads.setWifiOnly(wifi) }
            }
        }
    }

    /**
     * Shows [p] instead of the current provider. Playback stops (its position is saved); downloads
     * of both keep going. The UI then shows [p]'s library, or its setup if [sessionFor] is null.
     */
    suspend fun switchProvider(p: Provider) {
        if (p == activeProvider.value) return
        playback.stopForSwitch()
        spaceFor(p)
        sessions.setActive(p)
    }

    /**
     * Signs in to [provider]'s server and, on success, saves the sign-in and makes [provider] the
     * shown one. A BookOrbit account still on its temporary password is returned unsaved.
     */
    suspend fun signIn(provider: Provider, baseUrl: String, username: String, password: String): SignIn {
        val result = apiFor(provider).signIn(baseUrl, username, password)
        if (result.isDefaultPassword) return result
        sessions.save(result.session)
        switchProvider(provider)
        // Listening sessions this account recorded before it was last signed out can go now.
        ProgressRepository.scheduleSync(app)
        return result
    }

    /** Signs out of the shown provider only, clearing its catalogue, progress and stream cache. Downloads stay. */
    suspend fun signOut() = withContext(Dispatchers.Main.immediate) {
        // The player only takes calls on the main thread; signing out can start anywhere.
        val space = active
        // Close the session being listened to and send what this account has waiting; whatever
        // can't go now stays on the device for the next time this account signs in.
        playback.finishListening()
        runCatching { space.progress.pushSessions() }
        playback.reset()
        space.api.logout()
        sessions.clear(space.provider)
        space.progress.clear()
        space.library.clear()
        space.readAlong.clear()
        withContext(Dispatchers.IO) { space.caches.clearStreamCache() } // deletes files: not on the main thread
    }
}

/** A Coil disk cache that forwards to whichever provider is shown. */
private class SwitchingDiskCache(private val current: () -> DiskCache) : DiskCache {
    override val size: Long get() = current().size
    override val maxSize: Long get() = current().maxSize
    override val directory: Path get() = current().directory
    override val fileSystem: FileSystem get() = current().fileSystem
    override fun openSnapshot(key: String): DiskCache.Snapshot? = current().openSnapshot(key)
    override fun openEditor(key: String): DiskCache.Editor? = current().openEditor(key)
    override fun remove(key: String): Boolean = current().remove(key)
    override fun clear() = current().clear()
    override fun shutdown() = current().shutdown()
}

class OhrbitApp : Application(), SingletonImageLoader.Factory {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        // Outside the app's private files, so adb can read it from a build that isn't debuggable.
        DiagLog.init { File(getExternalFilesDir(null) ?: filesDir, "logs") }
        container = AppContainer(this)
    }

    override fun newImageLoader(context: android.content.Context): ImageLoader = container.imageLoader
}
