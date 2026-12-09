package com.ohrbit.app

import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.ohrbit.app.data.BookQuery
import com.ohrbit.app.data.BookTimeline
import com.ohrbit.app.data.Pagination
import com.ohrbit.app.data.ProbeResult
import com.ohrbit.app.data.Provider
import com.ohrbit.app.data.PutPlaybackState
import com.ohrbit.app.data.SortSpec
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.time.Instant
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * The Audiobookshelf backend against the local test server from `make abs-up`, plus provider
 * switching and separation. Emulator only (see [ResetProgressServerTest] for why).
 *
 * Instrumentation arguments (optional): `ohrbitAbsServer` (default http://localhost:13378, tunnelled
 * with `adb reverse tcp:13378 tcp:13378`), `ohrbitUser`, `ohrbitPassword`.
 */
@RunWith(AndroidJUnit4::class)
class AudiobookshelfServerTest {
    private val args = InstrumentationRegistry.getArguments()
    private val server = args.getString("ohrbitAbsServer") ?: "http://localhost:13378"
    private val user = args.getString("ohrbitUser") ?: "admin"
    private val password = args.getString("ohrbitPassword") ?: "Orbit-Test-2026"

    private val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as OhrbitApp
    private val c get() = app.container
    private val abs = Provider.Audiobookshelf
    private var before = Provider.DEFAULT

    @Before
    fun setUp() = runBlocking {
        assumeTrue("Server tests only run on an emulator", isEmulator())
        assumeTrue("No Audiobookshelf test server at $server (run `make abs-up`)", reachable())
        before = c.activeProvider.value
    }

    @After
    fun tearDown() = runBlocking {
        if (!isEmulator()) return@runBlocking
        if (c.activeProvider.value == abs) c.signOut()
        c.switchProvider(before)
    }

    @Test
    fun probeKnowsWhichServerItIs() = runBlocking {
        val found = c.probe.probe(server, abs)
        assertTrue(found is ProbeResult.Found)
        assertEquals(abs, (found as ProbeResult.Found).provider)
        val wrong = c.probe.probe(server, Provider.BookOrbit)
        assertTrue("$wrong", wrong is ProbeResult.Problem)
        assertEquals("$wrong", abs, (wrong as ProbeResult.Problem).otherProvider)
    }

    /** The chaptered Opus book (CHAPTER tags, AVIF cover) and the book kept as both an M4B and an Opus file. */
    @Test
    fun opusChaptersCoverAndTwoVersionsOfOneBook() = runBlocking {
        c.signIn(abs, server, user, password)
        val books = c.api.queryBooks(BookQuery(sort = listOf(SortSpec("title", "asc")), pagination = Pagination(0, 50))).items
        val uhr = c.api.manifest(books.first { it.title == "Die Uhr im Wohnzimmer" }.id)
        assertEquals(listOf("Emmy Noether"), uhr.book.authors)
        assertEquals(12, uhr.chapters.size)
        assertEquals("sorted by start, not tag order", uhr.chapters.sortedBy { it.startMs }, uhr.chapters)
        assertEquals("Kapitel 3: Über den Dächern", uhr.chapters[4].title)
        assertEquals(3_599_999L, uhr.chapters[9].startMs)
        val cover = com.ohrbit.app.media.EmbeddedCover.load(c.spaceFor(abs), c.sessions, uhr.book.id, "test")
        assertEquals("image/avif", cover?.mime)
        assertTrue("decodes", android.graphics.BitmapFactory.decodeByteArray(cover!!.bytes, 0, cover.bytes.size)?.width == 1200)

        val two = c.api.manifest(books.first { it.title == "Zwei Fassungen" }.id)
        assertEquals("only the smaller Opus file", listOf("opus"), two.assets.map { it.format })
        assertTrue("20 minutes, not 40: ${two.totalDurationMs}", two.totalDurationMs in 1_195_000L..1_205_000L)
    }

    @Test
    fun signInBrowseAndSyncProgress() = runBlocking {
        val bookOrbitSession = c.sessionFor(Provider.BookOrbit)
        c.signIn(abs, server, user, password)
        assertEquals(abs, c.activeProvider.value)
        assertNotNull(c.sessionFor(abs))
        assertTrue("access + refresh token style", c.sessionFor(abs)!!.refreshToken.isNotBlank())
        assertEquals("BookOrbit's sign-in is untouched", bookOrbitSession, c.sessionFor(Provider.BookOrbit))

        // Per-provider storage.
        assertTrue(c.spaceFor(abs).filesRoot.path.endsWith("providers/audiobookshelf"))
        assertTrue(c.spaceFor(abs).caches.downloadCache !== c.spaceFor(Provider.BookOrbit).caches.downloadCache)

        val page = c.api.queryBooks(BookQuery(sort = listOf(SortSpec("title", "asc")), pagination = Pagination(0, 50)))
        assertTrue("catalogue: ${page.total} ${page.items.map { it.title }}", page.total >= 3)
        val book = page.items.first { it.title == "Signals in the Fog" }
        assertFalse(book.hasCover) // the test book has no cover; The Orbit of Echoes has one
        val withCover = page.items.first { it.title == "The Orbit of Echoes" }
        assertTrue(withCover.hasCover)
        val cover = c.api.coverUrl(withCover.id, withCover.coverVersion, thumbnail = true)!!
        c.http.authed.newCall(Request.Builder().url(cover).build()).execute().use { assertTrue("cover HTTP ${it.code}", it.isSuccessful) }
        assertTrue(c.api.bookDetail(book.id).title == "Signals in the Fog")

        val manifest = c.api.manifest(book.id)
        assertEquals(3, manifest.assets.size)
        // The audio is reachable with the app's auth.
        val url = c.api.assetUrl(c.sessionFor(abs)!!.baseUrl, book.id, manifest.assets[0].assetId)
        c.http.authed.newCall(Request.Builder().url(url).header("Range", "bytes=0-1023").build()).execute().use {
            assertTrue("audio HTTP ${it.code}", it.isSuccessful)
        }

        c.api.resetReadingState(book.id)
        assertNull(c.api.playbackState(book.id))
        val timeline = BookTimeline(manifest)
        val saved = c.api.putPlaybackState(
            book.id,
            PutPlaybackState(manifest.assets[1].assetId, 20_000, Instant.now().toString(), UUID.randomUUID().toString(), 0, manifest.revision),
        )
        assertEquals(manifest.assets[1].assetId, saved.assetId)
        val back = c.api.playbackState(book.id)!!
        assertEquals(manifest.assets[1].assetId, back.assetId)
        assertEquals(20_000L, back.positionMs)
        assertEquals(timeline.toGlobal(1, 20_000), 200_000L)

        c.api.setReadStatus(book.id, "read")
        assertTrue(c.api.queryBooks(BookQuery(sort = listOf(SortSpec("title", "asc")), pagination = Pagination(0, 50))).items.first { it.id == book.id }.isFinished)
        c.api.setReadStatus(book.id, "unread")
        c.api.resetReadingState(book.id)
        assertNull(c.api.playbackState(book.id))

        // Ids survive a restart of the mapping.
        val ids = File(c.spaceFor(abs).filesRoot, "ids.json")
        assertTrue(ids.exists())

        // Switching back shows BookOrbit again; ABS stays signed in.
        c.switchProvider(Provider.BookOrbit)
        assertEquals(Provider.BookOrbit, c.activeProvider.value)
        assertNotNull(c.sessionFor(abs))
        assertFalse(c.api === c.apiFor(abs))
        c.switchProvider(abs)
    }

    private fun reachable(): Boolean = runCatching {
        OkHttpClient.Builder().callTimeout(3, TimeUnit.SECONDS).build()
            .newCall(Request.Builder().url("$server/status").build()).execute().use { it.isSuccessful }
    }.getOrDefault(false)

    private fun isEmulator() =
        Build.HARDWARE in setOf("ranchu", "goldfish") || Build.PRODUCT.startsWith("sdk_") || Build.FINGERPRINT.contains("emulator")
}
