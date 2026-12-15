package com.ohrbit.app.data

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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

    private fun testManifest() = AudiobookManifest(
        revision = "rev-1",
        book = ManifestBook(id = 42, title = "Test Book"),
        assets = listOf(ManifestAsset(assetId = "a1", fileId = 1, sequence = 0, format = "m4b", durationMs = 1_800_000L, sizeBytes = 1024, etag = "e1")),
        chapters = listOf(
            ManifestChapter(id = "c7", title = "Chapter 7", assetId = "a1", sequence = 0, assetOffsetMs = 0L, startMs = 0L, endMs = 900_000L),
            ManifestChapter(id = "c8", title = "Chapter 8", assetId = "a1", sequence = 1, assetOffsetMs = 900_000L, startMs = 900_000L, endMs = 1_800_000L),
        ),
        totalDurationMs = 1_800_000L,
    )

    @Test
    fun `409 conflict with divergent server position raises conflict instead of silently overwriting`() = runTest {
        val api = FakeApi()
        val manifest = testManifest()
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
        // Device A is at Chapter 8 (15:00), dirty.
        progress.record(bookId = 42, timeline = timeline, assetIndex = 0, positionMs = 900_000L)
        val localBefore = progress.local(42)!!

        // Server has an earlier position (00:30 in Chapter 7) with a newer timestamp and revision 5.
        val newerCapturedAt = Instant.ofEpochMilli(localBefore.capturedAt + 60_000L).toString()
        api.serverState = PlaybackState(
            assetId = "a1",
            positionMs = 30_000L,
            capturedAt = newerCapturedAt,
            revision = 5,
            manifestRevision = "rev-1",
        )
        api.putHandler = { _, _ -> throw ApiException(409, "conflict") }

        assertTrue(progress.push(42))

        // Local position must NOT have been silently overwritten.
        val localAfter = progress.local(42)!!
        assertEquals(900_000L, localAfter.positionMs)
        assertTrue(localAfter.dirty)

        // A conflict must be pending for the user.
        val conflict = progress.conflicts.value[42]
        assertNotNull("Expected a pending conflict", conflict)
        assertEquals("Test Book", conflict!!.bookTitle)
        assertEquals(900_000L, conflict.local.globalMs)
        assertEquals(30_000L, conflict.serverGlobalMs)
        assertEquals("Chapter 8", conflict.localChapter)
        assertEquals("Chapter 7", conflict.serverChapter)
    }

    @Test
    fun `resolving conflict with Server adopts server position and clears conflict`() = runTest {
        val api = FakeApi()
        val manifest = testManifest()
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
        progress.record(bookId = 42, timeline = timeline, assetIndex = 0, positionMs = 900_000L)
        val localBefore = progress.local(42)!!
        api.serverState = PlaybackState(
            assetId = "a1",
            positionMs = 30_000L,
            capturedAt = Instant.ofEpochMilli(localBefore.capturedAt + 60_000L).toString(),
            revision = 5,
            manifestRevision = "rev-1",
        )
        api.putHandler = { _, _ -> throw ApiException(409, "conflict") }

        progress.push(42)
        assertNotNull(progress.conflicts.value[42])

        val resolved = progress.resolveConflict(42, ConflictChoice.Server)!!
        assertNull(progress.conflicts.value[42])
        assertFalse(resolved.dirty)
        assertEquals(5, resolved.serverRevision)
        assertEquals(30_000L, resolved.positionMs)
        assertEquals(30_000L, resolved.globalMs)
    }

    @Test
    fun `resolving conflict with Local rebases onto server revision and pushes`() = runTest {
        val api = FakeApi()
        val manifest = testManifest()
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
        progress.record(bookId = 42, timeline = timeline, assetIndex = 0, positionMs = 900_000L)
        val localBefore = progress.local(42)!!
        api.serverState = PlaybackState(
            assetId = "a1",
            positionMs = 30_000L,
            capturedAt = Instant.ofEpochMilli(localBefore.capturedAt + 60_000L).toString(),
            revision = 5,
            manifestRevision = "rev-1",
        )

        val seenPuts = mutableListOf<PutPlaybackState>()
        api.putHandler = { _, state ->
            seenPuts += state
            if (seenPuts.size == 1) throw ApiException(409, "conflict")
            PlaybackState(
                assetId = state.assetId,
                positionMs = state.positionMs,
                capturedAt = state.capturedAt,
                revision = 6,
                manifestRevision = state.manifestRevision,
            )
        }

        progress.push(42)
        assertNotNull(progress.conflicts.value[42])

        progress.resolveConflict(42, ConflictChoice.Local)
        assertNull(progress.conflicts.value[42])
        assertEquals(2, seenPuts.size)
        assertEquals(5, seenPuts[1].baseRevision)
        assertEquals(900_000L, seenPuts[1].positionMs)
        assertNotEquals(seenPuts[0].operationId, seenPuts[1].operationId)

        val localAfter = progress.local(42)!!
        assertFalse(localAfter.dirty)
        assertEquals(6, localAfter.serverRevision)
        assertEquals(900_000L, localAfter.positionMs)
    }

    @Test
    fun `resolveStart raises conflict when server differs by more than tolerance instead of silently rewinding`() = runTest {
        val api = FakeApi()
        val manifest = testManifest()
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
        // Simulate local position synced earlier at Chapter 8 (15:00), rev 4.
        val localAt = System.currentTimeMillis() - 3_600_000L
        progress.restoreLocal(
            42,
            LocalPosition(
                bookId = 42,
                assetId = "a1",
                positionMs = 900_000L,
                globalMs = 900_000L,
                totalMs = 1_800_000L,
                capturedAt = localAt,
                manifestRevision = "rev-1",
                serverRevision = 4,
                dirty = false,
            ),
        )
        // Server now has an earlier position (Chapter 7, 00:30) with a newer timestamp and rev 5.
        api.serverState = PlaybackState(
            assetId = "a1",
            positionMs = 30_000L,
            capturedAt = Instant.ofEpochMilli(localAt + 60_000L).toString(),
            revision = 5,
            manifestRevision = "rev-1",
        )

        val start = progress.resolveStart(42, timeline, timeoutMs = 1_000)
        assertEquals("Should stay at local position until user chooses", 900_000L, start?.globalMs)
        val conflict = progress.conflicts.value[42]
        assertNotNull(conflict)
        assertEquals(900_000L, conflict!!.local.globalMs)
        assertEquals(30_000L, conflict.serverGlobalMs)
    }

    @Test
    fun `resolveStart does not raise conflict for unpushed offline progress when server has not moved`() = runTest {
        val api = FakeApi()
        val manifest = testManifest()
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
        val serverAt = System.currentTimeMillis() - 60_000L
        api.serverState = PlaybackState(
            assetId = "a1",
            positionMs = 30_000L,
            capturedAt = Instant.ofEpochMilli(serverAt).toString(),
            revision = 4,
            manifestRevision = "rev-1",
        )
        // User listened offline from rev 4 -> 15:00 (dirty = true, serverRevision = 4, newer capturedAt).
        progress.restoreLocal(
            42,
            LocalPosition(
                bookId = 42,
                assetId = "a1",
                positionMs = 900_000L,
                globalMs = 900_000L,
                totalMs = 1_800_000L,
                capturedAt = serverAt + 30_000L,
                manifestRevision = "rev-1",
                serverRevision = 4,
                dirty = true,
            ),
        )

        val start = progress.resolveStart(42, timeline, timeoutMs = 1_000)
        assertEquals(900_000L, start?.globalMs)
        assertNull("Unpushed offline progress on unchanged server is not a conflict", progress.conflicts.value[42])
    }

    @Test
    fun `409 conflict with unknown server assetId keeps local position without mixing fields`() = runTest {
        val api = FakeApi()
        val manifest = testManifest()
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
        assertNull(progress.conflicts.value[42])
    }

    @Test
    fun `409 conflict with missing cached manifest keeps local position without mixing fields`() = runTest {
        val api = FakeApi()
        val manifest = testManifest()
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
        assertNull(progress.conflicts.value[42])
    }

    // --- ProgressMerge.decide: revisions, never clocks, say who moved -------------------------------

    private fun pos(globalMs: Long, rev: Int, dirty: Boolean, capturedAt: Long = 0L) = LocalPosition(
        bookId = 42, assetId = "a1", positionMs = globalMs, globalMs = globalMs, totalMs = 1_800_000L,
        capturedAt = capturedAt, manifestRevision = "rev-1", serverRevision = rev, dirty = dirty,
    )

    private fun server(globalMs: Long, rev: Int, capturedAt: Long = 0L) =
        PlaybackState(assetId = "a1", positionMs = globalMs, capturedAt = Instant.ofEpochMilli(capturedAt).toString(), revision = rev, manifestRevision = "rev-1")

    private fun decide(local: LocalPosition, s: PlaybackState) = ProgressMerge.decide(local, s, s.positionMs)

    @Test
    fun `decide - within tolerance is a match whoever moved`() {
        assertEquals(ProgressMerge.Decision.Match, decide(pos(100_000, 1, dirty = true), server(108_000, 2)))
    }

    @Test
    fun `decide - server unchanged keeps local, dirty or not`() {
        assertEquals(ProgressMerge.Decision.KeepLocal, decide(pos(900_000, 4, dirty = true), server(30_000, 4)))
        assertEquals(ProgressMerge.Decision.KeepLocal, decide(pos(900_000, 4, dirty = false), server(30_000, 4)))
    }

    @Test
    fun `decide - handoff to a device that listened further is silent`() {
        assertEquals(ProgressMerge.Decision.AdoptServer, decide(pos(30_000, 4, dirty = false), server(900_000, 5)))
    }

    @Test
    fun `decide - server going back is never silent`() {
        assertEquals(ProgressMerge.Decision.Conflict, decide(pos(900_000, 4, dirty = false), server(30_000, 5)))
    }

    @Test
    fun `decide - both moved asks, whichever is ahead`() {
        assertEquals(ProgressMerge.Decision.Conflict, decide(pos(900_000, 4, dirty = true), server(30_000, 5)))
        assertEquals(ProgressMerge.Decision.Conflict, decide(pos(30_000, 4, dirty = true), server(900_000, 5)))
    }

    @Test
    fun `decide - ignores timestamps, so a skewed server clock changes nothing`() {
        val now = 1_800_000_000_000L
        // Server clock an hour ahead and an older position: still only the revision counts.
        assertEquals(ProgressMerge.Decision.KeepLocal, decide(pos(900_000, 4, dirty = true, capturedAt = now), server(30_000, 4, capturedAt = now + 3_600_000)))
        // Phone clock an hour ahead: the other device's further progress is still followed.
        assertEquals(ProgressMerge.Decision.AdoptServer, decide(pos(30_000, 4, dirty = false, capturedAt = now + 3_600_000), server(900_000, 5, capturedAt = now)))
    }

    @Test
    fun `resolveStart follows another device that listened further without asking`() = runTest {
        val api = FakeApi()
        val manifest = testManifest()
        api.manifestResponse = manifest
        val library = LibraryRepository(tmp.newFolder("lib"), api, backgroundScope)
        library.manifest(42)
        val progress = ProgressRepository(android.content.ContextWrapper(null), tmp.newFolder("progress"), api, library, backgroundScope) { "test-account" }

        progress.restoreLocal(42, pos(30_000, 4, dirty = false))
        api.serverState = server(900_000, 5)

        val start = progress.resolveStart(42, BookTimeline(manifest), timeoutMs = 1_000)
        assertEquals(900_000L, start?.globalMs)
        assertNull(progress.conflicts.value[42])
        val local = progress.local(42)!!
        assertFalse(local.dirty)
        assertEquals(5, local.serverRevision)
    }

    @Test
    fun `pending conflict holds back pushes until the listener chooses, then pushes their choice`() = runTest {
        val api = FakeApi()
        val manifest = testManifest()
        api.manifestResponse = manifest
        val library = LibraryRepository(tmp.newFolder("lib"), api, backgroundScope)
        library.manifest(42)
        val progress = ProgressRepository(android.content.ContextWrapper(null), tmp.newFolder("progress"), api, library, backgroundScope) { "test-account" }

        progress.restoreLocal(42, pos(900_000, 4, dirty = true))
        api.serverState = server(30_000, 5)
        progress.resolveStart(42, BookTimeline(manifest), timeoutMs = 1_000)
        assertNotNull(progress.conflicts.value[42])

        val puts = mutableListOf<PutPlaybackState>()
        api.putHandler = { _, s -> puts += s; PlaybackState(s.assetId, s.positionMs, capturedAt = s.capturedAt, revision = 6, manifestRevision = "rev-1") }
        progress.push(42)
        assertTrue("nothing sent while undecided", puts.isEmpty())

        progress.resolveConflict(42, ConflictChoice.Local)
        assertEquals(1, puts.size)
        assertEquals(900_000L, puts[0].positionMs)
        assertEquals("based on the server revision the listener saw", 5, puts[0].baseRevision)
        assertFalse(progress.local(42)!!.dirty)
    }
}
