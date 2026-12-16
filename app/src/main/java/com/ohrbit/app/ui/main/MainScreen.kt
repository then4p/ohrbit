package com.ohrbit.app.ui.main

import kotlinx.coroutines.launch
import androidx.compose.animation.core.LinearEasing
import androidx.compose.ui.unit.IntOffset
import androidx.compose.animation.core.animateDp
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.AnimatedContentScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.expandVertically
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideInHorizontally
import androidx.navigation.NavBackStackEntry
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.runtime.mutableFloatStateOf
import androidx.activity.compose.PredictiveBackHandler
import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DownloadForOffline
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.automirrored.outlined.LibraryBooks
import androidx.compose.material.icons.rounded.DownloadForOffline
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.automirrored.rounded.LibraryBooks
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import com.ohrbit.app.ui.book.BookScreen
import com.ohrbit.app.ui.common.appContainer
import com.ohrbit.app.ui.downloads.DownloadsScreen
import com.ohrbit.app.ui.home.HomeScreen
import com.ohrbit.app.ui.library.LibraryScreen
import com.ohrbit.app.ui.player.PlayerScreen
import com.ohrbit.app.ui.settings.SettingsScreen
import kotlinx.serialization.Serializable
import com.ohrbit.app.ui.series.SeriesScreen
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.EnterTransition
import androidx.navigation.NavDestination

@Serializable object HomeRoute
@Serializable object LibraryRoute
@Serializable object DownloadsRoute
@Serializable object SettingsRoute
@Serializable data class BookRoute(val id: Int)
@Serializable data class SeriesRoute(val name: String)

private data class Tab(val route: Any, val label: String, val icon: ImageVector, val selectedIcon: ImageVector)

private val tabs = listOf(
    Tab(HomeRoute, "Home", Icons.Outlined.Home, Icons.Rounded.Home),
    Tab(LibraryRoute, "Library", Icons.AutoMirrored.Outlined.LibraryBooks, Icons.AutoMirrored.Rounded.LibraryBooks),
)

/** Lets any screen open a book, start playback, or ask for the notification permission. */
class Navigator(
    val openBook: (Int) -> Unit,
    val openSettings: () -> Unit,
    /** Downloads lives under Settings now that the bottom bar has just Home and Library. */
    val openDownloads: () -> Unit = {},
    /** Call after the user starts listening from a screen; opens the full player if that's turned on. */
    val startedListening: () -> Unit = {},
    val openPlayer: () -> Unit,
    val ensureNotificationPermission: () -> Unit,
    val back: () -> Unit,
    val signInAgain: () -> Unit,
    /** Home tells us whether its card for the playing book is on screen (then the mini player hides). */
    val setPlayingCardVisible: (Boolean) -> Unit = {},
    val openSeries: (String) -> Unit = {},
    /** The big player is being swiped right: its book's page slides in from the left, under it. */
    val revealBook: (Int) -> Unit = {},
    /** The big player is being swiped left: its series slides in from the right, under it. */
    val revealSeries: (String) -> Unit = {},
    /** The swiped player has left the screen. */
    val playerSwipedAway: () -> Unit = {},
    /** A sideways swipe of the big player sprang back: the page put beside it goes again. */
    val revealCancelled: () -> Unit = {},
    /** How far the big player is swiped sideways; the page beside it follows. */
    val playerSide: com.ohrbit.app.ui.player.PlayerSideSwipe = com.ohrbit.app.ui.player.PlayerSideSwipe(),
    /**
     * A page beside the player was swiped back to it: the player comes in from the right (from a
     * book's page) or the left (from a series). A page the player was swiped away to closes.
     */
    val swipeBackToPlayer: (fromLeft: Boolean) -> Unit = {},
    /** The player is in its own pane beside this page (tablet), never off to its side. */
    val playerBeside: Boolean = false,
    /** The player is swiped sideways to the book's page and series (the Swipes setting), so they swipe back to it. */
    val sideSwipes: Boolean = false,
    /** The player's link to a book's page: back from there returns to the player. */
    val bookFromPlayer: (Int) -> Unit = openBook,
    /** The player's link to its series: back from there returns to the player. */
    val seriesFromPlayer: (String) -> Unit = openSeries,
)

@Composable
fun MainScreen(openPlayerRequest: Int, onSignInAgain: (String) -> Unit) {
    val c = appContainer()
    val context = LocalContext.current
    val nav = rememberNavController()
    val backStack by nav.currentBackStackEntryAsState()
    val destination = backStack?.destination
    // The playback state changes twice a second while a book plays. This screen reads only
    // whether there is a book and which one (hasBook, playingId); the dock and the player read
    // the rest themselves, so a tick doesn't recompose every page.
    val nowPlayingState = c.playback.state.collectAsStateWithLifecycle()
    val hasBook by remember { androidx.compose.runtime.derivedStateOf { nowPlayingState.value != null } }
    val playingId by remember { androidx.compose.runtime.derivedStateOf { nowPlayingState.value?.bookId } }
    var playerOpen by rememberSaveable { mutableStateOf(false) }
    // How the player arrives and leaves. A book's page sits to the player's left, so from there it
    // slides in from the right (the opposite of swiping the player right to get to that page);
    // swiped sideways it has already left the screen by the time it closes, so it just goes.
    // -1 from the left, 1 from the right, 0 up from the bottom.
    var playerFrom by remember { mutableStateOf(0) }
    // The page the player was last swiped away to; swiping back to the player closes it.
    var revealedEntry by remember { mutableStateOf<String?>(null) }
    // Where the player comes back from: the left of a series (-1), the right of a book's page (1),
    // or below a page its link opened (0).
    var revealedPlayerFrom by remember { mutableStateOf(1) }
    var playerSwiped by remember { mutableStateOf(false) }
    // Pages put beside a swiped player appear at once (they move with the player instead).
    var revealInstant by remember { mutableStateOf(false) }
    // The page a sideways swipe put beside the player, if it had to open one.
    var peekedEntry by remember { mutableStateOf<String?>(null) }
    val playerSide = remember { com.ohrbit.app.ui.player.PlayerSideSwipe() }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    // The page under a player sliding in from the side gets pushed the other way a little, like a drill-in.
    val pushed = remember { androidx.compose.animation.core.Animatable(0f) }
    // Tablets in landscape (and, by default, phones held sideways) keep the player open in a
    // pane of its own beside the pages.
    val wide = usePlayerPane()
    val settingsState = c.settings.settings.collectAsStateWithLifecycle()
    val playerNav by remember { androidx.compose.runtime.derivedStateOf { settingsState.value.playerNav } }
    var besideOpen by rememberSaveable { mutableStateOf(true) }
    val strip = remember { com.ohrbit.app.ui.player.BesideStrip() }
    // A newly loaded book starts with its player open.
    LaunchedEffect(hasBook) { if (!hasBook) besideOpen = true }
    fun closeSeries() {
        if (strip.series == null) return
        scope.launch {
            strip.progress.animateTo(0f, com.ohrbit.app.ui.player.PlayerSwipeSpring)
            strip.series = null
        }
    }
    fun showPlayer(fromLeft: Boolean = false, fromRight: Boolean = false) {
        if (wide) { besideOpen = true; return }
        if (playerOpen) return
        playerFrom = if (fromLeft) -1 else if (fromRight) 1 else 0
        playerSwiped = false
        revealInstant = false
        playerOpen = true
        if (fromLeft || fromRight) scope.launch {
            pushed.animateTo(if (fromLeft) 0.25f else -0.25f, com.ohrbit.app.ui.player.PlayerSwipeSpring)
            pushed.snapTo(0f) // hidden under the player by now
        }
    }
    LaunchedEffect(openPlayerRequest) { if (openPlayerRequest > 0 && c.playback.state.value != null) showPlayer() }

    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    // If local network access was revoked after setup, ask again (a home server is unreachable without it).
    val localNetworkLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    LaunchedEffect(Unit) { c.playback.preloadLastBook() }
    LaunchedEffect(Unit) {
        if (!com.ohrbit.app.LocalNetwork.granted(context)) localNetworkLauncher.launch(com.ohrbit.app.LocalNetwork.PERMISSION)
    }
    fun backToPlayer(from: Int = revealedPlayerFrom) {
        val entry = nav.currentBackStackEntry?.id
        showPlayer(fromLeft = from < 0, fromRight = from > 0)
        if (entry != null && entry == revealedEntry) scope.launch {
            // Closed once the player covers it, so it's simply gone when the player leaves again.
            kotlinx.coroutines.delay(700)
            if (nav.currentBackStackEntry?.id == entry) nav.popBackStack()
            revealedEntry = null
        }
    }
    // A page the player's links open sits over the page under the player; back closes it and
    // brings the player back up, as if the page had opened over the player.
    fun openFromPlayer(route: Any) {
        playerOpen = false
        nav.navigate(route) { launchSingleTop = true }
        revealedEntry = nav.currentBackStackEntry?.id
        revealedPlayerFrom = 0
    }
    fun ensureNotifications() {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
    val phoneNavigator = Navigator(
        openBook = { id -> playerOpen = false; nav.navigate(BookRoute(id)) { launchSingleTop = true } },
        openSettings = { nav.navigate(SettingsRoute) { launchSingleTop = true } },
        openDownloads = { nav.navigate(DownloadsRoute) { launchSingleTop = true } },
        startedListening = {
            if (c.settings.current.openPlayerOnPlay) showPlayer(fromRight = nav.currentDestination?.hasRoute<BookRoute>() == true)
        },
        openPlayer = { showPlayer() },
        ensureNotificationPermission = ::ensureNotifications,
        // From a page the player was swiped away to, back returns to the player, like swiping back.
        back = {
            if (!playerOpen && revealedEntry != null && nav.currentBackStackEntry?.id == revealedEntry) backToPlayer()
            else nav.popBackStack()
        },
        signInAgain = { c.sessions.current?.let { onSignInAgain(it.baseUrl) } },
        openSeries = { name -> playerOpen = false; nav.navigate(SeriesRoute(name)) { launchSingleTop = true } },
        revealBook = { id ->
            revealInstant = true
            peekedEntry = null
            if (nav.currentBackStackEntry?.destination?.hasRoute<BookRoute>() != true || nav.currentBackStackEntry?.toRoute<BookRoute>()?.id != id) {
                nav.navigate(BookRoute(id)) { launchSingleTop = true }
                peekedEntry = nav.currentBackStackEntry?.id
            }
        },
        revealSeries = { name ->
            revealInstant = true
            peekedEntry = null
            if (nav.currentBackStackEntry?.destination?.hasRoute<SeriesRoute>() != true || nav.currentBackStackEntry?.toRoute<SeriesRoute>()?.name != name) {
                nav.navigate(SeriesRoute(name)) { launchSingleTop = true }
                peekedEntry = nav.currentBackStackEntry?.id
            }
        },
        revealCancelled = {
            // Back under the player, which covers it all again.
            if (peekedEntry != null && nav.currentBackStackEntry?.id == peekedEntry) nav.popBackStack()
            peekedEntry = null
        },
        // The page has arrived, so later navigation is back to the usual slides.
        playerSwipedAway = {
            playerSwiped = true; playerOpen = false; revealInstant = false
            peekedEntry?.let { revealedEntry = it; revealedPlayerFrom = if (playerSide.side < 0) -1 else 1 }; peekedEntry = null
            playerSide.side = 0; playerSide.offset = 0f
        },
        playerSide = playerSide,
        swipeBackToPlayer = { fromLeft -> backToPlayer(if (fromLeft) -1 else 1) },
        sideSwipes = playerNav == com.ohrbit.app.data.PlayerNav.Swipes,
        bookFromPlayer = { id -> openFromPlayer(BookRoute(id)) },
        seriesFromPlayer = { name -> openFromPlayer(SeriesRoute(name)) },
    )
    // On a tablet nothing opens over the player: pages open beside it, and the series swipe
    // goes back when another page is opened.
    val tabletNavigator = Navigator(
        openBook = { id -> closeSeries(); nav.navigate(BookRoute(id)) { launchSingleTop = true } },
        openSettings = { nav.navigate(SettingsRoute) { launchSingleTop = true } },
        openDownloads = { nav.navigate(DownloadsRoute) { launchSingleTop = true } },
        startedListening = { if (c.settings.current.openPlayerOnPlay) besideOpen = true },
        openPlayer = { besideOpen = true },
        ensureNotificationPermission = ::ensureNotifications,
        back = { nav.popBackStack() },
        signInAgain = { c.sessions.current?.let { onSignInAgain(it.baseUrl) } },
        openSeries = { name -> closeSeries(); nav.navigate(SeriesRoute(name)) { launchSingleTop = true } },
        playerBeside = true,
    )
    // The series swiped in beside the player: back, or swiping toward the player, returns to it.
    val seriesNavigator = Navigator(
        openBook = tabletNavigator.openBook,
        openSettings = tabletNavigator.openSettings,
        openDownloads = tabletNavigator.openDownloads,
        startedListening = tabletNavigator.startedListening,
        openPlayer = tabletNavigator.openPlayer,
        ensureNotificationPermission = ::ensureNotifications,
        back = { closeSeries() },
        signInAgain = tabletNavigator.signInAgain,
        openSeries = tabletNavigator.openSeries,
        swipeBackToPlayer = { closeSeries() },
    )
    val navigator = if (wide) tabletNavigator else phoneNavigator
    fun minimize() { besideOpen = false; closeSeries() }

    // Predictive back: the player shrinks and lifts its corners as the back gesture progresses,
    // previewing the screen underneath, then closes if the gesture is committed.
    var backProgress by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(playerOpen, besideOpen) { backProgress = 0f }
    val playerBack: suspend (kotlinx.coroutines.flow.Flow<androidx.activity.BackEventCompat>) -> Unit = { events ->
        try {
            events.collect { backProgress = it.progress }
            if (wide) minimize() else playerOpen = false
        } catch (e: kotlinx.coroutines.CancellationException) {
            backProgress = 0f
            throw e
        }
    }
    // On a tablet, back first goes back through the pages (their handler is registered later, so
    // it comes first) and then minimizes the player. On a phone the player covers the pages, so
    // its handler is registered after theirs (further down) and closes it first.
    if (wide) PredictiveBackHandler(enabled = besideOpen && hasBook && strip.series == null, onBack = playerBack)
    val back by animateFloatAsState(backProgress, spring(stiffness = Spring.StiffnessHigh), label = "back")
    val motion = MaterialTheme.motionScheme

    // Long-pressing a book anywhere opens this menu.
    var menuCard by remember { mutableStateOf<com.ohrbit.app.data.BookCard?>(null) }
    val menuScope = androidx.compose.runtime.rememberCoroutineScope()
    var removeDownloadCard by remember { mutableStateOf<com.ohrbit.app.data.BookCard?>(null) }
    removeDownloadCard?.let { card ->
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { removeDownloadCard = null },
            title = { Text("Remove download?") },
            text = { Text("This book will no longer be available offline. Your listening progress is kept.") },
            confirmButton = { androidx.compose.material3.TextButton(onClick = { c.downloads.remove(card.id); removeDownloadCard = null }) { Text("Remove") } },
            dismissButton = { androidx.compose.material3.TextButton(onClick = { removeDownloadCard = null }) { Text("Cancel") } },
        )
    }
    val conflicts by c.progress.conflicts.collectAsStateWithLifecycle()
    val activeProvider by c.activeProvider.collectAsStateWithLifecycle()
    conflicts.values.firstOrNull()?.let { conflict ->
        com.ohrbit.app.ui.common.ProgressConflictDialog(
            conflict = conflict,
            providerLabel = activeProvider.label,
            onChoose = { choice -> scope.launch { c.playback.resolveConflict(conflict, choice) } },
            onDismiss = { c.playback.dismissConflict(conflict.bookId) },
        )
    }
    // Resetting deletes listening history on the server, so it asks first.
    var resetCard by remember { mutableStateOf<com.ohrbit.app.data.BookCard?>(null) }
    resetCard?.let { card ->
        com.ohrbit.app.ui.common.ResetProgressDialog(
            card = card,
            onDismiss = { resetCard = null },
            onConfirm = {
                resetCard = null
                menuScope.launch { com.ohrbit.app.ui.common.performResetProgress(c, context, card) }
            },
        )
    }
    menuCard?.let { card ->
        com.ohrbit.app.ui.common.BookMenuSheet(
            card,
            onDismiss = { menuCard = null },
            onReset = { resetCard = it },
            onDownload = { book ->
                navigator.ensureNotificationPermission()
                menuScope.launch {
                    val manifest = c.library.manifest(book.id)
                    val base = c.sessions.current?.baseUrl
                    if (manifest == null || base == null) {
                        android.widget.Toast.makeText(context, "Couldn't reach the server", android.widget.Toast.LENGTH_SHORT).show()
                        return@launch
                    }
                    // Downloads what you'll hear next first, like the book page does.
                    val np = c.playback.state.value
                    val from = when {
                        book.isFinished -> 0L
                        np?.bookId == book.id -> np.positionMs
                        else -> c.progress.positions.value[book.id]?.globalMs ?: 0L
                    }
                    c.downloads.download(book.id, manifest, from) { c.api.assetUrl(base, book.id, it) }
                }
            },
            onRemoveDownload = { book ->
                val d = c.downloads.books.value[book.id]
                // A finished download asks first; one still in progress just stops.
                if (d?.state == com.ohrbit.app.media.BookDownload.State.Completed) removeDownloadCard = book else c.downloads.remove(book.id)
            },
            onOpenInServer = { url -> com.ohrbit.app.ui.common.openExternalUrl(context, url) },
            onPlay = { book ->
                // Skips the book page: resumes where you left off, or starts over if it's finished.
                val np = c.playback.state.value
                if (np?.bookId == book.id) { if (!np.isPlaying) c.playback.togglePlayPause() }
                else c.playback.play(book.id, if (book.isFinished) 0L else null)
                if (np?.bookId == book.id && np.isPlaying) showPlayer() else navigator.startedListening()
            },
        ) { book, listened ->
            menuScope.launch { com.ohrbit.app.ui.common.performSetListened(c, context, book, listened) }
        }
    }

    // The pages, with their transitions: the same back stack on a phone and in a tablet's pane.
    val pages: @Composable () -> Unit = {
                // Tabs fade through (Material's guidance for peer destinations); drilling into a book
                // or Settings slides along the horizontal axis, and back reverses it.
                fun NavDestination.isDetail() = hasRoute<BookRoute>() || hasRoute<SeriesRoute>() || hasRoute<SettingsRoute>() || hasRoute<DownloadsRoute>()
                fun AnimatedContentTransitionScope<NavBackStackEntry>.isDrillIn() =
                    targetState.destination.isDetail() &&
                        !initialState.destination.hasRoute<BookRoute>().and(targetState.destination.hasRoute<SettingsRoute>())
                fun AnimatedContentTransitionScope<NavBackStackEntry>.isDrillOut() = initialState.destination.isDetail()
                // Book and Settings pages slide in over the screen they open from and slide back out
                // the same way (following the finger during a back swipe). The spring doesn't
                // bounce: an overshoot would open a gap at the screen edge.
                val slide = motion.defaultEffectsSpec<IntOffset>()
                // During a back swipe the gesture scrubs the animation: a linear timeline makes the
                // page move in step with the finger (a spring would race ahead of it). It's short
                // because after release the rest of it plays at this pace, which should feel at
                // least as quick as opening.
                val track = tween<IntOffset>(250, easing = LinearEasing)
                NavHost(
                    nav, startDestination = HomeRoute,
                    enterTransition = {
                        if (revealInstant) EnterTransition.None
                        else if (isDrillIn()) slideInHorizontally(slide) { it }
                        else fadeIn(motion.defaultEffectsSpec()) + scaleIn(motion.defaultSpatialSpec(), initialScale = 0.94f)
                    },
                    exitTransition = {
                        if (revealInstant) ExitTransition.None
                        else if (isDrillIn()) slideOutHorizontally(slide) { -it / 4 }
                        else fadeOut(motion.fastEffectsSpec())
                    },
                    popEnterTransition = {
                        if (revealInstant) EnterTransition.None
                        else if (isDrillOut()) slideInHorizontally(slide) { -it / 4 }
                        else fadeIn(motion.defaultEffectsSpec()) + scaleIn(motion.defaultSpatialSpec(), initialScale = 0.94f)
                    },
                    popExitTransition = {
                        if (revealInstant) ExitTransition.None
                        else if (isDrillOut()) slideOutHorizontally(slide) { it }
                        else fadeOut(motion.fastEffectsSpec())
                    },
                    // The back swipe scrubs the same animation as going back (instead of the default
                    // shrink-to-centre), so the page follows the finger out to the right.
                    predictivePopEnterTransition = {
                        if (isDrillOut()) slideInHorizontally(track) { -it / 4 }
                        else fadeIn(motion.defaultEffectsSpec()) + scaleIn(motion.defaultSpatialSpec(), initialScale = 0.94f)
                    },
                    predictivePopExitTransition = {
                        if (isDrillOut()) slideOutHorizontally(track) { it }
                        else fadeOut(motion.fastEffectsSpec())
                    },
                ) {
                    composable<HomeRoute> { Page { HomeScreen(navigator) } }
                    composable<LibraryRoute> { Page { LibraryScreen(navigator) } }
                    composable<DownloadsRoute> { Page { DownloadsScreen(navigator) } }
                    composable<SettingsRoute> { Page { SettingsScreen(navigator) } }
                    composable<BookRoute> { entry -> Page { BookScreen(entry.toRoute<BookRoute>().id, navigator) } }
                    composable<SeriesRoute> { entry -> Page { SeriesScreen(entry.toRoute<SeriesRoute>().name, navigator) } }
                }
    }
    val dockTabs = tabs.map { DockTab(it.label, it.icon, it.selectedIcon) }
    val selectedTab = tabs.indexOfFirst { tab -> destination?.hasRoute(tab.route::class) == true }.takeIf { it >= 0 }
    fun selectTab(i: Int) {
        // A page opened from a tab (a book, a series) belongs to that tab. Its own tab button goes
        // back to the tab's top: switching to it would restore the stack it's already in, page included.
        val tabRoutes = tabs.map { it.route::class }
        val inTab = nav.currentBackStack.value.lastOrNull { e -> tabRoutes.any { e.destination.hasRoute(it) } }
        if (inTab?.destination?.hasRoute(tabs[i].route::class) == true) {
            nav.popBackStack(inTab.destination.id, inclusive = false)
            return
        }
        nav.navigate(tabs[i].route) {
            popUpTo(nav.graph.findStartDestination().id) { saveState = true }
            launchSingleTop = true
            restoreState = true
        }
    }

    androidx.compose.runtime.CompositionLocalProvider(com.ohrbit.app.ui.common.LocalBookMenu provides { menuCard = it }) {
    if (wide) {
        TabletPanes(
            strip = strip,
            hasBook = hasBook,
            playerOpen = besideOpen && hasBook,
            back = back,
            pages = {
                Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface)) {
                    Box(Modifier.weight(1f)) { pages() }
                    // Only Home and Library have the tabs. The playing book joins them while
                    // the player is minimized; otherwise it's in view beside them already.
                    AnimatedVisibility(
                        visible = selectedTab != null,
                        enter = expandVertically(motion.defaultSpatialSpec()) + fadeIn(motion.defaultEffectsSpec()),
                        exit = shrinkVertically(motion.defaultSpatialSpec()) + fadeOut(motion.fastEffectsSpec()),
                    ) {
                        NowPlayingDock(
                            nowPlayingState, show = !besideOpen,
                            tabs = dockTabs, selected = selectedTab, onSelect = ::selectTab,
                            onOpenPlayer = { showPlayer() },
                            onToggle = c.playback::togglePlayPause,
                            compact = true,
                        )
                    }
                }
            },
            player = { nowPlayingState.value?.let { PlayerScreen(it, onCollapse = ::minimize, navigator = navigator, beside = strip) } },
            bookPage = {
                playingId?.let { id ->
                    androidx.compose.runtime.key(id) { BookScreen(id, navigator, showPlayer = { besideOpen = true }) }
                }
            },
            series = { name -> SeriesScreen(name, seriesNavigator) },
        )
        // Registered after the pages, so back closes the series before it goes back a page.
        BackHandler(enabled = strip.series != null) { closeSeries() }
    } else
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface)) {
        Column(
            Modifier.fillMaxSize().graphicsLayer {
                // Beside a sideways-swiped player, the page moves with it; otherwise it may be pushed a little.
                val side = playerSide.side
                translationX = if (side != 0) playerSide.offset - side * size.width else size.width * pushed.value
            }
        ) {
            Box(Modifier.weight(1f)) { pages() }
            // One floating bar on every page: the tabs, plus the playing book's play button. It
            // replaces both the navigation bar and the mini player.
            NowPlayingDock(
                nowPlayingState, show = true,
                tabs = dockTabs,
                selected = selectedTab,
                onSelect = ::selectTab,
                onOpenPlayer = { showPlayer() },
                onToggle = c.playback::togglePlayPause,
                sideways = androidx.compose.ui.platform.LocalConfiguration.current.let { it.screenWidthDp > it.screenHeightDp && it.screenWidthDp >= 600 },
            )
        }

        // Back with the player open closes it. The handler is added when the player opens, so it
        // comes before the pages' own (the latest added goes first); otherwise back would pop
        // the pages behind the player (Library to Home) while the player stays open.
        if (playerOpen) PredictiveBackHandler(onBack = playerBack)

        // The system back gesture on a page beside the player does what swiping back does. It's
        // registered after the NavHost so it takes precedence over its pop.
        androidx.activity.compose.BackHandler(enabled = !playerOpen && hasBook && revealedEntry != null && backStack?.id == revealedEntry) {
            backToPlayer()
        }

        AnimatedVisibility(
            visible = playerOpen && hasBook,
            enter = if (playerFrom != 0) slideInHorizontally(com.ohrbit.app.ui.player.PlayerSwipeOffsetSpring) { it * playerFrom }
                else slideInVertically(motion.slowSpatialSpec()) { it } + fadeIn(motion.defaultEffectsSpec()),
            exit = if (playerSwiped) ExitTransition.None
                else slideOutVertically(motion.defaultSpatialSpec()) { it } + fadeOut(motion.defaultEffectsSpec()),
        ) {
            val density = LocalDensity.current
            Box(
                Modifier.graphicsLayer {
                    val scale = 1f - 0.1f * back
                    scaleX = scale; scaleY = scale
                    translationY = with(density) { 48.dp.toPx() } * back
                    shape = RoundedCornerShape(36.dp * back)
                    clip = back > 0f
                }
            ) {
                nowPlayingState.value?.let { PlayerScreen(it, onCollapse = { playerOpen = false }, navigator = navigator) }
            }
        }
    }
    }
}

/**
 * Every destination is an opaque sheet. Screens only paint behind their rows, so without this
 * the screen underneath shows through the gaps (headers, spacers) while a transition or the
 * predictive back gesture has both on screen.
 */
@Composable
private fun AnimatedContentScope.Page(content: @Composable () -> Unit) {
    // While moving (including mid back-gesture) the page reads as a card with rounded corners.
    val corner by transition.animateDp(label = "pageCorner") { if (it == EnterExitState.Visible) 0.dp else 28.dp }
    Box(
        Modifier.fillMaxSize()
            .graphicsLayer { shape = RoundedCornerShape(corner); clip = corner > 0.dp }
            .background(MaterialTheme.colorScheme.surface)
    ) {
        // A plain background doesn't set a text colour the way a Surface does; without this, text
        // falls back to black, which is unreadable in dark mode.
        androidx.compose.runtime.CompositionLocalProvider(
            androidx.compose.material3.LocalContentColor provides MaterialTheme.colorScheme.onSurface,
            content = content,
        )
    }
}
