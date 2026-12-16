package com.ohrbit.app

import android.content.Intent
import android.os.Build
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.ohrbit.app.data.BookQuery
import com.ohrbit.app.data.Pagination
import com.ohrbit.app.data.Provider
import com.ohrbit.app.data.SortSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.TimeUnit

/**
 * Back with the player open closes the player and leaves the page under it as it was. On the
 * Library tab the pages have a back stack of their own (Home, Library), and back used to pop that
 * behind the player instead: nothing moved on screen, and closing the player then showed Home.
 *
 * Runs the real app without a Compose test rule (signed in first, then launched), and finds things
 * on screen through accessibility.
 */
@RunWith(AndroidJUnit4::class)
class PlayerBackServerTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val args = InstrumentationRegistry.getArguments()
    private val server = args.getString("ohrbitServer") ?: "http://localhost:3000"
    private val user = args.getString("ohrbitUser") ?: "admin"
    private val password = args.getString("ohrbitPassword") ?: "Orbit-Test-2026"

    private val app = instrumentation.targetContext.applicationContext as OhrbitApp
    private val c get() = app.container
    private var before = Provider.DEFAULT
    private var navBefore = com.ohrbit.app.data.PlayerNav.Links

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
    fun backClosesThePlayerOverTheLibrary() {
        assumeTrue("No BookOrbit test server at $server", reachable("$server/api/v1/auth/login-options"))
        val bookId = runBlocking(Dispatchers.Main) {
            if (c.sessionFor(Provider.BookOrbit)?.baseUrl?.trimEnd('/') != server.trimEnd('/') || c.sessions.needsReauthFor(Provider.BookOrbit)) {
                c.signIn(Provider.BookOrbit, server, user, password)
            } else c.switchProvider(Provider.BookOrbit)
            c.api.queryBooks(BookQuery(sort = listOf(SortSpec("title", "asc")), pagination = Pagination(0, 50))).items
                .first { it.title == "Signals in the Fog" }.id
        }
        val scenario = ActivityScenario.launch<MainActivity>(Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        try {
            click("Library")
            waitFor { find("Search your library") != null }

            instrumentation.runOnMainSync { c.playback.play(bookId) }
            waitFor(20_000) { c.playback.state.value?.isLoading == false }
            scenario.onActivity {
                it.startActivity(Intent(it, MainActivity::class.java).putExtra(MainActivity.EXTRA_OPEN_PLAYER, true).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP))
            }
            waitFor { find("Minimize player") != null }

            instrumentation.runOnMainSync {
                c.playback.pause()
                scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
            }
            SystemClock.sleep(2_000) // the player's closing animation

            assertNull("the player is still open", find("Minimize player"))
            assertNotNull("not on the Library any more", find("Search your library"))
        } finally {
            scenario.close()
        }
    }

    /**
     * Home in the dock leaves a series page the player was swiped to. Swiped to from the Home tab,
     * the page sat on Home's own back stack, and switching to Home (which restores that stack)
     * put it straight back, so the button did nothing.
     */
    @Test
    fun homeLeavesASeriesSwipedToFromThePlayer() {
        assumeTrue("No BookOrbit test server at $server", reachable("$server/api/v1/auth/login-options"))
        val bookId = runBlocking(Dispatchers.Main) {
            c.settings.update { it.copy(playerNav = com.ohrbit.app.data.PlayerNav.Swipes) }
            if (c.sessionFor(Provider.BookOrbit)?.baseUrl?.trimEnd('/') != server.trimEnd('/') || c.sessions.needsReauthFor(Provider.BookOrbit)) {
                c.signIn(Provider.BookOrbit, server, user, password)
            } else c.switchProvider(Provider.BookOrbit)
            c.api.queryBooks(BookQuery(sort = listOf(SortSpec("title", "asc")), pagination = Pagination(0, 50))).items
                .first { it.title == "The Orbit of Echoes" }.id
        }
        val scenario = ActivityScenario.launch<MainActivity>(Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        try {
            click("Home")
            instrumentation.runOnMainSync { c.playback.play(bookId) }
            waitFor(20_000) { c.playback.state.value?.isLoading == false }
            instrumentation.runOnMainSync { c.playback.pause() }
            scenario.onActivity {
                it.startActivity(Intent(it, MainActivity::class.java).putExtra(MainActivity.EXTRA_OPEN_PLAYER, true).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP))
            }
            waitFor { find("Minimize player") != null }
            SystemClock.sleep(1_000)

            // Swipe the player left, across the middle of the screen, to its series.
            val m = app.resources.displayMetrics
            val y = m.heightPixels / 2
            instrumentation.uiAutomation.executeShellCommand("input swipe ${m.widthPixels * 8 / 10} $y ${m.widthPixels / 10} $y 250").close()
            waitFor { find("SERIES") != null && find("Minimize player") == null }

            click("Home")
            SystemClock.sleep(1_500)
            assertNull("still on the series page", find("SERIES"))
        } finally {
            scenario.close()
        }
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
