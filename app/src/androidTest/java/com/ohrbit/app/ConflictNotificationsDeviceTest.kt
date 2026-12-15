package com.ohrbit.app

import android.Manifest
import android.app.NotificationManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.ohrbit.app.data.LocalPosition
import com.ohrbit.app.data.PlaybackState
import com.ohrbit.app.data.ProgressConflict
import com.ohrbit.app.data.Provider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A conflict found with no screen open (playback resumed from the notification or headphones) is
 * shown as a notification, and the notification goes away once the conflict is settled. No server needed.
 */
@RunWith(AndroidJUnit4::class)
class ConflictNotificationsDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val nm = context.getSystemService(NotificationManager::class.java)
    private var visible = false
    private val notifications = ConflictNotifications(context) { visible }

    private val conflict = ProgressConflict(
        bookId = 7, bookTitle = "Signals in the Fog",
        local = LocalPosition(7, "a1", 900_000, 900_000, 1_800_000, 0, "rev-1", serverRevision = 4),
        server = PlaybackState("a1", 30_000, capturedAt = "2026-12-15T20:00:00Z", revision = 5, manifestRevision = "rev-1"),
        serverGlobalMs = 30_000, localChapter = "Chapter 8", serverChapter = "Chapter 7", totalMs = 1_800_000,
    )

    @Before
    fun grant() {
        instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        nm.cancelAll()
    }

    @After
    fun clear() = nm.cancelAll()

    private fun shown() = nm.activeNotifications.filter { it.notification.channelId == ConflictNotifications.CHANNEL }

    private fun waitFor(count: Int) {
        val until = System.currentTimeMillis() + 5_000
        while (shown().size != count && System.currentTimeMillis() < until) Thread.sleep(100)
    }

    @Test
    fun conflictInTheBackgroundIsNotifiedAndClearedWhenSettled() {
        instrumentation.runOnMainSync { notifications.update(Provider.Audiobookshelf, mapOf(7 to conflict)) }
        waitFor(1)
        val n = shown().single().notification
        assertEquals("Choose where to continue Signals in the Fog", n.extras.getString("android.title"))
        assertTrue(n.extras.getCharSequence("android.text").toString().contains("Audiobookshelf"))

        instrumentation.runOnMainSync { notifications.update(Provider.Audiobookshelf, emptyMap()) }
        waitFor(0)
        assertEquals(0, shown().size)
    }

    @Test
    fun conflictWhileTheAppIsOpenIsLeftToTheDialog() {
        visible = true
        instrumentation.runOnMainSync { notifications.update(Provider.BookOrbit, mapOf(7 to conflict)) }
        Thread.sleep(500)
        assertEquals(0, shown().size)
    }
}
