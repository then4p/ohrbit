package com.example.audiobookorbit

import com.example.audiobookorbit.data.ServerActivity
import android.app.Application
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.disk.DiskCache
import coil3.disk.directory
import coil3.memory.MemoryCache
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.crossfade
import com.example.audiobookorbit.data.BookOrbitApi
import com.example.audiobookorbit.data.HttpClients
import com.example.audiobookorbit.data.LibraryRepository
import com.example.audiobookorbit.data.ProgressRepository
import com.example.audiobookorbit.data.ReadAlongRepository
import com.example.audiobookorbit.data.ServerProbe
import com.example.audiobookorbit.data.SessionStore
import com.example.audiobookorbit.data.SettingsStore
import com.example.audiobookorbit.media.Connectivity
import com.example.audiobookorbit.media.DownloadTracker
import com.example.audiobookorbit.media.MediaCaches
import com.example.audiobookorbit.media.PlaybackCoordinator
import com.example.audiobookorbit.media.ReadAheadCacher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import okio.Path.Companion.toOkioPath

/** Manual dependency graph; one instance per process, owned by [AudiobookOrbitApp]. */
class AppContainer(app: Application) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    val versionName: String = runCatching { app.packageManager.getPackageInfo(app.packageName, 0).versionName }.getOrNull() ?: "1.0"
    val sessions = SessionStore(app)
    val settings = SettingsStore(app)
    val serverActivity = ServerActivity()
    val http = HttpClients(sessions, serverActivity)
    val api = BookOrbitApi(http, sessions)
    val probe = ServerProbe(api)
    val connectivity = Connectivity(app)
    val library = LibraryRepository(app, api, scope)
    val progress = ProgressRepository(app, api, library, scope)
    val readAlong = ReadAlongRepository(app, api, library, scope)
    val caches = MediaCaches(app, http.authed, settings.current.streamCacheMb * 1024L * 1024L)
    val downloads = DownloadTracker(app, caches, scope, settings.current.downloadOnWifiOnly)
    private val readAhead = ReadAheadCacher(caches, settings, connectivity, scope)
    val playback = PlaybackCoordinator(app, sessions, api, library, progress, caches, readAhead, settings, connectivity, scope)

    val imageLoader: ImageLoader = ImageLoader.Builder(app)
        .components { add(OkHttpNetworkFetcherFactory(callFactory = { http.authed })) }
        .memoryCache { MemoryCache.Builder().maxSizePercent(app, 0.15).build() }
        .diskCache { DiskCache.Builder().directory(app.cacheDir.resolve("covers").toOkioPath()).maxSizeBytes(150L * 1024 * 1024).build() }
        .crossfade(true)
        .build()

    init {
        scope.launch {
            settings.settings.map { it.streamCacheMb }.distinctUntilChanged().drop(1)
                .collect { mb -> launch(Dispatchers.IO) { caches.setStreamCacheLimit(mb * 1024L * 1024L) } }
        }
        scope.launch {
            settings.settings.map { it.downloadOnWifiOnly }.distinctUntilChanged().drop(1).collect(downloads::setWifiOnly)
        }
    }

    suspend fun signOut() {
        playback.reset()
        api.logout()
        sessions.clear()
        progress.clear()
        library.clear()
        readAlong.clear()
        caches.clearStreamCache()
    }
}

class AudiobookOrbitApp : Application(), SingletonImageLoader.Factory {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
    }

    override fun newImageLoader(context: android.content.Context): ImageLoader = container.imageLoader
}
