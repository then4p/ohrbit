package com.ohrbit.app.media

import com.ohrbit.app.data.AudiobookManifest
import com.ohrbit.app.data.BookTimeline
import com.ohrbit.app.data.ManifestAsset
import com.ohrbit.app.data.ManifestBook
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReadAheadPlannerTest {
    private val mb = 1024L * 1024L
    private val minute = 60_000L

    private fun book(format: String, vararg sizesMb: Long) = BookTimeline(
        AudiobookManifest(
            revision = "1",
            book = ManifestBook(1, "Book"),
            assets = sizesMb.mapIndexed { i, size ->
                ManifestAsset("a$i", i, i, format, durationMs = 60 * minute, sizeBytes = size * mb, etag = "e")
            },
        )
    )

    private fun plan(timeline: BookTimeline, positionMs: Long, headBytes: Map<Int, Long> = emptyMap()) =
        ReadAheadPlanner.plan(timeline, 0, positionMs, 30 * minute, 1024 * mb, headBytes = headBytes)

    @Test fun `starting partway into an mp3 also keeps the start of the file`() {
        val ranges = plan(book("mp3", 60), positionMs = 30 * minute)
        val head = ranges.first()
        assertEquals(0L, head.start)
        assertEquals(ReadAheadPlanner.DEFAULT_HEAD_BYTES, head.end)
        assertTrue("the window after the playhead follows", ranges.drop(1).all { it.start > head.end })
    }

    @Test fun `the measured header size replaces the default`() {
        val ranges = plan(book("mp3", 60), positionMs = 30 * minute, headBytes = mapOf(0 to 3 * mb))
        assertEquals(3 * mb, ranges.first().end)
    }

    @Test fun `a header is never longer than the file`() {
        val ranges = plan(book("flac", 60), positionMs = 30 * minute, headBytes = mapOf(0 to 500 * mb))
        assertEquals(60 * mb, ranges.first().end)
    }

    @Test fun `starting at the beginning needs no extra header range`() {
        val ranges = plan(book("mp3", 60), positionMs = 0)
        assertEquals(1, ranges.size)
        assertEquals(0L, ranges.single().start)
    }

    @Test fun `later files start at their beginning so need no extra header range`() {
        val ranges = ReadAheadPlanner.plan(book("mp3", 60, 60), 0, 0, 120 * minute, 1024 * mb)
        assertEquals(listOf(0 to 0L, 1 to 0L), ranges.map { it.assetIndex to it.start })
    }

    @Test fun `mp4 files keep their index ranges, not a plain header`() {
        val ranges = ReadAheadPlanner.plan(book("m4b", 60), 0, 30 * minute, 30 * minute, 1024 * mb, indexes = mapOf(0 to (100L..199L)))
        assertEquals(CacheRange(0, 100, 200), ranges[0])
        assertEquals(CacheRange(0, 0, 64 * 1024), ranges[1])
    }
}

class AudioHeadTest {
    private val kb = 1024L

    /** A fake file made of [bytes] followed by zeros up to [size]. */
    private fun reader(bytes: ByteArray, size: Long = 100 * 1024 * kb): (Long, Int) -> ByteArray? = { offset, length ->
        when {
            offset >= size -> ByteArray(0)
            else -> ByteArray(minOf(length.toLong(), size - offset).toInt()) { i -> bytes.getOrElse((offset + i).toInt()) { 0 } }
        }
    }

    private fun id3(tagSize: Int, flags: Int = 0): ByteArray = byteArrayOf(
        'I'.code.toByte(), 'D'.code.toByte(), '3'.code.toByte(), 4, 0, flags.toByte(),
        ((tagSize shr 21) and 0x7F).toByte(), ((tagSize shr 14) and 0x7F).toByte(), ((tagSize shr 7) and 0x7F).toByte(), (tagSize and 0x7F).toByte(),
    )

    @Test fun `an mp3 without a tag gets the default minimum`() {
        assertEquals(ReadAheadPlanner.DEFAULT_HEAD_BYTES, AudioHead.headBytes(100 * kb * kb, reader(ByteArray(0))))
    }

    @Test fun `an id3 tag with cover art is covered in full plus the first frames`() {
        val tagSize = (3 * kb * kb).toInt()
        val expected = 10 + tagSize + 64 * kb
        assertEquals(expected, AudioHead.headBytes(100 * kb * kb, reader(id3(tagSize))))
    }

    @Test fun `an id3 footer is counted`() {
        val tagSize = (2 * kb * kb).toInt()
        assertEquals(10 + tagSize + 10 + 64 * kb, AudioHead.headBytes(100 * kb * kb, reader(id3(tagSize, flags = 0x10))))
    }

    @Test fun `an invalid id3 size is ignored`() {
        val broken = id3(0).also { it[6] = 0xFF.toByte() }
        assertEquals(ReadAheadPlanner.DEFAULT_HEAD_BYTES, AudioHead.headBytes(100 * kb * kb, reader(broken)))
    }

    @Test fun `flac metadata blocks are walked to the last one`() {
        val flac = "fLaC".toByteArray(Charsets.ISO_8859_1) +
            byteArrayOf(0x00, 0x00, 0x00, 0x22) + ByteArray(0x22) + // STREAMINFO, 34 bytes
            byteArrayOf(0x86.toByte(), 0x00, 0x00, 0x00) + ByteArray(0) // last block: a 0-byte one
        val head = AudioHead.headBytes(100 * kb * kb, reader(flac))!!
        assertEquals(ReadAheadPlanner.DEFAULT_HEAD_BYTES, head) // small metadata: the default minimum wins
    }

    @Test fun `a large flac picture block is covered`() {
        val pictureLength = (5 * kb * kb).toInt()
        val flac = "fLaC".toByteArray(Charsets.ISO_8859_1) +
            byteArrayOf(0x84.toByte(), ((pictureLength shr 16) and 0xFF).toByte(), ((pictureLength shr 8) and 0xFF).toByte(), (pictureLength and 0xFF).toByte())
        assertEquals(4 + 4 + pictureLength + 64 * kb, AudioHead.headBytes(100 * kb * kb, reader(flac)))
    }

    @Test fun `the header never exceeds the file`() {
        assertEquals(200 * kb, AudioHead.headBytes(200 * kb, reader(id3(10 * kb.toInt() * 1024), size = 200 * kb)))
    }

    @Test fun `an unreadable file gives no answer`() {
        assertNull(AudioHead.headBytes(100 * kb * kb) { _, _ -> null })
    }
}
