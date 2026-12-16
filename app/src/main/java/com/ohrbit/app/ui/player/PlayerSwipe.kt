package com.ohrbit.app.ui.player

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Alignment
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlin.math.abs

/** Sideways speed, in px/s, that counts as a flick (about 200 dp/s on a typical phone). */
private const val SwipeFlick = 600f

/** Pages swiped in from beside the player move on this spring, so the two travel together. */
val PlayerSwipeSpring: FiniteAnimationSpec<Float> = spring(dampingRatio = 1f, stiffness = Spring.StiffnessMediumLow)
val PlayerSwipeOffsetSpring: FiniteAnimationSpec<IntOffset> = spring(dampingRatio = 1f, stiffness = Spring.StiffnessMediumLow, visibilityThreshold = IntOffset(1, 1))

/**
 * Where a sideways swipe of the big player is: which way it's going (-1 left, 1 right, 0 not
 * at all) and how far, in pixels. The page beside the player moves in step with it.
 */
@Stable
class PlayerSideSwipe {
    var side by mutableIntStateOf(0)
    var offset by mutableFloatStateOf(0f)
}

/**
 * The big player follows the finger. Sideways it moves fully and lifts into a card, with the
 * page beside it moving in alongside; up and down it only gives a little unless there's
 * somewhere to go.
 *
 * [onLeft] and [onRight] put the page on that side in place, as soon as a drag heads that way,
 * so it's the only thing that shows beside the player; [onPeekCancelled] takes it away again if
 * the player springs back, and [onSwipedAway] runs once the player is off screen. A null
 * action means that direction has nothing beside it, and the player only gives a little.
 */
@Composable
fun PlayerSwipe(
    onLeft: (() -> Unit)?,
    onRight: (() -> Unit)?,
    onUp: (() -> Unit)?,
    onDown: () -> Unit,
    onPeekCancelled: () -> Unit,
    onSwipedAway: () -> Unit,
    sideSwipe: PlayerSideSwipe,
    content: @Composable BoxScope.() -> Unit,
) {
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    val x = remember { Animatable(0f) }
    val y = remember { Animatable(0f) }
    val left by rememberUpdatedState(onLeft)
    val right by rememberUpdatedState(onRight)
    val up by rememberUpdatedState(onUp)
    val down by rememberUpdatedState(onDown)
    val away by rememberUpdatedState(onSwipedAway)
    val peekCancelled by rememberUpdatedState(onPeekCancelled)
    // The side whose page is in place beside the player. It outlives a drag that ends while the
    // player is still springing back, so a quick second drag carries on with the same page.
    var dir = 0

    // The gesture is read on this box, which stays put; the player inside it moves.
    Box(
        Modifier.fillMaxSize().pointerInput(Unit) {
            val tracker = VelocityTracker()
            var horizontal: Boolean? = null
            var dx = 0f
            var dy = 0f
            fun settle() {
                scope.launch {
                    x.animateTo(0f, PlayerSwipeSpring) { sideSwipe.offset = value }
                    if (dir != 0) { dir = 0; sideSwipe.side = 0; peekCancelled() }
                }
                scope.launch { y.animateTo(0f, PlayerSwipeSpring) }
            }
            detectDragGestures(
                onDragStart = { horizontal = null; dx = x.value; dy = 0f; tracker.resetTracking() },
                onDragCancel = { settle() },
                onDragEnd = {
                    val v = tracker.calculateVelocity()
                    val w = size.width.toFloat()
                    val h = size.height.toFloat()
                    if (horizontal == true) {
                        val d = dir
                        // Like a pager: a flick that way goes, or a short drag that isn't flicked back.
                        val flick = v.x * d
                        if (d != 0 && dx * d > 0 && (flick > SwipeFlick || (dx * d > w * 0.12f && flick > -SwipeFlick))) {
                            haptics.performHapticFeedback(HapticFeedbackType.GestureEnd)
                            scope.launch {
                                x.animateTo(d * w, PlayerSwipeSpring, initialVelocity = v.x) { sideSwipe.offset = value }
                                dir = 0
                                away()
                            }
                        } else settle()
                    } else {
                        val upAction = up
                        when {
                            dy > 0 && (dy > h * 0.18f || v.y > 1500f) -> down()
                            dy < 0 && upAction != null && (dy < -h * 0.06f || v.y < -1200f) -> {
                                haptics.performHapticFeedback(HapticFeedbackType.GestureEnd)
                                upAction(); settle()
                            }
                            else -> settle()
                        }
                    }
                },
            ) { change, drag ->
                change.consume()
                tracker.addPosition(change.uptimeMillis, change.position)
                if (horizontal == null) horizontal = abs(drag.x) > abs(drag.y)
                if (horizontal == true) {
                    dx += drag.x
                    if (dir == 0 && dx != 0f) {
                        val d = if (dx < 0) -1 else 1
                        val action = if (d < 0) left else right
                        if (action != null) { dir = d; sideSwipe.side = d; action() }
                    }
                    // Full travel toward the page beside; a little give the other way.
                    val to = if (dir != 0 && dx * dir > 0) dx else dx * 0.15f
                    sideSwipe.offset = to
                    scope.launch { x.snapTo(to) }
                } else {
                    dy += drag.y
                    // Down follows the finger (it closes the player); up only hints at the chapters.
                    scope.launch { y.snapTo(if (dy > 0) dy else dy * if (up != null) 0.3f else 0.08f) }
                }
            }
        }
    ) {
        Box(
            Modifier.fillMaxSize().graphicsLayer {
                translationX = x.value
                translationY = y.value
                // Lifts into a card as it leaves, like a page in a stack.
                val lift = ((abs(x.value) / size.width) * 2f + (y.value.coerceAtLeast(0f) / size.height) * 2f).coerceIn(0f, 1f)
                val scale = 1f - 0.06f * lift
                scaleX = scale; scaleY = scale
                shape = RoundedCornerShape(32.dp * lift)
                clip = lift > 0f
            },
            content = content,
        )
    }
}

/**
 * A page beside the big player: swiping toward the player's side brings it back. The player
 * comes in from the right on a book's page and from the left on a series page, the reverse of
 * how the player left. A slim handle on that edge shows the page can be swiped.
 */
@Composable
fun SwipeToPlayer(
    /** The player is to the left (swipe right to bring it in), or to the right. */
    playerOnLeft: Boolean,
    enabled: Boolean,
    onOpen: () -> Unit,
    content: @Composable () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    val x = remember { Animatable(0f) }
    val open by rememberUpdatedState(onOpen)
    val sign = if (playerOnLeft) 1f else -1f
    Box(
        Modifier.fillMaxSize().then(
            if (!enabled) Modifier else Modifier.pointerInput(playerOnLeft) {
                val tracker = VelocityTracker()
                var dx = 0f
                detectHorizontalDragGestures(
                    onDragStart = { dx = 0f; tracker.resetTracking() },
                    onDragCancel = { scope.launch { x.animateTo(0f, PlayerSwipeSpring) } },
                    onDragEnd = {
                        val v = tracker.calculateVelocity().x * sign
                        val moved = dx * sign
                        if (moved > 0 && (v > SwipeFlick || (moved > size.width * 0.1f && v > -SwipeFlick))) {
                            haptics.performHapticFeedback(HapticFeedbackType.GestureEnd)
                            open()
                            // The player slides in over the page; once it's covered, put it back.
                            scope.launch { kotlinx.coroutines.delay(700); x.snapTo(0f) }
                        } else scope.launch { x.animateTo(0f, PlayerSwipeSpring) }
                    },
                ) { change, drag ->
                    change.consume()
                    tracker.addPosition(change.uptimeMillis, change.position)
                    dx += drag
                    // Toward the player it follows the finger, at a slower pace; the other way it holds.
                    scope.launch { x.snapTo(if (dx * sign > 0) dx * 0.5f else 0f) }
                }
            }
        )
    ) {
        Box(Modifier.fillMaxSize().graphicsLayer { translationX = x.value }) { content() }
        androidx.compose.animation.AnimatedVisibility(
            visible = enabled,
            enter = androidx.compose.animation.fadeIn(),
            exit = androidx.compose.animation.fadeOut(),
            modifier = Modifier.align(if (playerOnLeft) Alignment.CenterStart else Alignment.CenterEnd),
        ) {
            // Stretches a little as the page is pulled, like the chapters sheet's drag handle.
            val pull = (abs(x.value) / 120f).coerceIn(0f, 1f)
            Box(
                Modifier.padding(horizontal = 6.dp).size(width = 4.dp, height = 40.dp + 16.dp * pull)
                    .graphicsLayer { translationX = x.value }
                    .background(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f + 0.4f * pull), CircleShape),
            )
        }
    }
}

/**
 * The tablet's strip of panes: the pages, the player and, after a left swipe, the playing book's
 * series. [progress] is 0 with the player on the right and 1 with the series there and the
 * player in the middle; it goes a little past either end while a swipe has nowhere to go.
 * [series] is the series in its pane, if one is showing or on its way in.
 */
@Stable
class BesideStrip {
    val progress = Animatable(0f)
    var series by androidx.compose.runtime.mutableStateOf<String?>(null)
    /** How far the player travels between the two positions, in pixels. Set by the layout. */
    var travelPx = 1f
    /** Whether there's room for a series pane at all. Set by the layout. */
    var roomForSeries = false
    val open get() = progress.targetValue >= 0.5f
}

/**
 * The tablet player's gestures, in its pane beside the pages. Sideways it moves [strip]: left
 * brings in [series] (when the book is in one) and moves the player to the middle, right takes
 * it back. Like a pager, a flick or a drag past a short way commits; otherwise it springs back.
 * Up and down are the phone's: up for the chapters, down (following the finger) to minimize.
 * The player lifts into a card while it's on its way.
 */
@Composable
fun PaneSwipe(
    strip: BesideStrip,
    series: String?,
    onUp: (() -> Unit)?,
    onDown: () -> Unit,
    content: @Composable BoxScope.() -> Unit,
) {
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    val y = remember { Animatable(0f) }
    val up by rememberUpdatedState(onUp)
    val down by rememberUpdatedState(onDown)
    val name by rememberUpdatedState(series)

    Box(
        Modifier.fillMaxSize().pointerInput(strip) {
            val tracker = VelocityTracker()
            var horizontal: Boolean? = null
            var wasOpen = false
            var dx = 0f
            var dy = 0f
            fun canMove() = wasOpen || (name != null && strip.roomForSeries)
            fun settle(target: Float, velocity: Float) {
                scope.launch {
                    strip.progress.animateTo(target, PlayerSwipeSpring, initialVelocity = velocity)
                    if (target == 0f) strip.series = null
                }
            }
            detectDragGestures(
                onDragStart = { horizontal = null; wasOpen = strip.open; dx = 0f; dy = 0f; tracker.resetTracking() },
                onDragCancel = { settle(if (wasOpen) 1f else 0f, 0f); scope.launch { y.animateTo(0f, PlayerSwipeSpring) } },
                onDragEnd = {
                    val v = tracker.calculateVelocity()
                    if (horizontal == true) {
                        val p = strip.progress.value
                        val target = if (!wasOpen) {
                            if (canMove() && p > 0f && (v.x < -SwipeFlick || (p > 0.12f && v.x < SwipeFlick))) 1f else 0f
                        } else {
                            if (p < 1f && (v.x > SwipeFlick || (p < 0.88f && v.x > -SwipeFlick))) 0f else 1f
                        }
                        if ((target == 1f) != wasOpen) haptics.performHapticFeedback(HapticFeedbackType.GestureEnd)
                        settle(target, -v.x / strip.travelPx)
                    } else {
                        val h = size.height.toFloat()
                        val upAction = up
                        when {
                            dy > 0 && (dy > h * 0.18f || v.y > 1500f) -> { down(); scope.launch { y.snapTo(0f) } }
                            dy < 0 && upAction != null && (dy < -h * 0.06f || v.y < -1200f) -> {
                                haptics.performHapticFeedback(HapticFeedbackType.GestureEnd)
                                upAction(); scope.launch { y.animateTo(0f, PlayerSwipeSpring) }
                            }
                            else -> scope.launch { y.animateTo(0f, PlayerSwipeSpring) }
                        }
                    }
                },
            ) { change, drag ->
                change.consume()
                tracker.addPosition(change.uptimeMillis, change.position)
                if (horizontal == null) horizontal = abs(drag.x) > abs(drag.y)
                if (horizontal == true) {
                    dx += drag.x
                    val raw = (if (wasOpen) 1f else 0f) - dx / strip.travelPx
                    // The series' pane is put in place as soon as the swipe heads for it.
                    if (!wasOpen && canMove() && raw > 0f && strip.series == null) strip.series = name
                    // Full travel between the two places; a little give past either end.
                    val p = when {
                        !canMove() -> raw * 0.15f
                        raw < 0f -> raw * 0.15f
                        raw > 1f -> 1f + (raw - 1f) * 0.15f
                        else -> raw
                    }
                    scope.launch { strip.progress.snapTo(p) }
                } else {
                    dy += drag.y
                    scope.launch { y.snapTo(if (dy > 0) dy else dy * if (up != null) 0.3f else 0.08f) }
                }
            }
        }
    ) {
        Box(
            Modifier.fillMaxSize().graphicsLayer {
                translationY = y.value
                val p = strip.progress.value
                // Lifted most halfway between the two places, flat at either.
                val sideways = if (p in 0f..1f) 1f - abs(p * 2f - 1f) else (if (p < 0f) -p else p - 1f) * 2f
                val lift = (sideways + (y.value.coerceAtLeast(0f) / size.height) * 2f).coerceIn(0f, 1f)
                val scale = 1f - 0.06f * lift
                scaleX = scale; scaleY = scale
                shape = RoundedCornerShape(32.dp * lift)
                clip = lift > 0f
            },
            content = content,
        )
    }
}

/**
 * The scrolling player's pull to minimize (the Scroll setting). The player scrolls down to the
 * book, its series and chapters; pulled down once it's at the top, it follows the finger like the
 * other players and minimizes past the same distance or on a flick. It takes only what the scroll
 * leaves over, so a scroll never minimizes it partway down.
 */
@Composable
fun PlayerPull(onDown: () -> Unit, content: @Composable BoxScope.() -> Unit) {
    val scope = rememberCoroutineScope()
    val y = remember { Animatable(0f) }
    val down by rememberUpdatedState(onDown)
    var height by remember { mutableFloatStateOf(1f) }
    val connection = remember {
        object : androidx.compose.ui.input.nestedscroll.NestedScrollConnection {
            override fun onPreScroll(available: androidx.compose.ui.geometry.Offset, source: androidx.compose.ui.input.nestedscroll.NestedScrollSource): androidx.compose.ui.geometry.Offset {
                // Pulled down and now pushed back up: the player rises before the page scrolls.
                if (y.value > 0f && available.y < 0f) {
                    val taken = maxOf(available.y, -y.value)
                    scope.launch { y.snapTo(y.value + taken) }
                    return androidx.compose.ui.geometry.Offset(0f, taken)
                }
                return androidx.compose.ui.geometry.Offset.Zero
            }

            override fun onPostScroll(consumed: androidx.compose.ui.geometry.Offset, available: androidx.compose.ui.geometry.Offset, source: androidx.compose.ui.input.nestedscroll.NestedScrollSource): androidx.compose.ui.geometry.Offset {
                // Only a finger pulls it: a fling that reaches the top just stops there.
                if (source == androidx.compose.ui.input.nestedscroll.NestedScrollSource.UserInput && available.y > 0f) {
                    scope.launch { y.snapTo(y.value + available.y) }
                    return androidx.compose.ui.geometry.Offset(0f, available.y)
                }
                return androidx.compose.ui.geometry.Offset.Zero
            }

            override suspend fun onPreFling(available: androidx.compose.ui.unit.Velocity): androidx.compose.ui.unit.Velocity {
                if (y.value <= 0f) return androidx.compose.ui.unit.Velocity.Zero
                if (y.value > height * 0.18f || available.y > 1500f) down()
                else y.animateTo(0f, PlayerSwipeSpring)
                return available
            }
        }
    }
    Box(
        Modifier.fillMaxSize()
            .onSizeChanged { height = it.height.toFloat() }
            .nestedScroll(connection)
    ) {
        Box(
            Modifier.fillMaxSize().graphicsLayer {
                translationY = y.value
                val lift = ((y.value / size.height) * 2f).coerceIn(0f, 1f)
                val scale = 1f - 0.06f * lift
                scaleX = scale; scaleY = scale
                shape = RoundedCornerShape(32.dp * lift)
                clip = lift > 0f
            },
            content = content,
        )
    }
}
