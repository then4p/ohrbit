package com.ohrbit.app.data

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.time.Instant

@OptIn(ExperimentalCoroutinesApi::class)
class ProgressConflictTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private class FakeApi : BackendApi {
        override val provider = Provider.BookOrbit
        var manifestResponse: AudiobookManifest? = null
        var serverState: PlaybackState? = null
        var putHandler: suspend (Int, PutPlaybackState) -> PlaybackState = { _, _ ->
            throw ApiException(409, "conflict")
        }

        override suspend fun serverInfo(baseUrl: String) = error("unused")
        override suspend fun signIn(baseUrl: String, username: String, password: String) = error("unused")
        override suspend fun logout() {}
        override suspend fun queryBooks(query: BookQuery) = error("unused")
        override suspend fun bookDetail(id: Int) = error("unused")
        override suspend fun manifest(bookId: Int) = manifestResponse ?: error("no manifest")
        override suspend fun playbackState(bookId: Int): PlaybackState? = serverState
        override suspend fun putPlaybackState(bookId: Int, state: PutPlaybackState) = putHandler(bookId, state)
        override suspend fun setReadStatus(bookId: Int, status: String) {}
        override suspend fun resetReadingState(bookId: Int) {}
        override suspend fun mediaOverlay(bookId: Int, fileId: Int) = error("unused")
        override suspend fun epubText(bookId: Int, fileId: Int, href: String) = error("unused")
        override fun refreshTokensBlocking(session: Session) = error("unused")
        override fun assetUrl(baseUrl: String, bookId: Int, assetId: String) = "$baseUrl/$bookId/$assetId"
        override fun coverUrl(bookId: Int, version: String, thumbnail: Boolean) = null
    }

    @Test
    fun `409 conflict with newer server position adopts server position locally`() = runTest {
        val api = FakeApi()
        val manifest = AudiobookManifest(
            revision = "rev-1",
            book = ManifestBook(id = 42, title = "Test Book"),
            assets = listOf(ManifestAsset(assetId = "a1", fileId = 1, sequence = 0, format = "m4b", durationMs = 120_000L, sizeBytes = 1024, etag = "e1")),
            totalDurationMs = 120_000L,
        )
        api.manifestResponse = manifest

        val library = LibraryRepository(tmp.newFolder("lib"), api, backgroundScope)
        // Cache the manifest so timeline is available locally.
        library.manifest(42)

        val progress = ProgressRepository(
            context = android.content.ContextWrapper(null),
            dir = tmp.newFolder("progress"),
            api = api,
            library = library,
            scope = backgroundScope,
            account = { "test-account" },
        )

        val timeline = BookTimeline(manifest)
        // Device A recorded 10s locally (dirty).
        progress.record(bookId = 42, timeline = timeline, assetIndex = 0, positionMs = 10_000L)
        val localBefore = progress.local(42)!!

        // Meanwhile Device B saved 50s to the server with a newer timestamp and revision 5.
        val newerCapturedAt = Instant.ofEpochMilli(localBefore.capturedAt + 60_000L).toString()
        api.serverState = PlaybackState(
            assetId = "a1",
            positionMs = 50_000L,
            capturedAt = newerCapturedAt,
            revision = 5,
            manifestRevision = "rev-1",
        )
        api.putHandler = { _, _ -> throw ApiException(409, "conflict") }

        val pushed = progress.push(42)
        assertEquals(true, pushed)

        val localAfter = progress.local(42)
        assertNotNull(localAfter)
        assertFalse("Position should be clean after resolving 409", localAfter!!.dirty)
        assertEquals("Server revision should be adopted", 5, localAfter.serverRevision)
        assertEquals("Server's newer positionMs should be adopted locally", 50_000L, localAfter.positionMs)
        assertEquals("Server's newer globalMs should be adopted locally", 50_000L, localAfter.globalMs)
    }

    @Test
    fun `409 conflict with newer local recorded in flight rebases and retries`() = runTest {
        val api = FakeApi()
        val manifest = AudiobookManifest(
            revision = "rev-1",
            book = ManifestBook(id = 42, title = "Test Book"),
            assets = listOf(ManifestAsset(assetId = "a1", fileId = 1, sequence = 0, format = "m4b", durationMs = 120_000L, sizeBytes = 1024, etag = "e1")),
            totalDurationMs = 120_000L,
        )
        api.manifestResponse = manifest

        val library = LibraryRepository(tmp.newFolder("lib"), api, backgroundScope)
        library.manifest(42)

        val progress = ProgressRepository(
            context = android.content.ContextWrapper(null),
            dir = tmp.newFolder("progress"),
            api = api,
            library = library,
            scope = backgroundScope,
            account = { "test-account" },
        )

        val timeline = BookTimeline(manifest)
        progress.record(bookId = 42, timeline = timeline, assetIndex = 0, positionMs = 10_000L)
        val localBefore = progress.local(42)!!

        val serverCapturedAt = Instant.ofEpochMilli(localBefore.capturedAt + 60_000L).toString()
        api.serverState = PlaybackState(
            assetId = "a1",
            positionMs = 50_000L,
            capturedAt = serverCapturedAt,
            revision = 5,
            manifestRevision = "rev-1",
        )

        val seenStates = mutableListOf<PutPlaybackState>()
        api.putHandler = { _, state ->
            seenStates += state
            if (seenStates.size == 1) {
                // While the first push is in flight and about to hit 409, the listener seeks locally.
                progress.record(bookId = 42, timeline = timeline, assetIndex = 0, positionMs = 25_000L)
                throw ApiException(409, "conflict")
            }
            PlaybackState(
                assetId = state.assetId,
                positionMs = state.positionMs,
                capturedAt = state.capturedAt,
                revision = 6,
                manifestRevision = state.manifestRevision,
            )
        }

        val pushed = progress.push(42)
        assertTrue("push should succeed after rebasing and retrying the newer local position", pushed)
        assertEquals(2, seenStates.size)
        assertEquals(10_000L, seenStates[0].positionMs)
        assertEquals(0, seenStates[0].baseRevision)
        assertEquals(25_000L, seenStates[1].positionMs)
        assertEquals(5, seenStates[1].baseRevision)
        assertNotEquals(seenStates[0].operationId, seenStates[1].operationId)

        val localAfter = progress.local(42)!!
        assertFalse(localAfter.dirty)
        assertEquals(6, localAfter.serverRevision)
        assertEquals(25_000L, localAfter.positionMs)
    }

    @Test
    fun `409 conflict with newer local recorded in flight returns false when retry fails`() = runTest {
        val api = FakeApi()
        val manifest = AudiobookManifest(
            revision = "rev-1",
            book = ManifestBook(id = 42, title = "Test Book"),
            assets = listOf(ManifestAsset(assetId = "a1", fileId = 1, sequence = 0, format = "m4b", durationMs = 120_000L, sizeBytes = 1024, etag = "e1")),
            totalDurationMs = 120_000L,
        )
        api.manifestResponse = manifest

        val library = LibraryRepository(tmp.newFolder("lib"), api, backgroundScope)
        library.manifest(42)

        val progress = ProgressRepository(
            context = android.content.ContextWrapper(null),
            dir = tmp.newFolder("progress"),
            api = api,
            library = library,
            scope = backgroundScope,
            account = { "test-account" },
        )

        val timeline = BookTimeline(manifest)
        progress.record(bookId = 42, timeline = timeline, assetIndex = 0, positionMs = 10_000L)
        val localBefore = progress.local(42)!!

        api.serverState = PlaybackState(
            assetId = "a1",
            positionMs = 50_000L,
            capturedAt = Instant.ofEpochMilli(localBefore.capturedAt + 60_000L).toString(),
            revision = 5,
            manifestRevision = "rev-1",
        )

        var attempts = 0
        api.putHandler = { _, _ ->
            attempts++
            if (attempts == 1) {
                progress.record(bookId = 42, timeline = timeline, assetIndex = 0, positionMs = 25_000L)
                throw ApiException(409, "conflict")
            }
            throw IOException("offline")
        }

        val pushed = progress.push(42)
        assertFalse("push should return false so pushOrSchedule schedules a retry", pushed)
        val localAfter = progress.local(42)!!
        assertTrue("rebased newer local position must stay dirty", localAfter.dirty)
        assertEquals(5, localAfter.serverRevision)
        assertEquals(25_000L, localAfter.positionMs)
    }

    @Test
    fun `409 conflict with unknown server assetId keeps local position without mixing fields`() = runTest {
        val api = FakeApi()
        val manifest = AudiobookManifest(
            revision = "rev-1",
            book = ManifestBook(id = 42, title = "Test Book"),
            assets = listOf(ManifestAsset(assetId = "a1", fileId = 1, sequence = 0, format = "m4b", durationMs = 120_000L, sizeBytes = 1024, etag = "e1")),
            totalDurationMs = 120_000L,
        )
        api.manifestResponse = manifest

        val library = LibraryRepository(tmp.newFolder("lib"), api, backgroundScope)
        library.manifest(42)

        val progress = ProgressRepository(
            context = android.content.ContextWrapper(null),
            dir = tmp.newFolder("progress"),
            api = api,
            library = library,
            scope = backgroundScope,
            account = { "test-account" },
        )

        val timeline = BookTimeline(manifest)
        progress.record(bookId = 42, timeline = timeline, assetIndex = 0, positionMs = 10_000L)
        val localBefore = progress.local(42)!!

        api.serverState = PlaybackState(
            assetId = "unknown-asset",
            positionMs = 50_000L,
            capturedAt = Instant.ofEpochMilli(localBefore.capturedAt + 60_000L).toString(),
            revision = 5,
            manifestRevision = "rev-2",
        )
        api.putHandler = { _, _ -> throw ApiException(409, "conflict") }

        assertTrue(progress.push(42))
        val localAfter = progress.local(42)!!
        assertFalse(localAfter.dirty)
        assertEquals(5, localAfter.serverRevision)
        assertEquals("a1", localAfter.assetId)
        assertEquals(10_000L, localAfter.positionMs)
        assertEquals(10_000L, localAfter.globalMs)
        assertEquals(120_000L, localAfter.totalMs)
    }

    @Test
    fun `409 conflict with missing cached manifest keeps local position without mixing fields`() = runTest {
        val api = FakeApi()
        val manifest = AudiobookManifest(
            revision = "rev-1",
            book = ManifestBook(id = 42, title = "Test Book"),
            assets = listOf(ManifestAsset(assetId = "a1", fileId = 1, sequence = 0, format = "m4b", durationMs = 120_000L, sizeBytes = 1024, etag = "e1")),
            totalDurationMs = 120_000L,
        )
        // Intentionally do not cache manifest in library.
        val library = LibraryRepository(tmp.newFolder("lib"), api, backgroundScope)
        val progress = ProgressRepository(
            context = android.content.ContextWrapper(null),
            dir = tmp.newFolder("progress"),
            api = api,
            library = library,
            scope = backgroundScope,
            account = { "test-account" },
        )

        val timeline = BookTimeline(manifest)
        progress.record(bookId = 42, timeline = timeline, assetIndex = 0, positionMs = 10_000L)
        val localBefore = progress.local(42)!!

        api.serverState = PlaybackState(
            assetId = "a2",
            positionMs = 50_000L,
            capturedAt = Instant.ofEpochMilli(localBefore.capturedAt + 60_000L).toString(),
            revision = 5,
            manifestRevision = "rev-1",
        )
        api.putHandler = { _, _ -> throw ApiException(409, "conflict") }

        assertTrue(progress.push(42))
        val localAfter = progress.local(42)!!
        assertFalse(localAfter.dirty)
        assertEquals(5, localAfter.serverRevision)
        assertEquals("a1", localAfter.assetId)
        assertEquals(10_000L, localAfter.positionMs)
        assertEquals(10_000L, localAfter.globalMs)
        assertEquals(120_000L, localAfter.totalMs)
    }
}
