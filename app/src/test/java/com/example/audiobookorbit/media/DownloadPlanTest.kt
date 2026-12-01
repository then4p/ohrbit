package com.example.audiobookorbit.media

import com.example.audiobookorbit.data.AudiobookManifest
import com.example.audiobookorbit.data.BookTimeline
import com.example.audiobookorbit.data.ManifestAsset
import com.example.audiobookorbit.data.ManifestBook
import org.junit.Assert.assertEquals
import org.junit.Test

class DownloadPlanTest {
    private val mb = 1024L * 1024L

    private fun book(vararg sizesMb: Long, minutesEach: Long = 60) = BookTimeline(
        AudiobookManifest(
            revision = "1",
            book = ManifestBook(1, "Book"),
            assets = sizesMb.mapIndexed { i, size ->
                ManifestAsset("a$i", i, i, "mp3", durationMs = minutesEach * 60_000, sizeBytes = size * mb, etag = "e")
            },
        )
    )

    private fun ids(parts: List<DownloadPlan.Part>) = parts.map { it.asset.assetId + it.suffix }

    @Test fun `from the start, files download in order`() {
        assertEquals(listOf("a0", "a1", "a2"), ids(DownloadPlan.parts(book(10, 10, 10), 0)))
    }

    @Test fun `files from the current one onwards come first, earlier ones last`() {
        // 10 minutes into the second file: too early in it to be worth splitting.
        assertEquals(listOf("a1", "a2", "a0"), ids(DownloadPlan.parts(book(10, 10, 10), 70 * 60_000L)))
    }

    @Test fun `a single large file is split so the part ahead comes first`() {
        val parts = DownloadPlan.parts(book(100, minutesEach = 100), 50 * 60_000L)
        assertEquals(listOf("a0#head", "a0#ahead", "a0#behind"), ids(parts))
        val (head, ahead, behind) = parts
        // Head (2% of the file) covers the start, ahead runs to the end, behind fills the gap:
        // the whole file, no overlap.
        val headLen = 100 * mb / 50
        assertEquals(0L, head.offset); assertEquals(headLen, head.length)
        assertEquals(48 * mb, ahead.offset); assertEquals(100 * mb - 48 * mb, ahead.length)
        assertEquals(headLen, behind.offset); assertEquals(48 * mb - headLen, behind.length)
    }

    @Test fun `split current file sits between later files and earlier ones`() {
        val parts = DownloadPlan.parts(book(100, 100, 100), 90 * 60_000L) // 30 min into the second of three 1-hour files
        assertEquals(listOf("a1#head", "a1#ahead", "a2", "a0", "a1#behind"), ids(parts))
    }
}
