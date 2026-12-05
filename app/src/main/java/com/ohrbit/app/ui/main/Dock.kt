package com.ohrbit.app.ui.main

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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
) {
    if (np == null) { DockBar(tabs, selected, onSelect, null, onOpenPlayer, onToggle, compact); return }
    val c = appContainer()
    val card = remember(np.bookId) { c.library.cachedCard(np.bookId) }
    CoverThemed(np.bookId, card?.hasCover ?: np.hasCover, card?.coverVersion) {
        DockBar(tabs, selected, onSelect, np, onOpenPlayer, onToggle, compact)
    }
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
) {
    val scheme = MaterialTheme.colorScheme
    val shrunk = compact && np == null
    Box(
        Modifier.fillMaxWidth()
            .windowInsetsPadding(WindowInsets.navigationBars)
            .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            shape = RoundedCornerShape(36.dp),
            color = scheme.surfaceContainerHigh,
            contentColor = scheme.onSurface,
            shadowElevation = 6.dp,
            modifier = (if (shrunk) Modifier else Modifier.fillMaxWidth()).height(72.dp)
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
                tabs.forEachIndexed { i, tab -> TabButton(tab, selected == i) { onSelect(i) } }
                if (np == null) {
                    if (!shrunk) Spacer(Modifier.weight(1f))
                } else {
                    NowPlayingLabel(np, onOpenPlayer, Modifier.weight(1f))
                    PlayRing(np, onToggle, onOpenPlayer)
                }
            }
        }
    }
}

@Composable
private fun TabButton(tab: DockTab, selected: Boolean, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Row(
        Modifier.height(48.dp).clip(RoundedCornerShape(24.dp))
            .background(if (selected) scheme.secondaryContainer else Color.Transparent)
            .clickable(onClickLabel = tab.label, onClick = onClick)
            .semantics { contentDescription = tab.label }
            .animateContentSize(MaterialTheme.motionScheme.fastSpatialSpec())
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            if (selected) tab.selectedIcon else tab.icon, null,
            tint = if (selected) scheme.onSecondaryContainer else scheme.onSurfaceVariant,
        )
        AnimatedVisibility(selected, enter = fadeIn() + expandHorizontally(), exit = fadeOut() + shrinkHorizontally()) {
            Text(
                tab.label, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold,
                color = scheme.onSecondaryContainer, modifier = Modifier.padding(start = 8.dp, end = 4.dp), maxLines = 1,
            )
        }
    }
}

@Composable
private fun NowPlayingLabel(np: NowPlaying, onOpenPlayer: () -> Unit, modifier: Modifier) {
    val scheme = MaterialTheme.colorScheme
    val sub = when {
        np.error != null -> np.error
        np.waitingForNetwork -> "Waiting for connection"
        np.durationMs > 0 -> "${formatDuration(((np.durationMs - np.positionMs) / np.speed.coerceAtLeast(0.1f)).toLong())} left"
        else -> np.author
    }
    Column(
        modifier.clip(RoundedCornerShape(24.dp))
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
