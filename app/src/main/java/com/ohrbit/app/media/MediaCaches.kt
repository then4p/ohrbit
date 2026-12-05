@file:androidx.annotation.OptIn(UnstableApi::class)

package com.ohrbit.app.media

import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheEvictor
import androidx.media3.datasource.cache.CacheSpan
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.datasource.cache.ContentMetadataMutations
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.datasource.okhttp.OkHttpDataSource
import com.ohrbit.app.data.ManifestAsset
import okhttp3.OkHttpClient
import java.io.File
import java.util.TreeSet

/**
 * Two on-disk audio caches:
 *  - **downloads**: books the listener chose to keep offline. Never evicted.
 *  - **stream**: audio fetched ahead of the playhead while listening. Least-recently-used
 *    eviction, bounded by the cache-size setting.
 *
 * The player reads through both (downloads first) and never writes: only the read-ahead job and
 * the download manager write. That keeps writers from fighting over the same byte ranges, and
 * means a network failure mid-stream simply resumes from disk on the player's retry.
 */
class MediaCaches(
    /** This provider's media directory (holds `downloads` and `stream`). Each provider has its own. */
    root: File,
    /** Shared by every provider's caches and download index (each keeps its own tables). */
    val database: StandaloneDatabaseProvider,
    httpClient: OkHttpClient,
    initialStreamCacheBytes: Long,
) {
    val downloadCache: SimpleCache = SimpleCache(File(root, "downloads"), NoOpCacheEvictor(), database)

    private val streamEvictor = AdjustableLruEvictor(initialStreamCacheBytes)
    val streamCache: SimpleCache = SimpleCache(File(root, "stream"), streamEvictor, database)

    val httpFactory: DataSource.Factory = OkHttpDataSource.Factory(httpClient)

    /** What the player reads through: downloads → stream cache → network, all read-only. */
    val playerDataSourceFactory: DataSource.Factory = CacheDataSource.Factory()
        .setCache(downloadCache)
        .setCacheWriteDataSinkFactory(null)
        .setUpstreamDataSourceFactory(
            CacheDataSource.Factory()
                .setCache(streamCache)
                .setCacheWriteDataSinkFactory(null)
                .setUpstreamDataSourceFactory(httpFactory)
                .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
        )
        .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)

    /** Writes network data into the stream cache (used by read-ahead). */
    val streamWriterFactory: CacheDataSource.Factory = CacheDataSource.Factory()
        .setCache(streamCache)
        .setUpstreamDataSourceFactory(httpFactory)

    fun setStreamCacheLimit(bytes: Long) {
        streamEvictor.maxBytes = bytes
        synchronized(streamCache) { streamEvictor.evictTo(streamCache) }
    }

    val streamCacheLimit: Long get() = streamEvictor.maxBytes

    fun isDownloaded(asset: ManifestAsset): Boolean {
        val size = asset.sizeBytes ?: return false
        return downloadCache.isCached(asset.cacheKey, 0, size)
    }

    /** Bytes of [asset] available on disk from [position] onwards without a gap. */
    fun contiguousCached(asset: ManifestAsset, position: Long): Long {
        val size = asset.sizeBytes ?: return 0
        if (position >= size) return 0
        var pos = position
        while (pos < size) {
            val fromDownloads = downloadCache.getCachedLength(asset.cacheKey, pos, size - pos)
            val fromStream = streamCache.getCachedLength(asset.cacheKey, pos, size - pos)
            val step = maxOf(fromDownloads, fromStream)
            if (step <= 0) break
            pos += step
        }
        return pos - position
    }

    /**
     * Records the length of each file whose format needs it to seek. Read-ahead stores byte
     * ranges, never a whole file, so the cache wouldn't otherwise know where a file ends. Offline,
     * the player then treats an Ogg file (or a FLAC file without a seek table) as unseekable and
     * reads it from the start, through bytes that were never cached, and stalls.
     *
     * Once the length is known, the Ogg reader also reads the file's last page (to learn the
     * duration) before playing, so an Ogg file only gets its length once that tail is on disk.
     * Recording it any earlier would break offline playback that works from the start of the file.
     */
    fun rememberLengths(assets: List<ManifestAsset>) {
        for (asset in assets) {
            val size = asset.sizeBytes?.takeIf { it > 0 } ?: continue
            if (!ReadAheadPlanner.needsLength(asset.format)) continue
            val key = asset.cacheKey
            if (ContentMetadata.getContentLength(streamCache.getContentMetadata(key)) == size) continue
            if (ReadAheadPlanner.isOgg(asset.format)) {
                val tail = ReadAheadPlanner.oggTail(size)
                if (!streamCache.isCached(key, size - tail, tail)) continue
            }
            runCatching {
                streamCache.applyContentMetadataMutations(key, ContentMetadataMutations().also { ContentMetadataMutations.setContentLength(it, size) })
            }
        }
    }

    fun clearStreamCache() {
        for (key in streamCache.keys.toList()) streamCache.removeResource(key)
    }

    fun removeFromStream(asset: ManifestAsset) = streamCache.removeResource(asset.cacheKey)
}

/** LRU eviction whose size limit can change at runtime (the stock evictor's is fixed). */
private class AdjustableLruEvictor(@Volatile var maxBytes: Long) : CacheEvictor {
    private val spans = TreeSet<CacheSpan> { a, b ->
        val byTime = a.lastTouchTimestamp.compareTo(b.lastTouchTimestamp)
        if (byTime != 0) byTime else a.compareTo(b).let { if (it != 0) it else a.key.compareTo(b.key) }
    }
    private var currentSize = 0L

    override fun requiresCacheSpanTouches() = true
    override fun onCacheInitialized() {}

    override fun onStartFile(cache: Cache, key: String, position: Long, length: Long) {
        if (length != C.LENGTH_UNSET.toLong()) evict(cache, length)
    }

    override fun onSpanAdded(cache: Cache, span: CacheSpan) {
        spans.add(span)
        currentSize += span.length
        evict(cache, 0)
    }

    override fun onSpanRemoved(cache: Cache, span: CacheSpan) {
        if (spans.remove(span)) currentSize -= span.length
    }

    override fun onSpanTouched(cache: Cache, oldSpan: CacheSpan, newSpan: CacheSpan) {
        onSpanRemoved(cache, oldSpan)
        onSpanAdded(cache, newSpan)
    }

    fun evictTo(cache: Cache) = evict(cache, 0)

    private fun evict(cache: Cache, required: Long) {
        while (currentSize + required > maxBytes && spans.isNotEmpty()) {
            val oldest = spans.first()
            cache.removeSpan(oldest)
            // removeSpan normally calls back into onSpanRemoved; never spin if it didn't.
            if (spans.remove(oldest)) currentSize -= oldest.length
        }
    }
}
