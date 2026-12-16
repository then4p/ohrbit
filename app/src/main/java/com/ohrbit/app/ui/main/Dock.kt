package com.ohrbit.app.ui.main

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ohrbit.app.media.NowPlaying
import com.ohrbit.app.ui.common.appContainer
import com.ohrbit.app.ui.common.formatDuration
import com.ohrbit.app.ui.player.CoverThemed

data class DockTab(val label: String, val icon: ImageVector, val selectedIcon: ImageVector)

/**
 * The app's one bottom bar: a floating pill with the tabs on the left and, while a book is
 * loaded, its title and a play button ringed with progress on the right. Tap the title (or swipe
 * the bar up, or hold the play button) to open the full player. Tinted from the cover when
 * "Style player from cover art" is on.
 */
@Composable
fun Dock(
    tabs: List<DockTab>,
    selected: Int?,
    onSelect: (Int) -> Unit,
    np: NowPlaying?,
    onOpenPlayer: () -> Unit,
    onToggle: () -> Unit,
    /** On a tablet: with no book in it, the bar shrinks around its tabs. */
    compact: Boolean = false,
    /** A phone held sideways: the bar keeps to a phone's width, at the right, out of the pages' way. */
    sideways: Boolean = false,
) {
    if (np == null) { DockBar(tabs, selected, onSelect, null, onOpenPlayer, onToggle, compact, sideways); return }
    val c = appContainer()
    val card = remember(np.bookId) { c.library.cachedCard(np.bookId) }
    CoverThemed(np.bookId, card?.hasCover ?: np.hasCover, card?.coverVersion) {
        DockBar(tabs, selected, onSelect, np, onOpenPlayer, onToggle, compact, sideways)
    }
}

/**
 * The [Dock], reading the playback state itself: it changes twice a second while a book plays,
 * and read here only the bar is recomposed, not the screen around it. [show] false leaves the
 * book out (the tablet's player is beside the bar already).
 */
@Composable
fun NowPlayingDock(
    state: androidx.compose.runtime.State<NowPlaying?>,
    show: Boolean,
    tabs: List<DockTab>,
    selected: Int?,
    onSelect: (Int) -> Unit,
    onOpenPlayer: () -> Unit,
    onToggle: () -> Unit,
    compact: Boolean = false,
    sideways: Boolean = false,
) {
    // The bar shows the position only as its ring (and the minutes left), so it follows it in
    // steps of a thousandth of the book (1–30 s): a long book's ring would otherwise be redrawn
    // twice a second without visibly moving. The read-ahead figure isn't shown here at all.
    val np by androidx.compose.runtime.remember(state) {
        androidx.compose.runtime.derivedStateOf {
            state.value?.let { it.copy(positionMs = dockStep(it.positionMs, it.durationMs), cachedAheadMs = 0) }
        }
    }
    Dock(tabs, selected, onSelect, if (show) np else null, onOpenPlayer, onToggle, compact, sideways)
}

/** [positionMs] rounded down to the dock's step for a book of [durationMs]. */
internal fun dockStep(positionMs: Long, durationMs: Long): Long {
    val step = (durationMs / 1000).coerceIn(1_000, 30_000)
    return positionMs - positionMs.mod(step)
}

@Composable
private fun DockBar(
    tabs: List<DockTab>,
    selected: Int?,
    onSelect: (Int) -> Unit,
    np: NowPlaying?,
    onOpenPlayer: () -> Unit,
    onToggle: () -> Unit,
    compact: Boolean,
    sideways: Boolean,
) {
    val scheme = MaterialTheme.colorScheme
    val shrunk = compact && np == null
    // One animation per tab opens and closes its label. Every frame of it is read only when
    // laying out and drawing, so the bar isn't recomposed while it moves.
    val reveals = remember(tabs.size) { List(tabs.size) { TabReveal(Animatable(if (selected == it) 1f else 0f)) } }
    val spec = MaterialTheme.motionScheme.fastSpatialSpec<Float>()
    reveals.forEachIndexed { i, r -> LaunchedEffect(r, selected == i) { r.open.animateTo(if (selected == i) 1f else 0f, spec) } }
    Box(
        Modifier.fillMaxWidth()
            .windowInsetsPadding(WindowInsets.navigationBars)
            .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 10.dp),
        contentAlignment = if (sideways) Alignment.CenterEnd else Alignment.Center,
    ) {
        Surface(
            shape = RoundedCornerShape(36.dp),
            color = scheme.surfaceContainerHigh,
            contentColor = scheme.onSurface,
            shadowElevation = 6.dp,
            // The cap comes first: after fillMaxWidth it couldn't narrow the bar any more.
            modifier = (if (sideways) Modifier.widthIn(max = 560.dp) else Modifier).then(if (shrunk) Modifier else Modifier.fillMaxWidth()).height(72.dp)
                .then(
                    if (np == null) Modifier
                    else Modifier.pointerInput(Unit) {
                        // Swiping the bar up opens the player, like pulling up a sheet.
                        var dragged = 0f
                        detectVerticalDragGestures(
                            onDragStart = { dragged = 0f },
                            onDragEnd = { if (dragged < -32.dp.toPx()) onOpenPlayer() },
                        ) { _, dy -> dragged += dy }
                    }
                ),
        ) {
            Row(
                // On a tablet the bar grows and shrinks as the book joins and leaves it. The row
                // animates, not the Surface, whose shadow a size animation would clip.
                (if (compact) Modifier.animateContentSize(MaterialTheme.motionScheme.defaultSpatialSpec()) else Modifier)
                    .padding(start = 12.dp, end = if (shrunk) 12.dp else 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                tabs.forEachIndexed { i, tab -> TabButton(tab, selected == i, reveals[i]) { onSelect(i) } }
                if (np == null) {
                    if (!shrunk) Spacer(Modifier.weight(1f))
                } else {
                    NowPlayingLabel(np, onOpenPlayer, { reveals.sumOf { it.excess } }, Modifier.weight(1f))
                    PlayRing(np, onToggle, onOpenPlayer)
                }
            }
        }
    }
}

/**
 * A tab's label opening (1) or closing (0). [extent] is the room it takes when open and [shown]
 * how much of that the tab has now, in px, as last laid out.
 */
private class TabReveal(val open: Animatable<Float, AnimationVector1D>) {
    var extent = 0
    var shown = 0
    /** How much more room the tab has now than it will have once it settles. */
    val excess get() = shown - (extent * open.targetValue).toInt()
}

@Composable
private fun TabButton(tab: DockTab, selected: Boolean, reveal: TabReveal, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val pill = scheme.secondaryContainer
    Layout(
        content = {
            Icon(
                if (selected) tab.selectedIcon else tab.icon, null,
                tint = if (selected) scheme.onSecondaryContainer else scheme.onSurfaceVariant,
            )
            Text(
                tab.label, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold,
                color = scheme.onSecondaryContainer, maxLines = 1,
                // The tab is named already; a closed label is only hidden, not gone.
                modifier = Modifier.clearAndSetSemantics {},
            )
        },
        modifier = Modifier.height(48.dp).clip(RoundedCornerShape(24.dp))
            .drawBehind { drawRect(pill, alpha = reveal.open.value.coerceIn(0f, 1f)) }
            .clickable(onClickLabel = tab.label, onClick = onClick)
            .semantics { contentDescription = tab.label },
    ) { measurables, constraints ->
        // The label is measured once at its full width and only uncovered as the pill widens,
        // so nothing in it is laid out again while the tab opens.
        val pad = 12.dp.roundToPx()
        val gap = 8.dp.roundToPx()
        val icon = measurables[0].measure(Constraints())
        val label = measurables[1].measure(Constraints())
        reveal.extent = gap + label.width + 4.dp.roundToPx()
        val open = reveal.open.value
        reveal.shown = (reveal.extent * open).toInt().coerceAtLeast(0)
        val width = pad * 2 + icon.width + reveal.shown
        val height = constraints.maxHeight
        layout(width, height) {
            icon.place(pad, (height - icon.height) / 2)
            label.placeWithLayer(pad + icon.width + gap, (height - label.height) / 2) { alpha = open.coerceIn(0f, 1f) }
        }
    }
}

@Composable
private fun NowPlayingLabel(np: NowPlaying, onOpenPlayer: () -> Unit, settling: () -> Int, modifier: Modifier) {
    val scheme = MaterialTheme.colorScheme
    val sub = when {
        np.error != null -> np.error
        np.waitingForNetwork -> "Waiting for connection"
        np.durationMs > 0 -> "${formatDuration(((np.durationMs - np.positionMs) / np.speed.coerceAtLeast(0.1f)).toLong())} left"
        else -> np.author
    }
    Column(
        modifier
            // While a tab's label opens or closes, the title is laid out once at the width it
            // will end up with and kept against the play button, rather than re-fitted to every
            // frame's width (which made it shift a letter at a time).
            .clipToBounds()
            .layout { m, c ->
                val final = (c.maxWidth + settling()).coerceAtLeast(0)
                val p = m.measure(c.copy(minWidth = final, maxWidth = final))
                layout(c.maxWidth, p.height) { p.place(c.maxWidth - p.width, 0) }
            }
            .clip(RoundedCornerShape(24.dp))
            .clickable(onClickLabel = "Open player", onClick = onOpenPlayer)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.End,
    ) {
        Text(np.title, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.End)
        Text(sub, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun PlayRing(np: NowPlaying, onToggle: () -> Unit, onOpenPlayer: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val haptics = LocalHapticFeedback.current
    val target = if (np.durationMs > 0) (np.positionMs.toFloat() / np.durationMs).coerceIn(0f, 1f) else 0f
    val progress by animateFloatAsState(target, label = "dockProgress")
    val ring = scheme.primary
    Box(
        Modifier.size(60.dp).clip(CircleShape)
            .combinedClickable(
                onClickLabel = if (np.isPlaying) "Pause" else "Play",
                onClick = onToggle,
                onLongClickLabel = "Open player",
                onLongClick = { haptics.performHapticFeedback(HapticFeedbackType.LongPress); onOpenPlayer() },
            )
            .semantics {
                contentDescription = if (np.isPlaying) "Pause" else "Play"
                customActions = listOf(CustomAccessibilityAction("Open player") { onOpenPlayer(); true })
            },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val w = 3.dp.toPx()
            val inset = w / 2 + 1.dp.toPx()
            val arcSize = Size(size.width - inset * 2, size.height - inset * 2)
            drawArc(ring.copy(alpha = 0.22f), 0f, 360f, false, Offset(inset, inset), arcSize, style = Stroke(w))
            if (progress > 0f) drawArc(ring, -90f, 360f * progress, false, Offset(inset, inset), arcSize, style = Stroke(w, cap = StrokeCap.Round))
        }
        Box(Modifier.size(48.dp).clip(CircleShape).background(scheme.primary), contentAlignment = Alignment.Center) {
            if (np.isBuffering || np.isLoading) LoadingIndicator(Modifier.size(30.dp), color = scheme.onPrimary)
            else Icon(if (np.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, null, tint = scheme.onPrimary, modifier = Modifier.size(28.dp))
        }
    }
}
