package com.ohrbit.app

import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.ohrbit.app.data.BookQuery
import com.ohrbit.app.data.Pagination
import com.ohrbit.app.data.Provider
import com.ohrbit.app.data.SortSpec
import com.ohrbit.app.ui.book.BookScreen
import com.ohrbit.app.ui.common.BookDetailMenu
import com.ohrbit.app.ui.common.BookMenuSheet
import com.ohrbit.app.ui.main.Navigator
import com.ohrbit.app.ui.theme.AppTheme
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.TimeUnit

/**
 * Verifies the book detail three-dots menu, the long-press menu, and the provider web detail URLs
 * against the live local BookOrbit, Audiobookshelf, and Grimmory test servers on an emulator.
 */
@RunWith(AndroidJUnit4::class)
class BookDetailMenuServerTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val args = InstrumentationRegistry.getArguments()
    private val boServer = args.getString("ohrbitServer") ?: "http://localhost:3000"
    private val absServer = args.getString("ohrbitAbsServer") ?: "http://localhost:13378"
    private val grimServer = args.getString("ohrbitGrimmoryServer") ?: "http://localhost:6060"
    private val user = args.getString("ohrbitUser") ?: "admin"
    private val password = args.getString("ohrbitPassword") ?: "Orbit-Test-2026"
    private val bookTitle = args.getString("ohrbitBook") ?: "The Orbit of Echoes"

    private val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as OhrbitApp
    private val c get() = app.container
    private val http = OkHttpClient.Builder().callTimeout(5, TimeUnit.SECONDS).build()
    private var before = Provider.DEFAULT

    @Before
    fun setUp() {
        assumeTrue("Server tests only run on an emulator", isEmulator())
        before = c.activeProvider.value
    }

    @After
    fun tearDown() = runBlocking {
        if (!isEmulator()) return@runBlocking
        c.switchProvider(before)
    }

    @Test
    fun bookOrbit_detailOverflowMenuAndLongPressMenuHaveCorrectLinkAndItems() {
        assumeTrue("No BookOrbit test server at $boServer", reachable("$boServer/api/v1/auth/setup-status"))
        val card = runBlocking {
            c.switchProvider(Provider.BookOrbit)
            if (c.sessions.sessionFor(Provider.BookOrbit)?.baseUrl?.trimEnd('/') != boServer.trimEnd('/')) {
                c.signIn(Provider.BookOrbit, boServer, user, password)
            }
            val page = c.library.home()
            val found = page.recentlyAdded.firstOrNull { it.title == bookTitle }
                ?: error("Test book '$bookTitle' not found on BookOrbit")
            c.api.resetReadingState(found.id)
            c.library.home().recentlyAdded.first { it.id == found.id }
        }

        val url = c.api.bookWebUrl(card.id)
        assertEquals("${boServer.trimEnd('/')}/book/${card.id}", url)
        assertWebRouteReachable(url!!)

        // 1. Detail screen: three-dots button opens context menu without download item, with Open in BookOrbit
        compose.setContent {
            AppTheme {
                BookScreen(
                    bookId = card.id,
                    navigator = Navigator(
                        openBook = {},
                        openSettings = {},
                        openPlayer = {},
                        ensureNotificationPermission = {},
                        back = {},
                        signInAgain = {},
                    ),
                )
            }
        }

        compose.waitUntil(5_000) {
            compose.onAllNodesWithText(bookTitle).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithContentDescription("More options").assertIsDisplayed().performClick()
        compose.onNodeWithText("Mark as listened").assertIsDisplayed()
        compose.onNodeWithText("Open in BookOrbit").assertIsDisplayed()
        assertEquals(0, compose.onAllNodesWithText("Play now").fetchSemanticsNodes().size)
        assertEquals(0, compose.onAllNodesWithText("Open player").fetchSemanticsNodes().size)
        assertEquals(0, compose.onAllNodesWithText("Download").fetchSemanticsNodes().size)
        assertEquals(0, compose.onAllNodesWithText("Remove download").fetchSemanticsNodes().size)
        assertEquals(0, compose.onAllNodesWithText("Cancel download").fetchSemanticsNodes().size)
    }

    @Test
    fun bookOrbit_longPressMenuHasDownloadAndOpenInBookOrbitLink() {
        assumeTrue("No BookOrbit test server at $boServer", reachable("$boServer/api/v1/auth/setup-status"))
        val card = runBlocking {
            c.switchProvider(Provider.BookOrbit)
            if (c.sessions.sessionFor(Provider.BookOrbit)?.baseUrl?.trimEnd('/') != boServer.trimEnd('/')) {
                c.signIn(Provider.BookOrbit, boServer, user, password)
            }
            c.library.home().recentlyAdded.first { it.title == bookTitle }
        }
        val expectedUrl = "${boServer.trimEnd('/')}/book/${card.id}"
        assertWebRouteReachable(expectedUrl)

        var openedUrl: String? = null
        compose.setContent {
            AppTheme {
                BookMenuSheet(
                    card = card,
                    onDismiss = {},
                    onPlay = {},
                    onReset = {},
                    onDownload = {},
                    onRemoveDownload = {},
                    onOpenInServer = { openedUrl = it },
                    setListened = { _, _ -> },
                )
            }
        }

        compose.onNodeWithText("Download").assertIsDisplayed()
        compose.onNodeWithText("Open in BookOrbit").assertIsDisplayed().performClick()
        compose.waitUntil(3_000) { openedUrl != null }
        assertEquals(expectedUrl, openedUrl)
    }

    @Test
    fun audiobookshelf_webLinkMatchesLiveItemRouteAndMenusShowOpenInAudiobookshelf() {
        assumeTrue("No Audiobookshelf test server at $absServer", reachable("$absServer/status"))
        val card = runBlocking {
            c.signIn(Provider.Audiobookshelf, absServer, user, password)
            c.api.queryBooks(BookQuery(sort = listOf(SortSpec("title", "asc")), pagination = Pagination(0, 50)))
                .items.first { it.title == bookTitle }
        }

        val url = c.api.bookWebUrl(card.id)
        assertNotNull("Audiobookshelf bookWebUrl should be present", url)
        assertTrue("Expected /item/<id>, got $url", url!!.startsWith("${absServer.trimEnd('/')}/item/"))
        assertTrue("Item key should not be blank: $url", url.substringAfter("/item/").isNotBlank())
        assertWebRouteReachable(url)

        var openedUrl: String? = null
        var expanded by mutableStateOf(true)
        compose.setContent {
            AppTheme {
                Box {
                    Button(onClick = { expanded = true }) { Text("Anchor") }
                    BookDetailMenu(
                        expanded = expanded,
                        card = card,
                        onDismiss = { expanded = false },
                        onReset = {},
                        onOpenInServer = { openedUrl = it },
                        setListened = { _, _ -> },
                    )
                }
            }
        }

        compose.onNodeWithText("Open in Audiobookshelf").assertIsDisplayed().performClick()
        compose.waitUntil(3_000) { openedUrl != null }
        assertEquals(url, openedUrl)
    }

    @Test
    fun grimmory_webLinkMatchesLiveBookRouteAndMenusShowOpenInGrimmory() {
        assumeTrue("No Grimmory test server at $grimServer", reachable("$grimServer/api/v1/healthcheck"))
        val card = runBlocking {
            c.signIn(Provider.Grimmory, grimServer, user, password)
            c.api.queryBooks(BookQuery(sort = listOf(SortSpec("title", "asc")), pagination = Pagination(0, 50)))
                .items.first { it.title == bookTitle }
        }

        val url = c.api.bookWebUrl(card.id)
        assertEquals("${grimServer.trimEnd('/')}/book/${card.id}", url)
        assertWebRouteReachable(url!!)

        var openedUrl: String? = null
        var expanded by mutableStateOf(true)
        compose.setContent {
            AppTheme {
                Box {
                    Button(onClick = { expanded = true }) { Text("Anchor") }
                    BookDetailMenu(
                        expanded = expanded,
                        card = card,
                        onDismiss = { expanded = false },
                        onReset = {},
                        onOpenInServer = { openedUrl = it },
                        setListened = { _, _ -> },
                    )
                }
            }
        }

        compose.onNodeWithText("Open in Grimmory").assertIsDisplayed().performClick()
        compose.waitUntil(3_000) { openedUrl != null }
        assertEquals(url, openedUrl)
    }

    private fun assertWebRouteReachable(url: String) {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
        assertEquals(Uri.parse(url), intent.data)
        http.newCall(Request.Builder().url(url).header("Accept", "text/html").build()).execute().use { resp ->
            assertEquals("Expected HTTP 200 for $url", 200, resp.code)
            val body = resp.body.string()
            assertTrue("Expected HTML document for $url", body.contains("<html", ignoreCase = true) || body.contains("<!doctype html", ignoreCase = true))
        }
    }

    private fun reachable(url: String): Boolean = runCatching {
        http.newCall(Request.Builder().url(url).build()).execute().use { it.isSuccessful }
    }.getOrDefault(false)

    private fun isEmulator() =
        Build.HARDWARE in setOf("ranchu", "goldfish") || Build.PRODUCT.startsWith("sdk_") || Build.FINGERPRINT.contains("emulator")
}
