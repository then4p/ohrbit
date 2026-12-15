package com.ohrbit.app

import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.ohrbit.app.data.BookTimeline
import com.ohrbit.app.data.LocalPosition
import com.ohrbit.app.data.Provider
import com.ohrbit.app.data.PutPlaybackState
import com.ohrbit.app.ui.common.ProgressConflictDialog
import com.ohrbit.app.ui.common.formatClock
import com.ohrbit.app.ui.theme.AppTheme
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Reproduces a local-vs-server playback position conflict against the live BookOrbit test server
 * and verifies that the user is prompted to choose which position to accept, for both choices.
 *
 * Run with:
 *   make test-server SERVER_TESTS=com.ohrbit.app.ProgressConflictServerTest
 */
@RunWith(AndroidJUnit4::class)
class ProgressConflictServerTest {
    @get:Rule
    val compose = createComposeRule()

    private val args = InstrumentationRegistry.getArguments()
    private val server = args.getString("ohrbitServer") ?: "http://localhost:3000"
    private val user = args.getString("ohrbitUser") ?: "admin"
    private val password = args.getString("ohrbitPassword") ?: "Orbit-Test-2026"

    private val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as OhrbitApp
    private val c get() = app.container

    private var bookId: Int = -1

    @Before
    fun signIn() = runBlocking {
        assumeTrue("Server tests only run on an emulator", isEmulator())
        assumeTrue("No BookOrbit test server at $server (run `make server-up`)", reachable())
        c.switchProvider(Provider.BookOrbit)
        if (c.sessions.sessionFor(Provider.BookOrbit)?.baseUrl?.trimEnd('/') != server.trimEnd('/')) {
            c.signIn(Provider.BookOrbit, server, user, password)
        }
        val book = c.library.home().recentlyAdded.first { it.title == "The Opus Archive" }
        bookId = book.id
        c.progress.forget(bookId)
        c.api.resetReadingState(bookId)
    }

    @After
    fun cleanUp() {
        runBlocking {
            if (!isEmulator() || bookId <= 0) return@runBlocking
            c.progress.forget(bookId)
            runCatching { c.api.resetReadingState(bookId) }
        }
    }

    @Test
    fun conflictPromptAllowsKeepingLocalPositionAndPushingToServer() {
        val (timeline, localPosMs, serverPosMs) = setUpConflictOnLiveServer()

        renderConflictHost()

        // Both positions should be shown to the user.
        compose.onNodeWithText("Different playback positions").assertIsDisplayed()
        compose.onNodeWithText("The Opus Archive").assertIsDisplayed()
        compose.onNodeWithText(formatClock(localPosMs), substring = true).assertIsDisplayed()
        compose.onNodeWithText(formatClock(serverPosMs), substring = true).assertIsDisplayed()

        // User chooses to keep this device's position.
        compose.onNodeWithText("Keep this device").performClick()

        // Wait for conflict to clear and push to finish on the real server.
        compose.waitUntil(timeoutMillis = 10_000) {
            c.progress.conflicts.value[bookId] == null && c.progress.positions.value[bookId]?.dirty == false
        }

        runBlocking {
            val localAfter = c.progress.local(bookId)
            assertNotNull(localAfter)
            assertEquals(localPosMs, localAfter!!.globalMs)
            assertFalse(localAfter.dirty)

            val serverAfter = c.api.playbackState(bookId)
            assertNotNull(serverAfter)
            assertEquals("Server should now have the kept local position", localPosMs, serverAfter!!.positionMs)
        }
        assertEquals(timeline.manifest.book.id, bookId)
    }

    @Test
    fun conflictPromptAllowsAcceptingServerPosition() {
        val (_, localPosMs, serverPosMs) = setUpConflictOnLiveServer()

        renderConflictHost()

        compose.onNodeWithText("Different playback positions").assertIsDisplayed()
        compose.onNodeWithText(formatClock(localPosMs), substring = true).assertIsDisplayed()
        compose.onNodeWithText(formatClock(serverPosMs), substring = true).assertIsDisplayed()

        // User chooses BookOrbit's position.
        compose.onNodeWithText("Use BookOrbit").performClick()

        compose.waitUntil(timeoutMillis = 10_000) {
            c.progress.conflicts.value[bookId] == null && c.progress.positions.value[bookId]?.globalMs == serverPosMs
        }

        runBlocking {
            val localAfter = c.progress.local(bookId)
            assertNotNull(localAfter)
            assertEquals("Local position should adopt the server's position", serverPosMs, localAfter!!.globalMs)
            assertFalse(localAfter.dirty)
            assertNull(c.progress.conflicts.value[bookId])
        }
    }

    /**
     * Reproduces the reported scenario against live BookOrbit:
     * - Phone has local progress at 1:00:00 (from an earlier listening session).
     * - Server has an earlier position (0:45:00 — 15 minutes behind) saved at a newer revision/timestamp.
     * - Resolving start detects the conflict instead of silently rewinding local progress.
     */
    private fun setUpConflictOnLiveServer(): Triple<BookTimeline, Long, Long> = runBlocking {
        val manifest = c.library.manifest(bookId)!!
        val timeline = BookTimeline(manifest)
        val asset = timeline.assets.first()

        val localPosMs = 60 * 60_000L // 1:00:00
        val serverPosMs = 45 * 60_000L // 0:45:00 (15 min earlier)

        // First, simulate an initial sync on the server at 1:00:00 (rev 1).
        val initialCapturedAt = System.currentTimeMillis() - 120_000L
        val rev1 = c.api.putPlaybackState(
            bookId,
            PutPlaybackState(
                assetId = asset.assetId,
                positionMs = localPosMs,
                capturedAt = Instant.ofEpochMilli(initialCapturedAt).toString(),
                operationId = UUID.randomUUID().toString(),
                baseRevision = 0,
                manifestRevision = manifest.revision,
            ),
        )
        c.progress.restoreLocal(
            bookId,
            LocalPosition(
                bookId = bookId,
                assetId = asset.assetId,
                positionMs = localPosMs,
                globalMs = localPosMs,
                totalMs = timeline.totalMs,
                capturedAt = initialCapturedAt,
                manifestRevision = manifest.revision,
                serverRevision = rev1.revision,
                dirty = false,
            ),
        )

        // Meanwhile, the server gets updated to 0:45:00 with a newer timestamp (rev 2).
        c.api.putPlaybackState(
            bookId,
            PutPlaybackState(
                assetId = asset.assetId,
                positionMs = serverPosMs,
                capturedAt = Instant.ofEpochMilli(initialCapturedAt + 60_000L).toString(),
                operationId = UUID.randomUUID().toString(),
                baseRevision = rev1.revision,
                manifestRevision = manifest.revision,
            ),
        )

        // Next evening, Ohrbit resolves start position: must keep local (1:00:00) and raise a conflict.
        val resolved = c.progress.resolveStart(bookId, timeline, timeoutMs = 5_000)
        assertEquals("Should not silently rewind to server position", localPosMs, resolved?.globalMs)
        assertNotNull("Expected conflict to be raised", c.progress.conflicts.value[bookId])

        Triple(timeline, localPosMs, serverPosMs)
    }

    private fun renderConflictHost() {
        compose.setContent {
            AppTheme {
                val conflicts by c.progress.conflicts.collectAsStateWithLifecycle()
                val activeProvider by c.activeProvider.collectAsStateWithLifecycle()
                val scope = rememberCoroutineScope()
                conflicts.values.firstOrNull()?.let { conflict ->
                    ProgressConflictDialog(
                        conflict = conflict,
                        providerLabel = activeProvider.label,
                        onChoose = { choice -> scope.launch { c.playback.resolveConflict(conflict, choice) } },
                        onDismiss = { c.playback.dismissConflict(conflict.bookId) },
                    )
                }
            }
        }
    }

    private fun isEmulator(): Boolean =
        Build.FINGERPRINT.contains("generic", ignoreCase = true) ||
            Build.FINGERPRINT.contains("emulator", ignoreCase = true) ||
            Build.MODEL.contains("Emulator", ignoreCase = true) ||
            Build.MODEL.contains("sdk_gphone", ignoreCase = true) ||
            Build.HARDWARE.contains("ranchu", ignoreCase = true) ||
            Build.HARDWARE.contains("goldfish", ignoreCase = true)

    private fun reachable(): Boolean = runCatching {
        OkHttpClient.Builder().connectTimeout(2, TimeUnit.SECONDS).readTimeout(2, TimeUnit.SECONDS).build()
            .newCall(Request.Builder().url("$server/api/v1/auth/login-options").build())
            .execute().use { it.isSuccessful }
    }.getOrDefault(false)
}
