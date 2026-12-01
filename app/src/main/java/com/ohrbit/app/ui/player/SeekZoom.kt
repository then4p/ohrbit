package com.ohrbit.app.ui.player

import com.ohrbit.app.data.ManifestChapter

/**
 * The zoomed seek bar: one stretch of the book (the current chapter, the current hour in a
 * book without chapters, or a sliding time window around the position) gets a wide middle
 * zone, and the rest of the book is squeezed into the two ends.
 *
 * The zone isn't pinned to the centre. The space outside it is shared between the two ends in
 * proportion to the time before and after the window, so both ends are squeezed equally. That
 * puts an early chapter near the left edge, a late one near the right, and one halfway
 * through the book in the middle.
 *
 * The zone's width follows the window's length: about 70 % of the bar for an hour, less for
 * shorter windows and more for longer ones. It never takes less than the window's true share
 * of the book, so it always zooms in and never out.
 */
class SeekZoom(val totalMs: Long, val startMs: Long, val endMs: Long) {
    /** Where the zone starts and ends on the bar, as fractions of its width. */
    val zoneStart: Float
    val zoneEnd: Float

    init {
        val len = (endMs - startMs).coerceAtLeast(1)
        val outside = totalMs - len
        if (outside <= 0) {
            zoneStart = 0f; zoneEnd = 1f
        } else {
            val share = len.toFloat() / totalMs
            val w = maxOf(share, (MIN_WIDTH + (HOUR_WIDTH - MIN_WIDTH) * len.toFloat() / HOUR_MS).coerceIn(MIN_WIDTH, MAX_WIDTH))
            zoneStart = (1 - w) * startMs / outside
            zoneEnd = zoneStart + w
        }
    }

    /** Book time to a spot on the bar (0 to 1). */
    fun toBar(t: Long): Float = when {
        t < startMs -> if (startMs > 0) zoneStart * t / startMs else 0f
        t > endMs -> if (totalMs > endMs) zoneEnd + (1 - zoneEnd) * (t - endMs) / (totalMs - endMs) else 1f
        else -> zoneStart + (zoneEnd - zoneStart) * (t - startMs) / (endMs - startMs).coerceAtLeast(1)
    }.coerceIn(0f, 1f)

    /** A spot on the bar back to book time. */
    fun toTime(x: Float): Long = when {
        x < zoneStart -> (x / zoneStart * startMs).toLong()
        x > zoneEnd -> endMs + ((x - zoneEnd) / (1 - zoneEnd) * (totalMs - endMs)).toLong()
        else -> startMs + ((x - zoneStart) / (zoneEnd - zoneStart).coerceAtLeast(1e-6f) * (endMs - startMs)).toLong()
    }.coerceIn(0, totalMs)

    companion object {
        const val HOUR_MS = 60 * 60_000L
        /** Zone width for very short windows, for an hour, and the most it ever takes. */
        const val MIN_WIDTH = 0.3f
        const val HOUR_WIDTH = 0.7f
        const val MAX_WIDTH = 0.8f

        /**
         * The window that holds [t]: its chapter if the book has chapters, otherwise the hour
         * it falls in (the last hour may be shorter).
         */
        fun windowAt(chapters: List<ManifestChapter>, totalMs: Long, t: Long): Pair<Long, Long> {
            if (chapters.size > 1) {
                val i = chapters.indexOfLast { it.startMs <= t }.coerceAtLeast(0)
                val start = chapters[i].startMs
                val end = chapters.getOrNull(i + 1)?.startMs ?: totalMs
                return start to maxOf(end, start + 1)
            }
            val start = (t.coerceIn(0, maxOf(totalMs - 1, 0)) / HOUR_MS) * HOUR_MS
            return start to minOf(start + HOUR_MS, maxOf(totalMs, start + 1))
        }

        /**
         * A window [lengthMs] long centred on [anchor], slid back inside the book near its
         * start or end (and the whole book if the book is shorter than that).
         */
        fun around(anchor: Long, lengthMs: Long, totalMs: Long): Pair<Long, Long> {
            if (totalMs <= lengthMs) return 0L to maxOf(totalMs, 1)
            val start = (anchor - lengthMs / 2).coerceIn(0, totalMs - lengthMs)
            return start to start + lengthMs
        }
    }
}
