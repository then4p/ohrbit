package com.ohrbit.app

import android.Manifest
import android.app.NotificationManager
import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.ohrbit.app.data.ListeningSession
import com.ohrbit.app.data.Provider
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * A BookOrbit sign-in that the server stops accepting (it was revoked, or its refresh token
 * expired): the user gets a notification to sign in again, and listening time recorded meanwhile
 * reaches the server once they do. Against the local test BookOrbit; run with `make test-server`.
 */
@RunWith(AndroidJUnit4::class)
class SignInExpiryServerTest {
    private val args = InstrumentationRegistry.getArguments()
    private val server = args.getString("ohrbitServer") ?: "http://localhost:3000"
    private val user = args.getString("ohrbitUser") ?: "admin"
    private val password = args.getString("ohrbitPassword") ?: "Orbit-Test-2026"

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext.applicationContext as OhrbitApp
    private val c get() = app.container
    private val notifications get() = app.getSystemService(NotificationManager::class.java)

    @Before
    fun setUp() = runBlocking {
        assumeTrue("Server tests only run on an emulator", isEmulator())
        assumeTrue("No BookOrbit test server at $server (run `make server-up`)", reachable())
        instrumentation.uiAutomation.grantRuntimePermission(app.packageName, Manifest.permission.POST_NOTIFICATIONS)
        c.switchProvider(Provider.BookOrbit)
    }

    private fun signInPromptShown() =
        notifications.activeNotifications.any { it.notification.channelId == SignInNotifications.CHANNEL }

    @Test
    fun aRevokedSignInAsksToSignInAgainAndListeningTimeWaitsForIt() = runBlocking {
        c.signIn(Provider.BookOrbit, server, user, password) // a sign-in of its own, which this test revokes
        val book = c.api.queryBooks(com.ohrbit.app.data.BookQuery(sort = emptyList(), pagination = com.ohrbit.app.data.Pagination(0, 50)))
            .items.first { it.title == "The Orbit of Echoes" }
        val fileId = c.api.manifest(book.id).assets.first().fileId

        // The server forgets this device's sign-in, and the access token runs out.
        c.api.logout()
        c.sessions.updateTokens("expired-access-token", null, Provider.BookOrbit)

        // Ten minutes of listening while signed out.
        val now = System.currentTimeMillis()
        val listened = ListeningSession(UUID.randomUUID().toString(), book.id, fileId, now - 600_000, now, 600, 1.0, 5.0)
        c.progress.recordSession(listened)
        assertFalse("can't be sent while signed out", c.progress.pushSessions())

        assertTrue("marked as signed out", c.sessions.needsReauthFor(Provider.BookOrbit))
        assertTrue("the user is told, with a way to sign in again", eventually { signInPromptShown() })
        assertEquals("kept on the device", listOf(listened.sessionId), c.progress.pendingSessions().map { it.sessionId })

        // Signing out keeps them for this account; nothing is pending while no one is signed in.
        c.signOut()
        assertTrue(c.progress.pendingSessions().isEmpty())

        c.signIn(Provider.BookOrbit, server, user, password)
        assertEquals("back once the same account signs in", listOf(listened.sessionId), c.progress.pendingSessions().map { it.sessionId })
        assertFalse(c.sessions.needsReauthFor(Provider.BookOrbit))
        assertTrue("prompt gone once signed in", eventually { !signInPromptShown() })

        assertTrue("sent after signing in again", c.progress.pushSessions())
        assertTrue(c.progress.pendingSessions().isEmpty())
        val onServer = authedGet("/books/${book.id}/sessions?pageSize=100")
        assertTrue("the server has the listening session: $onServer", onServer.contains("\"durationSeconds\":600") && onServer.contains("listen"))
    }

    /** Notifications are posted and cancelled asynchronously by the system. */
    private fun eventually(check: () -> Boolean): Boolean {
        repeat(30) { if (check()) return true; Thread.sleep(100) }
        return check()
    }

    private fun authedGet(path: String): String {
        val s = c.sessions.sessionFor(Provider.BookOrbit)!!
        return c.http.authed.newCall(Request.Builder().url(s.baseUrl + "/api/v1" + path).build()).execute().use { it.body.string() }
    }

    private fun reachable(): Boolean = runCatching {
        OkHttpClient.Builder().callTimeout(3, TimeUnit.SECONDS).build()
            .newCall(Request.Builder().url("$server/api/v1/auth/setup-status").build()).execute().use { it.isSuccessful }
    }.getOrDefault(false)

    private fun isEmulator() =
        Build.HARDWARE in setOf("ranchu", "goldfish") || Build.PRODUCT.startsWith("sdk_") || Build.FINGERPRINT.contains("emulator")
}
