package com.ohrbit.app.ui.main

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ohrbit.app.data.LandscapeLayout
import com.ohrbit.app.ui.common.appContainer
import com.ohrbit.app.ui.player.BesideStrip
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** The widest the player's pane gets; on narrower tablets it's 3/8 of the width. */
private val PlayerPaneMax = 480.dp
/** The narrowest the player's pane gets (a phone held sideways), short of half the width. */
private val PlayerPaneMin = 380.dp
/** The narrowest a page may get to make room for a series beside the player. */
private val NarrowPaneMin = 320.dp

/**
 * Whether the player gets a pane of its own beside the pages. Tablets in landscape always do;
 * phones held sideways do unless "Landscape layout" is set to the full-screen player. Portrait
 * keeps the phone layout everywhere.
 */
@Composable
fun usePlayerPane(): Boolean {
    val settings by appContainer().settings.settings.collectAsStateWithLifecycle()
    val conf = LocalConfiguration.current
    val w = conf.screenWidthDp
    val h = conf.screenHeightDp
    return when {
        w <= h || w < 600 -> false
        w >= 840 && h >= 600 -> true
        else -> settings.landscapeLayout == LandscapeLayout.PlayerPane
    }
}

/**
 * The tablet's panes, side by side: the pages ([pages], with the tabs), the player's pane and,
 * after a left swipe of the player, the playing book's series ([series]). The player's pane
 * holds the player while it's open ([playerOpen]) and, once minimized, the playing book's page
 * ([bookPage]) in its place: the player slides down off it and back up over it, as it does
 * over the whole screen on a phone. With nothing loaded ([hasBook] false) the pages take the
 * whole width, and the player's pane slides in from the right when a book is.
 *
 * Sliding between the two places of [strip] narrows the pages to make room: everything moves
 * together, in the layout pass alone, so a drag doesn't recompose the pages.
 */
@Composable
fun TabletPanes(
    strip: BesideStrip,
    hasBook: Boolean,
    playerOpen: Boolean,
    /** The predictive back gesture's progress on the player (0 to 1): it shrinks into a card. */
    back: Float,
    pages: @Composable () -> Unit,
    player: @Composable () -> Unit,
    bookPage: @Composable () -> Unit,
    series: @Composable (String) -> Unit,
) {
    val motion = MaterialTheme.motionScheme
    val shown by animateFloatAsState(if (hasBook) 1f else 0f, motion.defaultSpatialSpec(), label = "playerPane")
    val density = LocalDensity.current
    val visible = remember { MutableTransitionState(playerOpen) }
    visible.targetState = playerOpen

    Layout(
        content = {
            Box(Modifier.layoutId("pages").clipToBounds()) { pages() }
            if (hasBook || shown > 0f) {
                Box(Modifier.layoutId("player").clipToBounds()) {
                    // The book's page only exists while the player isn't fully covering it.
                    if (!visible.currentState || !visible.targetState) {
                        Surface(color = MaterialTheme.colorScheme.surface, modifier = Modifier.fillMaxSize()) { bookPage() }
                    }
                    AnimatedVisibility(
                        visibleState = visible,
                        enter = slideInVertically(motion.slowSpatialSpec()) { it } + fadeIn(motion.defaultEffectsSpec()),
                        exit = slideOutVertically(motion.defaultSpatialSpec()) { it } + fadeOut(motion.defaultEffectsSpec()),
                    ) {
                        Box(
                            Modifier.fillMaxSize().graphicsLayer {
                                val scale = 1f - 0.1f * back
                                scaleX = scale; scaleY = scale
                                translationY = with(density) { 48.dp.toPx() } * back
                                shape = RoundedCornerShape(36.dp * back)
                                clip = back > 0f
                            }
                        ) { player() }
                    }
                }
            }
            strip.series?.let { name ->
                Box(Modifier.layoutId("series").clipToBounds()) {
                    Surface(color = MaterialTheme.colorScheme.surface, modifier = Modifier.fillMaxSize()) { series(name) }
                }
            }
        },
        modifier = Modifier.fillMaxSize(),
    ) { measurables, constraints ->
        val w = constraints.maxWidth
        val h = constraints.maxHeight
        val playerW = min(PlayerPaneMax.toPx(), max(w * 0.375f, PlayerPaneMin.toPx())).coerceAtMost(w * 0.5f)
        val half = (w - playerW) / 2f
        strip.travelPx = half.coerceAtLeast(1f)
        strip.roomForSeries = half >= NarrowPaneMin.toPx()
        // Read here, not in composition: a swipe only lays the panes out again.
        val p = strip.progress.value
        val wide = w - playerW * shown
        val pagesW = (wide + (half - wide) * p).roundToInt().coerceIn(1, w + playerW.roundToInt())
        val playerX = pagesW
        val seriesW = half.roundToInt().coerceAtLeast(1)
        fun fixed(width: Int) = Constraints.fixed(width.coerceAtLeast(1), h)
        val placeables = measurables.map { m ->
            m.layoutId to m.measure(
                when (m.layoutId) {
                    "pages" -> fixed(pagesW)
                    "player" -> fixed(playerW.roundToInt())
                    else -> fixed(seriesW)
                }
            )
        }
        layout(w, h) {
            placeables.forEach { (id, pl) ->
                when (id) {
                    "pages" -> pl.place(0, 0)
                    "player" -> pl.place(playerX, 0, zIndex = 1f)
                    else -> pl.place(playerX + playerW.roundToInt(), 0)
                }
            }
        }
    }
}
