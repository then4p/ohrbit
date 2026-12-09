package com.ohrbit.app.ui.main

import org.junit.Assert.assertEquals
import org.junit.Test

class DockStepTest {
    private val min = 60_000L

    @Test fun shortBookMovesEverySecond() {
        // 12 minutes: a thousandth is under a second, so the step is the 1 s floor.
        assertEquals(5_000L, dockStep(5_400, 12 * min))
        assertEquals(6_000L, dockStep(6_000, 12 * min))
    }

    @Test fun longBookMovesInThousandths() {
        // 5 hours: a thousandth is 18 s.
        assertEquals(36_000L, dockStep(53_999, 300 * min))
        assertEquals(54_000L, dockStep(54_000, 300 * min))
    }

    @Test fun veryLongBookIsCappedAtThirtySeconds() {
        // 40 hours would be 144 s steps; the minutes-left label needs at most 30 s.
        assertEquals(30_000L, dockStep(59_999, 2_400 * min))
    }

    @Test fun startAndUnknownDuration() {
        assertEquals(0L, dockStep(0, 12 * min))
        assertEquals(2_000L, dockStep(2_500, 0))
    }
}
