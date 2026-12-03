package com.ohrbit.app

import android.os.Build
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
 * multi-file MP3 book "Signals in the Fog" from `make books`. Run with `make test-server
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
        c.signIn(Provider.BookOrbit, server, user, password)
        bookOrbit.caches.clearStreamCache()
    }

    @After
    fun signOut() {
        if (!isEmulator()) return
        bookOrbit.caches.clearStreamCache()
        c.sessions.clear(Provider.BookOrbit)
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

    private fun reachable(): Boolean = runCatching {
        OkHttpClient.Builder().callTimeout(3, TimeUnit.SECONDS).build()
            .newCall(Request.Builder().url("$server/api/v1/auth/setup-status").build()).execute().use { it.isSuccessful }
    }.getOrDefault(false)

    private fun isEmulator() =
        Build.HARDWARE in setOf("ranchu", "goldfish") || Build.PRODUCT.startsWith("sdk_") || Build.FINGERPRINT.contains("emulator")
}
