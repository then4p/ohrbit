package com.ohrbit.app

import android.view.Choreographer
import androidx.activity.ComponentActivity
import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.runtime.Recomposer
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.platform.AndroidUiDispatcher
import androidx.compose.ui.platform.AndroidUiFrameClock
import androidx.compose.ui.platform.ComposeView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.ohrbit.app.ui.player.ScrubBar
import com.ohrbit.app.ui.theme.AppTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AndroidJUnit4::class)
class ScrubBarAnimationTest {

    /**
     * When paused (playing = false), ScrubBar must not keep requesting animation frames on the
     * frame clock indefinitely (which otherwise keeps Choreographer waking at 60-120Hz).
     */
    @Test
    fun pausedScrubBar_doesNotKeepRequestingAnimationFrames() {
        val frameRequests = AtomicInteger(0)
        var recomposer: Recomposer? = null
        var scope: CoroutineScope? = null

        val scenario = ActivityScenario.launch(ComponentActivity::class.java)
        try {
            scenario.onActivity { activity ->
                val uiClock = AndroidUiFrameClock(Choreographer.getInstance())
                val countingClock = object : MonotonicFrameClock {
                    override suspend fun <R> withFrameNanos(onFrame: (Long) -> R): R {
                        frameRequests.incrementAndGet()
                        return uiClock.withFrameNanos(onFrame)
                    }
                }
                val normalScale = object : MotionDurationScale {
                    override val scaleFactor: Float = 1f
                }
                val ctx = AndroidUiDispatcher.Main + countingClock + normalScale
                val rec = Recomposer(ctx)
                recomposer = rec
                val s = CoroutineScope(ctx + Job())
                scope = s
                s.launch { rec.runRecomposeAndApplyChanges() }

                val view = ComposeView(activity).apply {
                    setParentCompositionContext(rec)
                    setContent {
                        AppTheme {
                            ScrubBar(
                                fraction = 0.4f,
                                cachedFraction = 0.7f,
                                onScrub = {},
                                onSeek = {},
                                label = "Book",
                                playing = false,
                            )
                        }
                    }
                }
                activity.setContentView(view)
            }

            // Wait for initial composition and any settle animation to finish: wait until no
            // frame requests arrive for a continuous 300ms quiet window (bounded at 3s so a
            // broken infinite animation still reaches the assertion below and fails cleanly).
            val settleDeadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(3)
            var lastCount = frameRequests.get()
            var quietSince = System.nanoTime()
            while (System.nanoTime() < settleDeadline) {
                Thread.sleep(50)
                val now = System.nanoTime()
                val count = frameRequests.get()
                if (count != lastCount) {
                    lastCount = count
                    quietSince = now
                } else if (now - quietSince >= java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(300)) {
                    break
                }
            }

            frameRequests.set(0)
            Thread.sleep(600)

            val framesWhileIdle = frameRequests.get()
            assertEquals(
                "Paused ScrubBar should request 0 animation frames while idle, but requested $framesWhileIdle in 600ms",
                0,
                framesWhileIdle,
            )
        } finally {
            scenario.onActivity {
                recomposer?.cancel()
                scope?.cancel()
            }
            scenario.close()
        }
    }
}
