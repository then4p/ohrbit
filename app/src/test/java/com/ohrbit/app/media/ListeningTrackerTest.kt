package com.ohrbit.app.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ListeningTrackerTest {
    private var wall = 1_800_000_000_000L
    private var mono = 0L
    private val tracker = ListeningTracker(wallClock = { wall }, elapsed = { mono })

    private fun pass(ms: Long) { wall += ms; mono += ms }

    @Test fun aPlayStretchBecomesOneSession() {
        assertNull(tracker.started(bookId = 7, fileId = 70, percent = 10.0))
        pass(25 * 60_000)
        val s = tracker.stopped(percent = 12.5)!!
        assertEquals(7, s.bookId)
        assertEquals(70, s.fileId)
        assertEquals(25 * 60L, s.durationSeconds)
        assertEquals(s.startedAt + 25 * 60_000, s.endedAt)
        assertEquals(2.5, s.progressDelta!!, 1e-9)
        assertEquals(12.5, s.endProgress!!, 1e-9)
        assertNull("closed", tracker.stopped(20.0))
    }

    @Test fun checkpointsKeepTheIdAndGrow() {
        tracker.started(7, 70, 0.0)
        pass(5 * 60_000)
        val first = tracker.checkpoint(1.0)!!
        pass(5 * 60_000)
        val second = tracker.checkpoint(2.0)!!
        val last = tracker.stopped(2.5)!!
        assertEquals(first.sessionId, second.sessionId)
        assertEquals(first.sessionId, last.sessionId)
        assertEquals(listOf(300L, 600L, 600L), listOf(first, second, last).map { it.durationSeconds })
    }

    @Test fun switchingBooksClosesTheOldSession() {
        tracker.started(7, 70, 50.0)
        pass(60_000)
        val closed = tracker.started(8, 80, 0.0)!!
        assertEquals(7, closed.bookId)
        assertEquals(60L, closed.durationSeconds)
        assertNull("no end position known: no change reported", closed.progressDelta)
        assertEquals(50.0, closed.endProgress!!, 1e-9)
        pass(30_000)
        val next = tracker.stopped(1.0)!!
        assertEquals(8, next.bookId)
        assertNotEquals(closed.sessionId, next.sessionId)
    }
}
