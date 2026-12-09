package com.ohrbit.app.data

import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ServerActivityTest {

    @Test
    fun `background media paths for all providers do not flip busy`() {
        val activity = ServerActivity()
        val observedBusy = mutableListOf<Pair<String, Boolean>>()
        val client = OkHttpClient.Builder()
            .addInterceptor(activity.interceptor)
            .addInterceptor { chain ->
                observedBusy += chain.request().url.encodedPath to activity.busy.value
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body("".toResponseBody())
                    .build()
            }
            .build()

        val mediaPaths = listOf(
            "/api/v1/books/1/content",
            "/api/v1/books/1/cover",
            "/api/v1/books/1/thumbnail",
            "/api/v1/books/1/epub/ch1.xhtml",
            "/api/items/abc/file/123",
            "/api/v1/books/1/stream",
            "/api/v1/books/1/audiobook-cover",
            "/api/v1/books/1/audiobook-thumbnail",
        )
        for (path in mediaPaths) {
            client.newCall(Request.Builder().url("http://localhost$path").build()).execute().close()
        }
        for ((path, busyDuringCall) in observedBusy) {
            assertFalse("Media path $path should not mark ServerActivity busy", busyDuringCall)
        }

        // A normal API call SHOULD mark busy while in flight and clear afterwards.
        observedBusy.clear()
        client.newCall(Request.Builder().url("http://localhost/api/me/progress/abc").build()).execute().close()
        assertTrue("Progress sync path should mark ServerActivity busy while in flight", observedBusy.single().second)
        assertFalse("ServerActivity should clear busy after request finishes", activity.busy.value)
    }

    @Test
    fun `non-IOException in interceptor chain does not leave busy stuck true`() {
        val activity = ServerActivity()
        val client = OkHttpClient.Builder()
            .addInterceptor(activity.interceptor)
            .addInterceptor { throw IllegalStateException("boom") }
            .build()

        runCatching { client.newCall(Request.Builder().url("http://localhost/api/v1/books").build()).execute() }
        assertFalse("busy must not stay stuck true after non-IOException", activity.busy.value)
    }
}
