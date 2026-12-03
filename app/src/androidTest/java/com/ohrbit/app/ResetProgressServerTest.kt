package com.ohrbit.app

import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.ohrbit.app.data.BookCard
import com.ohrbit.app.data.PutPlaybackState
import com.ohrbit.app.data.Provider
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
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
 * "Reset progress" against a real BookOrbit: the local test server from `make server-up`.
 * Run it with `make test-server`, which starts an emulator and only runs there: these tests sign
 * the app in to the test server and Gradle uninstalls the app afterwards, so they must never run
 * on a phone that's in use.
 *
 * Instrumentation arguments (all optional): `ohrbitServer` (default http://localhost:3000, which
 * `make test-server` tunnels to this PC with `adb reverse`), `ohrbitUser`, `ohrbitPassword`, `ohrbitBook` (a test book title).
 */
@RunWith(AndroidJUnit4::class)
class ResetProgressServerTest {
    private val args = InstrumentationRegistry.getArguments()
    private val server = args.getString("ohrbitServer") ?: "http://localhost:3000"
    private val user = args.getString("ohrbitUser") ?: "admin"
    private val password = args.getString("ohrbitPassword") ?: "Orbit-Test-2026"
    private val bookTitle = args.getString("ohrbitBook") ?: "The Orbit of Echoes"

    private val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as OhrbitApp
    private val c get() = app.container

    @Before
    fun signIn() = runBlocking {
        assumeTrue("Server tests only run on an emulator", isEmulator())
        assumeTrue("No BookOrbit test server at $server (run `make server-up`)", reachable())
        c.switchProvider(Provider.BookOrbit)
        // The server allows 5 logins a minute, so reuse the session from an earlier test.
        if (c.sessions.sessionFor(Provider.BookOrbit)?.baseUrl?.trimEnd('/') != server.trimEnd('/')) {
            c.signIn(Provider.BookOrbit, server, user, password)
        }
        // Start from a clean book whatever an earlier run left behind.
        c.api.resetReadingState(book().id)
    }

    @Test
    fun resetClearsPositionAndRemovesTheBookFromContinueListeningAndHistory() = runBlocking {
        val book = book()
        listenTo(book, positionMs = 90_000)

        val before = c.library.home()
        assertTrue("listened-to book is in Continue listening", before.continueListening.any { it.id == book.id })
        assertTrue("listened-to book is in History", before.history.any { it.id == book.id })
        assertNotNull(c.api.playbackState(book.id))

        c.library.resetProgress(before.continueListening.first { it.id == book.id })

        assertNull("server forgot the position", c.api.playbackState(book.id))
        val after = c.library.home()
        assertFalse("gone from Continue listening", after.continueListening.any { it.id == book.id })
        assertFalse("gone from History", after.history.any { it.id == book.id })
        val card = after.recentlyAdded.first { it.id == book.id }
        assertEquals("unread", card.readStatus?.status)
        assertFalse(card.isFinished)

        // What the app keeps offline matches too.
        val snapshot = c.library.snapshot.value
        assertFalse(book.id in snapshot.inProgressIds)
        assertFalse(book.id in snapshot.historyIds)
        assertEquals("unread", c.library.cachedCard(book.id)?.readStatus?.status)
    }

    @Test
    fun resetClearsListenedStatus() = runBlocking {
        val book = book()
        listenTo(book, positionMs = 30_000)
        c.library.setListened(book, true)
        val listened = c.library.home().history.first { it.id == book.id }
        assertTrue("marked listened", listened.isFinished)

        c.library.resetProgress(listened)

        val after = c.library.home()
        assertFalse("gone from History", after.history.any { it.id == book.id })
        val card = after.recentlyAdded.first { it.id == book.id }
        assertEquals("unread", card.readStatus?.status)
        assertFalse("no longer listened", card.isFinished)
        assertNull(c.api.playbackState(book.id))
    }

    @Test
    fun resettingAnUntouchedBookIsHarmless() = runBlocking {
        val book = book()
        c.library.resetProgress(book)
        assertNull(c.api.playbackState(book.id))
        assertEquals("unread", c.library.home().recentlyAdded.first { it.id == book.id }.readStatus?.status)
    }

    // --- Helpers ---------------------------------------------------------------------------------

    private suspend fun book(): BookCard =
        c.library.home().recentlyAdded.firstOrNull { it.title == bookTitle }
            ?: error("Test book '$bookTitle' isn't on $server (run `make scan`)")

    /** Saves a position on the server the way the player does. */
    private suspend fun listenTo(book: BookCard, positionMs: Long) {
        val manifest = c.api.manifest(book.id)
        val asset = manifest.assets.first()
        c.api.putPlaybackState(
            book.id,
            PutPlaybackState(
                assetId = asset.assetId,
                positionMs = positionMs,
                capturedAt = Instant.now().toString(),
                operationId = UUID.randomUUID().toString(),
                baseRevision = c.api.playbackState(book.id)?.revision ?: 0,
                manifestRevision = manifest.revision,
            ),
        )
    }

    private fun reachable(): Boolean = runCatching {
        OkHttpClient.Builder().callTimeout(3, TimeUnit.SECONDS).build()
            .newCall(Request.Builder().url("$server/api/v1/auth/setup-status").build()).execute().use { it.isSuccessful }
    }.getOrDefault(false)

    private fun isEmulator() =
        Build.HARDWARE in setOf("ranchu", "goldfish") || Build.PRODUCT.startsWith("sdk_") || Build.FINGERPRINT.contains("emulator")

}
