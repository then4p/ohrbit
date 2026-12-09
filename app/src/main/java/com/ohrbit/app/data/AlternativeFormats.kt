package com.ohrbit.app.data

/**
 * One book kept as several files of the same audio in different formats (say an M4B and an Opus
 * next to each other). Every server lists them as consecutive parts, so the book would play twice
 * over at double length. This keeps only the smallest version, with the best chapter list any of
 * the versions has. Asset ids and the manifest revision are the server's, so streaming, downloads
 * and progress keep working against the files that are played.
 */
object AlternativeFormats {
    /** How far the versions' lengths may differ: re-encoding moves the end by a fraction of a second. */
    private const val SLACK_MS = 5_000L
    private const val SLACK_FRACTION = 0.01

    fun pickSmallest(manifest: AudiobookManifest): AudiobookManifest {
        val assets = manifest.assets.sortedBy { it.sequence }
        val groups = assets.groupBy { it.format.lowercase() }.values.toList()
        if (groups.size < 2 || assets.any { (it.durationMs ?: 0) <= 0 }) return manifest
        val lengths = groups.map { g -> g.sumOf { it.durationMs!! } }
        val longest = lengths.max()
        if (longest - lengths.min() > maxOf(SLACK_MS, (longest * SLACK_FRACTION).toLong())) return manifest

        // Where each asset starts in the server's (concatenated) book.
        val starts = HashMap<String, Long>()
        var t = 0L
        for (a in assets) { starts[a.assetId] = t; t += a.durationMs!! }

        val sizes = groups.map { g -> if (g.all { it.sizeBytes != null }) g.sumOf { it.sizeBytes!! } else null }
        val chosen = if (sizes.all { it != null }) sizes.indices.minBy { sizes[it]!! } else 0
        val keep = groups[chosen]
        val keepIds = keep.mapTo(HashSet()) { it.assetId }

        // Chapters: from the version with the most of them, moved onto the kept files by time.
        fun chaptersOf(g: List<ManifestAsset>): List<ManifestChapter> {
            val ids = g.mapTo(HashSet()) { it.assetId }
            return manifest.chapters.filter { it.assetId in ids }.sortedBy { it.startMs }
        }
        val source = groups.indices.maxWith(compareBy<Int> { chaptersOf(groups[it]).size }.thenBy { if (it == chosen) 1 else 0 })
        val sourceStart = starts.getValue(groups[source].first().assetId)
        val keepLength = lengths[chosen]
        val keepStarts = keep.map { starts.getValue(it.assetId) - starts.getValue(keep.first().assetId) }
        val chapters = chaptersOf(groups[source]).mapIndexed { i, c ->
            val start = (c.startMs - sourceStart).coerceIn(0, keepLength)
            val end = (c.endMs - sourceStart).coerceIn(start, keepLength)
            val a = keepStarts.indexOfLast { it <= start }.coerceAtLeast(0)
            c.copy(assetId = keep[a].assetId, sequence = i, startMs = start, endMs = end, assetOffsetMs = start - keepStarts[a])
        }
        return manifest.copy(
            assets = keep.mapIndexed { i, a -> a.copy(sequence = i) },
            chapters = chapters,
            totalDurationMs = keepLength,
            alternativesDropped = true,
        )
    }
}
