package com.ohrbit.app.media

import com.ohrbit.app.data.ListeningSession
import java.util.UUID

/**
 * Turns playback into listening sessions, which a server like BookOrbit counts for its stats and
 * streaks. A session runs from play to pause (or to the book changing). While it runs,
 * [checkpoint] gives the session so far under the same id, so a session cut short by the app
 * being killed still counts up to the last checkpoint; the server keeps the longest version.
 */
class ListeningTracker(
    /** Epoch millis, for the session's start and end. */
    private val wallClock: () -> Long = System::currentTimeMillis,
    /** A monotonic clock (elapsedRealtime), for how long playback actually ran. */
    private val elapsed: () -> Long,
) {
    private class Open(val id: String, val bookId: Int, val fileId: Int, val startedAt: Long, val startedElapsed: Long, val startPercent: Double?)

    private var open: Open? = null

    val isOpen: Boolean get() = open != null

    /**
     * Playback of [bookId] began. Returns the session this closes, if one for another book was
     * still open.
     */
    fun started(bookId: Int, fileId: Int, percent: Double?): ListeningSession? {
        val current = open
        if (current != null && current.bookId == bookId) return null
        val closed = stopped(percent = null)
        open = Open(UUID.randomUUID().toString(), bookId, fileId, wallClock(), elapsed(), percent)
        return closed
    }

    /** The open session so far, to save without ending it; null when nothing worth saving is open. */
    fun checkpoint(percent: Double?): ListeningSession? = open?.let { snapshot(it, percent) }

    /** Playback stopped: the finished session, or null if none was open or it was too short to count. */
    fun stopped(percent: Double?): ListeningSession? {
        val current = open ?: return null
        open = null
        return snapshot(current, percent)
    }

    private fun snapshot(o: Open, percent: Double?): ListeningSession? {
        val seconds = (elapsed() - o.startedElapsed).coerceAtLeast(0) / 1000
        if (seconds < MIN_SECONDS) return null
        val end = percent ?: o.startPercent
        return ListeningSession(
            sessionId = o.id,
            bookId = o.bookId,
            fileId = o.fileId,
            startedAt = o.startedAt,
            // Never more than the time that passed: the server caps the duration at the wall-clock span.
            endedAt = maxOf(wallClock(), o.startedAt + seconds * 1000),
            durationSeconds = seconds,
            progressDelta = if (percent != null && o.startPercent != null) percent - o.startPercent else null,
            endProgress = end?.coerceIn(0.0, 100.0),
        )
    }

    companion object {
        /** BookOrbit ignores sessions shorter than this. */
        const val MIN_SECONDS = 10L
        /** How often an open session is checkpointed while playing. */
        const val CHECKPOINT_MS = 5 * 60_000L
    }
}
