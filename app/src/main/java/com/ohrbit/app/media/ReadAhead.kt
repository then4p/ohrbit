@file:androidx.annotation.OptIn(UnstableApi::class)

package com.ohrbit.app.media

import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.common.C
import com.ohrbit.app.data.BookTimeline
import com.ohrbit.app.data.ReadAhead
import com.ohrbit.app.data.SettingsStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import java.io.IOException

/** A byte range of one asset to keep on disk. */
data class CacheRange(val assetIndex: Int, val start: Long, val end: Long) {
    val length: Long get() = end - start
}

object ReadAheadPlanner {
    const val UNLIMITED = Long.MAX_VALUE
    private const val MARGIN = 256L * 1024
    private const val HEAD_BYTES = 1L * 1024 * 1024
    /** Covers the tags and format headers of files whose real header size couldn't be read. */
    const val DEFAULT_HEAD_BYTES = 1L * 1024 * 1024

    /**
     * Byte ranges to cache so that [windowMs] of audio after the playhead survives a dropped
     * connection, in priority order. Byte offsets are estimated from each file's average bitrate
     * with a safety margin, which is accurate enough for audiobooks' near-constant bitrates.
     *
     * MP4-family files (m4b/m4a) can't start playing until the player has read their index (the
     * "moov" box), which for a long book is many megabytes, at either the start or the end of the
     * file. When [indexes] knows where it is, exactly that range is cached first; otherwise a
     * generous guess at both ends is. Either way the book also reopens offline after a restart.
     *
     * Every other format needs the start of the file before it can seek (an MP3's tags and Xing
     * header, a FLAC's metadata), so [headBytes] says how much of it to keep when playback
     * begins partway into a file, as it does when resuming. Without it the player would wait
     * forever for bytes the window never covered.
     */
    fun plan(
        timeline: BookTimeline, assetIndex: Int, positionMs: Long, windowMs: Long, byteBudget: Long,
        indexes: Map<Int, LongRange> = emptyMap(),
        headBytes: Map<Int, Long> = emptyMap(),
    ): List<CacheRange> {
        val ranges = mutableListOf<CacheRange>()
        var remainingMs = windowMs
        var budget = byteBudget
        var i = assetIndex
        var fromMs = positionMs
        while (i < timeline.assets.size && remainingMs > 0 && budget > 0) {
            val asset = timeline.assets[i]
            val size = asset.sizeBytes
            val duration = timeline.durations[i]
            if (size == null || size <= 0) { i++; fromMs = 0; continue }
            val bytesPerMs = if (duration > 0) size.toDouble() / duration else 0.0
            fun byteAt(ms: Long) = if (bytesPerMs == 0.0) 0L else (ms * bytesPerMs).toLong()

            if (isMp4(asset.format)) {
                val index = indexes[i]
                if (index != null) {
                    ranges += CacheRange(i, index.first, index.last + 1)
                    ranges += CacheRange(i, 0, minOf(64L * 1024, size)) // the "ftyp" box and friends
                } else {
                    val tail = maxOf(4L * 1024 * 1024, size / 50).coerceAtMost(size)
                    ranges += CacheRange(i, size - tail, size)
                    ranges += CacheRange(i, 0, maxOf(HEAD_BYTES, size / 50).coerceAtMost(size))
                }
            }

            val start = (byteAt(fromMs) - MARGIN).coerceIn(0, size)
            if (!isMp4(asset.format) && start > 0) {
                val head = (headBytes[i] ?: DEFAULT_HEAD_BYTES).coerceAtMost(size)
                if (head > 0) ranges += CacheRange(i, 0, head)
            }
            // An Ogg file's last page gives the player its duration, and it reads that page
            // before it plays or seeks once the file's length is known (see MediaCaches.rememberLengths).
            if (isOgg(asset.format)) {
                val tail = oggTail(size)
                if (tail > 0) ranges += CacheRange(i, size - tail, size)
            }
            val msLeftInAsset = (duration - fromMs).coerceAtLeast(0)
            val endMs = if (remainingMs == UNLIMITED || remainingMs >= msLeftInAsset) duration else fromMs + remainingMs
            var end = if (endMs >= duration || bytesPerMs == 0.0) size else (byteAt(endMs) + MARGIN).coerceAtMost(size)
            if (end - start > budget) end = start + budget
            if (end > start) {
                ranges += CacheRange(i, start, end)
                budget -= end - start
            }
            if (remainingMs != UNLIMITED) remainingMs -= msLeftInAsset
            i++
            fromMs = 0
        }
        return ranges
    }

    fun isMp4(format: String) = format.lowercase() in setOf("m4b", "m4a", "mp4", "aac")

    fun isOgg(format: String) = format.lowercase() in setOf("ogg", "oga", "opus")

    /** Formats the player can only seek in when it knows the file's length (see [MediaCaches.rememberLengths]). */
    fun needsLength(format: String) = isOgg(format) || format.lowercase() == "flac"

    /** Bytes at the end of an Ogg file that hold its last page: two of the largest possible pages. */
    fun oggTail(size: Long): Long = minOf(size, 2L * OGG_MAX_PAGE)

    private const val OGG_MAX_PAGE = 65_307L
}

/**
 * While a book plays, keeps the audio ahead of the playhead in the stream cache. Restarts on
 * seeks, track changes, settings changes and when the network comes back.
 */
class ReadAheadCacher(
    private val caches: MediaCaches,
    private val settings: SettingsStore,
    private val connectivity: Connectivity,
    private val scope: CoroutineScope,
) {
    private var job: Job? = null
    private val _active = MutableStateFlow(false)
    val active: StateFlow<Boolean> = _active.asStateFlow()

    fun stop() {
        job?.cancel()
        job = null
        _active.value = false
    }

    /**
     * How far ahead to save, and how low the saved audio may run before topping it up. Filling in
     * batches (rather than trickling) leaves long stretches with no traffic to the server, which
     * lets the radio sleep and the server rest.
     */
    data class Policy(val windowMs: Long, val refillBelowMs: Long)

    fun policy(): Policy {
        val net = connectivity.state.value
        return when (settings.current.readAhead) {
            ReadAhead.WholeBook -> Policy(ReadAheadPlanner.UNLIMITED, ReadAheadPlanner.UNLIMITED)
            ReadAhead.Minimal -> Policy(30 * MINUTE, 20 * MINUTE)
            ReadAhead.Smart -> if (net.unmetered) Policy(120 * MINUTE, 90 * MINUTE) else Policy(30 * MINUTE, 20 * MINUTE)
        }
    }

    fun start(timeline: BookTimeline, assetIndex: Int, positionMs: Long, uriFor: (Int) -> Uri) {
        stop()
        val net = connectivity.state.value
        if (!net.online) return
        val window = policy().windowMs
        // Leave a quarter of the cache for other recently played books.
        val budget = caches.streamCacheLimit * 3 / 4
        job = scope.launch(Dispatchers.IO) {
            _active.value = true
            try {
                // Find the index of the file being played (and the next one) so starting playback
                // never has to fetch it over the network again.
                val indexes = (assetIndex..minOf(assetIndex + 1, timeline.assets.lastIndex)).mapNotNull { i ->
                    val asset = timeline.assets[i]
                    if (!ReadAheadPlanner.isMp4(asset.format) || caches.isDownloaded(asset)) return@mapNotNull null
                    Mp4Index.locate(caches, uriFor(i), asset.cacheKey, asset.sizeBytes)?.let { i to it }
                }.toMap()
                val heads = headSizes(timeline, assetIndex, positionMs, uriFor)
                val ranges = ReadAheadPlanner.plan(timeline, assetIndex, positionMs, window, budget, indexes, heads)
                for (range in ranges) {
                    val asset = timeline.assets[range.assetIndex]
                    if (caches.isDownloaded(asset)) continue
                    // Small chunks keep each cache lock short and let cancellation land quickly.
                    var pos = range.start
                    while (pos < range.end && isActive) {
                        val len = minOf(CHUNK, range.end - pos)
                        if (!caches.streamCache.isCached(asset.cacheKey, pos, len)) {
                            val spec = DataSpec.Builder().setUri(uriFor(range.assetIndex)).setPosition(pos).setLength(len)
                                .setKey(asset.cacheKey).build()
                            if (!copyToCache(spec)) return@launch // network gone or server unhappy: retried later
                        }
                        pos += len
                    }
                    // Ranges come in priority order, so an Ogg file's tail lands early and its
                    // length can be recorded while the rest of the window is still downloading.
                    caches.rememberLengths(timeline.assets)
                    delay(1) // yield between ranges
                }
            } finally {
                _active.value = false
            }
        }
    }

    /** Header sizes of the file being played when it isn't MP4 and playback starts partway in. */
    private fun headSizes(timeline: BookTimeline, assetIndex: Int, positionMs: Long, uriFor: (Int) -> Uri): Map<Int, Long> {
        val asset = timeline.assets.getOrNull(assetIndex) ?: return emptyMap()
        if (positionMs <= 0 || ReadAheadPlanner.isMp4(asset.format) || caches.isDownloaded(asset)) return emptyMap()
        val head = AudioHead.locate(caches, uriFor(assetIndex), asset.cacheKey, asset.sizeBytes) ?: return emptyMap()
        return mapOf(assetIndex to head)
    }

    /**
     * Reads exactly [spec]'s range through the caching data source, which stores it as it goes.
     * (Media3's CacheWriter isn't used: when its bounded request fails, for instance because the
     * job was cancelled mid-open, it retries without an end and pulls the rest of the file.)
     */
    private suspend fun copyToCache(spec: DataSpec): Boolean = runInterruptible {
        val source = caches.streamWriterFactory.createDataSourceForDownloading()
        try {
            source.open(spec)
            val buffer = ByteArray(64 * 1024)
            var left = spec.length
            while (left > 0) {
                if (Thread.currentThread().isInterrupted) return@runInterruptible false
                val n = source.read(buffer, 0, minOf(buffer.size.toLong(), left).toInt())
                if (n == C.RESULT_END_OF_INPUT) break
                left -= n
            }
            true
        } catch (e: IOException) {
            false
        } finally {
            runCatching { source.close() }
        }
    }

    private companion object {
        const val MINUTE = 60_000L
        const val CHUNK = 2L * 1024 * 1024
    }
}

/**
 * Finds an MP4 file's "moov" box (its index) by walking the top-level box headers, which costs
 * one tiny ranged read per box (usually three or four). Reads go through the stream cache, so
 * once a file has been examined, later lookups don't touch the network.
 */
internal object Mp4Index {
    private val known = java.util.concurrent.ConcurrentHashMap<String, LongRange>()

    fun locate(caches: MediaCaches, uri: Uri, cacheKey: String, size: Long?): LongRange? {
        known[cacheKey]?.let { return it }
        var offset = 0L
        repeat(64) {
            if (size != null && offset + 8 > size) return null
            val header = RangeReader.read(caches, uri, cacheKey, offset, 16) ?: return null
            val read = header.size
            if (read < 8) return null
            var boxSize = readUInt32(header, 0)
            val type = String(header, 4, 4, Charsets.ISO_8859_1)
            if (boxSize == 1L) {
                if (read < 16) return null
                boxSize = readUInt64(header, 8)
            } else if (boxSize == 0L) {
                boxSize = (size ?: return null) - offset // box runs to the end of the file
            }
            if (boxSize < 8) return null
            if (type == "moov") return (offset until offset + boxSize).also { known[cacheKey] = it }
            offset += boxSize
        }
        return null
    }

    private fun readUInt64(b: ByteArray, at: Int): Long = (readUInt32(b, at) shl 32) or readUInt32(b, at + 4)
}

/** Big-endian unsigned 32-bit integer at [at]. */
internal fun readUInt32(b: ByteArray, at: Int): Long =
    ((b[at].toLong() and 0xFF) shl 24) or ((b[at + 1].toLong() and 0xFF) shl 16) or
        ((b[at + 2].toLong() and 0xFF) shl 8) or (b[at + 3].toLong() and 0xFF)

/** Small ranged reads of a file through the stream cache, so a file that was examined once can be examined again offline. */
internal object RangeReader {
    /** Up to [length] bytes at [offset] (fewer at the end of the file), or null if they couldn't be read. */
    fun read(caches: MediaCaches, uri: Uri, cacheKey: String, offset: Long, length: Int): ByteArray? {
        val source = caches.streamWriterFactory.createDataSource()
        return try {
            source.open(DataSpec.Builder().setUri(uri).setKey(cacheKey).setPosition(offset).setLength(length.toLong()).build())
            val bytes = ByteArray(length)
            var read = 0
            while (read < length) {
                val n = source.read(bytes, read, length - read)
                if (n < 0) break
                read += n
            }
            bytes.copyOf(read)
        } catch (e: IOException) {
            null
        } finally {
            runCatching { source.close() }
        }
    }
}

/**
 * How many bytes at the start of a non-MP4 file the player must read before it can seek: the
 * ID3 tag (which may hold cover art) plus the first audio frames with their Xing/VBR header, or a
 * FLAC file's metadata blocks.
 */
internal object AudioHead {
    private const val ID3_HEADER = 10
    private const val FLAC_MARKER = 4
    private const val OGG_PAGE_HEADER = 27
    private const val FIRST_FRAMES = 64L * 1024
    private const val MAX_HEAD = 32L * 1024 * 1024
    private val known = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /** Null if the start of the file couldn't be read (no connection), in which case the planner guesses. */
    fun locate(caches: MediaCaches, uri: Uri, cacheKey: String, size: Long?): Long? {
        known[cacheKey]?.let { return it }
        val head = headBytes(size) { offset, length -> RangeReader.read(caches, uri, cacheKey, offset, length) } ?: return null
        known[cacheKey] = head
        return head
    }

    internal fun headBytes(size: Long?, read: (offset: Long, length: Int) -> ByteArray?): Long? {
        val first = read(0, ID3_HEADER) ?: return null
        val tagEnd = id3TagEnd(first)
        val audioStart = if (tagEnd > 0) tagEnd else 0L
        val metadataEnd = flacMetadataEnd(audioStart, read) ?: oggHeadersEnd(audioStart, read)
        val end = metadataEnd ?: (audioStart + FIRST_FRAMES)
        val limit = minOf(MAX_HEAD, size ?: MAX_HEAD)
        return end.coerceIn(ReadAheadPlanner.DEFAULT_HEAD_BYTES.coerceAtMost(limit), limit)
    }

    /** Where an ID3v2 tag at the start ends, or 0 if there isn't one. */
    private fun id3TagEnd(header: ByteArray): Long {
        if (header.size < ID3_HEADER || String(header, 0, 3, Charsets.ISO_8859_1) != "ID3") return 0
        val sizeBytes = header.slice(6..9).map { it.toInt() }
        if (sizeBytes.any { it and 0x80 != 0 }) return 0 // sizes are 7 bits per byte
        val size = sizeBytes.fold(0L) { acc, b -> (acc shl 7) or b.toLong() }
        val footer = if (header[5].toInt() and 0x10 != 0) ID3_HEADER else 0
        return ID3_HEADER + size + footer
    }

    /**
     * The end of an Ogg file's header pages (an Opus or Vorbis file's identification and comment
     * headers, which may hold cover art) plus the first audio, or null if the file isn't Ogg.
     * Header pages have a granule position of 0; the first page with a later one carries audio.
     */
    private fun oggHeadersEnd(audioStart: Long, read: (Long, Int) -> ByteArray?): Long? {
        var offset = audioStart
        repeat(1024) {
            val page = read(offset, OGG_PAGE_HEADER + 255) ?: return null
            if (page.size < OGG_PAGE_HEADER || String(page, 0, 4, Charsets.ISO_8859_1) != "OggS") return null
            val segments = page[26].toInt() and 0xFF
            if (page.size < OGG_PAGE_HEADER + segments) return null
            val body = (0 until segments).sumOf { page[OGG_PAGE_HEADER + it].toLong() and 0xFF }
            var granule = 0L
            for (b in 13 downTo 6) granule = (granule shl 8) or (page[b].toLong() and 0xFF)
            offset += OGG_PAGE_HEADER + segments + body
            if (granule != 0L) return offset + FIRST_FRAMES
            if (offset > MAX_HEAD) return MAX_HEAD
        }
        return null
    }

    /** The end of a FLAC file's metadata blocks if the audio starts with FLAC, otherwise null. */
    private fun flacMetadataEnd(audioStart: Long, read: (Long, Int) -> ByteArray?): Long? {
        val marker = read(audioStart, FLAC_MARKER) ?: return null
        if (marker.size < FLAC_MARKER || String(marker, 0, 4, Charsets.ISO_8859_1) != "fLaC") return null
        var offset = audioStart + FLAC_MARKER
        repeat(128) {
            val block = read(offset, 4)?.takeIf { it.size == 4 } ?: return null
            val isLast = block[0].toInt() and 0x80 != 0
            val length = ((block[1].toLong() and 0xFF) shl 16) or ((block[2].toLong() and 0xFF) shl 8) or (block[3].toLong() and 0xFF)
            offset += 4 + length
            if (isLast) return offset + FIRST_FRAMES
        }
        return null
    }
}
