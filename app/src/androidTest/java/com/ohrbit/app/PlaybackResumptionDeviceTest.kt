package com.ohrbit.app

import android.net.Uri
import android.os.Build
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.ohrbit.app.data.AudiobookManifest
import com.ohrbit.app.data.BookTimeline
import com.ohrbit.app.data.ManifestAsset
import com.ohrbit.app.data.ManifestBook
import com.ohrbit.app.data.Provider
import com.ohrbit.app.data.Session
import com.ohrbit.app.media.PatientLoadErrorPolicy
import com.ohrbit.app.media.PlaybackCoordinator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.ServerSocket
import java.time.Instant
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * Emulator-only tests for playback resumption, offline load error policy, and network recovery.
 * Snapshots and restores BookOrbit session, active provider, last-played pref, and book 42's local
 * progress/manifest so running alongside SERVER_TESTS leaves existing app state intact.
 */
@androidx.annotation.OptIn(UnstableApi::class)
@RunWith(AndroidJUnit4::class)
class PlaybackResumptionDeviceTest {

    @Before
    fun emulatorOnly() {
        assumeTrue("Playback resumption device test only runs on an emulator", isEmulator())
    }

    @Test
    fun resumptionItems_keepsUnsyncedLocalAndAsksWhenServerAlsoMoved() = runBlocking {
        val serverPosMs = 50_000L
        val localPosMs = 10_000L
        val serverCapturedAt = Instant.now().plusSeconds(60).toString()
        val wavBytes = silentWav(durationSec = 2)

        withLocalBookServer(wavBytes, serverPosMs = serverPosMs, serverCapturedAt = serverCapturedAt) { port, _ ->
            withBookOrbitSandbox("http://127.0.0.1:$port") { container, space ->
                val manifest = AudiobookManifest(
                    revision = "rev-1",
                    book = ManifestBook(id = TEST_BOOK_ID, title = "Test"),
                    assets = listOf(ManifestAsset(assetId = "a1", fileId = 1, sequence = 0, format = "wav", durationMs = 120_000L, sizeBytes = wavBytes.size.toLong(), etag = "e1")),
                    totalDurationMs = 120_000L,
                )
                space.library.manifest(TEST_BOOK_ID)
                space.progress.record(TEST_BOOK_ID, BookTimeline(manifest), assetIndex = 0, positionMs = localPosMs)
                space.playbackPrefs.edit().putInt("last_book", TEST_BOOK_ID).commit()

                // Unsynced progress here (10s) and another device's save on the server (50s): both
                // moved, so neither is dropped silently. Playback resumes here and the listener is asked.
                val resumed = container.playback.resumptionItems()
                assertNotNull(resumed)
                assertEquals("keeps this device's unsynced position", localPosMs, resumed!!.startPositionMs)
                val conflict = space.progress.conflicts.value[TEST_BOOK_ID]
                assertNotNull("asks which to keep", conflict)
                assertEquals(serverPosMs, conflict!!.serverGlobalMs)
                space.progress.dismissConflict(TEST_BOOK_ID)
            }
        }
    }

    @Test
    fun patientLoadErrorPolicy_preservesBufferedAudioOfflineAndStopsWhenStalled() {
        val dataSpec = DataSpec(Uri.parse("http://localhost/audio.m4b"))
        val loadEvent = LoadEventInfo(0L, dataSpec, dataSpec.uri, emptyMap(), 0L, 0L, 0L)
        val mediaLoad = MediaLoadData(C.DATA_TYPE_MEDIA)
        val ioError = LoadErrorHandlingPolicy.LoadErrorInfo(loadEvent, mediaLoad, IOException("offline"), 1)

        var online = false
        var buffering = false
        var playWhenReady = false
        var retryingCalls = 0
        val policy = PatientLoadErrorPolicy(
            isOnline = { online },
            isBuffering = { buffering },
            playWhenReady = { playWhenReady },
            onRetrying = { retryingCalls++ },
        )

        // 1) Offline while still playing buffered audio: back off slowly without aborting playback.
        assertEquals(PatientLoadErrorPolicy.OFFLINE_BUFFERED_RETRY_MS, policy.getRetryDelayMsFor(ioError))
        assertEquals(0, retryingCalls)

        // 2) Offline once the buffer runs dry (buffering): stop retrying so WAKE_MODE_NETWORK releases.
        buffering = true
        assertEquals(C.TIME_UNSET, policy.getRetryDelayMsFor(ioError))
        assertEquals(0, retryingCalls)

        // 3) Online while paused (playWhenReady = false): retry silently without notifying UI.
        online = true
        playWhenReady = false
        assertEquals(1_000L, policy.getRetryDelayMsFor(ioError))
        assertEquals(0, retryingCalls)

        // 4) Online while playWhenReady = true (transient server blip): retry promptly and notify UI.
        playWhenReady = true
        assertEquals(1_000L, policy.getRetryDelayMsFor(ioError))
        assertEquals(1, retryingCalls)
    }

    @Test
    fun togglePlayPause_whileIdleAndWaitingForNetwork_preparesAndPlays() = runBlocking {
        val wavBytes = silentWav(durationSec = 5)
        withLocalBookServer(wavBytes, failAudioInitially = true) { port, failAudio ->
            withBookOrbitSandbox("http://127.0.0.1:$port") { container, space ->
                val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as OhrbitApp
                space.library.manifest(TEST_BOOK_ID)

                val failFastPolicy = object : DefaultLoadErrorHandlingPolicy() {
                    override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long = C.TIME_UNSET
                    override fun getMinimumLoadableRetryCount(dataType: Int): Int = 0
                }
                val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
                val coordinator = PlaybackCoordinator(
                    context = app,
                    sessions = container.sessions,
                    space = { container.spaceFor(Provider.BookOrbit) },
                    settings = container.settings,
                    connectivity = container.connectivity,
                    scope = testScope,
                )
                val exo = withContext(Dispatchers.Main) {
                    ExoPlayer.Builder(app)
                        .setMediaSourceFactory(
                            DefaultMediaSourceFactory(DefaultHttpDataSource.Factory())
                                .setLoadErrorHandlingPolicy(failFastPolicy)
                        )
                        .build()
                        .also { coordinator.attach(it) }
                }

                try {
                    withContext(Dispatchers.Main) {
                        coordinator.play(TEST_BOOK_ID, fromGlobalMs = 0L)
                    }

                    // Wait for the load failure to put the player into IDLE with waitingForNetwork = true.
                    waitUntil(timeoutMs = 5_000) {
                        withContext(Dispatchers.Main) {
                            exo.playbackState == Player.STATE_IDLE && coordinator.state.value?.waitingForNetwork == true
                        }
                    }

                    // Restore the audio endpoint and tap Play: it must clear waitingForNetwork,
                    // prepare, and play rather than falling into the pause branch.
                    failAudio.set(false)
                    withContext(Dispatchers.Main) {
                        coordinator.togglePlayPause()
                        assertFalse(
                            "Tapping Play while IDLE + waitingForNetwork should clear waitingForNetwork",
                            coordinator.state.value?.waitingForNetwork == true,
                        )
                        assertTrue(
                            "Tapping Play while IDLE + waitingForNetwork should keep/set playWhenReady = true",
                            exo.playWhenReady,
                        )
                    }

                    waitUntil(timeoutMs = 5_000) {
                        withContext(Dispatchers.Main) {
                            exo.playbackState == Player.STATE_READY && exo.isPlaying
                        }
                    }
                    assertFalse(coordinator.state.value?.waitingForNetwork == true)
                } finally {
                    withContext(Dispatchers.Main) {
                        coordinator.detach()
                        exo.release()
                    }
                    testScope.cancel()
                }
            }
        }
    }

    @Test
    fun onNetworkBack_recoversFromIdleAndBuffering() = runBlocking {
        val wavBytes = silentWav(durationSec = 5)
        withLocalBookServer(wavBytes, failAudioInitially = true) { port, failAudio ->
            withBookOrbitSandbox("http://127.0.0.1:$port") { container, space ->
                val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as OhrbitApp
                space.library.manifest(TEST_BOOK_ID)

                // Part 1: IDLE + waitingForNetwork -> onNetworkBack() prepares and plays immediately.
                run {
                    val failFastPolicy = object : DefaultLoadErrorHandlingPolicy() {
                        override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long = C.TIME_UNSET
                        override fun getMinimumLoadableRetryCount(dataType: Int): Int = 0
                    }
                    val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
                    val coordinator = PlaybackCoordinator(
                        context = app,
                        sessions = container.sessions,
                        space = { container.spaceFor(Provider.BookOrbit) },
                        settings = container.settings,
                        connectivity = container.connectivity,
                        scope = testScope,
                    )
                    val exo = withContext(Dispatchers.Main) {
                        ExoPlayer.Builder(app)
                            .setMediaSourceFactory(
                                DefaultMediaSourceFactory(DefaultHttpDataSource.Factory())
                                    .setLoadErrorHandlingPolicy(failFastPolicy)
                            )
                            .build()
                            .also { coordinator.attach(it) }
                    }
                    try {
                        withContext(Dispatchers.Main) { coordinator.play(TEST_BOOK_ID, fromGlobalMs = 0L) }
                        waitUntil(timeoutMs = 5_000) {
                            withContext(Dispatchers.Main) {
                                exo.playbackState == Player.STATE_IDLE && coordinator.state.value?.waitingForNetwork == true
                            }
                        }

                        failAudio.set(false)
                        withContext(Dispatchers.Main) { coordinator.onNetworkBack() }
                        waitUntil(timeoutMs = 5_000) {
                            withContext(Dispatchers.Main) {
                                exo.playbackState == Player.STATE_READY && exo.isPlaying
                            }
                        }
                        assertFalse(coordinator.state.value?.waitingForNetwork == true)
                    } finally {
                        withContext(Dispatchers.Main) {
                            coordinator.detach()
                            exo.release()
                        }
                        testScope.cancel()
                    }
                }

                // Part 2: playWhenReady && STATE_BUFFERING stuck on 30s OFFLINE_BUFFERED_RETRY_MS ->
                // onNetworkBack() kicks loading immediately so playback recovers well under 30s.
                run {
                    failAudio.set(true)
                    val loadErrors = AtomicInteger(0)
                    val delegate = PatientLoadErrorPolicy(
                        isOnline = { false },
                        isBuffering = { false },
                        playWhenReady = { true },
                        onRetrying = {},
                    )
                    val offlineBackoffPolicy = object : DefaultLoadErrorHandlingPolicy() {
                        override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
                            loadErrors.incrementAndGet()
                            return delegate.getRetryDelayMsFor(loadErrorInfo)
                        }

                        override fun getMinimumLoadableRetryCount(dataType: Int): Int =
                            delegate.getMinimumLoadableRetryCount(dataType)
                    }
                    val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
                    val coordinator = PlaybackCoordinator(
                        context = app,
                        sessions = container.sessions,
                        space = { container.spaceFor(Provider.BookOrbit) },
                        settings = container.settings,
                        connectivity = container.connectivity,
                        scope = testScope,
                    )
                    val exo = withContext(Dispatchers.Main) {
                        ExoPlayer.Builder(app)
                            .setMediaSourceFactory(
                                DefaultMediaSourceFactory(DefaultHttpDataSource.Factory())
                                    .setLoadErrorHandlingPolicy(offlineBackoffPolicy)
                            )
                            .build()
                            .also { coordinator.attach(it) }
                    }
                    try {
                        withContext(Dispatchers.Main) { coordinator.play(TEST_BOOK_ID, fromGlobalMs = 0L) }
                        // Wait until the first load attempt failed and scheduled the 30s retry while BUFFERING.
                        waitUntil(timeoutMs = 5_000) {
                            loadErrors.get() >= 1 && withContext(Dispatchers.Main) {
                                exo.playWhenReady && exo.playbackState == Player.STATE_BUFFERING
                            }
                        }

                        failAudio.set(false)
                        withContext(Dispatchers.Main) { coordinator.onNetworkBack() }
                        // Without kickBufferingLoad, this would wait 30s and time out here.
                        waitUntil(timeoutMs = 5_000) {
                            withContext(Dispatchers.Main) {
                                exo.playbackState == Player.STATE_READY && exo.isPlaying
                            }
                        }
                    } finally {
                        withContext(Dispatchers.Main) {
                            coordinator.detach()
                            exo.release()
                        }
                        testScope.cancel()
                    }
                }
            }
        }
    }

    private suspend fun withBookOrbitSandbox(
        baseUrl: String,
        block: suspend (AppContainer, ProviderSpace) -> Unit,
    ) {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as OhrbitApp
        val container = app.container
        val existingSession = container.sessions.sessionFor(Provider.BookOrbit)
        val existingProvider = container.sessions.activeProvider.value
        val space = container.spaceFor(Provider.BookOrbit)
        val hadLastBook = space.playbackPrefs.contains("last_book")
        val existingLastBook = space.playbackPrefs.getInt("last_book", -1)
        val existingProgress = space.progress.local(TEST_BOOK_ID)
        val existingManifest = space.library.cachedManifest(TEST_BOOK_ID)

        try {
            container.sessions.save(
                Session(
                    provider = Provider.BookOrbit,
                    baseUrl = baseUrl,
                    accessToken = "tok",
                    refreshToken = "ref",
                    username = "tester",
                    displayName = "Tester",
                ),
            )
            container.sessions.setActive(Provider.BookOrbit)
            block(container, space)
        } finally {
            withContext(Dispatchers.Main) {
                container.playback.reset()
            }
            space.progress.restoreLocal(TEST_BOOK_ID, existingProgress)
            space.library.putCachedManifest(TEST_BOOK_ID, existingManifest)
            space.playbackPrefs.edit().apply {
                if (hadLastBook) putInt("last_book", existingLastBook) else remove("last_book")
            }.commit()
            if (existingSession != null) container.sessions.save(existingSession) else container.sessions.clear(Provider.BookOrbit)
            container.sessions.setActive(existingProvider)
        }
    }

    private suspend fun withLocalBookServer(
        wavBytes: ByteArray,
        serverPosMs: Long? = null,
        serverCapturedAt: String? = null,
        failAudioInitially: Boolean = false,
        block: suspend (port: Int, failAudio: AtomicBoolean) -> Unit,
    ) {
        val server = ServerSocket(0)
        val port = server.localPort
        val running = AtomicInteger(1)
        val failAudio = AtomicBoolean(failAudioInitially)
        val serverThread = thread(isDaemon = true) {
            while (running.get() == 1) {
                val sock = try { server.accept() } catch (_: Exception) { break }
                thread(isDaemon = true) {
                    sock.use { s ->
                        val reader = s.getInputStream().bufferedReader()
                        val requestLine = reader.readLine() ?: return@use
                        val parts = requestLine.split(" ")
                        val method = parts.getOrNull(0) ?: return@use
                        val path = parts.getOrNull(1) ?: return@use
                        var rangeHeader: String? = null
                        var contentLength = 0
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isEmpty()) break
                            if (line.startsWith("Range:", ignoreCase = true)) {
                                rangeHeader = line.substringAfter(':').trim()
                            } else if (line.startsWith("Content-Length:", ignoreCase = true)) {
                                contentLength = line.substringAfter(':').trim().toIntOrNull() ?: 0
                            }
                        }
                        if (contentLength > 0) {
                            val buf = CharArray(contentLength)
                            var read = 0
                            while (read < contentLength) {
                                val n = reader.read(buf, read, contentLength - read)
                                if (n <= 0) break
                                read += n
                            }
                        }
                        val out = s.getOutputStream()
                        when {
                            method == "GET" && path.endsWith("/playback-state") -> {
                                if (serverPosMs != null && serverCapturedAt != null) {
                                    val json = """{"assetId":"a1","positionMs":$serverPosMs,"capturedAt":"$serverCapturedAt","revision":5,"manifestRevision":"rev-1"}"""
                                    out.write("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${json.length}\r\nConnection: close\r\n\r\n$json".toByteArray())
                                } else {
                                    out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                                }
                            }
                            method == "PUT" && path.endsWith("/playback-state") -> {
                                val json = """{"assetId":"a1","positionMs":0,"capturedAt":"${Instant.now()}","revision":1,"manifestRevision":"rev-1"}"""
                                out.write("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${json.length}\r\nConnection: close\r\n\r\n$json".toByteArray())
                            }
                            method == "GET" && path.endsWith("/manifest") -> {
                                val json = """{"revision":"rev-1","book":{"id":$TEST_BOOK_ID,"title":"Test"},"totalDurationMs":120000,"assets":[{"assetId":"a1","fileId":1,"sequence":0,"format":"wav","durationMs":120000,"sizeBytes":${wavBytes.size},"etag":"e1"}]}"""
                                out.write("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${json.length}\r\nConnection: close\r\n\r\n$json".toByteArray())
                            }
                            method == "GET" && path.endsWith("/content") -> {
                                if (failAudio.get()) {
                                    // Drop connection immediately to simulate a network error.
                                    return@use
                                }
                                val range = rangeHeader?.removePrefix("bytes=")
                                if (range != null) {
                                    val start = range.substringBefore('-').toIntOrNull()?.coerceIn(0, wavBytes.size - 1) ?: 0
                                    val end = range.substringAfter('-', "").toIntOrNull()?.coerceIn(start, wavBytes.size - 1) ?: (wavBytes.size - 1)
                                    val len = end - start + 1
                                    val header = "HTTP/1.1 206 Partial Content\r\nContent-Type: audio/wav\r\nAccept-Ranges: bytes\r\nContent-Range: bytes $start-$end/${wavBytes.size}\r\nContent-Length: $len\r\nConnection: close\r\n\r\n"
                                    out.write(header.toByteArray())
                                    out.write(wavBytes, start, len)
                                } else {
                                    val header = "HTTP/1.1 200 OK\r\nContent-Type: audio/wav\r\nAccept-Ranges: bytes\r\nContent-Length: ${wavBytes.size}\r\nConnection: close\r\n\r\n"
                                    out.write(header.toByteArray())
                                    out.write(wavBytes)
                                }
                            }
                            else -> {
                                out.write("HTTP/1.1 200 OK\r\nContent-Length: 2\r\nConnection: close\r\n\r\n{}".toByteArray())
                            }
                        }
                        out.flush()
                    }
                }
            }
        }
        try {
            block(port, failAudio)
        } finally {
            running.set(0)
            runCatching { server.close() }
            serverThread.join(1_000)
        }
    }

    private suspend fun waitUntil(timeoutMs: Long, condition: suspend () -> Boolean) {
        withTimeout(timeoutMs) {
            while (!condition()) delay(50)
        }
    }

    private fun isEmulator() =
        Build.HARDWARE in setOf("ranchu", "goldfish") || Build.PRODUCT.startsWith("sdk_") || Build.FINGERPRINT.contains("emulator")

    private fun silentWav(durationSec: Int): ByteArray {
        val sampleRate = 8000
        val dataSize = sampleRate * durationSec
        val out = ByteArrayOutputStream(44 + dataSize)
        fun leInt(v: Int) { out.write(v and 0xff); out.write((v shr 8) and 0xff); out.write((v shr 16) and 0xff); out.write((v shr 24) and 0xff) }
        fun leShort(v: Int) { out.write(v and 0xff); out.write((v shr 8) and 0xff) }
        out.write("RIFF".toByteArray())
        leInt(36 + dataSize)
        out.write("WAVEfmt ".toByteArray())
        leInt(16); leShort(1); leShort(1); leInt(sampleRate); leInt(sampleRate); leShort(1); leShort(8)
        out.write("data".toByteArray())
        leInt(dataSize)
        out.write(ByteArray(dataSize) { 0x80.toByte() })
        return out.toByteArray()
    }

    private companion object {
        const val TEST_BOOK_ID = 42
    }
}
