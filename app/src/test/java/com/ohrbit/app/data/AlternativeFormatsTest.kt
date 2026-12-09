package com.ohrbit.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class AlternativeFormatsTest {
    private val min = 60_000L

    private fun asset(id: String, seq: Int, format: String, ms: Long, size: Long?) =
        ManifestAsset(id, seq, seq, format, ms, size, "e$id")

    private fun manifest(assets: List<ManifestAsset>, chapters: List<ManifestChapter>) =
        AudiobookManifest("rev1", ManifestBook(1, "Zwei Fassungen"), assets, chapters, assets.sumOf { it.durationMs ?: 0 })

    private fun quarters(assetId: String, offset: Long) = (0 until 4).map { i ->
        ManifestChapter("c$i", "Teil ${i + 1}", assetId, i, offset + i * 5 * min, offset + (i + 1) * 5 * min, i * 5 * min)
    }

    @Test fun keepsTheSmallerFileAndMovesTheChaptersOntoIt() {
        // As Audiobookshelf reports it: the M4B's chapters, then the Opus file appended as a second part.
        val m = manifest(
            listOf(asset("m4b", 0, "m4b", 20 * min, 9_885_328), asset("opus", 1, "opus", 20 * min + 6, 5_891_416)),
            quarters("m4b", 0),
        )
        val out = AlternativeFormats.pickSmallest(m)
        assertEquals(listOf("opus"), out.assets.map { it.assetId })
        assertEquals(0, out.assets[0].sequence)
        assertEquals(20 * min + 6, out.totalDurationMs)
        assertEquals("rev1", out.revision)
        assertEquals(listOf(0L, 5 * min, 10 * min, 15 * min), out.chapters.map { it.startMs })
        assertEquals(out.chapters.map { it.startMs }, out.chapters.map { it.assetOffsetMs })
        assertEquals(setOf("opus"), out.chapters.map { it.assetId }.toSet())
        assertEquals(listOf("Teil 1", "Teil 2", "Teil 3", "Teil 4"), out.chapters.map { it.title })
    }

    @Test fun prefersTheVersionWithMoreChapters() {
        // As BookOrbit reports it: four chapters in the M4B, one "file" chapter for the Opus part.
        val m = manifest(
            listOf(asset("m4b", 0, "m4b", 20 * min, 9_885_328), asset("opus", 1, "opus", 20 * min, 5_891_416)),
            quarters("m4b", 0) + ManifestChapter("f", "Zwei Fassungen", "opus", 4, 20 * min, 40 * min, 0),
        )
        assertEquals(4, AlternativeFormats.pickSmallest(m).chapters.size)
    }

    @Test fun keepsTheFirstVersionWhenItIsSmaller() {
        val m = manifest(
            listOf(asset("opus", 0, "opus", 20 * min - 293, 5_891_416), asset("m4b", 1, "m4b", 20 * min, 9_885_328)),
            emptyList(),
        )
        val out = AlternativeFormats.pickSmallest(m)
        assertEquals(listOf("opus"), out.assets.map { it.assetId })
        assertEquals(20 * min - 293, out.totalDurationMs)
    }

    @Test fun handlesVersionsMadeOfSeveralFiles() {
        // Three MP3 parts and one M4B of the same hour; the chapters come from the M4B.
        val mp3 = (0 until 3).map { asset("p$it", it, "mp3", 20 * min, 30_000_000) }
        val m = manifest(mp3 + asset("m4b", 3, "m4b", 60 * min, 60_000_000), listOf(
            ManifestChapter("a", "A", "m4b", 0, 60 * min, 85 * min, 0),
            ManifestChapter("b", "B", "m4b", 1, 85 * min, 120 * min, 25 * min),
        ))
        val out = AlternativeFormats.pickSmallest(m)
        assertEquals(listOf("m4b"), out.assets.map { it.assetId })
        assertEquals(listOf(0L, 25 * min), out.chapters.map { it.startMs })

        val bigM4b = manifest(mp3 + asset("m4b", 3, "m4b", 60 * min, 120_000_000), m.chapters)
        val parts = AlternativeFormats.pickSmallest(bigM4b)
        assertEquals(listOf("p0", "p1", "p2"), parts.assets.map { it.assetId })
        // B starts 25 min in: in the second part, 5 min into it.
        assertEquals("p1", parts.chapters[1].assetId)
        assertEquals(5 * min, parts.chapters[1].assetOffsetMs)
        assertEquals(25 * min, parts.chapters[1].startMs)
    }

    @Test fun leavesRealMultiFileBooksAlone() {
        // Different formats but different lengths: two halves of one book, not two versions.
        val halves = manifest(listOf(asset("a", 0, "mp3", 30 * min, 1), asset("b", 1, "m4a", 50 * min, 1)), emptyList())
        assertSame(halves, AlternativeFormats.pickSmallest(halves))
        // One format only.
        val parts = manifest(listOf(asset("a", 0, "mp3", 20 * min, 1), asset("b", 1, "mp3", 20 * min, 1)), emptyList())
        assertSame(parts, AlternativeFormats.pickSmallest(parts))
        // Unknown lengths.
        val unknown = manifest(listOf(asset("a", 0, "m4b", 0, 1), asset("b", 1, "opus", 0, 1)), emptyList())
        assertSame(unknown, AlternativeFormats.pickSmallest(unknown))
    }
}
