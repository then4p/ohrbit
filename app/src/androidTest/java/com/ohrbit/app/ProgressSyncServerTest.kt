package com.ohrbit.app

import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.ohrbit.app.data.ApiException
import com.ohrbit.app.data.BackendApi
import com.ohrbit.app.data.BookQuery
import com.ohrbit.app.data.BookTimeline
import com.ohrbit.app.data.Pagination
import com.ohrbit.app.data.ProgressRepository
import com.ohrbit.app.data.Provider
import com.ohrbit.app.data.PutPlaybackState
import com.ohrbit.app.data.SortSpec
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Cross-device progress sync against the three local test servers (`make server-up`, `abs-up`,
 * `grimmory-up`): the cases that made a listener hear the same part of a book twice. Each test
 * runs on every server that is up and skips the others. Emulator only.
 *
 *   make test-server SERVER_TESTS=com.ohrbit.app.ProgressSyncServerTest
 */
@RunWith(AndroidJUnit4::class)
class ProgressSyncServerTest {
    private val args = InstrumentationRegistry.getArguments()
    private val user = args.getString("ohrbitUser") ?: "admin"
    private val password = args.getString("ohrbitPassword") ?: "Orbit-Test-2026"
    private val servers = mapOf(
        Provider.BookOrbit to (args.getString("ohrbitServer") ?: "http://localhost:3000") + "|/api/v1/auth/login-options",
        Provider.Audiobookshelf to (args.getString("ohrbitAbsServer") ?: "http://localhost:13378") + "|/status",
        Provider.Grimmory to (args.getString("ohrbitGrimmoryServer") ?: "http://localhost:6060") + "|/",
    )

    private val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as OhrbitApp
    private val c get() = app.container
    private var before = Provider.DEFAULT
    private val touched = mutableListOf<Pair<Provider, Int>>()

    @Before
    fun setUp() {
        assumeTrue("Server tests only run on an emulator", isEmulator())
        before = c.activeProvider.value
    }

    @After
    fun tearDown() = runBlocking {
        if (!isEmulator()) return@runBlocking
        for ((p, id) in touched) {
            c.spaceFor(p).progress.forget(id)
            runCatching { c.apiFor(p).resetReadingState(id) }
        }
        c.switchProvider(before)
    }

    private class Book(val provider: Provider, val id: Int, val api: BackendApi, val progress: ProgressRepository, val timeline: BookTimeline)

    /** Signs in to every reachable server and runs [block] with a book there whose progress starts empty. */
    private fun onEveryServer(block: suspend (Book) -> Unit) = runBlocking {
        var ran = 0
        val failures = mutableListOf<String>()
        for ((p, spec) in servers) {
            val (url, probe) = spec.split('|')
            if (!reachable(url + probe)) continue
            if (c.sessionFor(p)?.baseUrl?.trimEnd('/') != url.trimEnd('/') || c.sessions.needsReauthFor(p)) c.signIn(p, url, user, password)
            else c.switchProvider(p)
            val api = c.apiFor(p)
            val card = api.queryBooks(BookQuery(sort = listOf(SortSpec("title", "asc")), pagination = Pagination(0, 50))).items
                .first { it.title == "Signals in the Fog" }
            val timeline = BookTimeline(c.spaceFor(p).library.manifest(card.id)!!)
            assertTrue("book long enough: ${timeline.totalMs}", timeline.totalMs > 300_000)
            val progress = c.spaceFor(p).progress
            progress.forget(card.id)
            api.resetReadingState(card.id)
            touched += p to card.id
            ran++
            try {
                block(Book(p, card.id, api, progress, timeline))
            } catch (e: AssertionError) {
                failures += "${p.label}: ${e.message}"
            } finally {
                progress.dismissConflict(card.id)
            }
        }
        assumeTrue("No test server is up", ran > 0)
        if (failures.isNotEmpty()) fail(failures.joinToString("\n"))
    }

    private suspend fun Book.recordAt(globalMs: Long) {
        val (idx, pos) = timeline.toLocal(globalMs)
        progress.record(id, timeline, idx, pos)
    }

    /** What another device saving [globalMs] looks like to the server: a write from the revision it last saw. */
    private suspend fun Book.otherDeviceSaves(globalMs: Long, base: Int): Int {
        val (idx, pos) = timeline.toLocal(globalMs)
        return api.putPlaybackState(
            id,
            PutPlaybackState(timeline.assets[idx].assetId, pos, Instant.now().toString(), UUID.randomUUID().toString(), base, timeline.manifest.revision),
        ).revision
    }

    private suspend fun Book.serverGlobalMs(): Long {
        val s = api.playbackState(id)!!
        return timeline.toGlobal(timeline.indexOfAsset(s.assetId), s.positionMs)
    }

    /** The revision a save answers with is the one the server then reports, so the next sync can tell whether the server moved. */
    @Test
    fun saveReportsTheRevisionTheServerKeeps() = onEveryServer { b ->
        b.recordAt(30_000)
        delay(1_500) // a ticker push sends a position recorded a few seconds earlier
        assertTrue(b.progress.push(b.id))
        val local = b.progress.local(b.id)!!
        assertEquals("local revision vs server revision", b.api.playbackState(b.id)!!.revision, local.serverRevision)
    }

    /** A save based on a revision the server has moved past is refused, not applied over the newer position. */
    @Test
    fun staleSaveIsRefused() = onEveryServer { b ->
        val r1 = b.otherDeviceSaves(30_000, base = 0)
        delay(1_500)
        b.otherDeviceSaves(240_000, base = r1)
        delay(1_500)
        val e = runCatching { b.otherDeviceSaves(40_000, base = r1) }.exceptionOrNull()
        assertEquals("stale save: $e", 409, (e as? ApiException)?.code)
        assertEquals(240_000L, b.serverGlobalMs())
    }

    /**
     * The reported bug: a device resumes from its old position without seeing the newer one (the
     * 800 ms server check timed out) and saves. It must not drag the server back.
     */
    @Test
    fun staleDeviceDoesNotRewindTheServer() = onEveryServer { b ->
        b.recordAt(30_000)
        assertTrue(b.progress.push(b.id))
        val seen = b.progress.local(b.id)!!.serverRevision
        delay(1_500)
        b.otherDeviceSaves(240_000, base = seen)
        delay(1_500)
        b.recordAt(40_000) // played on from the old position
        b.progress.push(b.id)
        assertEquals("server keeps the newer position", 240_000L, b.serverGlobalMs())
        assertNotNull("this device asks which to keep", b.progress.conflicts.value[b.id])
        assertEquals(40_000L, b.progress.local(b.id)!!.globalMs)
    }

    /** Listening offline moves only this device: when it's back, nothing to ask, and the progress reaches the server. */
    @Test
    fun offlineProgressIsNotAConflict() = onEveryServer { b ->
        b.recordAt(30_000)
        delay(1_500)
        assertTrue(b.progress.push(b.id))
        delay(1_500)
        b.recordAt(200_000) // offline: not pushed
        val start = b.progress.resolveStart(b.id, b.timeline, timeoutMs = 10_000)
        assertEquals(200_000L, start?.globalMs)
        assertNull("no conflict", b.progress.conflicts.value[b.id])
        assertTrue(b.progress.push(b.id))
        assertEquals(200_000L, b.serverGlobalMs())
    }

    /** Another device listened further while this one had nothing new: follow it without asking. */
    @Test
    fun handoffFollowsTheOtherDevice() = onEveryServer { b ->
        b.recordAt(30_000)
        assertTrue(b.progress.push(b.id))
        val seen = b.progress.local(b.id)!!.serverRevision
        delay(1_500)
        b.otherDeviceSaves(240_000, base = seen)
        val start = b.progress.resolveStart(b.id, b.timeline, timeoutMs = 10_000)
        assertEquals(240_000L, start?.globalMs)
        assertNull("no conflict", b.progress.conflicts.value[b.id])
        assertFalse(b.progress.local(b.id)!!.dirty)
    }

    /** The server went back (another device, a web player): never follow that silently. */
    @Test
    fun serverGoingBackAsksFirst() = onEveryServer { b ->
        b.recordAt(240_000)
        assertTrue(b.progress.push(b.id))
        val seen = b.progress.local(b.id)!!.serverRevision
        delay(1_500)
        b.otherDeviceSaves(30_000, base = seen)
        val start = b.progress.resolveStart(b.id, b.timeline, timeoutMs = 10_000)
        assertEquals(240_000L, start?.globalMs)
        assertNotNull(b.progress.conflicts.value[b.id])
    }

    private fun reachable(url: String): Boolean = runCatching {
        OkHttpClient.Builder().callTimeout(3, TimeUnit.SECONDS).build()
            .newCall(Request.Builder().url(url).build()).execute().use { it.code < 500 }
    }.getOrDefault(false)

    private fun isEmulator() =
        Build.HARDWARE in setOf("ranchu", "goldfish") || Build.PRODUCT.startsWith("sdk_") || Build.FINGERPRINT.contains("emulator")
}
