package com.ohrbit.app.ui.player

import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ohrbit.app.data.ManifestChapter
import com.ohrbit.app.media.NowPlaying
import com.ohrbit.app.media.SleepTimer
import com.ohrbit.app.ui.common.formatClock
import kotlin.math.roundToInt

private val SPEED_PRESETS = listOf(0.8f, 1.0f, 1.2f, 1.5f, 2.0f)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SpeedSheet(speed: Float, onSpeed: (Float) -> Unit, onDismiss: () -> Unit) {
    var value by remember { mutableFloatStateOf(speed) }
    fun set(v: Float) {
        value = ((v * 20).roundToInt() / 20f).coerceIn(0.5f, 3.0f)
        onSpeed(value)
    }
    PlayerSheet(onDismiss, skipPartiallyExpanded = true) {
        Column(Modifier.padding(horizontal = 24.dp).padding(bottom = 32.dp)) {
            Text("Playback speed", style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.height(20.dp))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                FilledTonalIconButton(onClick = { set(value - 0.05f) }) { Icon(Icons.Rounded.Remove, "Slower") }
                Text(
                    "${trimSpeed(value)}×", style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.Normal,
                    modifier = Modifier.weight(1f), textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                )
                FilledTonalIconButton(onClick = { set(value + 0.05f) }) { Icon(Icons.Rounded.Add, "Faster") }
            }
            Spacer(Modifier.height(12.dp))
            val slider = androidx.compose.material3.rememberSliderState(value, steps = 49, trackRange = 0.5f..3.0f)
            // The buttons and presets change the speed too: the slider follows them.
            androidx.compose.runtime.LaunchedEffect(value) { slider.value = value }
            Slider(state = slider, onValueChange = { slider.value = it; set(it) })
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                SPEED_PRESETS.forEach { p ->
                    FilterChip(
                        selected = kotlin.math.abs(value - p) < 0.01f,
                        onClick = { set(p) },
                        label = { Text("${trimSpeed(p)}×") },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SleepSheet(current: SleepTimer?, hasChapters: Boolean, onMinutes: (Int?) -> Unit, onEndOfChapter: () -> Unit, onDismiss: () -> Unit) {
    PlayerSheet(onDismiss, skipPartiallyExpanded = false) {
        Column(Modifier.padding(bottom = 24.dp)) {
            Text("Sleep timer", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp))
            Text(
                "Playback fades out gently, then pauses.",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 24.dp).padding(bottom = 8.dp),
            )
            if (current != null) SheetRow("Turn off timer", selected = false) { onMinutes(null) }
            if (hasChapters) SheetRow("End of chapter", selected = current is SleepTimer.EndOfChapter, onClick = onEndOfChapter)
            listOf(5, 10, 15, 30, 45, 60, 90).forEach { m ->
                SheetRow(if (m < 60) "$m minutes" else if (m == 60) "1 hour" else "1 hour 30 minutes", selected = false) { onMinutes(m) }
            }
        }
    }
}

@Composable
private fun SheetRow(text: String, selected: Boolean, onClick: () -> Unit) {
    ListItem(
        trailingContent = if (selected) ({ Icon(Icons.Rounded.Check, null, tint = MaterialTheme.colorScheme.primary) }) else null,
        colors = ListItemDefaults.colors(containerColor = androidx.compose.ui.graphics.Color.Transparent),
        modifier = Modifier.clickable(onClick = onClick).padding(horizontal = 8.dp),
    ) { Text(text) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChaptersSheet(np: NowPlaying, onPick: (ManifestChapter) -> Unit, onTogglePlay: () -> Unit, onDismiss: () -> Unit) {
    val list = rememberLazyListState(initialFirstVisibleItemIndex = np.chapterIndex.coerceAtLeast(0))
    // Open with the current chapter centred in the list.
    LaunchedEffect(Unit) {
        if (np.chapterIndex <= 0) return@LaunchedEffect
        list.scrollToItem(np.chapterIndex)
        val info = list.layoutInfo
        val itemH = info.visibleItemsInfo.firstOrNull()?.size ?: 0
        list.scrollBy(-((info.viewportSize.height - itemH) / 2f))
    }
    PlayerSheet(onDismiss, skipPartiallyExpanded = true) {
        Text("Chapters", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp))
        LazyColumn(state = list, contentPadding = PaddingValues(bottom = 24.dp)) {
            itemsIndexed(np.chapters, key = { _, ch -> ch.id }) { i, ch ->
                val current = i == np.chapterIndex
                ListItem(
                    leadingContent = {
                        if (current) Icon(Icons.Rounded.GraphicEq, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(24.dp))
                        else Text("${i + 1}", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(24.dp))
                    },
                    trailingContent = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(formatClock(ch.endMs - ch.startMs), style = MaterialTheme.typography.labelMedium)
                            if (current) {
                                Spacer(Modifier.width(12.dp))
                                FilledTonalIconButton(onClick = onTogglePlay) {
                                    Icon(if (np.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, if (np.isPlaying) "Pause" else "Play")
                                }
                            }
                        }
                    },
                    colors = ListItemDefaults.colors(containerColor = androidx.compose.ui.graphics.Color.Transparent),
                    modifier = Modifier.clickable { onPick(ch) }.padding(horizontal = 8.dp),
                ) {
                        Text(
                            ch.title, maxLines = 2, overflow = TextOverflow.Ellipsis,
                            color = if (current) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                            fontWeight = if (current) FontWeight.Medium else FontWeight.Normal,
                        )
                    }
            }
        }
    }
}

/**
 * Whether the player's sheets open inside the player's own pane (on a tablet, where the player
 * shares the screen with other pages) instead of over the whole window.
 */
val LocalSheetsInPane = androidx.compose.runtime.staticCompositionLocalOf { false }

/**
 * A sheet of the player: Material's modal bottom sheet, or on a tablet the same sheet drawn
 * inside the player's pane over a scrim, so the pages beside the player stay in view and usable.
 * Tapping the scrim, dragging the handle down or going back closes it.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlayerSheet(onDismiss: () -> Unit, skipPartiallyExpanded: Boolean, content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) {
    if (!LocalSheetsInPane.current) {
        ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberSheetState(skipPartiallyExpanded), content = content)
        return
    }
    val dismiss by androidx.compose.runtime.rememberUpdatedState(onDismiss)
    androidx.activity.compose.BackHandler { dismiss() }
    val shown = remember { androidx.compose.animation.core.MutableTransitionState(false).apply { targetState = true } }
    val motion = MaterialTheme.motionScheme
    androidx.compose.foundation.layout.Box(Modifier.fillMaxSize()) {
        androidx.compose.animation.AnimatedVisibility(shown, enter = androidx.compose.animation.fadeIn(motion.defaultEffectsSpec())) {
            androidx.compose.foundation.layout.Box(
                Modifier.fillMaxSize().background(androidx.compose.material3.BottomSheetDefaults.ScrimColor)
                    .clickable(interactionSource = null, indication = null, onClickLabel = "Close", onClick = { dismiss() })
            )
        }
        androidx.compose.animation.AnimatedVisibility(
            shown,
            enter = androidx.compose.animation.slideInVertically(motion.defaultSpatialSpec()) { it },
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            var drag by remember { androidx.compose.runtime.mutableFloatStateOf(0f) }
            androidx.compose.material3.Surface(
                shape = androidx.compose.material3.BottomSheetDefaults.ExpandedShape,
                color = androidx.compose.material3.BottomSheetDefaults.ContainerColor,
                tonalElevation = androidx.compose.material3.BottomSheetDefaults.Elevation,
                modifier = Modifier.fillMaxWidth().fillMaxHeight(0.85f).wrapContentHeight(Alignment.Bottom)
                    .graphicsLayer { translationY = drag },
            ) {
                Column(Modifier.windowInsetsPadding(androidx.compose.foundation.layout.WindowInsets.navigationBars)) {
                    // The handle: dragging it down far enough closes the sheet.
                    androidx.compose.foundation.layout.Box(
                        Modifier.fillMaxWidth().height(36.dp).pointerInput(Unit) {
                            detectVerticalDragGestures(
                                onDragEnd = { if (drag > 80.dp.toPx()) dismiss() else drag = 0f },
                                onDragCancel = { drag = 0f },
                            ) { _, dy -> drag = (drag + dy).coerceAtLeast(0f) }
                        },
                        contentAlignment = Alignment.Center,
                    ) { androidx.compose.material3.BottomSheetDefaults.DragHandle() }
                    content()
                }
            }
        }
    }
}

/** A modal sheet's state: it opens fully when [skipPartiallyExpanded], otherwise half way first. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun rememberSheetState(skipPartiallyExpanded: Boolean): androidx.compose.material3.SheetState =
    androidx.compose.material3.rememberBottomSheetState(
        initialValue = androidx.compose.material3.SheetValue.Hidden,
        enabledValues = if (skipPartiallyExpanded) setOf(androidx.compose.material3.SheetValue.Hidden, androidx.compose.material3.SheetValue.Expanded)
        else setOf(androidx.compose.material3.SheetValue.Hidden, androidx.compose.material3.SheetValue.PartiallyExpanded, androidx.compose.material3.SheetValue.Expanded),
    )
