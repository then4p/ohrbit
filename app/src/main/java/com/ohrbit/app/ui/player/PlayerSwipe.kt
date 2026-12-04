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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlin.math.abs

/** Pages swiped in from beside the player move on this spring, so the two travel together. */
val PlayerSwipeSpring: FiniteAnimationSpec<Float> = spring(dampingRatio = 1f, stiffness = Spring.StiffnessMediumLow)
val PlayerSwipeOffsetSpring: FiniteAnimationSpec<IntOffset> = spring(dampingRatio = 1f, stiffness = Spring.StiffnessMediumLow, visibilityThreshold = IntOffset(1, 1))

/**
 * The big player follows the finger. Sideways it moves fully and lifts into a card, revealing
 * the page it's heading to; up and down it only gives a little unless there's somewhere to go.
 *
 * [onLeft] and [onRight] are called as soon as a sideways swipe commits, so the next page can
 * start moving in with the player; [onSwipedAway] once the player is off screen. A null action
 * means that direction has nothing behind it, and the player springs back.
 */
@Composable
fun PlayerSwipe(
    onLeft: (() -> Unit)?,
    onRight: (() -> Unit)?,
    onUp: (() -> Unit)?,
    onDown: () -> Unit,
    onSwipedAway: () -> Unit,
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

    // The gesture is read on this box, which stays put; the player inside it moves.
    Box(
        Modifier.fillMaxSize().pointerInput(Unit) {
            val tracker = VelocityTracker()
            var horizontal: Boolean? = null
            var dx = 0f
            var dy = 0f
            fun settle() {
                scope.launch { x.animateTo(0f, PlayerSwipeSpring) }
                scope.launch { y.animateTo(0f, PlayerSwipeSpring) }
            }
            detectDragGestures(
                onDragStart = { horizontal = null; dx = 0f; dy = 0f; tracker.resetTracking() },
                onDragCancel = { settle() },
                onDragEnd = {
                    val v = tracker.calculateVelocity()
                    val w = size.width.toFloat()
                    val h = size.height.toFloat()
                    if (horizontal == true) {
                        val go = when {
                            dx < 0 && (dx < -w * 0.25f || v.x < -1500f) -> left?.let { it to -w }
                            dx > 0 && (dx > w * 0.25f || v.x > 1500f) -> right?.let { it to w }
                            else -> null
                        }
                        if (go == null) settle() else {
                            haptics.performHapticFeedback(HapticFeedbackType.GestureEnd)
                            go.first()
                            scope.launch {
                                x.animateTo(go.second, PlayerSwipeSpring, initialVelocity = v.x)
                                away()
                            }
                        }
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
                    // Full travel toward a page; a little give toward nothing.
                    val free = (dx < 0 && left != null) || (dx > 0 && right != null)
                    scope.launch { x.snapTo(if (free) dx else dx * 0.15f) }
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
 * comes in from the left on a book's page and from the right on a series page, the reverse of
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
                        if (moved > size.width * 0.2f || (moved > 0 && v > 1200f)) {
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
