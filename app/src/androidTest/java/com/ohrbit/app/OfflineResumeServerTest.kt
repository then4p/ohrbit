package com.ohrbit.app

import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import java.io.IOException
import java.util.concurrent.CompletableFuture
import androidx.core.net.toUri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.ohrbit.app.data.BookTimeline
import com.ohrbit.app.data.Provider
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.TimeUnit

/**
 * Resuming a book partway into a file must leave the file's start cached too, or the player can't
 * start it once the server is gone (it can't read the MP3 header and buffers forever). Uses the
 * multi-file MP3 book "Signals in the Fog" and the Opus book "The Opus Archive" from `make books`. Run with `make test-server
 * SERVER_TESTS=com.ohrbit.app.OfflineResumeServerTest`.
 */
@RunWith(AndroidJUnit4::class)
class OfflineResumeServerTest {
    private val args = InstrumentationRegistry.getArguments()
    private val server = args.getString("ohrbitServer") ?: "http://localhost:3000"
    private val user = args.getString("ohrbitUser") ?: "admin"
    private val password = args.getString("ohrbitPassword") ?: "Orbit-Test-2026"

    private val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as OhrbitApp
    private val c get() = app.container
    private val bookOrbit get() = c.spaceFor(Provider.BookOrbit)

    @Before
    fun signIn() = runBlocking {
        assumeTrue("Server tests only run on an emulator", isEmulator())
        assumeTrue("No BookOrbit test server at $server (run `make server-up`)", reachable())
        c.switchProvider(Provider.BookOrbit)
        // The server allows 5 logins a minute, so reuse the session from an earlier test.
        if (c.sessions.sessionFor(Provider.BookOrbit)?.baseUrl?.trimEnd('/') != server.trimEnd('/')) {
            c.signIn(Provider.BookOrbit, server, user, password)
        }
        bookOrbit.caches.clearStreamCache()
    }

    @After
    fun clearCache() {
        if (!isEmulator()) return
        bookOrbit.caches.clearStreamCache()
    }

    @Test
    fun resumingMidFileKeepsTheFileHeaderForOfflinePlayback() = runBlocking {
        val book = c.library.home().recentlyAdded.first { it.title == "Signals in the Fog" }
        val timeline = BookTimeline(c.api.manifest(book.id))
        val baseUrl = c.sessions.sessionFor(Provider.BookOrbit)!!.baseUrl
        val first = timeline.assets.first()
        val resumeAtMs = 100_000L

        bookOrbit.readAhead.start(timeline, 0, resumeAtMs) { i -> c.api.assetUrl(baseUrl, book.id, timeline.assets[i].assetId).toUri() }
        withTimeout(60_000) {
            delay(200)
            while (bookOrbit.readAhead.active.value) delay(200)
        }

        val caches = bookOrbit.caches
        val headBytes = 512L * 1024
        assertTrue("the file's start is on the phone", caches.contiguousCached(first, 0) >= headBytes)
        val size = first.sizeBytes!!
        val playhead = (resumeAtMs.toDouble() / timeline.durations[0] * size).toLong()
        assertEquals("the rest of the file is on the phone", size - playhead, caches.contiguousCached(first, playhead))
    }

    /**
     * An Ogg file is only seekable when the player knows its length and can read its last page.
     * Read-ahead caches byte ranges, so without both, an offline resume reads the file from its
     * start, through bytes that were never cached, and buffers forever.
     */
    @Test
    fun anOpusBookResumesMidFileOffline() = runBlocking {
        val book = c.library.home().recentlyAdded.first { it.title == "The Opus Archive" }
        val timeline = BookTimeline(c.api.manifest(book.id))
        val baseUrl = c.sessions.sessionFor(Provider.BookOrbit)!!.baseUrl
        val asset = timeline.assets.first()
        val resumeAtMs = 600_000L

        bookOrbit.readAhead.start(timeline, 0, resumeAtMs) { i -> c.api.assetUrl(baseUrl, book.id, timeline.assets[i].assetId).toUri() }
        withTimeout(60_000) {
            delay(200)
            while (bookOrbit.readAhead.active.value) delay(200)
        }
        // Here read-ahead reaches the end of the file, and reading up to the end records its length.
        // In the app it often stops sooner (going offline 15 s after resuming), so forget the length.
        val cache = bookOrbit.caches.streamCache
        cache.applyContentMetadataMutations(asset.cacheKey,
            androidx.media3.datasource.cache.ContentMetadataMutations().remove(androidx.media3.datasource.cache.ContentMetadata.KEY_CONTENT_LENGTH))
        bookOrbit.caches.rememberLengths(timeline.assets)
        assertTrue("the whole file wasn't cached, so the test means something",
            bookOrbit.caches.contiguousCached(asset, 0) < asset.sizeBytes!!)

        // The server is gone: every read that misses the cache fails.
        val missed = java.util.concurrent.CopyOnWriteArrayList<String>()
        val offline = DataSource.Factory {
            object : DataSource by androidx.media3.datasource.DefaultHttpDataSource.Factory().createDataSource() {
                override fun open(dataSpec: androidx.media3.datasource.DataSpec): Long {
                    missed += "${dataSpec.position}+${dataSpec.length}"
                    throw IOException("offline")
                }
            }
        }
        val source = CacheDataSource.Factory()
            .setCache(bookOrbit.caches.streamCache)
            .setUpstreamDataSourceFactory(offline)
            .setCacheWriteDataSinkFactory(null)
        val thread = HandlerThread("player").apply { start() }
        val outcome = CompletableFuture<String>()
        lateinit var player: ExoPlayer
        Handler(thread.looper).post {
            player = ExoPlayer.Builder(app).setLooper(thread.looper)
                .setMediaSourceFactory(DefaultMediaSourceFactory(source)).build()
            player.addListener(object : Player.Listener {
                override fun onPlaybackStateChanged(state: Int) {
                    // An unseekable file is "ready" too, but at 0:00 instead of where the listener left off.
                    if (state == Player.STATE_READY) {
                        outcome.complete(if (player.isCurrentMediaItemSeekable && player.currentPosition >= resumeAtMs - 1_000) "ready" else "ready at ${player.currentPosition} ms, seekable ${player.isCurrentMediaItemSeekable}")
                    }
                }
                override fun onPlayerError(error: PlaybackException) { outcome.complete("error: ${error.errorCodeName}") }
            })
            val item = MediaItem.Builder()
                .setUri(c.api.assetUrl(baseUrl, book.id, asset.assetId).toUri())
                .setCustomCacheKey(asset.cacheKey)
                .build()
            player.setMediaItem(item, resumeAtMs)
            player.prepare()
        }
        val result = runCatching { outcome.get(20, TimeUnit.SECONDS) }.getOrDefault("still buffering")
        Handler(thread.looper).post { player.release(); thread.quitSafely() }
        val spans = cache.getCachedSpans(asset.cacheKey).filter { it.isCached }.sortedBy { it.position }
            .fold(mutableListOf<LongArray>()) { acc, sp ->
                val last = acc.lastOrNull()
                if (last != null && last[1] == sp.position) last[1] += sp.length else acc += longArrayOf(sp.position, sp.position + sp.length)
                acc
            }.joinToString { "${it[0]}-${it[1]}" }
        val length = androidx.media3.datasource.cache.ContentMetadata.getContentLength(cache.getContentMetadata(asset.cacheKey))
        assertEquals("the player is ready at ${resumeAtMs / 60_000} min with no server " +
            "(size ${asset.sizeBytes}, recorded length $length, cached $spans, missed $missed)", "ready", result)
    }

    private fun reachable(): Boolean = runCatching {
        OkHttpClient.Builder().callTimeout(3, TimeUnit.SECONDS).build()
            .newCall(Request.Builder().url("$server/api/v1/auth/setup-status").build()).execute().use { it.isSuccessful }
    }.getOrDefault(false)

    private fun isEmulator() =
        Build.HARDWARE in setOf("ranchu", "goldfish") || Build.PRODUCT.startsWith("sdk_") || Build.FINGERPRINT.contains("emulator")
}
