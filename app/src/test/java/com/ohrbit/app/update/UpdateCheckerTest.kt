package com.ohrbit.app.update

import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class UpdateCheckerTest {
    private val server = MockWebServer()

    @Before fun start() = server.start()
    @After fun stop() = server.shutdown()

    private fun checker() = UpdateChecker(OkHttpClient(), "then4p/ohrbit", server.url("/").toString().trimEnd('/'))

    private fun release(tag: String, extra: String = "") = """
        {"tag_name":"$tag","body":"## Fixes\n\n- Something","draft":false,"prerelease":false,$extra
         "assets":[
          {"name":"ohrbit-${tag.removePrefix("v")}.apk","browser_download_url":"https://example.com/rel.apk","size":100},
          {"name":"ohrbit-${tag.removePrefix("v")}-dev.apk","browser_download_url":"https://example.com/dev.apk","size":200}
         ],"unused":{"x":1}}
    """.trimIndent()

    private fun serve(body: String, code: Int = 200) =
        server.enqueue(MockResponse().setResponseCode(code).setBody(body))

    @Test fun releaseBuildGetsTheReleaseApk() = runBlocking {
        serve(release("v0.12.0"))
        val r = checker().latest("0.11.4", UpdateChannel.Release)!!
        assertEquals("0.12.0", r.version)
        assertEquals("https://example.com/rel.apk", r.apkUrl)
        assertEquals(100L, r.apkSize)
        assertEquals("## Fixes\n\n- Something", r.notes)
        assertEquals("/repos/then4p/ohrbit/releases/latest", server.takeRequest().path)
    }

    @Test fun devBuildGetsTheDevApk() = runBlocking {
        serve(release("v0.12.0"))
        val r = checker().latest("0.11.4", UpdateChannel.Dev)!!
        assertEquals("https://example.com/dev.apk", r.apkUrl)
        assertEquals(200L, r.apkSize)
    }

    @Test fun sameOrOlderVersionIsNoUpdate() = runBlocking {
        serve(release("v0.11.4"))
        assertNull(checker().latest("0.11.4", UpdateChannel.Release))
        serve(release("v0.11.3"))
        assertNull(checker().latest("0.11.4", UpdateChannel.Dev))
    }

    @Test fun versionsCompareNumerically() {
        assertTrue(Versions.isNewer("v0.11.10", "0.11.9"))
        assertTrue(Versions.isNewer("v1.0.0", "0.99.99"))
        assertTrue(Versions.isNewer("0.12", "0.11.4"))
        assertFalse(Versions.isNewer("v0.11.4", "0.11.4"))
        assertFalse(Versions.isNewer("v0.11.4", "0.11.4.0"))
        assertFalse(Versions.isNewer("v0.9.0", "0.11.4"))
        assertFalse(Versions.isNewer("nightly", "0.11.4"))
        assertEquals(listOf(1, 2, 3), Versions.parse("v1.2.3-rc1"))
    }
}
