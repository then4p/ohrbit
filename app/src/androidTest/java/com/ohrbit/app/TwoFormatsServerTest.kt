package com.ohrbit.app

import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.ohrbit.app.data.BookQuery
import com.ohrbit.app.data.BookTimeline
import com.ohrbit.app.data.Pagination
import com.ohrbit.app.data.Provider
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.TimeUnit

/**
 * A book kept on BookOrbit as an M4B, an Opus of the same audio and a read-along EPUB ("Drei
 * Fassungen" from the test books, 3 minutes). BookOrbit counts the audio twice, so on its own it
 * shows half the real percentage and can't move the EPUB along; Ohrbit keeps all versions in step.
 * Against the local test BookOrbit; run with `make test-server`.
 */
@RunWith(AndroidJUnit4::class)
class TwoFormatsServerTest {
    private val args = InstrumentationRegistry.getArguments()
    private val server = args.getString("ohrbitServer") ?: "http://localhost:3000"
    private val user = args.getString("ohrbitUser") ?: "admin"
    private val password = args.getString("ohrbitPassword") ?: "Orbit-Test-2026"

    private val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as OhrbitApp
    private val c get() = app.container

    @Before
    fun signIn() = runBlocking {
        assumeTrue("Server tests only run on an emulator", isEmulator())
        assumeTrue("No BookOrbit test server at $server (run `make server-up`)", reachable())
        c.switchProvider(Provider.BookOrbit)
        if (c.sessions.sessionFor(Provider.BookOrbit)?.baseUrl?.trimEnd('/') != server.trimEnd('/')) {
            c.signIn(Provider.BookOrbit, server, user, password)
        }
    }

    @Test
    fun progressReachesEveryVersionOfTheBook() = runBlocking {
        val id = c.api.queryBooks(BookQuery(sort = emptyList(), pagination = Pagination(0, 50)))
            .items.firstOrNull { it.title == "Drei Fassungen" }?.id ?: error("Test book 'Drei Fassungen' isn't on $server (run `make scan`)")
        c.api.resetReadingState(id)

        val manifest = c.library.manifest(id)!!
        assertTrue("one of the two audio files is dropped", manifest.alternativesDropped)
        assertEquals(listOf("opus"), manifest.assets.map { it.format })
        assertEquals(180_000L, manifest.totalDurationMs)
        val timeline = BookTimeline(manifest)
        val epub = c.api.bookDetail(id).files.first { it.format == "epub" }.id

        // Halfway: 1:30, the fourth sentence of chapter two.
        c.progress.record(id, timeline, 0, 90_000)
        assertTrue(c.progress.push(id))
        assertEquals("BookOrbit's percentage is the real one, not half of it", 50.0, c.api.playbackState(id)!!.percentage, 1.0)
        val half = fileProgress(id, epub)
        assertEquals("OEBPS/c1.xhtml#s1-3", half.first)
        assertEquals(50.0, half.second, 1.0)

        // Further on, the next save goes through too (the correction doesn't leave a stale revision behind).
        c.progress.record(id, timeline, 0, 170_000)
        assertTrue(c.progress.push(id))
        assertEquals(94.4, c.api.playbackState(id)!!.percentage, 1.0)
        assertEquals("OEBPS/c2.xhtml#s2-5", fileProgress(id, epub).first)
        assertTrue("nothing left to send", c.progress.positions.value[id]?.dirty == false)

        c.api.resetReadingState(id)
    }

    /** The EPUB's narration marker and percentage, as BookOrbit stores them. */
    private fun fileProgress(bookId: Int, fileId: Int): Pair<String?, Double> {
        val s = c.sessions.sessionFor(Provider.BookOrbit)!!
        val body = c.http.authed.newCall(Request.Builder().url("${s.baseUrl}/api/v1/books/$bookId/progress").build()).execute().use { it.body.string() }
        val row = Json.parseToJsonElement(body).jsonArray.map { it.jsonObject }.first { it["fileId"]!!.jsonPrimitive.int == fileId }
        return row["mediaOverlayFragment"]?.jsonPrimitive?.contentOrNull to row["percentage"]!!.jsonPrimitive.double
    }

    private fun reachable(): Boolean = runCatching {
        OkHttpClient.Builder().callTimeout(3, TimeUnit.SECONDS).build()
            .newCall(Request.Builder().url("$server/api/v1/auth/setup-status").build()).execute().use { it.isSuccessful }
    }.getOrDefault(false)

    private fun isEmulator() =
        Build.HARDWARE in setOf("ranchu", "goldfish") || Build.PRODUCT.startsWith("sdk_") || Build.FINGERPRINT.contains("emulator")
}
