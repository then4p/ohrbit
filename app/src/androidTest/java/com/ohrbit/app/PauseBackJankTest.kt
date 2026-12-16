package com.ohrbit.app

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Choreographer
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.ohrbit.app.data.BookQuery
import com.ohrbit.app.data.Pagination
import com.ohrbit.app.data.Provider
import com.ohrbit.app.data.SortSpec
import com.ohrbit.app.ui.home.HomeViewModel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.TimeUnit

/**
 * Measures "pause, then go straight back": plays a book, opens the player, pauses and goes back in
 * the same moment (as a quick tap and back gesture would), and records the next two seconds on the
 * main thread. Runs on every test server that is up, over the Library tab and over Home. Results
 * are logged under the `OhrbitPerf` tag, per round and as medians:
 *
 *   make test-server SERVER_TESTS=com.ohrbit.app.PauseBackJankTest && adb logcat -d -s OhrbitPerf
 *
 * `otherMs`/`otherLongestMs` (main-thread work that isn't drawing a frame: syncing, parsing,
 * library queries) is the number to compare. Frame counts are logged too, but a headless emulator
 * draws in software at ~100 ms a frame, which drowns out anything the app does; on a real phone a
 * piece of `other` work over ~16 ms is a dropped frame. Use a large library (a few hundred books)
 * to see the costs that grow with it. Optional arguments: `ohrbitPerfRounds`, `ohrbitPerfServers`
 * (provider ids), `ohrbitPerfControl=true` (also measure plain playback without a pause),
 * `ohrbitPerfSync=false` (hold back Home's sync on pause, to see what the pause alone costs).
 * Main-thread stack samples (one per millisecond) are summed up per phase and per app method.
 *
 * Runs without a Compose test rule on purpose: the rule drives every composition from a test clock,
 * so the app's animations and effects wouldn't run in real time. Home's automatic sync on pause
 * (at most every 30 minutes) is let through on every round, as after a long listening session.
 */
@RunWith(AndroidJUnit4::class)
class PauseBackJankTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val args = InstrumentationRegistry.getArguments()
    private val user = args.getString("ohrbitUser") ?: "admin"
    private val password = args.getString("ohrbitPassword") ?: "Orbit-Test-2026"
    private val rounds = args.getString("ohrbitPerfRounds")?.toIntOrNull() ?: 6
    /** Comma-separated provider ids to measure (default: every server that is up). */
    private val only = args.getString("ohrbitPerfServers")?.split(',')?.toSet()
    /** Also record a window of plain playback with no pause, to see what the setup itself costs. */
    private val control = args.getString("ohrbitPerfControl") == "true"
    /** Let Home's sync on pause run in every round (default), or hold it back (`false`). */
    private val sync = args.getString("ohrbitPerfSync") != "false"
    private val servers = listOf(
        Triple(Provider.BookOrbit, args.getString("ohrbitServer") ?: "http://localhost:3000", "/api/v1/auth/login-options"),
        Triple(Provider.Audiobookshelf, args.getString("ohrbitAbsServer") ?: "http://localhost:13378", "/status"),
        Triple(Provider.Grimmory, args.getString("ohrbitGrimmoryServer") ?: "http://localhost:6060", "/"),
    )

    private val app = instrumentation.targetContext.applicationContext as OhrbitApp
    private val c get() = app.container
    private var before = Provider.DEFAULT

    @Before
    fun setUp() {
        assumeTrue("Emulator only", isEmulator())
        before = c.activeProvider.value
    }

    @After
    fun tearDown() = runBlocking {
        if (!isEmulator()) return@runBlocking
        withContext(kotlinx.coroutines.Dispatchers.Main) {
            c.playback.pause()
            c.switchProvider(before)
        }
    }

    @Test
    fun pauseThenBackToLibrary() = measure("Library")

    @Test
    fun pauseThenBackToHome() = measure("Home")

    private fun measure(tab: String) {
        var ran = 0
        for ((p, url, probe) in servers) {
            if (only != null && p.id !in only) continue
            if (!reachable(url + probe)) continue
            ran++
            val bookId = runBlocking(kotlinx.coroutines.Dispatchers.Main) {
                if (c.sessionFor(p)?.baseUrl?.trimEnd('/') != url.trimEnd('/') || c.sessions.needsReauthFor(p)) c.signIn(p, url, user, password)
                else c.switchProvider(p)
                c.api.queryBooks(BookQuery(sort = listOf(SortSpec("title", "asc")), pagination = Pagination(0, 50))).items
                    .first { it.title == "Signals in the Fog" }.id
            }
            val scenario = ActivityScenario.launch<MainActivity>(Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            try {
                // No Compose test rule: it would drive the app's frames from a test clock instead of the display.
                // Home is where the app opens: no tap, so accessibility stays out of the measurement.
                if (tab != "Home") click(tab)
                SystemClock.sleep(2_000)
                val results = (1..rounds).map { round(scenario, bookId) }
                report(p, tab, results)
            } finally {
                scenario.close()
            }
        }
        assumeTrue("No test server is up", ran > 0)
    }

    private class Round(
        /** Main-thread stack samples (1 per ms): how often each of the app's methods was on the stack, and each phase. */
        val methods: Map<String, Int>, val phases: Map<String, Int>,
        val frames: Int, val janky: Int, val worstFrameMs: Long, val longTasks: Int, val longestTaskMs: Long, val blockedMs: Long,
        /** Main-thread work outside drawing frames (sync, parsing, queries): in total, and the longest single piece. */
        val otherMs: Long, val otherLongestMs: Long,
    )

    private fun round(scenario: ActivityScenario<MainActivity>, bookId: Int): Round {
        instrumentation.runOnMainSync { c.playback.play(bookId) }
        waitFor(20_000) { c.playback.state.value?.isPlaying == true }
        SystemClock.sleep(3_000)
        scenario.onActivity {
            it.startActivity(Intent(it, MainActivity::class.java).putExtra(MainActivity.EXTRA_OPEN_PLAYER, true).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP))
        }
        SystemClock.sleep(2_000)
        check(find("Minimize player") != null) { "the player didn't open" }
        if (control) {
            val idle = Recorder()
            instrumentation.runOnMainSync { idle.start() }
            SystemClock.sleep(2_000)
            instrumentation.runOnMainSync { idle.stop() }
            val r = idle.result()
            Log.i(TAG, "control (playing, no pause): f=${r.frames} j=${r.janky} worst=${r.worstFrameMs} blocked=${r.blockedMs} other=${r.otherMs} otherMax=${r.otherLongestMs}")
        }

        // As after a long listening session: Home's sync on pause isn't held back by its 30-minute limit.
        // With ohrbitPerfSync=false it is, to see what the pause itself costs.
        HomeViewModel::class.java.getDeclaredField("lastSync").apply { isAccessible = true }
            .setLong(null, if (sync) 0L else SystemClock.elapsedRealtime())

        val recorder = Recorder()
        instrumentation.runOnMainSync {
            recorder.start()
            Log.i(TAG, "pause+back")
            c.playback.pause()
            scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        }
        SystemClock.sleep(2_000)
        instrumentation.runOnMainSync { recorder.stop() }
        check(find("Minimize player") == null) { "back didn't close the player" }
        // Let the sync and reloads finish before the next round.
        SystemClock.sleep(4_000)
        return recorder.result()
    }

    /** Frame intervals from Choreographer and the duration of every main-thread message. */
    private inner class Recorder {
        private val frameTimes = mutableListOf<Long>()
        private val tasks = mutableListOf<Long>()
        private val other = mutableListOf<Long>()
        @Volatile private var running = false
        private var taskStart = 0L
        @Volatile private var taskIsFrame = false
        @Volatile private var inTask = false
        private val methods = HashMap<String, Int>()
        private val phases = HashMap<String, Int>()
        private val sampler = Thread {
            val main = Looper.getMainLooper().thread
            while (running) {
                if (inTask) sample(main.stackTrace, taskIsFrame)
                SystemClock.sleep(1)
            }
        }

        private fun sample(stack: Array<StackTraceElement>, frame: Boolean) {
            fun has(s: String) = stack.any { s in it.className || s in it.methodName }
            val phase = when {
                !frame -> "non-frame"
                has("Recomposer") || has("recompose") -> "frame:compose"
                has("MeasureAndLayoutDelegate") || has("measureAndLayout") -> "frame:layout"
                has("dispatchDraw") || has("RenderNode") || has("draw") -> "frame:draw"
                else -> "frame:other"
            }
            synchronized(phases) {
                phases.merge(phase, 1, Int::plus)
                if (phase == "frame:draw") methods.merge("top " + stack.take(4).joinToString(" < ") { "${it.className.substringAfterLast('.')}.${it.methodName}" }, 1, Int::plus)
                stack.asSequence()
                    .filter { it.className.startsWith("com.ohrbit.") && "Test" !in it.className }
                    .map { "${it.className.substringAfterLast('.').substringBefore('$')}.${it.methodName.substringBefore('-')}" }
                    .distinct()
                    .forEach { methods.merge("$phase ${it}", 1, Int::plus) }
            }
        }
        private val vsyncMs = 1000.0 / (instrumentation.targetContext.getSystemService(android.hardware.display.DisplayManager::class.java)
            .getDisplay(android.view.Display.DEFAULT_DISPLAY)?.refreshRate ?: 60f)
        private val callback = object : Choreographer.FrameCallback {
            override fun doFrame(frameTimeNanos: Long) {
                if (!running) return
                frameTimes += SystemClock.uptimeMillis()
                Choreographer.getInstance().postFrameCallback(this)
            }
        }

        fun start() {
            running = true
            Looper.getMainLooper().setMessageLogging { line ->
                if (line.startsWith(">>>>>")) {
                    taskStart = SystemClock.uptimeMillis()
                    taskIsFrame = "Choreographer" in line
                    inTask = true
                } else if (line.startsWith("<<<<<") && taskStart > 0) {
                    inTask = false
                    val ms = SystemClock.uptimeMillis() - taskStart
                    tasks += ms
                    if (!taskIsFrame) other += ms
                }
            }
            Choreographer.getInstance().postFrameCallback(callback)
            sampler.start()
        }

        fun stop() {
            running = false
            Looper.getMainLooper().setMessageLogging(null)
        }

        fun result(): Round {
            val intervals = frameTimes.zipWithNext { a, b -> b - a }
            return Round(
                methods = synchronized(phases) { HashMap(methods) }, phases = synchronized(phases) { HashMap(phases) },
                frames = frameTimes.size,
                janky = intervals.count { it > vsyncMs * 1.5 },
                worstFrameMs = intervals.maxOrNull() ?: 0,
                longTasks = tasks.count { it > vsyncMs },
                longestTaskMs = tasks.maxOrNull() ?: 0,
                blockedMs = tasks.filter { it > vsyncMs }.sum(),
                otherMs = other.sum(),
                otherLongestMs = other.maxOrNull() ?: 0,
            )
        }
    }

    private fun report(p: Provider, tab: String, rs: List<Round>) {
        val phases = rs.flatMap { it.phases.entries }.groupBy({ it.key }, { it.value }).mapValues { it.value.sum() / rs.size }
        Log.i(TAG, "${p.label}/$tab samples/round (~ms on main): $phases")
        rs.flatMap { it.methods.entries }.groupBy({ it.key }, { it.value }).mapValues { it.value.sum() / rs.size }
            .entries.sortedByDescending { it.value }.take(40)
            .forEach { Log.i(TAG, "${p.label}/$tab   ${it.value}ms  ${it.key}") }
        fun med(f: (Round) -> Number) = rs.map { f(it).toDouble() }.sorted().let { (it[(it.size - 1) / 2] + it[it.size / 2]) / 2 }
        val rows = rs.joinToString(" | ") { "f=${it.frames} j=${it.janky} worst=${it.worstFrameMs} blocked=${it.blockedMs} other=${it.otherMs} otherMax=${it.otherLongestMs}" }
        Log.i(TAG, "${p.label}/$tab rounds: $rows")
        Log.i(
            TAG,
            "${p.label}/$tab MEDIAN frames=${med { it.frames }} janky=${med { it.janky }} worstFrameMs=${med { it.worstFrameMs }} " +
                "longTasks=${med { it.longTasks }} longestTaskMs=${med { it.longestTaskMs }} blockedMs=${med { it.blockedMs }} " +
                "otherMs=${med { it.otherMs }} otherLongestMs=${med { it.otherLongestMs }}",
        )
    }

    private fun waitFor(ms: Long, condition: () -> Boolean) {
        val until = SystemClock.uptimeMillis() + ms
        while (!condition()) {
            check(SystemClock.uptimeMillis() < until) { "timed out" }
            SystemClock.sleep(50)
        }
    }

    /** Taps the on-screen element described as [description], through accessibility like a screen reader would. */
    private fun click(description: String) {
        waitFor(15_000) { find(description) != null }
        var node = find(description)
        while (node != null && !node.isClickable) node = node.parent
        checkNotNull(node) { "nothing clickable for $description" }.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK)
    }

    private fun find(description: String): android.view.accessibility.AccessibilityNodeInfo? {
        // The accessibility cache can hold nodes that are already gone (a closed player, say).
        instrumentation.uiAutomation.clearCache()
        val root = instrumentation.uiAutomation.rootInActiveWindow ?: return null
        val queue = ArrayDeque(listOf(root))
        while (queue.isNotEmpty()) {
            val n = queue.removeFirst()
            if (n.contentDescription?.toString() == description || n.text?.toString() == description) return n
            for (i in 0 until n.childCount) n.getChild(i)?.let(queue::add)
        }
        return null
    }

    private fun reachable(url: String): Boolean = runCatching {
        OkHttpClient.Builder().callTimeout(3, TimeUnit.SECONDS).build()
            .newCall(Request.Builder().url(url).build()).execute().use { it.code < 500 }
    }.getOrDefault(false)

    private fun isEmulator() =
        Build.HARDWARE in setOf("ranchu", "goldfish") || Build.PRODUCT.startsWith("sdk_") || Build.FINGERPRINT.contains("emulator")

    companion object {
        private const val TAG = "OhrbitPerf"
    }
}
