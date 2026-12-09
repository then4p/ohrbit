package com.ohrbit.app.media

import android.net.Uri
import com.ohrbit.app.ProviderSpace
import com.ohrbit.app.data.Provider
import com.ohrbit.app.data.SessionStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

/**
 * Cover art kept inside an Ogg (Opus or Vorbis) file, for books whose server didn't extract one:
 * none of the supported servers read an embedded AVIF cover. The cover sits in the comment header,
 * base64 of a FLAC PICTURE block in METADATA_BLOCK_PICTURE, and is read through the stream cache,
 * so once seen it shows offline too. Android decodes JPEG, PNG, WebP and AVIF covers.
 */
object EmbeddedCover {
    class Picture(val mime: String, val bytes: ByteArray)

    /** Read size: a few requests cover a typical header with its cover. */
    private const val WINDOW = 256 * 1024
    /** Comment headers past this aren't worth reading for a cover. */
    private const val MAX_PACKET = 16 * 1024 * 1024
    private const val FRONT_COVER = 3L

    /** Books known to have no embedded cover, per provider, book and cover version. */
    private val none = ConcurrentHashMap.newKeySet<String>()

    /** URI handed to the media notification for an embedded cover; see [isUri] and [load]. */
    fun uri(provider: Provider, bookId: Int): Uri = Uri.parse("ohrbit-cover://${provider.id}/$bookId")
    fun isUri(uri: Uri) = uri.scheme == "ohrbit-cover"
    fun parseUri(uri: Uri): Pair<String, Int>? = uri.host?.let { p -> uri.lastPathSegment?.toIntOrNull()?.let { p to it } }

    /**
     * The cover inside [bookId]'s first audio file, or null if it isn't an Ogg file, has none, or
     * can't be read now.
     */
    suspend fun load(space: ProviderSpace, sessions: SessionStore, bookId: Int, version: String): Picture? {
        val key = "${space.provider.id}/$bookId/$version"
        if (key in none) return null
        val manifest = space.library.manifest(bookId, preferCache = true) ?: return null
        val asset = manifest.assets.minByOrNull { it.sequence } ?: return null
        if (!ReadAheadPlanner.isOgg(asset.format)) return null.also { none += key }
        val baseUrl = sessions.sessionFor(space.provider)?.baseUrl ?: return null
        val uri = Uri.parse(space.api.assetUrl(baseUrl, bookId, asset.assetId))
        return withContext(Dispatchers.IO) {
            val window = Window { offset, length -> RangeReader.read(space.caches, uri, asset.cacheKey, offset, length) }
            val packet = commentPacket(window::read) ?: return@withContext null // unreadable (offline?): try again later
            picture(packet).also { if (it == null) none += key }
        }
    }

    private class Window(private val fetch: (Long, Int) -> ByteArray?) {
        private var start = 0L
        private var buf = ByteArray(0)

        /** Exactly [length] bytes at [offset], or null at the end of the file or on a read error. */
        fun read(offset: Long, length: Int): ByteArray? {
            if (offset < start || offset + length > start + buf.size) {
                val got = fetch(offset, maxOf(length, WINDOW)) ?: return null
                start = offset; buf = got
                if (got.size < length) return null
            }
            val at = (offset - start).toInt()
            return buf.copyOfRange(at, at + length)
        }
    }

    /**
     * Reassembles an Ogg stream's second packet (the comment header), which may run over many pages.
     * [read] returns exactly the bytes asked for, or null.
     */
    fun commentPacket(read: (Long, Int) -> ByteArray?): ByteArray? {
        var offset = 0L
        var packetIndex = 0
        val out = java.io.ByteArrayOutputStream()
        repeat(4096) {
            val head = read(offset, 27) ?: return null
            if (String(head, 0, 4, Charsets.ISO_8859_1) != "OggS") return null
            val count = head[26].toInt() and 0xFF
            val lacing = read(offset + 27, count) ?: return null
            var body = offset + 27 + count
            for (l in lacing) {
                val len = l.toInt() and 0xFF
                if (packetIndex == 1 && len > 0) {
                    out.write(read(body, len) ?: return null)
                    if (out.size() > MAX_PACKET) return null
                }
                body += len
                if (len < 255) {
                    if (packetIndex == 1) return out.toByteArray()
                    packetIndex++
                }
            }
            offset = body
        }
        return null
    }

    /** The front cover (or else the first picture) in an Opus or Vorbis comment packet. */
    fun picture(packet: ByteArray): Picture? {
        val p = when {
            packet.startsWith("OpusTags") -> 8
            packet.size > 7 && packet[0].toInt() == 3 && String(packet, 1, 6, Charsets.ISO_8859_1) == "vorbis" -> 7
            else -> return null
        }
        var at = p
        fun le32(): Long? {
            if (at + 4 > packet.size) return null
            val v = (packet[at].toLong() and 0xFF) or ((packet[at + 1].toLong() and 0xFF) shl 8) or
                ((packet[at + 2].toLong() and 0xFF) shl 16) or ((packet[at + 3].toLong() and 0xFF) shl 24)
            at += 4
            return v
        }
        val vendor = le32() ?: return null
        at += vendor.toInt().coerceAtLeast(0)
        val count = le32() ?: return null
        var first: Picture? = null
        for (i in 0 until count) {
            val len = le32() ?: return null
            if (len < 0 || at + len > packet.size) return null
            val start = at
            at += len.toInt()
            val eq = (start until at).firstOrNull { packet[it] == '='.code.toByte() } ?: continue
            if (!String(packet, start, eq - start, Charsets.US_ASCII).equals("METADATA_BLOCK_PICTURE", ignoreCase = true)) continue
            val block = try {
                java.util.Base64.getMimeDecoder().decode(String(packet, eq + 1, at - eq - 1, Charsets.US_ASCII))
            } catch (e: IllegalArgumentException) {
                continue
            }
            val (type, pic) = flacPicture(block) ?: continue
            if (type == FRONT_COVER) return pic
            if (first == null) first = pic
        }
        return first
    }

    /** A FLAC PICTURE block's type and image; null for a linked (URL) picture or a malformed block. */
    fun flacPicture(b: ByteArray): Pair<Long, Picture>? {
        var at = 0
        fun be32(): Long? = if (at + 4 > b.size) null else readUInt32(b, at).also { at += 4 }
        val type = be32() ?: return null
        val mimeLen = be32()?.toInt() ?: return null
        if (mimeLen < 0 || at + mimeLen > b.size) return null
        val mime = String(b, at, mimeLen, Charsets.US_ASCII).lowercase()
        at += mimeLen
        if (!mime.startsWith("image/")) return null
        val descLen = be32()?.toInt() ?: return null
        if (descLen < 0 || at + descLen > b.size) return null
        at += descLen + 16 // description, then width, height, colour depth and colour count
        val dataLen = be32()?.toInt() ?: return null
        if (dataLen <= 0 || at + dataLen > b.size) return null
        return type to Picture(mime, b.copyOfRange(at, at + dataLen))
    }

    private fun ByteArray.startsWith(s: String) = size >= s.length && String(this, 0, s.length, Charsets.ISO_8859_1) == s
}

/** A Coil image request for the cover inside a book's audio file; see [EmbeddedCover]. */
data class EmbeddedCoverImage(val provider: Provider, val bookId: Int, val version: String)

/** Loads [EmbeddedCoverImage]s for Coil. Fails (so the generated cover stays) when there is none. */
class EmbeddedCoverFetcher(
    private val data: EmbeddedCoverImage,
    private val options: coil3.request.Options,
    private val container: com.ohrbit.app.AppContainer,
) : coil3.fetch.Fetcher {
    override suspend fun fetch(): coil3.fetch.FetchResult {
        val pic = EmbeddedCover.load(container.spaceFor(data.provider), container.sessions, data.bookId, data.version)
            ?: throw java.io.IOException("No embedded cover in book ${data.bookId}")
        return coil3.fetch.SourceFetchResult(
            source = coil3.decode.ImageSource(okio.Buffer().write(pic.bytes), options.fileSystem),
            mimeType = pic.mime,
            dataSource = coil3.decode.DataSource.DISK,
        )
    }

    class Factory(private val container: com.ohrbit.app.AppContainer) : coil3.fetch.Fetcher.Factory<EmbeddedCoverImage> {
        override fun create(data: EmbeddedCoverImage, options: coil3.request.Options, imageLoader: coil3.ImageLoader) =
            EmbeddedCoverFetcher(data, options, container)
    }

    /** Lets Coil keep decoded embedded covers in its memory cache. */
    class Keyer : coil3.key.Keyer<EmbeddedCoverImage> {
        override fun key(data: EmbeddedCoverImage, options: coil3.request.Options) = "embedded:${data.provider.id}:${data.bookId}:${data.version}"
    }
}
