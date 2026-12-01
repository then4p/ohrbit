@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package com.example.audiobookorbit.ui.player

import com.example.audiobookorbit.data.ReadAlongBook
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.produceState
import androidx.compose.material.icons.automirrored.rounded.MenuBook
import androidx.compose.ui.graphics.Color
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.FilledTonalIconToggleButton
import com.example.audiobookorbit.ui.common.WavyBar
import kotlinx.coroutines.launch
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.animation.togetherWith
import androidx.compose.animation.scaleOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.fadeIn
import androidx.compose.animation.AnimatedContent
import androidx.compose.material3.LoadingIndicator
import kotlin.math.sin
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.Path
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.rememberInfiniteTransition
import com.example.audiobookorbit.data.BookCard
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.draw.blur
import coil3.compose.AsyncImage
import androidx.compose.runtime.rememberUpdatedState
import com.example.audiobookorbit.data.SeekBarScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.animation.core.tween
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.CloudDone
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.CloudSync
import androidx.compose.material.icons.rounded.Forward10
import androidx.compose.material.icons.rounded.Forward30
import androidx.compose.material.icons.rounded.Forward5
import androidx.compose.material.icons.rounded.FormatListBulleted
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.OfflinePin
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material.icons.rounded.Replay10
import androidx.compose.material.icons.rounded.Replay30
import androidx.compose.material.icons.rounded.Replay5
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.audiobookorbit.media.NowPlaying
import com.example.audiobookorbit.media.SleepTimer
import com.example.audiobookorbit.ui.common.BookCover
import com.example.audiobookorbit.ui.common.appContainer
import com.example.audiobookorbit.ui.common.formatClock
import com.example.audiobookorbit.ui.common.formatDuration
import com.example.audiobookorbit.ui.main.Navigator
import kotlinx.coroutines.delay

private enum class Sheet { Speed, Sleep, Chapters }

@Composable
fun PlayerScreen(np: NowPlaying, onCollapse: () -> Unit, navigator: Navigator) {
    val c = appContainer()
    val settings by c.settings.settings.collectAsStateWithLifecycle()
    val card = remember(np.bookId) { c.library.cachedCard(np.bookId) }
    // Optionally theme the whole player (including its sheets) from the cover's colour.
    // The library list is refreshed on every visit to Home, so it knows about newly added covers
    // sooner than the book data saved when playback started.
    val hasCover = card?.hasCover ?: np.hasCover
    val coverColor = if (settings.coverColors) rememberCoverColor(np.bookId, hasCover, card?.coverVersion) else null
    val coverScheme = remember(coverColor) { coverColor?.let(::coverColorScheme) }
    LightSystemBarIcons(enabled = coverScheme != null)
    MaterialTheme(colorScheme = coverScheme ?: MaterialTheme.colorScheme) {
        PlayerContent(np, card, coverMode = coverScheme != null, onCollapse = onCollapse)
    }
}

@Composable
private fun PlayerContent(np: NowPlaying, card: BookCard?, coverMode: Boolean, onCollapse: () -> Unit) {
    val c = appContainer()
    val settings by c.settings.settings.collectAsStateWithLifecycle()
    var sheet by remember { mutableStateOf<Sheet?>(null) }
    val scheme = MaterialTheme.colorScheme

    // The seek bar spans either the current chapter (fine control, like Google Play Books)
    // or the whole book (big jumps in long books), per the user's setting.
    val wholeBook = settings.seekBarScope == SeekBarScope.Book || np.chapters.size <= 1
    val chStart = if (wholeBook) 0L else np.chapterStartMs
    val chLen = (if (wholeBook) np.durationMs else np.chapterEndMs - np.chapterStartMs).coerceAtLeast(1)
    var scrubFraction by remember { mutableStateOf<Float?>(null) }
    val livePos = np.positionMs - chStart
    val shownPos = scrubFraction?.let { (it * chLen).toLong() } ?: livePos
    val chapterMarks = remember(wholeBook, np.chapters, np.durationMs) {
        if (!wholeBook || np.durationMs <= 0) emptyList()
        else np.chapters.drop(1).map { it.startMs.toFloat() / np.durationMs }
    }

    // Read along: the book's synced EPUB, if it has one, loaded as soon as the player opens.
    val readAlong by produceState<ReadAlongBook?>(null, np.bookId, np.durationMs > 0) {
        value = null
        if (np.durationMs > 0) value = c.readAlong.open(np.bookId, np.durationMs, np.chapters)
    }
    var showText by rememberSaveable(np.bookId) { mutableStateOf(false) }
    BackHandler(enabled = showText && readAlong != null) { showText = false }
    val motion = MaterialTheme.motionScheme

    // Briefly show how much is saved ahead when playback starts, then get out of the way.
    var showSaved by remember { mutableStateOf(false) }
    LaunchedEffect(np.bookId, np.isPlaying) {
        if (np.isPlaying) { showSaved = true; delay(4_000); showSaved = false }
    }

    Surface(color = scheme.surface, modifier = Modifier.fillMaxSize()) {
        Box(
            Modifier.fillMaxSize().then(
                if (coverMode) Modifier
                else Modifier.background(Brush.verticalGradient(0f to scheme.primaryContainer.copy(alpha = 0.55f), 0.55f to scheme.surface))
            )
        ) {
            if (coverMode) {
                // The cover itself, hugely blurred, under a scrim in the cover's own deep tone.
                AsyncImage(
                    model = c.api.coverUrl(np.bookId, card?.coverVersion.orEmpty(), thumbnail = true),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize().graphicsLayer { scaleX = 1.3f; scaleY = 1.3f }.blur(70.dp),
                )
                Box(
                    Modifier.fillMaxSize().background(
                        Brush.verticalGradient(
                            0f to scheme.surface.copy(alpha = 0.35f),
                            0.5f to scheme.surface.copy(alpha = 0.6f),
                            1f to scheme.surface.copy(alpha = 0.88f),
                        )
                    )
                )
            }
            Column(
                Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).padding(horizontal = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onCollapse) { Icon(Icons.Rounded.KeyboardArrowDown, "Minimize player", Modifier.size(30.dp)) }
                    Text(
                        if (np.chapters.size > 1 && np.chapterIndex >= 0) "Chapter ${np.chapterIndex + 1} of ${np.chapters.size}" else "",
                        style = MaterialTheme.typography.labelLarge,
                        color = scheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.weight(1f),
                    )
                    // Read along: shown only for books with a synced EPUB. An empty slot otherwise
                    // balances the collapse button so the title stays centred.
                    Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                        androidx.compose.animation.AnimatedVisibility(visible = readAlong != null, enter = fadeIn() + scaleIn(initialScale = 0.6f), exit = fadeOut() + scaleOut(targetScale = 0.6f)) {
                            FilledTonalIconToggleButton(
                                checked = showText,
                                onCheckedChange = { showText = it },
                                colors = IconButtonDefaults.filledTonalIconToggleButtonColors(containerColor = Color.Transparent),
                            ) {
                                Icon(Icons.AutoMirrored.Rounded.MenuBook, if (showText) "Hide text" else "Read along")
                            }
                        }
                    }
                }

                AnimatedContent(
                    targetState = readAlong?.takeIf { showText },
                    transitionSpec = {
                        (fadeIn(motion.defaultEffectsSpec()) + scaleIn(motion.defaultSpatialSpec(), initialScale = 0.94f)) togetherWith
                            (fadeOut(motion.fastEffectsSpec()) + scaleOut(motion.defaultSpatialSpec(), targetScale = 0.94f))
                    },
                    contentKey = { it != null },
                    label = "readAlong",
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                ) { book ->
                    if (book != null) ReadAlongView(book, np, Modifier.fillMaxSize().padding(top = 8.dp))
                    else Column(Modifier.fillMaxSize()) {
                        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                            val side = minOf(maxWidth * 0.82f, maxHeight, 340.dp)
                            BookCover(
                                np.bookId, np.title, card?.hasCover ?: np.hasCover, card?.coverVersion,
                                Modifier.size(side).padding(vertical = 16.dp).aspectRatio(1f).shadow(24.dp, RoundedCornerShape(28.dp), clip = false),
                                RoundedCornerShape(28.dp), thumbnail = false, titleSize = 22.dp,
                            )
                        }

                        Column(Modifier.fillMaxWidth()) {
                            Text(np.title, style = MaterialTheme.typography.headlineSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Spacer(Modifier.height(4.dp))
                            Text(
                                np.chapterTitle?.takeIf { np.chapters.size > 1 } ?: np.author,
                                style = MaterialTheme.typography.bodyLarge, color = scheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
                Spacer(Modifier.height(20.dp))

                ScrubBar(
                    fraction = scrubFraction ?: (livePos.toFloat() / chLen).coerceIn(0f, 1f),
                    cachedFraction = ((livePos + np.cachedAheadMs).toFloat() / chLen).coerceIn(0f, 1f),
                    onScrub = { scrubFraction = it },
                    onSeek = { f -> scrubFraction = null; c.playback.seekToGlobal(chStart + (f * chLen).toLong()) },
                    label = if (wholeBook) "Position in book" else "Position in chapter",
                    marks = chapterMarks,
                    playing = np.isPlaying && !np.isBuffering,
                )
                Row(Modifier.fillMaxWidth().padding(top = 2.dp)) {
                    Text(formatClock(shownPos), style = MaterialTheme.typography.labelMedium, color = scheme.onSurfaceVariant)
                    Spacer(Modifier.weight(1f))
                    StatusLine(np, showSaved, Modifier.weight(3f))
                    Spacer(Modifier.weight(1f))
                    Text("-" + formatClock(chLen - shownPos), style = MaterialTheme.typography.labelMedium, color = scheme.onSurfaceVariant)
                }
                Spacer(Modifier.height(16.dp))

                Controls(np, settings.skipBackSec, settings.skipForwardSec)

                Spacer(Modifier.height(20.dp))
                Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = { sheet = Sheet.Speed }) {
                        Text("%s×".format(trimSpeed(np.speed)), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    }
                    SleepButton(np.sleepTimer) { sheet = Sheet.Sleep }
                    IconButton(onClick = { sheet = Sheet.Chapters }, enabled = np.chapters.size > 1) {
                        Icon(Icons.Rounded.FormatListBulleted, "Chapters")
                    }
                }
            }
        }
    }

    when (sheet) {
        Sheet.Speed -> SpeedSheet(np.speed, onSpeed = c.playback::setSpeed, onDismiss = { sheet = null })
        Sheet.Sleep -> SleepSheet(
            np.sleepTimer, hasChapters = np.chapters.size > 1,
            onMinutes = { c.playback.setSleepTimer(it); sheet = null },
            onEndOfChapter = { c.playback.setSleepAtEndOfChapter(); sheet = null },
            onDismiss = { sheet = null },
        )
        Sheet.Chapters -> ChaptersSheet(
            np, onPick = { c.playback.seekToGlobal(it.startMs); sheet = null },
            onTogglePlay = c.playback::togglePlayPause, onDismiss = { sheet = null },
        )
        null -> {}
    }
}

fun trimSpeed(s: Float): String = "%.2f".format(s).trimEnd('0').let { if (it.endsWith('.')) it + "0" else it }

@Composable
private fun StatusLine(np: NowPlaying, showSaved: Boolean, modifier: Modifier) {
    val problem = np.error != null || np.waitingForNetwork
    val (icon, text) = when {
        np.error != null -> Icons.Rounded.CloudOff to np.error
        np.waitingForNetwork -> Icons.Rounded.CloudOff to "Waiting for connection"
        np.fullyOffline -> Icons.Rounded.OfflinePin to "Downloaded"
        np.cachedAheadMs >= np.remainingMs - 1_000 && np.remainingMs > 0 -> Icons.Rounded.CloudDone to "Rest of book saved"
        np.cachedAheadMs > 60_000 -> Icons.Rounded.CloudSync to "${formatDuration(np.cachedAheadMs)} saved ahead"
        else -> null to ""
    }
    // Problems always show; the saved-ahead note only appears briefly after playback starts.
    val alpha by animateFloatAsState(if (problem || (showSaved && text.isNotEmpty())) 1f else 0f, tween(400), label = "status")
    Row(modifier.graphicsLayer { this.alpha = alpha }, horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
        val color = if (np.error != null || np.waitingForNetwork) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
        if (icon != null) {
            Icon(icon, null, tint = color, modifier = Modifier.size(14.dp))
            Spacer(Modifier.width(4.dp))
        }
        Text(text, style = MaterialTheme.typography.labelMedium, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun Controls(np: NowPlaying, backSec: Int, forwardSec: Int) {
    val c = appContainer()
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = c.playback::previousChapter, enabled = np.chapters.size > 1, modifier = Modifier.size(48.dp)) {
            Icon(Icons.Rounded.SkipPrevious, "Previous chapter", Modifier.size(30.dp))
        }
        KickButton(c.playback::skipBack, direction = -1f) { Icon(replayIcon(backSec), "Back $backSec seconds", Modifier.size(34.dp)) }
        PlayPauseButton(np.isPlaying, np.isBuffering || np.isLoading, onClick = c.playback::togglePlayPause)
        KickButton(c.playback::skipForward, direction = 1f) { Icon(forwardIcon(forwardSec), "Forward $forwardSec seconds", Modifier.size(34.dp)) }
        IconButton(onClick = c.playback::nextChapter, enabled = np.chapters.size > 1 && np.chapterIndex < np.chapters.lastIndex, modifier = Modifier.size(48.dp)) {
            Icon(Icons.Rounded.SkipNext, "Next chapter", Modifier.size(30.dp))
        }
    }
}

/** A skip button whose icon swings in the skip direction and springs back, a small tactile cue. */
@Composable
private fun KickButton(onClick: () -> Unit, direction: Float, icon: @Composable () -> Unit) {
    val rotation = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    IconButton(
        onClick = {
            onClick()
            scope.launch {
                rotation.animateTo(32f * direction, tween(90))
                rotation.animateTo(0f, spring(dampingRatio = 0.35f, stiffness = 400f))
            }
        },
        modifier = Modifier.size(56.dp).graphicsLayer { rotationZ = rotation.value },
    ) { icon() }
}

fun replayIcon(sec: Int): ImageVector = when (sec) { 5 -> Icons.Rounded.Replay5; 10 -> Icons.Rounded.Replay10; 30 -> Icons.Rounded.Replay30; else -> Icons.Rounded.Replay }
fun forwardIcon(sec: Int): ImageVector = when (sec) { 5 -> Icons.Rounded.Forward5; 10 -> Icons.Rounded.Forward10; else -> Icons.Rounded.Forward30 }

/** The big button morphs from a circle (paused) to a rounded square (playing), Material 3 Expressive style. */
@Composable
private fun PlayPauseButton(playing: Boolean, busy: Boolean, onClick: () -> Unit) {
    val corner by animateDpAsState(if (playing) 28.dp else 48.dp, spring(dampingRatio = 0.6f, stiffness = 500f), label = "corner")
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(corner),
        color = MaterialTheme.colorScheme.primary,
        contentColor = MaterialTheme.colorScheme.onPrimary,
        modifier = Modifier.size(96.dp).semantics { contentDescription = if (playing) "Pause" else "Play" },
    ) {
        Box(contentAlignment = Alignment.Center) {
            // While buffering, the icon gives way to the morphing Material loading indicator.
            AnimatedContent(busy, transitionSpec = { fadeIn() + scaleIn(initialScale = 0.6f) togetherWith fadeOut() + scaleOut(targetScale = 0.6f) }, label = "busy") { b ->
                if (b) LoadingIndicator(Modifier.size(56.dp), color = MaterialTheme.colorScheme.onPrimary)
                else Icon(if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, null, Modifier.size(44.dp))
            }
        }
    }
}

@Composable
private fun SleepButton(timer: SleepTimer?, onClick: () -> Unit) {
    var now by remember { mutableLongStateOf(android.os.SystemClock.elapsedRealtime()) }
    LaunchedEffect(timer) { while (timer is SleepTimer.At) { now = android.os.SystemClock.elapsedRealtime(); delay(1_000) } }
    TextButton(onClick = onClick) {
        Icon(Icons.Rounded.Bedtime, "Sleep timer", Modifier.size(22.dp))
        when (timer) {
            is SleepTimer.At -> { Spacer(Modifier.width(6.dp)); Text(formatClock(timer.endsAtElapsed - now)) }
            is SleepTimer.EndOfChapter -> { Spacer(Modifier.width(6.dp)); Text("End of chapter") }
            null -> {}
        }
    }
}

/**
 * Seek bar with three layers: what's been heard, what's already saved on the phone (so the
 * listener can see how far they can go without a connection), and what's left.
 */
@Composable
fun ScrubBar(
    fraction: Float, cachedFraction: Float, onScrub: (Float?) -> Unit, onSeek: (Float) -> Unit, label: String,
    marks: List<Float> = emptyList(),
    playing: Boolean = false,
) {
    val scheme = MaterialTheme.colorScheme
    var dragging by remember { mutableStateOf(false) }
    var dragValue by remember { mutableStateOf(0f) }
    val trackH by animateDpAsState(if (dragging) 10.dp else 6.dp, label = "track")
    val thumbR by animateDpAsState(if (dragging) 11.dp else 8.dp, label = "thumb")
    val shown by animateFloatAsState(if (dragging) dragValue else fraction, if (dragging) spring(stiffness = 10_000f) else spring(), label = "pos")
    // The gesture handlers below live as long as the bar does, so read the latest callbacks
    // (which capture the current chapter's start and length) instead of the first ones.
    val seek by rememberUpdatedState(onSeek)
    val scrub by rememberUpdatedState(onScrub)
    // The played part ripples while audio plays (like Android's media controls) and flattens
    // when paused or while the user drags.
    val amp by animateFloatAsState(if (playing && !dragging) 1f else 0f, MaterialTheme.motionScheme.slowEffectsSpec(), label = "amp")
    val phase by rememberInfiniteTransition(label = "wave").animateFloat(
        0f, (2 * Math.PI).toFloat(), infiniteRepeatable(tween(1_400, easing = LinearEasing)), label = "phase",
    )

    Canvas(
        Modifier.fillMaxWidth().height(36.dp)
            .semantics {
                contentDescription = label
                progressBarRangeInfo = ProgressBarRangeInfo(fraction, 0f..1f)
                setProgress { v -> seek(v.coerceIn(0f, 1f)); true }
            }
            .pointerInput(Unit) {
                detectTapGestures { o -> seek((o.x / size.width).coerceIn(0f, 1f)) }
            }
            .pointerInput(Unit) {
                detectHorizontalDragGestures(
                    onDragStart = { o -> dragging = true; dragValue = (o.x / size.width).coerceIn(0f, 1f); scrub(dragValue) },
                    onHorizontalDrag = { change, _ -> change.consume(); dragValue = (change.position.x / size.width).coerceIn(0f, 1f); scrub(dragValue) },
                    onDragEnd = { dragging = false; seek(dragValue) },
                    onDragCancel = { dragging = false; scrub(null) },
                )
            }
    ) {
        val h = trackH.toPx()
        val y = size.height / 2 - h / 2
        val r = CornerRadius(h / 2)
        val thumbX = size.width * shown
        val cy = size.height / 2
        val gap = if (amp > 0f) 4.dp.toPx() * amp else 0f
        // Remaining track (starts after the thumb, so it never shows beneath the wave)
        val restStart = (thumbX + gap).coerceAtMost(size.width)
        drawRoundRect(scheme.surfaceContainerHighest, Offset(restStart, y), Size(size.width - restStart, h), r)
        // Saved-ahead track
        val cachedEnd = size.width * maxOf(cachedFraction, shown)
        if (cachedEnd > restStart) drawRoundRect(scheme.primary.copy(alpha = 0.28f), Offset(restStart, y), Size(cachedEnd - restStart, h), r)
        // Played track: a sine wave whose height follows [amp]
        val playedEnd = thumbX - gap
        if (playedEnd > 0) {
            val a = 3.dp.toPx() * amp
            if (a < 0.3f) {
                drawRoundRect(scheme.primary, Offset(0f, y), Size(playedEnd, h), r)
            } else {
                val wavelength = 28.dp.toPx()
                val path = Path()
                val stroke = h * 0.75f
                var x = stroke / 2
                path.moveTo(x, cy + a * sin(x / wavelength * 2 * Math.PI.toFloat() - phase))
                while (x < playedEnd - stroke / 2) {
                    x = minOf(x + 2f, playedEnd - stroke / 2)
                    path.lineTo(x, cy + a * sin(x / wavelength * 2 * Math.PI.toFloat() - phase))
                }
                drawPath(path, scheme.primary, style = Stroke(width = stroke, cap = StrokeCap.Round))
            }
        }
        // Chapter boundaries (whole-book mode): small dots on the track
        val markR = 1.5.dp.toPx()
        marks.forEach { m ->
            val x = size.width * m
            val played = x < thumbX
            drawCircle(if (played) scheme.onPrimary.copy(alpha = 0.7f) else scheme.onSurfaceVariant.copy(alpha = 0.6f), markR, Offset(x, size.height / 2))
        }
        // Thumb: a dot
        drawCircle(scheme.primary, thumbR.toPx(), Offset(thumbX, size.height / 2))
    }
}

@Composable
fun MiniPlayer(np: NowPlaying, onOpen: () -> Unit, onToggle: () -> Unit, modifier: Modifier = Modifier) {
    val c = appContainer()
    val card = remember(np.bookId) { c.library.cachedCard(np.bookId) }
    val progress = if (np.durationMs > 0) np.positionMs.toFloat() / np.durationMs else 0f
    CoverThemed(np.bookId, card?.hasCover ?: np.hasCover, card?.coverVersion) {
    Surface(
        onClick = onOpen,
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        modifier = modifier.fillMaxWidth(),
    ) {
        Column {
            Row(Modifier.padding(start = 8.dp, end = 4.dp, top = 8.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                BookCover(np.bookId, np.title, card?.hasCover ?: np.hasCover, card?.coverVersion, Modifier.size(44.dp), RoundedCornerShape(8.dp))
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(np.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val sub = when {
                        np.error != null -> np.error
                        np.waitingForNetwork -> "Waiting for connection"
                        else -> np.chapterTitle?.takeIf { np.chapters.size > 1 } ?: np.author
                    }
                    Text(sub, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.8f))
                }
                IconButton(onClick = c.playback::skipBack) { Icon(replayIcon(c.settings.current.skipBackSec), "Skip back") }
                Box(contentAlignment = Alignment.Center) {
                    IconButton(onClick = onToggle) {
                        if (np.isBuffering || np.isLoading) LoadingIndicator(Modifier.size(32.dp))
                        else Icon(if (np.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, if (np.isPlaying) "Pause" else "Play", Modifier.size(30.dp))
                    }
                }
            }
            WavyBar(
                progress, active = np.isPlaying && !np.isBuffering,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp).padding(bottom = 6.dp),
                trackColor = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.15f),
            )
        }
    }
    }
}
