package com.ohrbit.app.media

import com.ohrbit.app.data.BookOrbitSessions
import com.ohrbit.app.data.ListeningSession
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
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

    @Test fun tooShortToCount() {
        tracker.started(7, 70, 0.0)
        pass(9_000)
        assertNull(tracker.stopped(0.1))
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

    @Test fun startingTheSameBookAgainKeepsTheSession() {
        tracker.started(7, 70, 0.0)
        pass(30_000)
        assertNull(tracker.started(7, 70, 0.5))
        pass(30_000)
        assertEquals(60L, tracker.stopped(1.0)!!.durationSeconds)
    }

    @Test fun bookOrbitBodyIsAnAndroidListenSession() {
        val body = Json.parseToJsonElement(
            BookOrbitSessions.body(ListeningSession("abc", 7, 70, 1_800_000_000_000, 1_800_000_600_000, 600, 2.5, 12.5))
        ).jsonObject
        assertEquals("abc", body["sessionId"]!!.jsonPrimitive.content)
        assertEquals("2027-01-15T08:00:00Z", body["startedAt"]!!.jsonPrimitive.content)
        assertEquals("2027-01-15T08:10:00Z", body["endedAt"]!!.jsonPrimitive.content)
        assertEquals(600, body["durationSeconds"]!!.jsonPrimitive.content.toInt())
        assertEquals("listen", body["sessionType"]!!.jsonPrimitive.content)
        assertEquals("android", body["source"]!!.jsonPrimitive.content)
        assertEquals(12.5, body["endProgress"]!!.jsonPrimitive.content.toDouble(), 1e-9)
    }
}
