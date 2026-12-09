package com.ohrbit.app.media

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64

class EmbeddedCoverTest {
    private fun le32(v: Int) = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v).array()
    private fun be32(v: Int) = ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putInt(v).array()

    private fun flacPicture(type: Int, mime: String, data: ByteArray) = ByteArrayOutputStream().apply {
        write(be32(type)); write(be32(mime.length)); write(mime.toByteArray())
        write(be32(5)); write("cover".toByteArray())
        repeat(4) { write(be32(0)) } // width, height, depth, colours
        write(be32(data.size)); write(data)
    }.toByteArray()

    private fun opusTags(vararg comments: String) = ByteArrayOutputStream().apply {
        write("OpusTags".toByteArray())
        val vendor = "test".toByteArray()
        write(le32(vendor.size)); write(vendor)
        write(le32(comments.size))
        for (c in comments) { val b = c.toByteArray(Charsets.UTF_8); write(le32(b.size)); write(b) }
    }.toByteArray()

    private fun picture(type: Int, mime: String, data: ByteArray) =
        "METADATA_BLOCK_PICTURE=" + Base64.getEncoder().encodeToString(flacPicture(type, mime, data))

    /** An Ogg stream of [packets], at most [perPage] lacing values a page, as an Opus file lays them out. */
    private fun ogg(packets: List<ByteArray>, perPage: Int = 255): ByteArray {
        val out = ByteArrayOutputStream()
        for (p in packets) {
            val lacing = List(p.size / 255) { 255 } + (p.size % 255)
            var off = 0
            for (chunk in lacing.chunked(perPage)) {
                out.write("OggS".toByteArray()); out.write(ByteArray(22)); out.write(chunk.size)
                chunk.forEach { out.write(it) }
                val n = chunk.sum(); out.write(p, off, n); off += n
            }
        }
        return out.toByteArray()
    }

    private fun reader(file: ByteArray): (Long, Int) -> ByteArray? = { offset, length ->
        if (offset + length > file.size) null else file.copyOfRange(offset.toInt(), offset.toInt() + length)
    }

    @Test fun readsTheFrontCoverFromACommentPacketSpanningPages() {
        val avif = ByteArray(200_000) { (it * 31).toByte() }
        val tags = opusTags(
            "TITLE=Die Uhr im Wohnzimmer",
            "CHAPTER000=00:00:00.000", "chapter000name=Intro",
            picture(4, "image/png", byteArrayOf(1, 2, 3)), // back cover first
            "metadata_block_picture=" + Base64.getEncoder().encodeToString(flacPicture(3, "image/avif", avif)),
        )
        val file = ogg(listOf("OpusHead".toByteArray() + ByteArray(11), tags, ByteArray(300)), perPage = 40)
        val packet = EmbeddedCover.commentPacket(reader(file))!!
        assertArrayEquals(tags, packet)
        val pic = EmbeddedCover.picture(packet)!!
        assertEquals("image/avif", pic.mime)
        assertArrayEquals(avif, pic.bytes)
    }

    @Test fun takesAnyPictureWhenThereIsNoFrontCover() {
        val pic = EmbeddedCover.picture(opusTags(picture(0, "image/JPEG", byteArrayOf(9, 9))))!!
        assertEquals("image/jpeg", pic.mime)
        assertArrayEquals(byteArrayOf(9, 9), pic.bytes)
    }

    @Test fun readsVorbisCommentHeaders() {
        // Same layout after a different magic: 0x03 "vorbis" instead of "OpusTags".
        val tags = opusTags(picture(3, "image/png", byteArrayOf(7)))
        val vorbis = byteArrayOf(3) + "vorbis".toByteArray() + tags.copyOfRange(8, tags.size)
        assertArrayEquals(byteArrayOf(7), EmbeddedCover.picture(vorbis)!!.bytes)
    }

    @Test fun noCover() {
        assertNull(EmbeddedCover.picture(opusTags("TITLE=x", "ARTIST=y")))
        // A linked picture ("-->" MIME type) and a truncated block are skipped.
        assertNull(EmbeddedCover.picture(opusTags(picture(3, "-->", "http://x/y.jpg".toByteArray()))))
        val truncated = flacPicture(3, "image/png", ByteArray(100)).copyOf(60)
        assertNull(EmbeddedCover.picture(opusTags("METADATA_BLOCK_PICTURE=" + Base64.getEncoder().encodeToString(truncated))))
        // Not an Ogg file at all.
        assertNull(EmbeddedCover.commentPacket(reader(ByteArray(4096))))
    }
}
