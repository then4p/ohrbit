@file:androidx.annotation.OptIn(UnstableApi::class)

package com.ohrbit.app.media

import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.net.toUri
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.offline.Download
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.exoplayer.offline.DefaultDownloadIndex
import androidx.media3.exoplayer.offline.DefaultDownloaderFactory
import androidx.media3.exoplayer.offline.DownloadManager
import com.ohrbit.app.data.Provider
import androidx.core.app.NotificationCompat
import androidx.media3.exoplayer.offline.DownloadRequest
import androidx.media3.exoplayer.offline.DownloadService
import androidx.media3.exoplayer.scheduler.PlatformScheduler
import androidx.media3.exoplayer.scheduler.Requirements
import androidx.media3.exoplayer.scheduler.Scheduler
import com.ohrbit.app.OhrbitApp
import com.ohrbit.app.MainActivity
import com.ohrbit.app.R
import com.ohrbit.app.data.AudiobookManifest
import com.ohrbit.app.data.BookTimeline
import com.ohrbit.app.data.ManifestAsset
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.Executors

/** A whole book's offline state, aggregated over its audio files. */
data class BookDownload(
    val bookId: Int,
    val state: State,
    val bytesDownloaded: Long,
    val bytesTotal: Long,
    val waitingForWifi: Boolean = false,
) {
    enum class State { Queued, Downloading, Completed, Failed }

    val fraction: Float get() = if (bytesTotal > 0) (bytesDownloaded.toFloat() / bytesTotal).coerceIn(0f, 1f) else 0f
}

/**
 * One provider's downloads. Each provider has its own download cache, its own index in the shared
 * database ([indexName]; the original provider keeps the default one) and its own [service] class.
 */
class DownloadTracker(
    private val context: Context,
    private val caches: MediaCaches,
    private val scope: CoroutineScope,
    wifiOnly: Boolean,
    indexName: String,
    private val service: Class<out DownloadService>,
) {
    val manager: DownloadManager = DownloadManager(
        context,
        DefaultDownloadIndex(caches.database, indexName),
        DefaultDownloaderFactory(
            CacheDataSource.Factory().setCache(caches.downloadCache).setUpstreamDataSourceFactory(caches.httpFactory),
            Executors.newFixedThreadPool(2),
        ),
    ).apply {
        // One at a time, so files are fetched in the order queued: from where the listener is, onwards.
        maxParallelDownloads = 1
        requirements = requirementsFor(wifiOnly)
    }

    private data class PartSnapshot(val bytesDownloaded: Long, val bytesTotal: Long)

    private val _books = MutableStateFlow<Map<Int, BookDownload>>(emptyMap())
    val books: StateFlow<Map<Int, BookDownload>> = _books.asStateFlow()
    private val downloadIdsByBook = java.util.concurrent.ConcurrentHashMap<Int, Set<String>>()
    @Volatile private var partsByBook: Map<Int, Map<String, PartSnapshot>> = emptyMap()
    private var ticker: Job? = null
    private var refreshJob: Job? = null
    private var refreshPending = false
    // Books whose read-ahead copy has already been cleared since the app started.
    private val pruned = java.util.Collections.synchronizedSet(mutableSetOf<Int>())

    init {
        manager.addListener(object : DownloadManager.Listener {
            override fun onInitialized(downloadManager: DownloadManager) { refresh(); resumeIfPending() }
            override fun onDownloadChanged(downloadManager: DownloadManager, download: Download, finalException: Exception?) = refresh()
            override fun onDownloadRemoved(downloadManager: DownloadManager, download: Download) = refresh()
            override fun onRequirementsStateChanged(downloadManager: DownloadManager, requirements: Requirements, notMetRequirements: Int) = refresh()
        })
        refresh()
    }

    /**
     * Restarts unfinished downloads. Media3's DownloadManager starts out paused and only its
     * service resumes it, so after the process died mid-download (the system reclaiming memory,
     * an update) nothing would start it again until another book was downloaded or removed: the
     * download sat at its last percentage. Starting the service is refused while the app is in
     * the background, so the activity calls this again each time it comes to the front.
     */
    fun resumeIfPending() {
        if (!manager.isInitialized || manager.currentDownloads.isEmpty()) return
        runCatching { DownloadService.start(context, service) }
            .onFailure { android.util.Log.i("Downloads", "Can't resume downloads from the background yet", it) }
    }

    fun setWifiOnly(wifiOnly: Boolean) {
        manager.requirements = requirementsFor(wifiOnly)
    }

    private fun requirementsFor(wifiOnly: Boolean) =
        Requirements(if (wifiOnly) Requirements.NETWORK_UNMETERED else Requirements.NETWORK)

    /**
     * Downloads a whole book, starting with the audio ahead of [fromGlobalMs] so the part the
     * listener needs next is offline soonest. Files after the current one follow, then whatever
     * lies behind. A single large file (an M4B) is split into byte ranges to the same effect.
     */
    fun download(bookId: Int, manifest: AudiobookManifest, fromGlobalMs: Long, assetUrl: (String) -> String) {
        val title = manifest.book.title
        val addedIds = mutableListOf<String>()
        for (part in DownloadPlan.parts(BookTimeline(manifest), fromGlobalMs)) {
            val a = part.asset
            val id = downloadId(bookId, a.assetId) + part.suffix
            addedIds += id
            val builder = DownloadRequest.Builder(id, assetUrl(a.assetId).toUri())
                .setCustomCacheKey(a.cacheKey)
                .setData(DownloadMeta(title, part.length ?: a.sizeBytes).encode())
            if (part.length != null) builder.setByteRange(part.offset, part.length)
            DownloadService.sendAddDownload(context, service, builder.build(), false)
        }
        if (addedIds.isNotEmpty()) {
            downloadIdsByBook.merge(bookId, addedIds.toSet()) { old, new -> old + new }
        }
    }

    fun remove(bookId: Int) {
        if (_books.value[bookId] == null && !downloadIdsByBook.containsKey(bookId)) return
        pruned.remove(bookId)
        val cachedIds = downloadIdsByBook.remove(bookId)
        if (!cachedIds.isNullOrEmpty()) {
            for (id in cachedIds) DownloadService.sendRemoveDownload(context, service, id, false)
            return
        }
        scope.launch {
            val ids = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                allDownloads().filter { bookIdOf(it.request.id) == bookId }.map { it.request.id }
            }
            for (id in ids) DownloadService.sendRemoveDownload(context, service, id, false)
        }
    }

    /**
     * A downloaded book plays from the download, so whatever read-ahead saved of it is dead
     * weight: free that room for other books. Runs once per book each time the app starts, which
     * also tidies books downloaded before this was in place.
     */
    private fun pruneReadAhead(grouped: Map<Int?, List<Download>>) {
        for ((bookId, downloads) in grouped) {
            if (bookId == null || !downloads.all { it.state == Download.STATE_COMPLETED } || !pruned.add(bookId)) continue
            val keys = downloads.mapNotNull { it.request.customCacheKey }.distinct()
            scope.launch(kotlinx.coroutines.Dispatchers.IO) {
                for (key in keys) runCatching { caches.streamCache.removeResource(key) }
            }
        }
    }

    fun refresh() {
        if (refreshJob?.isActive == true) {
            refreshPending = true
            return
        }
        refreshJob = scope.launch {
            do {
                refreshPending = false
                val grouped = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    allDownloads().groupBy { bookIdOf(it.request.id) }
                }
                val latestIds = grouped.mapNotNull { (bookId, downloads) ->
                    bookId?.let { it to downloads.map { d -> d.request.id }.toSet() }
                }.toMap()
                downloadIdsByBook.keys.retainAll(latestIds.keys)
                downloadIdsByBook.putAll(latestIds)
                partsByBook = grouped.mapNotNull { (bookId, downloads) ->
                    bookId?.let {
                        it to downloads.associate { d ->
                            val partTotal = DownloadMeta.decode(d.request.data).bytes ?: d.contentLength.coerceAtLeast(0L)
                            d.request.id to PartSnapshot(d.bytesDownloaded, partTotal)
                        }
                    }
                }.toMap()
                val notMet = manager.notMetRequirements
                _books.value = grouped.mapNotNull { (bookId, downloads) ->
                    if (bookId == null) return@mapNotNull null
                    // Sizes come from the manifest, so queued files count towards the total from the start
                    // and progress is for the whole book, not just the file currently downloading.
                    val total = downloads.sumOf { d -> DownloadMeta.decode(d.request.data).bytes ?: d.contentLength.coerceAtLeast(0L) }
                    val done = downloads.sumOf { it.bytesDownloaded }
                    val state = when {
                        downloads.all { it.state == Download.STATE_COMPLETED } -> BookDownload.State.Completed
                        downloads.any { it.state == Download.STATE_FAILED } -> BookDownload.State.Failed
                        downloads.any { it.state == Download.STATE_DOWNLOADING } -> BookDownload.State.Downloading
                        else -> BookDownload.State.Queued
                    }
                    bookId to BookDownload(bookId, state, done, total, waitingForWifi = notMet and Requirements.NETWORK_UNMETERED != 0 && state != BookDownload.State.Completed)
                }.toMap()
                pruneReadAhead(grouped)
                // Progress isn't pushed by DownloadManager; poll while a file is downloading. Queued files
                // (waiting their turn, or for Wi-Fi) don't change until the manager reports it, which
                // refreshes anyway, so they're not polled for hours.
                val inFlight = _books.value.values.any { it.state == BookDownload.State.Downloading }
                if (inFlight && ticker?.isActive != true) {
                    ticker = scope.launch {
                        while (isActive) { delay(700); refresh() }
                    }
                } else if (!inFlight) {
                    ticker?.cancel(); ticker = null
                }
            } while (refreshPending)
        }
    }

    private fun allDownloads(): List<Download> = buildList {
        manager.downloadIndex.getDownloads().use { cursor -> while (cursor.moveToNext()) add(cursor.download) }
    }

    /**
     * Whole-book progress for the books currently downloading, combining completed parts from the
     * last [refresh] with live [Download.getBytesDownloaded] from [activeDownloads] so the
     * foreground notification is never a tick behind while async [refresh] runs.
     */
    internal fun liveTotals(activeDownloads: List<Download>): Pair<Long, Long> {
        val activeByBook = activeDownloads.groupBy { bookIdOf(it.request.id) }
        val snapshot = partsByBook
        var done = 0L
        var total = 0L
        for ((bookId, liveList) in activeByBook) {
            if (bookId == null) continue
            val knownParts = snapshot[bookId]
            val liveById = liveList.associateBy { it.request.id }
            if (knownParts != null) {
                for ((id, part) in knownParts) {
                    val live = liveById[id]
                    done += live?.bytesDownloaded ?: part.bytesDownloaded
                    total += part.bytesTotal
                }
                for ((id, live) in liveById) {
                    if (id !in knownParts) {
                        done += live.bytesDownloaded
                        total += DownloadMeta.decode(live.request.data).bytes ?: live.contentLength.coerceAtLeast(0L)
                    }
                }
            } else {
                for (live in liveList) {
                    done += live.bytesDownloaded
                    total += DownloadMeta.decode(live.request.data).bytes ?: live.contentLength.coerceAtLeast(0L)
                }
            }
        }
        return done to total
    }

    fun totalDownloadedBytes(): Long = allDownloads().sumOf { it.bytesDownloaded }

    companion object {
        fun downloadId(bookId: Int, assetId: String) = "$bookId/$assetId"
        fun bookIdOf(downloadId: String): Int? = downloadId.substringBefore('/').toIntOrNull()
    }
}

/**
 * Runs one provider's downloads in the background. Media3 keeps a single DownloadManager per
 * service class, so each provider has its own subclass (and manifest entry); see
 * [com.ohrbit.app.ProviderRegistry.downloadService].
 */
abstract class ProviderDownloadService(
    private val provider: Provider,
    notificationId: Int,
    private val jobId: Int,
) : DownloadService(
    notificationId, DEFAULT_FOREGROUND_NOTIFICATION_UPDATE_INTERVAL, CHANNEL_ID, R.string.channel_downloads, R.string.channel_downloads_description,
) {
    private val tracker get() = (application as OhrbitApp).container.spaceFor(provider).downloads

    override fun getDownloadManager(): DownloadManager = tracker.manager

    override fun getScheduler(): Scheduler = PlatformScheduler(this, jobId)

    private val eta = EtaEstimator()

    override fun getForegroundNotification(downloads: MutableList<Download>, notMetRequirements: Int): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE,
        )
        // Whole-book totals (including parts already finished, which aren't in [downloads]),
        // merged with live bytesDownloaded from [downloads] so the notification isn't a tick stale.
        val tracker = tracker
        tracker.refresh()
        val (done, total) = tracker.liveTotals(downloads)
        val titles = downloads.map { DownloadMeta.decode(it.request.data).title }.filter { it.isNotBlank() }.distinct()
        val title = when {
            titles.size == 1 -> titles.first()
            titles.size > 1 -> "Downloading ${titles.size} books"
            else -> "Downloading"
        }
        val waiting = notMetRequirements != 0
        val text = when {
            waiting && notMetRequirements and Requirements.NETWORK_UNMETERED != 0 -> "Waiting for Wi-Fi"
            waiting -> "Waiting for a connection"
            total <= 0 -> "Starting…"
            else -> buildString {
                append("${(done * 100 / total).coerceIn(0, 100)}%")
                eta.minutesLeft(done, total)?.let { append(" · ").append(formatEta(it)) }
            }
        }
        if (waiting) eta.reset()
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_download)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(open)
            .setProgress(100, if (total > 0) (done * 100 / total).toInt() else 0, total <= 0 && !waiting)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    private companion object {
        const val CHANNEL_ID = "downloads"
    }
}

/** BookOrbit's downloads (the name predates providers; the manifest and pending jobs refer to it). */
class AppDownloadService : ProviderDownloadService(Provider.BookOrbit, notificationId = 2, jobId = 7)

class AbsDownloadService : ProviderDownloadService(Provider.Audiobookshelf, notificationId = 3, jobId = 8)

class GrimmoryDownloadService : ProviderDownloadService(Provider.Grimmory, notificationId = 4, jobId = 9)

/** What we store with each download request: the book title (for the notification) and the part's size. */
internal data class DownloadMeta(val title: String, val bytes: Long?) {
    fun encode(): ByteArray = "$title\n${bytes ?: ""}".toByteArray()

    companion object {
        fun decode(data: ByteArray): DownloadMeta {
            val text = String(data)
            // Older downloads stored only the title.
            val title = text.substringBefore('\n')
            val bytes = text.substringAfter('\n', "").toLongOrNull()
            return DownloadMeta(title, bytes)
        }
    }
}

/** Orders a book's audio into download parts so what's ahead of the listener comes first. */
internal object DownloadPlan {
    data class Part(val asset: ManifestAsset, val suffix: String, val offset: Long = 0, val length: Long? = null)

    private const val MB = 1024L * 1024L
    /** Container headers (often including an MP4's index) are fetched first. */
    private const val HEAD = MB

    fun parts(timeline: BookTimeline, fromGlobalMs: Long): List<Part> {
        val assets = timeline.assets
        if (assets.isEmpty()) return emptyList()
        val (current, localMs) = timeline.toLocal(fromGlobalMs.coerceAtLeast(0))
        val first = mutableListOf<Part>()
        val last = mutableListOf<Part>()
        val a = assets[current]
        val size = a.sizeBytes
        val duration = timeline.durations[current]
        // Estimate the byte position from the bitrate, and start a little before it to be safe.
        val split = if (size != null && duration > 0 && localMs > 0) {
            ((size.toDouble() * localMs / duration).toLong() - 2 * MB).coerceAtLeast(0) / MB * MB
        } else 0L
        // An MP4's index can sit at the front and run to many megabytes in a long book; the player
        // needs all of it before it can start, so the head part scales with the file (1–32 MB).
        val head = if (size != null) (size / 50).coerceIn(HEAD, 32 * MB) else HEAD
        if (size != null && split > 4 * head) {
            first += Part(a, "#head", 0, head)
            first += Part(a, "#ahead", split, size - split)
            last += Part(a, "#behind", head, split - head)
        } else {
            first += Part(a, "")
        }
        for (i in current + 1 until assets.size) first += Part(assets[i], "")
        for (i in 0 until current) last.add(i, Part(assets[i], ""))
        return first + last
    }
}

/** Smooths download speed over time so the ETA doesn't jump around. */
internal class EtaEstimator {
    private var lastBytes = -1L
    private var lastAt = 0L
    private var speed = 0.0 // bytes per ms

    fun reset() { lastBytes = -1; speed = 0.0 }

    fun minutesLeft(done: Long, total: Long): Long? {
        val now = android.os.SystemClock.elapsedRealtime()
        if (lastBytes in 0..done && now > lastAt) {
            val sample = (done - lastBytes).toDouble() / (now - lastAt)
            speed = if (speed == 0.0) sample else speed * 0.85 + sample * 0.15
        }
        if (lastBytes < 0 || done < lastBytes) speed = 0.0
        lastBytes = done; lastAt = now
        if (speed <= 0.0) return null
        val ms = (total - done) / speed
        return kotlin.math.ceil(ms / 60_000.0).toLong()
    }
}

internal fun formatEta(minutes: Long): String = when {
    minutes <= 1 -> "about a minute left"
    minutes < 60 -> "about $minutes min left"
    else -> "about ${minutes / 60} h ${minutes % 60} min left"
}
