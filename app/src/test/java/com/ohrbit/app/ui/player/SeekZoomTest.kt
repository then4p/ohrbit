package com.ohrbit.app.ui.player

import com.ohrbit.app.data.ManifestChapter
import org.junit.Assert.assertEquals
import org.junit.Test

class SeekZoomTest {
    private val min = 60_000L
    private val hour = SeekZoom.HOUR_MS

    private fun chapters(vararg lensMin: Long): List<ManifestChapter> {
        var t = 0L
        return lensMin.mapIndexed { i, m ->
            ManifestChapter("c$i", "Ch ${i + 1}", "a", i, t, t + m * min, 0).also { t += m * min }
        }
    }

    @Test fun barAndTimeRoundTrip() {
        val total = 7 * hour + 13 * min
        val z = SeekZoom(total, 2 * hour, 2 * hour + 25 * min)
        for (t in listOf(0L, 30 * min, 2 * hour, 2 * hour + 10 * min, 2 * hour + 25 * min, 5 * hour, total)) {
            assertEquals(t.toDouble(), z.toTime(z.toBar(t)).toDouble(), 1_000.0)
        }
        assertEquals(0f, z.toBar(0), 1e-6f)
        assertEquals(1f, z.toBar(total), 1e-6f)
    }

    @Test fun windowIsTheChapterOrTheHour() {
        val ch = chapters(10, 40, 20)
        assertEquals(10 * min to 50 * min, SeekZoom.windowAt(ch, 70 * min, 30 * min))
        assertEquals(50 * min to 70 * min, SeekZoom.windowAt(ch, 70 * min, 69 * min))
        val total = 2 * hour + 5 * min
        assertEquals(hour to 2 * hour, SeekZoom.windowAt(emptyList(), total, hour + 1))
        assertEquals(2 * hour to total, SeekZoom.windowAt(emptyList(), total, total))
        assertEquals(0L to 40 * min, SeekZoom.windowAt(emptyList(), 40 * min, 10 * min))
    }

    @Test fun timeWindowCentresOnTheAnchorAndStaysInsideTheBook() {
        val total = 10 * hour
        assertEquals(3 * hour - 20 * min to 3 * hour + 20 * min, SeekZoom.around(3 * hour, 40 * min, total))
        assertEquals(0L to 40 * min, SeekZoom.around(5 * min, 40 * min, total))
        assertEquals(total - 90 * min to total, SeekZoom.around(total - min, 90 * min, total))
        assertEquals(0L to 30 * min, SeekZoom.around(10 * min, 60 * min, 30 * min))
    }
}
