package com.ohrbit.app.data

import okhttp3.Request
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException

/**
 * What happens when the server stops accepting this device's access token: the refresh, its
 * retries, and when the user has to be told to sign in again (a 401 that survives the refresh).
 */
class SignInExpiryTest {
    private lateinit var server: MockWebServer
    private lateinit var sessions: FakeSessions
    private lateinit var http: HttpClients
    /** The access token the server accepts. */
    @Volatile private var valid = "fresh"

    private class FakeSessions(var session: Session) : AuthSessions {
        val signedOut = mutableListOf<Provider>()
        override val current: Session get() = session
        override fun all() = listOf(session)
        override fun updateTokens(access: String, refresh: String?, provider: Provider) {
            session = session.copy(accessToken = access, refreshToken = refresh ?: session.refreshToken)
        }
        override fun markNeedsReauth(provider: Provider) { signedOut += provider }
    }

    @Before fun setUp() {
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) =
                if (request.getHeader("Authorization") == "Bearer $valid") MockResponse().setBody("{}")
                else MockResponse().setResponseCode(401).setBody("""{"message":"Unauthorized"}""")
        }
        server.start()
        val base = server.url("/").toString().trimEnd('/')
        sessions = FakeSessions(Session(base, "me", "Me", accessToken = "expired", refreshToken = "r1"))
        http = HttpClients(sessions)
        http.refreshRetryDelaysMs = longArrayOf(0, 10, 10, 10)
    }

    @After fun tearDown() = server.shutdown()

    private fun call(): Int = http.authed.newCall(Request.Builder().url(server.url("/api/v1/books")).build()).execute().use { it.code }

    @Test fun anExpiredAccessTokenIsRefreshedQuietly() {
        var refreshes = 0
        http.refreshBlocking = { refreshes++; "fresh" to "r2" }
        assertEquals(200, call())
        assertEquals(1, refreshes)
        assertEquals("r2", sessions.session.refreshToken)
        assertTrue("no sign-in prompt", sessions.signedOut.isEmpty())
    }

    @Test fun aRefusedRefreshAsksTheUserToSignInAgain() {
        http.refreshBlocking = { throw ApiException(401, "Unauthorized") }
        assertEquals(401, call())
        assertTrue(sessions.signedOut.isNotEmpty())
        assertEquals(setOf(Provider.BookOrbit), sessions.signedOut.toSet())
    }

    @Test fun aTokenRefusedEvenAfterARefreshAsksTheUserToSignInAgain() {
        http.refreshBlocking = { "also-refused" to "r2" } // the refresh works, the server still says 401
        assertEquals(401, call())
        assertTrue(sessions.signedOut.isNotEmpty())
    }

    @Test fun aRefreshLostToTheNetworkIsRetriedWithinSeconds() {
        // The server may have rotated the refresh token while its answer was lost; BookOrbit takes
        // the old one again only for 30 seconds, so the retry has to come right away.
        var attempts = 0
        http.refreshBlocking = { if (++attempts < 3) throw IOException("connection reset") else "fresh" to "r2" }
        assertEquals(200, call())
        assertEquals(3, attempts)
        assertTrue(sessions.signedOut.isEmpty())
    }

    @Test fun noNetworkForTheRefreshIsNotASignOut() {
        var attempts = 0
        http.refreshBlocking = { attempts++; throw IOException("no network") }
        assertEquals(401, call())
        assertEquals("tried, then gave up", 4, attempts)
        assertTrue("offline is not signed out", sessions.signedOut.isEmpty())
        assertEquals("keeps the refresh token for later", "r1", sessions.session.refreshToken)
    }

    @Test fun aServerErrorDuringTheRefreshIsNotASignOut() {
        http.refreshBlocking = { throw ApiException(503, "Unavailable") }
        assertEquals(401, call())
        assertTrue(sessions.signedOut.isEmpty())
    }

    @Test fun requestsToOtherServersAreLeftAlone() {
        val other = MockWebServer().apply { enqueue(MockResponse().setResponseCode(401)); start() }
        try {
            http.refreshBlocking = { throw AssertionError("must not refresh for another server") }
            val code = http.authed.newCall(Request.Builder().url(other.url("/x")).build()).execute().use { it.code }
            assertEquals(401, code)
            assertTrue(sessions.signedOut.isEmpty())
        } finally {
            other.shutdown()
        }
    }
}
