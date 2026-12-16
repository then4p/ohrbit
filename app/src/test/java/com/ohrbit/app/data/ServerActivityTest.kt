package com.ohrbit.app.data

import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertFalse
import org.junit.Test

class ServerActivityTest {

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
