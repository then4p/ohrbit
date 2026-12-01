package com.example.audiobookorbit.data

/**
 * Maps between the book-wide timeline (what the listener sees) and the per-file positions the
 * player and server use. A book is one or more audio assets played back to back.
 */
class BookTimeline(val manifest: AudiobookManifest) {
    val assets: List<ManifestAsset> = manifest.assets.sortedBy { it.sequence }

    /** Duration of each asset; unknown durations fall back to the chapters that live in that asset. */
    val durations: List<Long> = assets.map { asset ->
        asset.durationMs ?: manifest.chapters.filter { it.assetId == asset.assetId }
            .maxOfOrNull { it.assetOffsetMs + (it.endMs - it.startMs) } ?: 0L
    }

    val starts: List<Long> = durations.runningFold(0L) { acc, d -> acc + d }.dropLast(1)

    val totalMs: Long = maxOf(manifest.totalDurationMs, durations.sum())

    val chapters: List<ManifestChapter> = manifest.chapters.sortedBy { it.startMs }

    fun indexOfAsset(assetId: String): Int = assets.indexOfFirst { it.assetId == assetId }

    fun toGlobal(assetIndex: Int, positionMs: Long): Long =
        (starts.getOrElse(assetIndex) { 0L } + positionMs).coerceIn(0, totalMs.coerceAtLeast(0))

    /** Asset index and in-asset position for a book-wide position. */
    fun toLocal(globalMs: Long): Pair<Int, Long> {
        if (assets.isEmpty()) return 0 to 0L
        val g = globalMs.coerceIn(0, totalMs)
        var idx = starts.indexOfLast { it <= g }.coerceAtLeast(0)
        // The very end of an asset is the start of the next one.
        if (idx < assets.lastIndex && g >= starts[idx] + durations[idx]) idx++
        return idx to (g - starts[idx]).coerceAtLeast(0)
    }

    fun chapterIndexAt(globalMs: Long): Int {
        if (chapters.isEmpty()) return -1
        val i = chapters.indexOfLast { it.startMs <= globalMs }
        return i.coerceAtLeast(0)
    }

    fun chapterAt(globalMs: Long): ManifestChapter? = chapters.getOrNull(chapterIndexAt(globalMs))

    fun chapterEnd(index: Int): Long = chapters.getOrNull(index)?.endMs ?: totalMs
}
