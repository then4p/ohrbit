package com.example.audiobookorbit.ui.main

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
import androidx.compose.material.icons.outlined.LibraryBooks
import androidx.compose.material.icons.rounded.DownloadForOffline
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.LibraryBooks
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
import com.example.audiobookorbit.ui.book.BookScreen
import com.example.audiobookorbit.ui.common.appContainer
import com.example.audiobookorbit.ui.downloads.DownloadsScreen
import com.example.audiobookorbit.ui.home.HomeScreen
import com.example.audiobookorbit.ui.library.LibraryScreen
import com.example.audiobookorbit.ui.player.MiniPlayer
import com.example.audiobookorbit.ui.player.PlayerScreen
import com.example.audiobookorbit.ui.settings.SettingsScreen
import kotlinx.serialization.Serializable

@Serializable object HomeRoute
@Serializable object LibraryRoute
@Serializable object DownloadsRoute
@Serializable object SettingsRoute
@Serializable data class BookRoute(val id: Int)

private data class Tab(val route: Any, val label: String, val icon: ImageVector, val selectedIcon: ImageVector)

private val tabs = listOf(
    Tab(HomeRoute, "Home", Icons.Outlined.Home, Icons.Rounded.Home),
    Tab(LibraryRoute, "Library", Icons.Outlined.LibraryBooks, Icons.Rounded.LibraryBooks),
    Tab(DownloadsRoute, "Downloads", Icons.Outlined.DownloadForOffline, Icons.Rounded.DownloadForOffline),
)

/** Lets any screen open a book, start playback, or ask for the notification permission. */
class Navigator(
    val openBook: (Int) -> Unit,
    val openSettings: () -> Unit,
    val openPlayer: () -> Unit,
    val ensureNotificationPermission: () -> Unit,
    val back: () -> Unit,
    val signInAgain: () -> Unit,
    /** Home tells us whether its card for the playing book is on screen (then the mini player hides). */
    val setPlayingCardVisible: (Boolean) -> Unit = {},
)

@Composable
fun MainScreen(openPlayerRequest: Int, onSignInAgain: (String) -> Unit) {
    val c = appContainer()
    val context = LocalContext.current
    val nav = rememberNavController()
    val backStack by nav.currentBackStackEntryAsState()
    val destination = backStack?.destination
    val nowPlaying by c.playback.state.collectAsStateWithLifecycle()
    var playerOpen by rememberSaveable { mutableStateOf(false) }
    var playingCardVisible by remember { mutableStateOf(false) }
    LaunchedEffect(openPlayerRequest) { if (openPlayerRequest > 0 && c.playback.state.value != null) playerOpen = true }

    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    // If local network access was revoked after setup, ask again (a home server is unreachable without it).
    val localNetworkLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    LaunchedEffect(Unit) { c.playback.preloadLastBook() }
    LaunchedEffect(Unit) {
        if (!com.example.audiobookorbit.LocalNetwork.granted(context)) localNetworkLauncher.launch(com.example.audiobookorbit.LocalNetwork.PERMISSION)
    }
    val navigator = Navigator(
        openBook = { id -> playerOpen = false; nav.navigate(BookRoute(id)) { launchSingleTop = true } },
        openSettings = { nav.navigate(SettingsRoute) { launchSingleTop = true } },
        openPlayer = { playerOpen = true },
        ensureNotificationPermission = {
            if (Build.VERSION.SDK_INT >= 33 &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        },
        back = { nav.popBackStack() },
        signInAgain = { c.sessions.current?.let { onSignInAgain(it.baseUrl) } },
        setPlayingCardVisible = { playingCardVisible = it },
    )
    val onTopLevel = tabs.any { tab -> destination?.hasRoute(tab.route::class) == true }

    // Predictive back: the player shrinks and lifts its corners as the back gesture progresses,
    // previewing the screen underneath, then closes if the gesture is committed.
    var backProgress by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(playerOpen) { if (playerOpen) backProgress = 0f }
    PredictiveBackHandler(enabled = playerOpen) { events ->
        try {
            events.collect { backProgress = it.progress }
            playerOpen = false
        } catch (e: kotlinx.coroutines.CancellationException) {
            backProgress = 0f
            throw e
        }
    }
    val back by animateFloatAsState(backProgress, spring(stiffness = Spring.StiffnessHigh), label = "back")
    val motion = MaterialTheme.motionScheme

    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface)) {
        Column(Modifier.fillMaxSize()) {
            Box(Modifier.weight(1f)) {
                // Tabs fade through (Material's guidance for peer destinations); drilling into a book
                // or Settings slides along the horizontal axis, and back reverses it.
                fun AnimatedContentTransitionScope<NavBackStackEntry>.isDrillIn() =
                    targetState.destination.let { it.hasRoute<BookRoute>() || it.hasRoute<SettingsRoute>() } &&
                        !initialState.destination.hasRoute<BookRoute>().and(targetState.destination.hasRoute<SettingsRoute>())
                fun AnimatedContentTransitionScope<NavBackStackEntry>.isDrillOut() =
                    initialState.destination.let { it.hasRoute<BookRoute>() || it.hasRoute<SettingsRoute>() }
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
                        if (isDrillIn()) slideInHorizontally(slide) { it }
                        else fadeIn(motion.defaultEffectsSpec()) + scaleIn(motion.defaultSpatialSpec(), initialScale = 0.94f)
                    },
                    exitTransition = {
                        if (isDrillIn()) slideOutHorizontally(slide) { -it / 4 }
                        else fadeOut(motion.fastEffectsSpec())
                    },
                    popEnterTransition = {
                        if (isDrillOut()) slideInHorizontally(slide) { -it / 4 }
                        else fadeIn(motion.defaultEffectsSpec()) + scaleIn(motion.defaultSpatialSpec(), initialScale = 0.94f)
                    },
                    popExitTransition = {
                        if (isDrillOut()) slideOutHorizontally(slide) { it }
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
                }
            }
            // Mini player sits above the navigation bar, Google Podcasts / YouTube Music style.
            // On Home, the continue card already is the player; the mini player rises out of the
            // navigation bar once that card scrolls away, growing its space as it comes.
            val onHome = destination?.hasRoute<HomeRoute>() == true
            AnimatedVisibility(
                nowPlaying != null && !(onHome && playingCardVisible),
                enter = expandVertically(motion.defaultSpatialSpec(), expandFrom = Alignment.Top) +
                    slideInVertically(motion.slowSpatialSpec()) { it / 2 } +
                    scaleIn(motion.slowSpatialSpec(), initialScale = 0.92f, transformOrigin = TransformOrigin(0.5f, 1f)) +
                    fadeIn(motion.defaultEffectsSpec()),
                exit = shrinkVertically(motion.fastSpatialSpec(), shrinkTowards = Alignment.Top) +
                    slideOutVertically(motion.fastSpatialSpec()) { it / 2 } +
                    scaleOut(motion.fastSpatialSpec(), targetScale = 0.92f, transformOrigin = TransformOrigin(0.5f, 1f)) +
                    fadeOut(motion.fastEffectsSpec()),
            ) {
                nowPlaying?.let { np ->
                    Surface(color = if (onTopLevel) MaterialTheme.colorScheme.surfaceContainer else MaterialTheme.colorScheme.surface) {
                        MiniPlayer(
                            np,
                            onOpen = { playerOpen = true },
                            onToggle = c.playback::togglePlayPause,
                            modifier = Modifier
                                .then(if (!onTopLevel) Modifier.windowInsetsPadding(WindowInsets.navigationBars) else Modifier)
                                .padding(horizontal = 8.dp, vertical = 6.dp),
                        )
                    }
                }
            }
            if (onTopLevel) {
                NavigationBar {
                    tabs.forEach { tab ->
                        val selected = destination?.hasRoute(tab.route::class) == true
                        NavigationBarItem(
                            selected = selected,
                            onClick = {
                                nav.navigate(tab.route) {
                                    popUpTo(nav.graph.findStartDestination().id) { saveState = true }
                                    launchSingleTop = true
                                    restoreState = true
                                }
                            },
                            icon = { Icon(if (selected) tab.selectedIcon else tab.icon, null) },
                            label = { Text(tab.label) },
                        )
                    }
                }
            }
        }

        AnimatedVisibility(
            visible = playerOpen && nowPlaying != null,
            enter = slideInVertically(motion.slowSpatialSpec()) { it } + fadeIn(motion.defaultEffectsSpec()),
            exit = slideOutVertically(motion.defaultSpatialSpec()) { it } + fadeOut(motion.defaultEffectsSpec()),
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
                nowPlaying?.let { PlayerScreen(it, onCollapse = { playerOpen = false }, navigator = navigator) }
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
