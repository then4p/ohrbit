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
import java.time.Instant
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * The Grimmory backend against the local test server from `make grimmory-up`. Emulator only (see
 * [ResetProgressServerTest] for why).
 *
 * Instrumentation arguments (optional): `ohrbitGrimmoryServer` (default http://localhost:6060,
 * tunnelled with `adb reverse tcp:6060 tcp:6060`), `ohrbitUser`, `ohrbitPassword`.
 */
@RunWith(AndroidJUnit4::class)
class GrimmoryServerTest {
    private val args = InstrumentationRegistry.getArguments()
    private val server = args.getString("ohrbitGrimmoryServer") ?: "http://localhost:6060"
    private val user = args.getString("ohrbitUser") ?: "admin"
    private val password = args.getString("ohrbitPassword") ?: "Orbit-Test-2026"

    private val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as OhrbitApp
    private val c get() = app.container
    private val grim = Provider.Grimmory
    private var before = Provider.DEFAULT

    @Before
    fun setUp() = runBlocking {
        assumeTrue("Server tests only run on an emulator", isEmulator())
        assumeTrue("No Grimmory test server at $server (run `make grimmory-up`)", reachable())
        before = c.activeProvider.value
    }

    @After
    fun tearDown() = runBlocking {
        if (!isEmulator()) return@runBlocking
        if (c.activeProvider.value == grim) c.signOut()
        c.switchProvider(before)
    }

    @Test
    fun probeKnowsWhichServerItIs() = runBlocking {
        val found = c.probe.probe(server, grim)
        assertTrue("$found", found is ProbeResult.Found)
        assertEquals(grim, (found as ProbeResult.Found).provider)
        assertTrue("version ${found.version}", found.version?.firstOrNull()?.isDigit() == true)
        for (other in listOf(Provider.BookOrbit, Provider.Audiobookshelf)) {
            val wrong = c.probe.probe(server, other)
            assertTrue("$other: $wrong", wrong is ProbeResult.Problem)
            assertEquals("$other: $wrong", grim, (wrong as ProbeResult.Problem).otherProvider)
        }
    }

    @Test
    fun wrongPasswordIsRefused() = runBlocking {
        val e = runCatching { c.apiFor(grim).signIn(server, user, "not-the-password") }.exceptionOrNull()
        assertTrue("$e", e is com.ohrbit.app.data.ApiException && e.code == 401)
    }

    /** The chaptered Opus book (CHAPTER tags, AVIF cover) and the book kept as both an M4B and an Opus file. */
    @Test
    fun opusChaptersCoverAndTwoVersionsOfOneBook() = runBlocking {
        c.signIn(grim, server, user, password)
        val books = c.api.queryBooks(BookQuery(sort = listOf(SortSpec("title", "asc")), pagination = Pagination(0, 50))).items
        val uhr = c.api.manifest(books.first { it.title == "Die Uhr im Wohnzimmer" }.id)
        assertEquals(listOf("Emmy Noether"), uhr.book.authors)
        assertEquals(12, uhr.chapters.size)
        assertEquals("sorted by start, not tag order", uhr.chapters.sortedBy { it.startMs }, uhr.chapters)
        assertEquals("Kapitel 3: Über den Dächern", uhr.chapters[4].title)
        assertEquals(3_599_999L, uhr.chapters[9].startMs)
        val cover = com.ohrbit.app.media.EmbeddedCover.load(c.spaceFor(grim), c.sessions, uhr.book.id, "test")
        assertEquals("image/avif", cover?.mime)
        assertTrue("decodes", android.graphics.BitmapFactory.decodeByteArray(cover!!.bytes, 0, cover.bytes.size)?.width == 1200)

        val two = c.api.manifest(books.first { it.title == "Zwei Fassungen" }.id)
        assertEquals("only the smaller Opus file", listOf("opus"), two.assets.map { it.format })
        assertTrue("20 minutes, not 40: ${two.totalDurationMs}", two.totalDurationMs in 1_195_000L..1_205_000L)
    }

    @Test
    fun signInBrowseAndSyncProgress() = runBlocking {
        val bookOrbitSession = c.sessionFor(Provider.BookOrbit)
        c.signIn(grim, server, user, password)
        assertEquals(grim, c.activeProvider.value)
        assertTrue("access + refresh token", c.sessionFor(grim)!!.refreshToken.isNotBlank())
        assertEquals("BookOrbit's sign-in is untouched", bookOrbitSession, c.sessionFor(Provider.BookOrbit))
        assertTrue(c.spaceFor(grim).filesRoot.path.endsWith("providers/grimmory"))

        val page = c.api.queryBooks(BookQuery(sort = listOf(SortSpec("title", "asc")), pagination = Pagination(0, 50)))
        val titles = page.items.map { it.title }
        assertEquals("only audiobooks, not the EPUBs next to them: $titles", 9, page.total)
        assertEquals(titles.sortedBy { it?.lowercase() }, titles)

        // Covers: uploaded for The Orbit of Echoes by the test server's bootstrap, none for Signals in the Fog.
        val withCover = page.items.first { it.title == "The Orbit of Echoes" }
        assertTrue(withCover.hasCover)
        for (thumb in listOf(true, false)) {
            val cover = c.api.coverUrl(withCover.id, withCover.coverVersion, thumbnail = thumb)!!
            c.http.authed.newCall(Request.Builder().url(cover).build()).execute().use {
                assertTrue("cover HTTP ${it.code}", it.isSuccessful)
                assertTrue("${it.header("Content-Type")}", it.header("Content-Type").orEmpty().startsWith("image/"))
            }
        }
        val book = page.items.first { it.title == "Signals in the Fog" }
        assertFalse(book.hasCover)
        assertEquals("Signals in the Fog", c.api.bookDetail(book.id).title)

        // A single file with chapters.
        val single = c.api.manifest(withCover.id)
        assertEquals(1, single.assets.size)
        assertEquals(3, single.chapters.size)

        // A folder of files: one asset per file, each reachable with the app's auth.
        val manifest = c.api.manifest(book.id)
        assertEquals(3, manifest.assets.size)
        val base = c.sessionFor(grim)!!.baseUrl
        for ((id, a) in manifest.assets.map { book.id to it } + single.assets.map { withCover.id to it }) {
            c.http.authed.newCall(Request.Builder().url(c.api.assetUrl(base, id, a.assetId)).header("Range", "bytes=0-1023").build()).execute().use {
                assertEquals("audio ${a.assetId}", 206, it.code)
                assertEquals(1024, it.body.bytes().size)
            }
        }

        c.api.resetReadingState(book.id)
        assertNull(c.api.playbackState(book.id))
        val saved = c.api.putPlaybackState(
            book.id,
            PutPlaybackState(manifest.assets[1].assetId, 20_000, Instant.now().toString(), UUID.randomUUID().toString(), 0, manifest.revision),
        )
        assertEquals(manifest.assets[1].assetId, saved.assetId)
        val back = c.api.playbackState(book.id)!!
        assertEquals(manifest.assets[1].assetId, back.assetId)
        assertEquals(20_000L, back.positionMs)
        assertEquals(BookTimeline(manifest).toGlobal(1, 20_000) * 100.0 / BookTimeline(manifest).totalMs, back.percentage, 0.5)
        val listed = c.api.queryBooks(BookQuery(filter = com.ohrbit.app.data.Rule("readProgress", "isInProgress"), sort = listOf(SortSpec("lastReadAt", "desc")), pagination = Pagination(0, 50)))
        assertEquals("most recently played first", book.id, listed.items.first().id)

        // Progress in a single-file book is a position in the book.
        c.api.resetReadingState(withCover.id)
        c.api.putPlaybackState(
            withCover.id,
            PutPlaybackState(single.assets[0].assetId, 300_000, Instant.now().toString(), UUID.randomUUID().toString(), 0, single.revision),
        )
        assertEquals(300_000L, c.api.playbackState(withCover.id)!!.positionMs)
        c.api.resetReadingState(withCover.id)

        c.api.setReadStatus(book.id, "read")
        assertTrue(c.api.queryBooks(BookQuery(sort = listOf(SortSpec("title", "asc")), pagination = Pagination(0, 50))).items.first { it.id == book.id }.isFinished)
        c.api.setReadStatus(book.id, "unread")
        assertFalse(c.api.queryBooks(BookQuery(sort = listOf(SortSpec("title", "asc")), pagination = Pagination(0, 50))).items.first { it.id == book.id }.isFinished)
        c.api.resetReadingState(book.id)
        assertNull(c.api.playbackState(book.id))

    }

    @Test
    fun tokenRefresh() = runBlocking {
        c.signIn(grim, server, user, password)
        val s = c.sessionFor(grim)!!
        // Grimmory's refresh tokens only work two minutes after they are issued. Until then a
        // refresh is a temporary failure, not an expired session that would sign the user out.
        val early = runCatching { c.api.refreshTokensBlocking(s) }.exceptionOrNull()
        assertTrue("$early", early is java.io.IOException && early !is com.ohrbit.app.data.ApiException)
        val nbf = com.ohrbit.app.data.GrimmoryMapping.notBefore(s.refreshToken)!!
        Thread.sleep((nbf * 1000 - System.currentTimeMillis()).coerceAtLeast(0) + 2_000)
        val (access, refresh) = c.api.refreshTokensBlocking(s)
        assertTrue(access.isNotBlank() && !refresh.isNullOrBlank())
        // The new access token is accepted.
        c.http.authed.newCall(Request.Builder().url("$server/api/v1/books").header("Authorization", "Bearer $access").build()).execute().use {
            assertTrue("HTTP ${it.code}", it.isSuccessful)
        }
    }

    private fun reachable(): Boolean = runCatching {
        OkHttpClient.Builder().callTimeout(3, TimeUnit.SECONDS).build()
            .newCall(Request.Builder().url("$server/api/v1/healthcheck").build()).execute().use { it.isSuccessful }
    }.getOrDefault(false)

    private fun isEmulator() =
        Build.HARDWARE in setOf("ranchu", "goldfish") || Build.PRODUCT.startsWith("sdk_") || Build.FINGERPRINT.contains("emulator")
}
