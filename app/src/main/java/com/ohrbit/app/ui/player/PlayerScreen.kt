@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package com.ohrbit.app.ui.player

import com.ohrbit.app.data.ReadAlongBook
import com.ohrbit.app.data.PlayerNav
import com.ohrbit.app.data.seriesPosition
import com.ohrbit.app.data.formatSeriesNumber
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.produceState
import androidx.compose.material.icons.automirrored.rounded.MenuBook
import androidx.compose.ui.graphics.Color
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.FilledTonalIconToggleButton
import com.ohrbit.app.ui.common.WavyBar
import kotlinx.coroutines.launch
import androidx.compose.runtime.mutableIntStateOf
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
import com.ohrbit.app.data.BookCard
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.draw.blur
import coil3.compose.AsyncImage
import androidx.compose.runtime.rememberUpdatedState
import com.ohrbit.app.data.SeekBarScope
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
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.material.icons.automirrored.rounded.FormatListBulleted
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
import androidx.compose.runtime.derivedStateOf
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
import androidx.compose.ui.layout.Layout
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.layout.Placeable
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ohrbit.app.media.NowPlaying
import com.ohrbit.app.media.SleepTimer
import com.ohrbit.app.ui.common.BookCover
import com.ohrbit.app.ui.common.appContainer
import com.ohrbit.app.ui.common.coverModel
import com.ohrbit.app.ui.common.formatClock
import com.ohrbit.app.ui.common.formatDuration
import com.ohrbit.app.ui.main.Navigator
import kotlinx.coroutines.delay

private enum class Sheet { Speed, Sleep, Chapters }

@Composable
fun PlayerScreen(np: NowPlaying, onCollapse: () -> Unit, navigator: Navigator, beside: BesideStrip? = null) {
    val c = appContainer()
    val settings by c.settings.settings.collectAsStateWithLifecycle()
    val card = remember(np.bookId) { c.library.cachedCard(np.bookId) }
    // Optionally theme the whole player (including its sheets) from the cover's colour.
    // The library list is refreshed on every visit to Home, so it knows about newly added covers
    // sooner than the book data saved when playback started.
    val hasCover = card?.hasCover ?: np.hasCover
    val coverColor = if (settings.coverColors) rememberCoverColor(np.bookId, hasCover, card?.coverVersion) else null
    val coverScheme = remember(coverColor) { coverColor?.let(::coverColorScheme) }
    // Only a player that fills the screen owns the system bars; beside other pages it doesn't.
    LightSystemBarIcons(enabled = coverScheme != null && beside == null)
    // The book's page sits to the left of the player and its series to the right: swipe right
    // for the page, left for the series (when it's in one), up for the chapters.
    var chaptersRequest by remember { mutableIntStateOf(0) }
    val series = card?.seriesName?.takeIf { it.isNotBlank() }
    // How the player leads on to the book's page and series: sideways swipes, links, or a scroll
    // down past the controls. Being tried out in Settings.
    val mode = settings.playerNav
    val links = PlayerLinks(
        mode = mode,
        openBook = navigator.bookFromPlayer,
        openSeries = navigator.seriesFromPlayer,
        seriesName = series,
        seriesNumber = card?.let { seriesPosition(it) }?.let(::formatSeriesNumber),
    )
    val content: @Composable () -> Unit = {
        MaterialTheme(colorScheme = coverScheme ?: MaterialTheme.colorScheme) {
            PlayerContent(np, card, coverMode = coverScheme != null, chaptersRequest = chaptersRequest, onCollapse = onCollapse, links = links)
        }
    }
    if (mode == PlayerNav.Scroll) {
        PlayerPull(onDown = onCollapse) {
            androidx.compose.runtime.CompositionLocalProvider(LocalSheetsInPane provides (beside != null)) { content() }
        }
        return
    }
    if (beside != null) {
        // On a tablet: the series comes in beside the player (when swiping), and the book's page is
        // where minimizing goes, so there's no swipe for it.
        PaneSwipe(beside, series.takeIf { mode == PlayerNav.Swipes }, onUp = if (np.chapters.size > 1) ({ chaptersRequest++ }) else null, onDown = onCollapse) {
            androidx.compose.runtime.CompositionLocalProvider(LocalSheetsInPane provides true) { content() }
        }
        return
    }
    val swipes = mode == PlayerNav.Swipes
    PlayerSwipe(
        onLeft = if (!swipes) null else series?.let { name -> { navigator.revealSeries(name) } },
        onRight = if (!swipes) null else ({ navigator.revealBook(np.bookId) }),
        onUp = if (np.chapters.size > 1) ({ chaptersRequest++ }) else null,
        onDown = onCollapse,
        onPeekCancelled = navigator.revealCancelled,
        onSwipedAway = navigator.playerSwipedAway,
        sideSwipe = navigator.playerSide,
    ) { content() }
}

/** Where the player's title, series button and (scrolling) cards lead. */
class PlayerLinks(
    val mode: PlayerNav,
    val openBook: (Int) -> Unit,
    val openSeries: (String) -> Unit,
    val seriesName: String?,
    val seriesNumber: String?,
)

@Composable
private fun PlayerContent(np: NowPlaying, card: BookCard?, coverMode: Boolean, chaptersRequest: Int, onCollapse: () -> Unit, links: PlayerLinks) {
    val c = appContainer()
    val settings by c.settings.settings.collectAsStateWithLifecycle()
    var sheet by remember { mutableStateOf<Sheet?>(null) }
    LaunchedEffect(chaptersRequest) { if (chaptersRequest > 0) sheet = Sheet.Chapters }
    val scheme = MaterialTheme.colorScheme

    // The seek bar spans the current chapter (fine control, like Google Play Books), the whole
    // book (big jumps in long books), or both at once: zoomed in on the chapter (or the hour, in
    // a book without chapters) with the rest of the book squeezed at the ends.
    val hasChapters = np.chapters.size > 1
    // The time window is centred on where playback was when it was set, and stays put while
    // the listener plays (or scrubs) through it, so the thumb moves across it like on any bar.
    // Once playback or a seek leaves it, it re-centres on the new position.
    val windowMs = settings.seekWindowMin * 60_000L
    var windowAnchor by remember(np.bookId, windowMs) { mutableStateOf(np.positionMs) }
    val timeWindow = if (settings.seekBarScope == SeekBarScope.Window && np.durationMs > 0) {
        SeekZoom.around(windowAnchor, windowMs, np.durationMs).let { w ->
            if (np.positionMs in w.first..w.second) w else SeekZoom.around(np.positionMs, windowMs, np.durationMs)
        }
    } else null
    SideEffect { if (timeWindow != null && np.positionMs !in SeekZoom.around(windowAnchor, windowMs, np.durationMs).let { it.first..it.second }) windowAnchor = np.positionMs }
    val zoomWindow = when {
        np.durationMs <= 0 -> null
        settings.seekBarScope == SeekBarScope.Zoomed -> SeekZoom.windowAt(np.chapters, np.durationMs, np.positionMs)
        else -> timeWindow
    }
    val zoom = remember(zoomWindow, np.durationMs) { zoomWindow?.let { SeekZoom(np.durationMs, it.first, it.second) } }
    val wholeBook = settings.seekBarScope == SeekBarScope.Book || !hasChapters
    val chStart = if (wholeBook) 0L else np.chapterStartMs
    val chLen = (if (wholeBook) np.durationMs else np.chapterEndMs - np.chapterStartMs).coerceAtLeast(1)
    val toBar: (Long) -> Float = { t -> zoom?.toBar(t) ?: ((t - chStart).toFloat() / chLen).coerceIn(0f, 1f) }
    val toTime: (Float) -> Long = { f -> zoom?.toTime(f) ?: (chStart + (f * chLen).toLong()) }
    var scrubFraction by remember { mutableStateOf<Float?>(null) }
    val shownTime = scrubFraction?.let(toTime) ?: np.positionMs
    val chapterMarks = remember(wholeBook, zoom, np.chapters, np.durationMs) {
        if (zoom != null || !wholeBook || np.durationMs <= 0) emptyList()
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
                    model = c.coverModel(np.bookId, card?.hasCover ?: np.hasCover, card?.coverVersion, thumbnail = true),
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
            // Three shapes: the tall phone player; a short pane (a phone held sideways, the player
            // beside the pages), where a small cover sits beside the title; and a wide, short screen
            // (the full-screen player on a phone held sideways), with the cover beside the controls.
            // In a pane at the right, the left side's insets (a camera cutout, say) are the pages' to keep clear.
            val insets = if (LocalSheetsInPane.current) WindowInsets.safeDrawing.only(WindowInsetsSides.Vertical + WindowInsetsSides.End) else WindowInsets.safeDrawing
            BoxWithConstraints(Modifier.fillMaxSize().windowInsetsPadding(insets)) {
                val split = maxWidth >= 600.dp && maxWidth > maxHeight
                val compact = !split && maxHeight < 560.dp
                val topBar: @Composable () -> Unit = {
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
                }
                val cover: @Composable (Modifier) -> Unit = { m ->
                    BookCover(
                        np.bookId, np.title, card?.hasCover ?: np.hasCover, card?.coverVersion,
                        m.aspectRatio(1f).shadow(if (compact) 12.dp else 24.dp, RoundedCornerShape(if (compact) 16.dp else 28.dp), clip = false),
                        RoundedCornerShape(if (compact) 16.dp else 28.dp), thumbnail = compact, titleSize = if (compact) 12.dp else 22.dp, downloadBadge = false,
                    )
                }
                val linked = links.mode == PlayerNav.Links
                val titles: @Composable (Modifier) -> Unit = { m ->
                    Column(m) {
                        // With links, the title leads to the book's page and a button under it to the series.
                        Row(
                            if (!linked) Modifier else Modifier.clip(RoundedCornerShape(12.dp))
                                .clickable(onClickLabel = "Open the book's page") { links.openBook(np.bookId) },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(np.title, style = if (compact) MaterialTheme.typography.titleLarge else MaterialTheme.typography.headlineSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    np.chapterTitle?.takeIf { np.chapters.size > 1 } ?: np.author,
                                    style = if (compact) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.bodyLarge,
                                    color = scheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                )
                            }
                            if (linked) Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, tint = scheme.onSurfaceVariant)
                        }
                        val seriesName = links.seriesName
                        if (linked && seriesName != null && !compact) {
                            Spacer(Modifier.height(8.dp))
                            SeriesButton(seriesName, links.seriesNumber) { links.openSeries(seriesName) }
                        }
                    }
                }
                // The text replaces the cover (and, below, its title) while reading along.
                val coverOrText: @Composable (Modifier, @Composable () -> Unit) -> Unit = { m, art ->
                    AnimatedContent(
                        targetState = readAlong?.takeIf { showText },
                        transitionSpec = {
                            (fadeIn(motion.defaultEffectsSpec()) + scaleIn(motion.defaultSpatialSpec(), initialScale = 0.94f)) togetherWith
                                (fadeOut(motion.fastEffectsSpec()) + scaleOut(motion.defaultSpatialSpec(), targetScale = 0.94f))
                        },
                        contentKey = { it != null },
                        label = "readAlong",
                        modifier = m,
                    ) { book ->
                        if (book != null) ReadAlongView(book, np, Modifier.fillMaxSize().padding(top = 8.dp))
                        else art()
                    }
                }
                val seekAndControls: @Composable () -> Unit = {
                    ScrubBar(
                        fraction = scrubFraction ?: toBar(np.positionMs),
                        cachedFraction = toBar(np.positionMs + np.cachedAheadMs),
                        onScrub = { scrubFraction = it },
                        onSeek = { f -> scrubFraction = null; c.playback.seekToGlobal(toTime(f)) },
                        label = when {
                            zoom != null -> when {
                                timeWindow != null -> "Position in book, zoomed on ${settings.seekWindowMin} minutes around you"
                                hasChapters -> "Position in book, zoomed on this chapter"
                                else -> "Position in book, zoomed on this hour"
                            }
                            wholeBook -> "Position in book"
                            else -> "Position in chapter"
                        },
                        marks = chapterMarks,
                        playing = np.isPlaying && !np.isBuffering,
                        zone = zoom?.let { it.zoneStart..it.zoneEnd },
                    )
                    if (zoom != null) {
                        ZoomedClock(zoom, shownTime, scrubFraction, statusIsProblem = np.error != null || np.waitingForNetwork) { StatusLine(np, showSaved, Modifier) }
                    } else {
                        Row(Modifier.fillMaxWidth().padding(top = 2.dp)) {
                            Text(formatClock(shownTime - chStart), style = MaterialTheme.typography.labelMedium, color = scheme.onSurfaceVariant)
                            Spacer(Modifier.weight(1f))
                            StatusLine(np, showSaved, Modifier.weight(3f))
                            Spacer(Modifier.weight(1f))
                            Text("-" + formatClock(chStart + chLen - shownTime), style = MaterialTheme.typography.labelMedium, color = scheme.onSurfaceVariant)
                        }
                    }
                    Spacer(Modifier.height(if (compact || split) 8.dp else 16.dp))

                    Controls(np, settings.skipBackSec, settings.skipForwardSec, small = compact || split)

                    Spacer(Modifier.height(if (compact || split) 4.dp else 20.dp))
                    // Three equal cells, each button centred in its own: the sleep timer stays exactly under
                    // the play button however wide the speed label or its own countdown gets.
                    Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                            TextButton(onClick = { sheet = Sheet.Speed }) {
                                Text("%s×".format(trimSpeed(np.speed)), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                            }
                        }
                        Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                            SleepButton(np.sleepTimer) { sheet = Sheet.Sleep }
                        }
                        Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                            IconButton(onClick = { sheet = Sheet.Chapters }, enabled = np.chapters.size > 1) {
                                Icon(Icons.AutoMirrored.Rounded.FormatListBulleted, "Chapters")
                            }
                        }
                    }
                }

                val layout: @Composable () -> Unit = {
                if (split) {
                    Row(Modifier.fillMaxSize().padding(horizontal = 24.dp), horizontalArrangement = Arrangement.spacedBy(32.dp)) {
                        coverOrText(Modifier.weight(0.9f).fillMaxHeight().padding(vertical = 16.dp)) {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { cover(Modifier.fillMaxSize()) }
                        }
                        Column(Modifier.weight(1.1f).fillMaxHeight(), verticalArrangement = Arrangement.Center) {
                            topBar()
                            titles(Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 16.dp))
                            seekAndControls()
                        }
                    }
                } else {
                    Column(Modifier.fillMaxSize().padding(horizontal = if (compact) 20.dp else 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        topBar()
                        coverOrText(Modifier.weight(1f).fillMaxWidth()) {
                            if (compact) Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
                                cover(Modifier.size(88.dp))
                                Spacer(Modifier.width(16.dp))
                                titles(Modifier.weight(1f))
                            } else Column(Modifier.fillMaxSize()) {
                                BoxWithConstraints(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                                    val side = minOf(maxWidth * 0.82f, maxHeight, 340.dp)
                                    cover(Modifier.size(side).padding(vertical = 16.dp))
                                }
                                titles(Modifier.fillMaxWidth())
                            }
                        }
                        Spacer(Modifier.height(if (compact) 12.dp else 20.dp))
                        seekAndControls()
                    }
                }
                }
                if (links.mode == PlayerNav.Scroll) {
                    // The player fills the screen but for a strip at the bottom, where the first
                    // card peeks out to show there's more below.
                    val scroll = androidx.compose.foundation.rememberScrollState()
                    val viewport = maxHeight
                    LaunchedEffect(showText) { if (showText) scroll.animateScrollTo(0) }
                    Column(Modifier.fillMaxSize().verticalScroll(scroll, enabled = !showText)) {
                        Box(Modifier.fillMaxWidth().height(viewport - 28.dp)) { layout() }
                        PlayerCards(np, card, links, onChapters = { sheet = Sheet.Chapters })
                    }
                } else layout()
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

/**
 * The times under the zoomed seek bar. The whole book's elapsed and remaining time, in hours
 * and minutes, sit at the bar's outer ends. The chapter's (or hour's), in minutes and seconds,
 * sit at the edges of the zoomed zone and move with it. While the finger is outside the zone
 * the chapter times fade away and the book times, which then follow the finger, light up.
 * The status note sits in a gap between the times; a problem that fits in none of them (such as
 * "Waiting for connection" when the zone is narrow) gets a line of its own underneath.
 */
@Composable
private fun ZoomedClock(zoom: SeekZoom, shownTime: Long, scrub: Float?, statusIsProblem: Boolean, status: @Composable () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val spec = MaterialTheme.motionScheme.defaultSpatialSpec<Float>()
    // Same motion as the bar's own zone, so the labels slide along with it.
    val zl by animateFloatAsState(zoom.zoneStart, spec, label = "clockStart")
    val zr by animateFloatAsState(zoom.zoneEnd, spec, label = "clockEnd")
    val inside = scrub == null || scrub in zoom.zoneStart..zoom.zoneEnd
    val chapterAlpha by animateFloatAsState(if (inside) 1f else 0f, tween(150), label = "chapterClock")
    val t = shownTime.coerceIn(0, zoom.totalMs)
    val inZone = t.coerceIn(zoom.startMs, zoom.endMs)
    // A short book without chapters is one window: the book times would only repeat it.
    val whole = zoom.startMs <= 0 && zoom.endMs >= zoom.totalMs
    val bookColor = if (!inside) scheme.primary else scheme.onSurfaceVariant.copy(alpha = 0.7f)
    val chapterStyle = MaterialTheme.typography.labelMedium
    val bookStyle = MaterialTheme.typography.labelMedium.copy(fontWeight = if (!inside) FontWeight.SemiBold else null)
    Layout(
        content = {
            Text(if (whole) "" else formatHoursMinutes(t), style = bookStyle, color = bookColor)
            Text(formatClock(inZone - zoom.startMs), style = chapterStyle, color = scheme.onSurfaceVariant, modifier = Modifier.graphicsLayer { alpha = chapterAlpha })
            Box { status() }
            Text("-" + formatClock(zoom.endMs - inZone), style = chapterStyle, color = scheme.onSurfaceVariant, modifier = Modifier.graphicsLayer { alpha = chapterAlpha })
            Text(if (whole) "" else "-" + formatHoursMinutes(zoom.totalMs - t), style = bookStyle, color = bookColor)
        },
        modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
    ) { m, c ->
        val loose = c.copy(minWidth = 0, minHeight = 0)
        val w = c.maxWidth
        val gap = if (whole) 0 else 10.dp.roundToPx()
        val bookStart = m[0].measure(loose)
        val chStart = m[1].measure(loose)
        val chEnd = m[3].measure(loose)
        val bookEnd = m[4].measure(loose)
        // Chapter times line up with the zone's edges, but never run into the book times when
        // the zone reaches the end of the bar (the first or last chapter).
        val chStartX = (zl * w).toInt().coerceIn(bookStart.width + gap, maxOf(bookStart.width + gap, w - bookEnd.width - gap - chStart.width))
        val chEndX = ((zr * w).toInt() - chEnd.width).coerceIn(chStartX + chStart.width + gap, maxOf(chStartX + chStart.width + gap, w - bookEnd.width - gap - chEnd.width))
        // The status note goes in whichever gap between the times fits it whole (the zone's
        // middle first). A passing note is left out rather than cut short when none does; a
        // problem drops to its own line instead, since the listener needs to see it.
        val statusP = m[2].measure(loose)
        val gaps = listOf(
            chStartX + chStart.width + gap to chEndX - gap,
            bookStart.width + gap to chStartX - gap,
            chEndX + chEnd.width + gap to w - bookEnd.width - gap,
        )
        val spot = gaps.firstOrNull { (a, b) -> b - a >= statusP.width }
        val below = spot == null && statusIsProblem
        val row = maxOf(bookStart.height, chStart.height, chEnd.height, bookEnd.height, if (spot != null) statusP.height else 0)
        val h = row + if (below) statusP.height + 2.dp.roundToPx() else 0
        layout(w, h) {
            fun Placeable.at(x: Int) = place(x, (row - height) / 2)
            bookStart.at(0)
            chStart.at(chStartX)
            spot?.let { (a, b) -> statusP.at(a + (b - a - statusP.width) / 2) }
            if (below) statusP.place(((w - statusP.width) / 2).coerceAtLeast(0), h - statusP.height)
            chEnd.at(chEndX)
            bookEnd.at(w - bookEnd.width)
        }
    }
}

/** Hours and minutes, like 2:05, for the whole book's times under the zoomed bar. */
private fun formatHoursMinutes(ms: Long): String {
    val min = ms.coerceAtLeast(0) / 60_000
    return "%d:%02d".format(min / 60, min % 60)
}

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
private fun Controls(np: NowPlaying, backSec: Int, forwardSec: Int, small: Boolean = false) {
    val c = appContainer()
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = c.playback::previousChapter, enabled = np.chapters.size > 1, modifier = Modifier.size(48.dp)) {
            Icon(Icons.Rounded.SkipPrevious, "Previous chapter", Modifier.size(30.dp))
        }
        KickButton(c.playback::skipBack, direction = -1f) { Icon(replayIcon(backSec), "Back $backSec seconds", Modifier.size(34.dp)) }
        PlayPauseButton(np.isPlaying, np.isBuffering || np.isLoading, onClick = c.playback::togglePlayPause, size = if (small) 72.dp else 96.dp)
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
private fun PlayPauseButton(playing: Boolean, busy: Boolean, onClick: () -> Unit, size: androidx.compose.ui.unit.Dp = 96.dp) {
    val corner = animateDpAsState(if (playing) size * 0.29f else size / 2, spring(dampingRatio = 0.6f, stiffness = 500f), label = "corner")
    // The corner is read in the layer, not here: as it springs after play or pause (often while
    // the player is closing), only the button's outline is redrawn, without recomposing it.
    Box(
        Modifier.size(size)
            .graphicsLayer { shape = RoundedCornerShape(corner.value); clip = true }
            .background(MaterialTheme.colorScheme.primary)
            .clickable(role = androidx.compose.ui.semantics.Role.Button, onClick = onClick)
            .semantics { contentDescription = if (playing) "Pause" else "Play" },
        contentAlignment = Alignment.Center,
    ) {
        androidx.compose.runtime.CompositionLocalProvider(androidx.compose.material3.LocalContentColor provides MaterialTheme.colorScheme.onPrimary) {
            // While buffering, the icon gives way to the morphing Material loading indicator.
            AnimatedContent(busy, transitionSpec = { fadeIn() + scaleIn(initialScale = 0.6f) togetherWith fadeOut() + scaleOut(targetScale = 0.6f) }, label = "busy") { b ->
                if (b) LoadingIndicator(Modifier.size(size * 0.58f), color = MaterialTheme.colorScheme.onPrimary)
                else Icon(if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, null, Modifier.size(size * 0.46f))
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
    /** Zoomed mode: the part of the bar that is zoomed in. The ends outside it are drawn thinner. */
    zone: ClosedFloatingPointRange<Float>? = null,
) {
    val scheme = MaterialTheme.colorScheme
    // The zone slides and resizes smoothly when the window moves on to the next chapter.
    val zoneSpec = MaterialTheme.motionScheme.defaultSpatialSpec<Float>()
    val zl by animateFloatAsState(zone?.start ?: 0f, zoneSpec, label = "zoneStart")
    val zr by animateFloatAsState(zone?.endInclusive ?: 1f, zoneSpec, label = "zoneEnd")
    val thin by animateFloatAsState(if (zone != null) 1f else 0f, zoneSpec, label = "thin")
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
    // when paused or while the user drags. Only run the infinite transition while the wave is visible,
    // and read ampState.value inside derivedStateOf / Canvas so ScrubBar doesn't recompose every frame.
    val ampState = animateFloatAsState(if (playing && !dragging && com.ohrbit.app.ui.common.wavesOn()) 1f else 0f, MaterialTheme.motionScheme.slowEffectsSpec(), label = "amp")
    val waveActive by remember { derivedStateOf { ampState.value > 0f } }
    val phaseState = if (waveActive) {
        rememberInfiniteTransition(label = "wave").animateFloat(
            0f, (2 * Math.PI).toFloat(), infiniteRepeatable(tween(1_400, easing = LinearEasing)), label = "phase",
        )
    } else null
    val wavePath = remember { Path() }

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
        val amp = ampState.value
        val h = trackH.toPx()
        val thumbX = size.width * shown
        val cy = size.height / 2
        val gap = if (amp > 0f) 4.dp.toPx() * amp else 0f
        // Zoomed mode: the bar is three pieces, the zone at full height and the squeezed ends
        // thinner, with a small gap at each edge of the zone that sits inside the bar.
        val zoneGap = 3.dp.toPx() * thin
        val endH = h * (1f - 0.5f * thin)
        val zlX = size.width * zl
        val zrX = size.width * zr
        val gapL = if (zl > 0.002f) zoneGap / 2 else 0f
        val gapR = if (zr < 0.998f) zoneGap / 2 else 0f
        fun drawSegment(a: Float, b: Float, ph: Float, from: Float, to: Float, color: Color) {
            val s = maxOf(from, a)
            val e = minOf(to, b)
            if (e > s + 0.5f) drawRoundRect(color, Offset(s, cy - ph / 2), Size(e - s, ph), CornerRadius(ph / 2))
        }
        fun track(from: Float, to: Float, color: Color) {
            drawSegment(0f, zlX - gapL, endH, from, to, color)
            drawSegment(zlX + gapL, zrX - gapR, h, from, to, color)
            drawSegment(zrX + gapR, size.width, endH, from, to, color)
        }
        // Remaining track (starts after the thumb, so it never shows beneath the wave)
        val restStart = (thumbX + gap).coerceAtMost(size.width)
        track(restStart, size.width, scheme.surfaceContainerHighest)
        // Saved-ahead track
        val cachedEnd = size.width * maxOf(cachedFraction, shown)
        if (cachedEnd > restStart) track(restStart, cachedEnd, scheme.primary.copy(alpha = 0.28f))
        // Played track: a sine wave whose height follows [amp], running the whole way from
        // the start of the bar to the thumb. In zoomed mode each piece gets its own stroke
        // (thinner on the squeezed ends), and the wave keeps one phase across the gaps.
        val playedEnd = thumbX - gap
        if (playedEnd > 0) {
            val a = 3.dp.toPx() * amp
            if (a < 0.3f) {
                track(0f, playedEnd, scheme.primary)
            } else {
                val phase = phaseState?.value ?: 0f
                val wavelength = 28.dp.toPx()
                fun waveY(x: Float) = cy + a * sin(x / wavelength * 2 * Math.PI.toFloat() - phase)
                fun drawWave(from: Float, to: Float, ph: Float) {
                    val stroke = ph * 0.75f
                    val end = minOf(playedEnd, to) - stroke / 2
                    var x = maxOf(0f, from) + stroke / 2
                    if (end <= x) return
                    wavePath.reset()
                    wavePath.moveTo(x, waveY(x))
                    while (x < end) {
                        x = minOf(x + 2f, end)
                        wavePath.lineTo(x, waveY(x))
                    }
                    drawPath(wavePath, scheme.primary, style = Stroke(width = stroke, cap = StrokeCap.Round))
                }
                drawWave(0f, zlX - gapL, endH)
                drawWave(zlX + gapL, zrX - gapR, h)
                drawWave(zrX + gapR, size.width, endH)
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
                BookCover(np.bookId, np.title, card?.hasCover ?: np.hasCover, card?.coverVersion, Modifier.size(44.dp), RoundedCornerShape(8.dp), downloadBadge = false)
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
