package com.ohrbit.app

import android.content.Intent
import android.os.Build
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.ohrbit.app.data.BookQuery
import com.ohrbit.app.data.PlayerNav
import com.ohrbit.app.data.Pagination
import com.ohrbit.app.data.Provider
import com.ohrbit.app.data.SortSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertNull
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.TimeUnit

/**
 * The player's ways to its book's page and series, picked in Settings: links (the title and a
 * series button) and a scroll down to cards. Each page opened from the player goes back to the
 * player, and the scrolling player still pulls down to minimize.
 *
 * Screenshots go to /data/local/tmp/ohrbit-*.png, for a look by eye.
 */
@RunWith(AndroidJUnit4::class)
class PlayerNavServerTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val args = InstrumentationRegistry.getArguments()
    private val server = args.getString("ohrbitServer") ?: "http://localhost:3000"
    private val user = args.getString("ohrbitUser") ?: "admin"
    private val password = args.getString("ohrbitPassword") ?: "Orbit-Test-2026"

    private val app = instrumentation.targetContext.applicationContext as OhrbitApp
    private val c get() = app.container
    private var before = Provider.DEFAULT
    private var navBefore = PlayerNav.Links

    @Before
    fun setUp() {
        assumeTrue("Server tests only run on an emulator", isEmulator())
        before = c.activeProvider.value
        navBefore = c.settings.current.playerNav
    }

    @After
    fun tearDown() = runBlocking {
        if (!isEmulator()) return@runBlocking
        withContext(Dispatchers.Main) {
            c.settings.update { it.copy(playerNav = navBefore) }
            c.playback.pause()
            c.switchProvider(before)
        }
    }

    @Test
    fun linksOpenTheBookAndSeriesAndBackReturnsToThePlayer() {
        val scenario = openPlayer(PlayerNav.Links)
        try {
            shot("links-player")
            click("The Orbit Cycle · Book 1")
            waitFor { find("SERIES") != null && find("Minimize player") == null }
            shot("links-series")
            back(scenario)
            waitFor { find("Minimize player") != null }
            SystemClock.sleep(1_500) // the series page closes once the player covers it
            assertNull("the series page stayed open under the player", find("SERIES"))

            clickAction("Open the book's page")
            waitFor { find("More options") != null && find("Minimize player") == null }
            shot("links-book")
            back(scenario)
            waitFor { find("Minimize player") != null }
        } finally {
            scenario.close()
        }
    }

    @Test
    fun scrollLeadsToTheSeriesAndPullsDownToMinimize() {
        val scenario = openPlayer(PlayerNav.Scroll)
        try {
            val m = app.resources.displayMetrics
            val x = m.widthPixels / 2
            shot("scroll-player")
            shell("input swipe $x ${m.heightPixels * 8 / 10} $x ${m.heightPixels * 2 / 10} 400")
            waitFor { find("See the series") != null }
            SystemClock.sleep(800)
            shot("scroll-cards")
            click("See the series")
            SystemClock.sleep(1_500)
            shot("scroll-after-click")
            waitFor { find("SERIES") != null && find("Minimize player") == null }
            back(scenario)
            waitFor { find("Minimize player") != null }
            SystemClock.sleep(1_500)

            // Back at the top (it may have kept its scroll): pull down from the top to minimize.
            shell("input swipe $x ${m.heightPixels * 2 / 10} $x ${m.heightPixels * 8 / 10} 400")
            SystemClock.sleep(600)
            shell("input swipe $x ${m.heightPixels * 2 / 10} $x ${m.heightPixels * 8 / 10} 400")
            SystemClock.sleep(1_500)
            assertNull("pulling down didn't minimize the player", find("Minimize player"))
        } finally {
            scenario.close()
        }
    }

    private fun openPlayer(mode: PlayerNav): ActivityScenario<MainActivity> {
        assumeTrue("No BookOrbit test server at $server", reachable("$server/api/v1/auth/login-options"))
        val bookId = runBlocking(Dispatchers.Main) {
            c.settings.update { it.copy(playerNav = mode) }
            if (c.sessionFor(Provider.BookOrbit)?.baseUrl?.trimEnd('/') != server.trimEnd('/') || c.sessions.needsReauthFor(Provider.BookOrbit)) {
                c.signIn(Provider.BookOrbit, server, user, password)
            } else c.switchProvider(Provider.BookOrbit)
            c.api.queryBooks(BookQuery(sort = listOf(SortSpec("title", "asc")), pagination = Pagination(0, 50))).items
                .first { it.title == "The Orbit of Echoes" }.id
        }
        val scenario = ActivityScenario.launch<MainActivity>(Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        click("Home")
        instrumentation.runOnMainSync { c.playback.play(bookId) }
        waitFor(20_000) { c.playback.state.value?.isLoading == false }
        instrumentation.runOnMainSync { c.playback.pause() }
        scenario.onActivity {
            it.startActivity(Intent(it, MainActivity::class.java).putExtra(MainActivity.EXTRA_OPEN_PLAYER, true).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP))
        }
        waitFor { find("Minimize player") != null }
        SystemClock.sleep(1_500)
        return scenario
    }

    private fun back(scenario: ActivityScenario<MainActivity>) =
        instrumentation.runOnMainSync { scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() } }

    private fun shell(cmd: String) = instrumentation.uiAutomation.executeShellCommand(cmd).close()

    /** Saved where the build's uninstall doesn't reach it. */
    private fun shot(name: String) = shell("screencap -p /data/local/tmp/ohrbit-$name.png")

    /** Taps the element whose click action is labelled [label]. */
    private fun clickAction(label: String) {
        var node: AccessibilityNodeInfo? = null
        waitFor {
            instrumentation.uiAutomation.clearCache()
            node = all().firstOrNull { n -> n.actionList.any { it.id == AccessibilityNodeInfo.ACTION_CLICK && it.label?.toString() == label } }
            node != null
        }
        node!!.performAction(AccessibilityNodeInfo.ACTION_CLICK)
    }

    private fun all(): List<AccessibilityNodeInfo> {
        val root = instrumentation.uiAutomation.rootInActiveWindow ?: return emptyList()
        val out = mutableListOf<AccessibilityNodeInfo>()
        val queue = ArrayDeque(listOf(root))
        while (queue.isNotEmpty()) {
            val n = queue.removeFirst()
            out += n
            for (i in 0 until n.childCount) n.getChild(i)?.let(queue::add)
        }
        return out
    }

    private fun waitFor(ms: Long = 15_000, condition: () -> Boolean) {
        val until = SystemClock.uptimeMillis() + ms
        while (!condition()) {
            check(SystemClock.uptimeMillis() < until) { "timed out" }
            SystemClock.sleep(100)
        }
    }

    /** Taps the on-screen element described as [description], through accessibility like a screen reader would. */
    private fun click(description: String) {
        waitFor { find(description) != null }
        var node = find(description)
        while (node != null && !node.isClickable) node = node.parent
        checkNotNull(node) { "nothing clickable for $description" }.performAction(AccessibilityNodeInfo.ACTION_CLICK)
    }

    private fun find(description: String): AccessibilityNodeInfo? {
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

    private fun isEmulator() =
        Build.HARDWARE in setOf("ranchu", "goldfish") || Build.PRODUCT.startsWith("sdk_") || Build.FINGERPRINT.contains("emulator")

    private fun reachable(url: String): Boolean = runCatching {
        OkHttpClient.Builder().callTimeout(3, TimeUnit.SECONDS).build()
            .newCall(Request.Builder().url(url).build()).execute().use { it.code < 500 }
    }.getOrDefault(false)
}
