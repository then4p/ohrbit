package com.ohrbit.app.data

import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class TokenRefreshTest {

    @Test
    fun `redirected 401 still refreshes token instead of falsely signing out`() {
        val server = MockWebServer()
        server.start()
        try {
            val baseUrl = server.url("/").toString().trimEnd('/')
            var reauthMarked = 0
            val sessions = object : AuthSessions {
                override var current: Session? = Session(baseUrl, "u", "U", "old-tok", "ref-tok", Provider.BookOrbit)
                override fun all() = listOfNotNull(current)
                override fun updateTokens(access: String, refresh: String?, provider: Provider) {
                    current = current?.copy(accessToken = access, refreshToken = refresh ?: current!!.refreshToken)
                }
                override fun markNeedsReauth(provider: Provider) { reauthMarked++ }
                override fun needsReauthFor(provider: Provider) = reauthMarked > 0
            }

            val refreshCalls = AtomicInteger(0)
            val http = HttpClients(sessions).apply {
                refreshRetryDelaysMs = longArrayOf(0L)
                refreshBlocking = {
                    refreshCalls.incrementAndGet()
                    "new-tok" to "new-ref"
                }
            }

            server.enqueue(MockResponse().setResponseCode(302).addHeader("Location", "$baseUrl/api/v1/target"))
            server.enqueue(MockResponse().setResponseCode(401))
            server.enqueue(MockResponse().setResponseCode(200).setBody("ok"))

            http.authed.newCall(Request.Builder().url("$baseUrl/api/v1/start").build()).execute().use { resp ->
                assertEquals(200, resp.code)
            }
            assertEquals(1, refreshCalls.get())
            assertEquals(0, reauthMarked)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `concurrent 401s coalesce onto a single failed refresh and retry after cooldown`() {
        val server = MockWebServer()
        server.start()
        try {
            val baseUrl = server.url("/").toString().trimEnd('/')
            var reauthMarked = 0
            val sessions = object : AuthSessions {
                override var current: Session? = Session(baseUrl, "u", "U", "tok-1", "ref-1", Provider.BookOrbit)
                override fun all() = listOfNotNull(current)
                override fun updateTokens(access: String, refresh: String?, provider: Provider) {
                    current = current?.copy(accessToken = access, refreshToken = refresh ?: current!!.refreshToken)
                }
                override fun markNeedsReauth(provider: Provider) { reauthMarked++ }
                override fun needsReauthFor(provider: Provider) = reauthMarked > 0
            }

            val now = AtomicLong(10_000L)
            val refreshCalls = AtomicInteger(0)
            val http = HttpClients(sessions).apply {
                clockMs = { now.get() }
                refreshRetryDelaysMs = longArrayOf(0L)
                refreshBlocking = {
                    refreshCalls.incrementAndGet()
                    throw IOException("offline")
                }
            }

            repeat(3) { server.enqueue(MockResponse().setResponseCode(401)) }
            val pool = Executors.newFixedThreadPool(3)
            val start = CountDownLatch(1)
            val done = CountDownLatch(3)
            repeat(3) {
                pool.execute {
                    start.await()
                    runCatching {
                        http.authed.newCall(Request.Builder().url("$baseUrl/api/v1/books").build()).execute().close()
                    }
                    done.countDown()
                }
            }
            start.countDown()
            done.await()
            pool.shutdown()

            assertEquals("Concurrent 401s should coalesce onto a single failed refresh", 1, refreshCalls.get())
            assertEquals("Network failure during refresh must not mark needsReauth", 0, reauthMarked)

            // Once the cooldown has elapsed, a subsequent 401 should attempt refresh again.
            now.addAndGet(HttpClients.REFRESH_FAILURE_COOLDOWN_MS + 1)
            http.refreshBlocking = {
                refreshCalls.incrementAndGet()
                "tok-2" to "ref-2"
            }
            server.enqueue(MockResponse().setResponseCode(401))
            server.enqueue(MockResponse().setResponseCode(200).setBody("ok"))
            http.authed.newCall(Request.Builder().url("$baseUrl/api/v1/books").build()).execute().use { resp ->
                assertEquals(200, resp.code)
            }
            assertEquals(2, refreshCalls.get())
        } finally {
            server.shutdown()
        }
    }
}
