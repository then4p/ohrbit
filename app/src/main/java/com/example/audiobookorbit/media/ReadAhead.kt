@file:OptIn(UnstableApi::class)

package com.example.audiobookorbit.media

import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.common.C
import com.example.audiobookorbit.data.BookTimeline
import com.example.audiobookorbit.data.ReadAhead
import com.example.audiobookorbit.data.SettingsStore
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

    /**
     * Byte ranges to cache so that [windowMs] of audio after the playhead survives a dropped
     * connection, in priority order. Byte offsets are estimated from each file's average bitrate
     * with a safety margin, which is accurate enough for audiobooks' near-constant bitrates.
     *
     * MP4-family files (m4b/m4a) can't start playing until the player has read their index (the
     * "moov" box), which for a long book is many megabytes, at either the start or the end of the
     * file. When [indexes] knows where it is, exactly that range is cached first; otherwise a
     * generous guess at both ends is. Either way the book also reopens offline after a restart.
     */
    fun plan(
        timeline: BookTimeline, assetIndex: Int, positionMs: Long, windowMs: Long, byteBudget: Long,
        indexes: Map<Int, LongRange> = emptyMap(),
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
                val ranges = ReadAheadPlanner.plan(timeline, assetIndex, positionMs, window, budget, indexes)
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
                    delay(1) // yield between ranges
                }
            } finally {
                _active.value = false
            }
        }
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
        val source = caches.streamWriterFactory.createDataSource()
        var offset = 0L
        repeat(64) {
            if (size != null && offset + 8 > size) return null
            val header = ByteArray(16)
            val read = try {
                source.open(DataSpec.Builder().setUri(uri).setKey(cacheKey).setPosition(offset).setLength(16).build())
                var n = 0
                while (n < 16) {
                    val r = source.read(header, n, 16 - n)
                    if (r < 0) break
                    n += r
                }
                n
            } catch (e: IOException) {
                return null
            } finally {
                runCatching { source.close() }
            }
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

    private fun readUInt32(b: ByteArray, at: Int): Long =
        ((b[at].toLong() and 0xFF) shl 24) or ((b[at + 1].toLong() and 0xFF) shl 16) or
            ((b[at + 2].toLong() and 0xFF) shl 8) or (b[at + 3].toLong() and 0xFF)

    private fun readUInt64(b: ByteArray, at: Int): Long = (readUInt32(b, at) shl 32) or readUInt32(b, at + 4)
}
