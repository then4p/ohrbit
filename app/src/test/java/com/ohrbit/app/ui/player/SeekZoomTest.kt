package com.ohrbit.app.ui.player

import com.ohrbit.app.data.ManifestChapter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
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

    @Test fun zoneSitsWhereTheWindowIsInTheBook() {
        val total = 10 * hour
        val first = SeekZoom(total, 0, hour)
        val middle = SeekZoom(total, 4 * hour + 30 * min, 5 * hour + 30 * min)
        val last = SeekZoom(total, 9 * hour, total)
        assertEquals(0f, first.zoneStart, 1e-6f)
        assertEquals(1f, last.zoneEnd, 1e-6f)
        assertEquals(0.5f, (middle.zoneStart + middle.zoneEnd) / 2, 1e-4f)
        assertEquals(SeekZoom.HOUR_WIDTH, middle.zoneEnd - middle.zoneStart, 1e-4f)
    }

    @Test fun shortWindowsGetANarrowerZoneAndLongOnesAWider() {
        val total = 20 * hour
        val w = { len: Long -> SeekZoom(total, 5 * hour, 5 * hour + len).let { it.zoneEnd - it.zoneStart } }
        assertTrue(w(10 * min) < w(30 * min))
        assertTrue(w(30 * min) < w(hour))
        assertTrue(w(hour) < w(90 * min))
        assertEquals(SeekZoom.MAX_WIDTH, w(3 * hour), 1e-4f)
        assertEquals(SeekZoom.MIN_WIDTH, w(1 * min), 0.01f)
    }

    @Test fun neverZoomsOut() {
        // A 50-minute chapter in a 60-minute book already fills 83 % of a plain bar.
        val z = SeekZoom(hour, 5 * min, 55 * min)
        assertTrue(z.zoneEnd - z.zoneStart >= 50f / 60 - 1e-4f)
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
