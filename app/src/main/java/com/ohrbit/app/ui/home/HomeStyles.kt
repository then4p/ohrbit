@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package com.ohrbit.app.ui.home

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ohrbit.app.ui.common.bookClick
import com.ohrbit.app.ui.common.appContainer
import com.ohrbit.app.ui.player.rememberCoverColor
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ohrbit.app.data.BookCard
import com.ohrbit.app.data.HomeContent
import com.ohrbit.app.data.LocalPosition
import com.ohrbit.app.ui.common.BookCover
import com.ohrbit.app.ui.common.WavyBar
import com.ohrbit.app.ui.common.formatDuration
import com.ohrbit.app.ui.player.CoverThemed
import androidx.compose.foundation.lazy.LazyListScope

/** Everything a home layout needs: the data and what tapping things does. */
class HomeUi(
    val content: HomeContent,
    /** Read where a book's progress is drawn, not by the screen, so saving a position doesn't redraw all of Home. */
    private val positionsState: State<Map<Int, LocalPosition>>,
    val nowPlayingId: Int?,
    val isPlaying: Boolean,
    val openBook: (Int) -> Unit,
    val openSettings: () -> Unit,
    val play: (BookCard) -> Unit,
    val setPlayingCardVisible: (Boolean) -> Unit,
    /** The signed-out and offline banners, placed under each layout's header. */
    val notices: LazyListScope.() -> Unit,
) {
    val positions: Map<Int, LocalPosition> get() = positionsState.value
    val hero: BookCard? get() = content.continueListening.firstOrNull()
    fun progress(card: BookCard): Float? = progressOf(card, positions[card.id])
    fun playing(card: BookCard) = nowPlayingId == card.id && isPlaying
    fun isCurrent(card: BookCard) = nowPlayingId == card.id

    /** Listening time left when this phone knows it. */
    fun leftMs(card: BookCard): Long? = positions[card.id]?.let { it.totalMs - it.globalMs }?.takeIf { it > 0 }

    /** "4 h 12 min left", or "62% complete" when only the server's percentage is known. */
    fun timeLeft(card: BookCard): String? =
        leftMs(card)?.let { "${formatDuration(it)} left" } ?: progress(card)?.let { "${(it * 100).toInt()}% complete" }

    /** A short line under a shelf cover: finished, how far along, or the author. */
    fun note(card: BookCard): String = when {
        card.isFinished -> "Finished"
        (progress(card) ?: 0f) > 0f -> "${((progress(card) ?: 0f) * 100).toInt()}% listened"
        else -> card.authorLine
    }
}

/**
 * Tells the app whether the card for the book that's playing is mostly on screen, so the mini
 * player can step aside while the card shows the same controls. Only the current book's card
 * reports, so other cards coming and going (in a carousel) don't override it.
 */
@Composable
private fun playingCardTracker(ui: HomeUi, card: BookCard): Modifier {
    val isCurrent = ui.isCurrent(card)
    DisposableEffect(isCurrent) { onDispose { if (isCurrent) ui.setPlayingCardVisible(false) } }
    var shown by remember { mutableStateOf(false) }
    LaunchedEffect(isCurrent, shown) { if (isCurrent) ui.setPlayingCardVisible(shown) }
    return Modifier.onGloballyPositioned { coords ->
        val w = coords.size.width.takeIf { it > 0 } ?: return@onGloballyPositioned
        val h = coords.size.height.takeIf { it > 0 } ?: return@onGloballyPositioned
        val bounds = coords.boundsInWindow()
        val fraction = minOf(bounds.width / w, bounds.height / h)
        // The mini player only comes in once the card has all but left the screen. A little
        // hysteresis keeps it from flickering at the edge.
        shown = if (shown) fraction > 0.12f else fraction > 0.25f
    }
}

private fun greeting(): String = when (java.time.LocalTime.now().hour) {
    in 5..11 -> "Good morning."
    in 12..17 -> "Good afternoon."
    in 18..22 -> "Good evening."
    else -> "Hello, night owl."
}

@Composable
private fun PlayIcon(playing: Boolean, size: Dp) {
    Icon(if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, if (playing) "Pause" else "Play", modifier = Modifier.size(size))
}

/**
 * A thin rounded progress line. While [active] (the book is playing) the listened part ripples
 * like the player's seek bar; the wave draws past the line's bounds, so nothing around it moves.
 */
@Composable
private fun ProgressLine(progress: Float, color: Color, track: Color, modifier: Modifier = Modifier, height: Dp = 4.dp, active: Boolean = false) {
    val waves = com.ohrbit.app.ui.common.wavesOn()
    val amp by animateFloatAsState(if (active && waves) 1f else 0f, MaterialTheme.motionScheme.slowEffectsSpec(), label = "lineWave")
    val phase by if (amp > 0f) {
        androidx.compose.animation.core.rememberInfiniteTransition(label = "lineWave").animateFloat(
            0f, (2 * Math.PI).toFloat(),
            androidx.compose.animation.core.infiniteRepeatable(androidx.compose.animation.core.tween(1_400, easing = androidx.compose.animation.core.LinearEasing)),
            label = "phase",
        )
    } else remember { androidx.compose.runtime.mutableFloatStateOf(0f) }
    androidx.compose.foundation.Canvas(modifier.height(height)) {
        val p = progress.coerceIn(0f, 1f)
        val stroke = size.height
        val cy = size.height / 2
        val r = stroke / 2
        val endX = (size.width * p).coerceIn(r, size.width - r)
        val cap = androidx.compose.ui.graphics.StrokeCap.Round
        // The rest of the track; with a wave, it starts a little after the played part, as Material's wavy bars do.
        val gap = if (amp > 0f) 4.dp.toPx() * amp else 0f
        val trackStart = if (p > 0f) endX + gap else r
        if (trackStart < size.width - r) drawLine(track, Offset(trackStart, cy), Offset(size.width - r, cy), stroke, cap)
        if (p <= 0f) return@Canvas
        if (amp <= 0f) {
            drawLine(color, Offset(r, cy), Offset(endX, cy), stroke, cap)
        } else {
            val a = 2.5.dp.toPx() * amp
            val wavelength = 24.dp.toPx()
            val path = androidx.compose.ui.graphics.Path()
            var x = r
            path.moveTo(x, cy + a * kotlin.math.sin(x / wavelength * 2 * Math.PI.toFloat() - phase))
            while (x < endX) {
                x = (x + 2f).coerceAtMost(endX)
                path.lineTo(x, cy + a * kotlin.math.sin(x / wavelength * 2 * Math.PI.toFloat() - phase))
            }
            drawPath(path, color, style = androidx.compose.ui.graphics.drawscope.Stroke(width = stroke.coerceAtLeast(2.dp.toPx()), cap = cap))
        }
    }
}

/** A horizontal row of covers with a caption under each. */
@Composable
private fun Shelf(
    ui: HomeUi,
    books: List<BookCard>,
    coverSize: Dp,
    shape: (Int) -> Shape,
    caption: @Composable (BookCard) -> Unit,
    horizontalPadding: Dp = 16.dp,
    spacing: Dp = 12.dp,
    coverProgress: Boolean = true,
) {
    LazyRow(contentPadding = PaddingValues(horizontal = horizontalPadding), horizontalArrangement = Arrangement.spacedBy(spacing)) {
        items(books, key = { it.id }) { card ->
            val index = books.indexOf(card)
            Column(Modifier.animateItem().width(coverSize).clip(RoundedCornerShape(8.dp)).bookClick(card) { ui.openBook(card.id) }) {
                BookCover(
                    card.id, card.displayTitle, card.hasCover, card.coverVersion, Modifier.fillMaxWidth().aspectRatio(1f), shape(index),
                    titleSize = 12.dp, progress = if (coverProgress) ui.progress(card) else null, finished = card.isFinished,
                )
                caption(card)
            }
        }
    }
}

// ─── Editorial ─────────────────────────────────────────────────────────────────────────────────
// Big greeting, no card surfaces, hierarchy from size and whitespace. Same sans as the rest of the app.

@Composable
internal fun EditorialHome(ui: HomeUi) {
    val scheme = MaterialTheme.colorScheme
    val hero = ui.hero
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item {
            Column(Modifier.windowInsetsPadding(WindowInsets.statusBars)) {
                Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 12.dp, top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "OHRBIT", style = MaterialTheme.typography.labelMedium, letterSpacing = 2.4.sp,
                        color = scheme.onSurfaceVariant, modifier = Modifier.weight(1f),
                    )
                    SyncAvatar(ui.openSettings)
                }
                Text(
                    greeting(), fontSize = 34.sp, lineHeight = 40.sp, letterSpacing = (-0.6).sp, fontWeight = FontWeight.Normal,
                    modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 4.dp),
                )
                if (hero != null) {
                    val left = ui.leftMs(hero)
                    Text(
                        buildAnnotatedString {
                            append(if (left != null) "${formatDuration(left)} to go in " else "Pick up where you left off in ")
                            withStyle(SpanStyle(fontWeight = FontWeight.Medium, color = scheme.onSurface)) { append(hero.displayTitle) }
                            append(".")
                        },
                        style = MaterialTheme.typography.bodyLarge, color = scheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 8.dp),
                    )
                }
            }
        }
        ui.notices(this)
        if (hero != null) item { EditorialHero(ui, hero) }

        val shelves = listOf(
            "Also in progress" to ui.content.continueListening.drop(1),
            "History" to ui.content.history,
            "Recently added" to ui.content.recentlyAdded,
        ).filter { it.second.isNotEmpty() }
        shelves.forEach { (name, books) ->
            item {
                HorizontalDivider(Modifier.padding(start = 24.dp, end = 24.dp, top = 32.dp), color = scheme.outlineVariant.copy(alpha = 0.6f))
                Text(name, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Medium, modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 20.dp, bottom = 14.dp))
                Shelf(
                    ui, books, coverSize = 104.dp, shape = { RoundedCornerShape(4.dp) }, horizontalPadding = 24.dp, spacing = 16.dp,
                    caption = { card ->
                        Text(
                            card.displayTitle, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(top = 8.dp),
                        )
                        Text(
                            ui.note(card), style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant,
                            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp, bottom = 4.dp),
                        )
                    },
                )
            }
        }
    }
}

@Composable
private fun EditorialHero(ui: HomeUi, hero: BookCard) {
    val scheme = MaterialTheme.colorScheme
    val progress = ui.progress(hero)
    val playing = ui.playing(hero)
    Row(
        playingCardTracker(ui, hero).fillMaxWidth().height(IntrinsicSize.Min).padding(start = 24.dp, end = 24.dp, top = 28.dp)
            .bookClick(hero) { ui.openBook(hero.id) },
        horizontalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        BookCover(
            hero.id, hero.displayTitle, hero.hasCover, hero.coverVersion,
            Modifier.size(152.dp).shadow(14.dp, RoundedCornerShape(4.dp)), RoundedCornerShape(4.dp), titleSize = 14.dp,
        )
        Column(Modifier.weight(1f).fillMaxHeight()) {
            Text("CONTINUE LISTENING", style = MaterialTheme.typography.labelSmall, letterSpacing = 1.6.sp, color = scheme.primary)
            Text(
                hero.displayTitle, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 6.dp),
            )
            Text(hero.authorLine, style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.weight(1f).height(12.dp))
            if (progress != null) {
                ProgressLine(progress, scheme.primary, scheme.outlineVariant, Modifier.fillMaxWidth(), height = 2.dp, active = ui.playing(hero))
                Text(
                    listOfNotNull("${(progress * 100).toInt()}%", ui.leftMs(hero)?.let { "${formatDuration(it)} left" }).joinToString(" · "),
                    style = MaterialTheme.typography.labelMedium, color = scheme.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp),
                )
            }
            Button(
                onClick = { ui.play(hero) }, contentPadding = PaddingValues(start = 12.dp, end = 18.dp),
                modifier = Modifier.padding(top = 10.dp).height(44.dp),
            ) {
                PlayIcon(playing, 22.dp)
                Spacer(Modifier.width(6.dp))
                Text(if (playing) "Pause" else "Resume")
            }
        }
    }
}

// ─── Immersive ─────────────────────────────────────────────────────────────────────────────────
// The current book takes the top of the screen, on a wash of its cover's colours.

@Composable
internal fun ImmersiveHome(ui: HomeUi) {
    val scheme = MaterialTheme.colorScheme
    val pageColor = scheme.surface
    val hero = ui.hero
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item {
            if (hero == null) PlainHeader(ui.openSettings)
            else CoverThemed(hero.id, hero.hasCover, hero.coverVersion) { ImmersiveHero(ui, hero, pageColor) }
        }
        ui.notices(this)
        val others = ui.content.continueListening.drop(1)
        if (others.isNotEmpty()) {
            item { ImmersiveTitle("Also in progress") }
            item {
                LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(others, key = { it.id }) { card ->
                        Surface(
                            shape = RoundedCornerShape(16.dp), color = scheme.surfaceContainer,
                            modifier = Modifier.animateItem().width(220.dp).clip(RoundedCornerShape(16.dp)).bookClick(card) { ui.openBook(card.id) },
                        ) {
                            Row(Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                BookCover(card.id, card.displayTitle, card.hasCover, card.coverVersion, Modifier.size(56.dp), RoundedCornerShape(10.dp))
                                Column(Modifier.padding(start = 12.dp).weight(1f)) {
                                    Text(card.displayTitle, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    ProgressLine(ui.progress(card) ?: 0f, scheme.onSurfaceVariant, scheme.surfaceContainerHighest, Modifier.padding(top = 8.dp).fillMaxWidth(), height = 3.dp, active = ui.playing(card))
                                }
                            }
                        }
                    }
                }
            }
        }
        listOf("Recently added" to ui.content.recentlyAdded, "History" to ui.content.history).filter { it.second.isNotEmpty() }.forEach { (name, books) ->
            item { ImmersiveTitle(name) }
            item {
                Shelf(ui, books, coverSize = 112.dp, shape = { RoundedCornerShape(12.dp) }, caption = { card ->
                    Text(card.displayTitle, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp, bottom = 4.dp))
                })
            }
        }
    }
}

@Composable
private fun ImmersiveTitle(text: String) {
    Text(text, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 28.dp, bottom = 12.dp))
}

@Composable
private fun ImmersiveHero(ui: HomeUi, hero: BookCard, pageColor: Color) {
    // The wash uses the cover's own colour, made more vivid, rather than the muted player palette.
    val coverColors = appContainer().settings.settings.collectAsStateWithLifecycle().value.coverColors
    val raw = if (coverColors) rememberCoverColor(hero.id, hero.hasCover, hero.coverVersion) else null
    val wash = remember(raw) { raw?.let(::vivid) }
    val scheme = MaterialTheme.colorScheme // the cover's colours, when "Color player from cover art" is on
    val progress = ui.progress(hero)
    val playing = ui.playing(hero)
    Column(
        playingCardTracker(ui, hero).fillMaxWidth()
            // The cover's colour washes the top of the screen and fades out well below the hero, behind
            // the first shelf. Later list items draw on top, so painting past our bounds is fine.
            .drawBehind {
                val accent = wash ?: scheme.primary
                val fade = 280.dp.toPx()
                val h = size.height + fade
                drawRect(
                    Brush.verticalGradient(
                        0f to lerp(pageColor, accent, 0.46f),
                        0.4f to lerp(pageColor, accent, 0.30f),
                        0.7f to lerp(pageColor, accent, 0.14f),
                        1f to pageColor,
                        endY = h,
                    ),
                    size = Size(size.width, h),
                )
                val glow = Offset(size.width / 2, size.height * 0.34f)
                drawCircle(
                    Brush.radialGradient(listOf(accent.copy(alpha = 0.38f), Color.Transparent), center = glow, radius = size.width * 0.75f),
                    radius = size.width * 0.75f, center = glow,
                )
            }
            .windowInsetsPadding(WindowInsets.statusBars)
            .padding(bottom = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Ohrbit", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = scheme.onSurface.copy(alpha = 0.8f), modifier = Modifier.weight(1f))
            SyncAvatar(ui.openSettings)
        }
        Text("CONTINUE LISTENING", style = MaterialTheme.typography.labelMedium, letterSpacing = 1.4.sp, color = scheme.primary, modifier = Modifier.padding(top = 4.dp))
        BookCover(
            hero.id, hero.displayTitle, hero.hasCover, hero.coverVersion,
            Modifier.padding(top = 18.dp).size(232.dp).shadow(24.dp, RoundedCornerShape(22.dp)).bookClick(hero) { ui.openBook(hero.id) },
            RoundedCornerShape(22.dp), thumbnail = false, titleSize = 18.dp,
        )
        Text(
            hero.displayTitle, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold, color = scheme.onSurface,
            textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 22.dp),
        )
        Text(hero.authorLine, style = MaterialTheme.typography.bodyLarge, color = scheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 24.dp))
        if (progress != null) {
            Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = 20.dp), verticalAlignment = Alignment.CenterVertically) {
                ProgressLine(progress, scheme.primary, scheme.onSurface.copy(alpha = 0.18f), Modifier.weight(1f), active = ui.playing(hero))
                ui.timeLeft(hero)?.let { Text(it, style = MaterialTheme.typography.labelLarge, color = scheme.onSurfaceVariant, modifier = Modifier.padding(start = 12.dp)) }
            }
        }
        Button(
            onClick = { ui.play(hero) }, contentPadding = PaddingValues(start = 24.dp, end = 32.dp),
            modifier = Modifier.padding(top = 22.dp).height(56.dp),
        ) {
            PlayIcon(playing, 26.dp)
            Spacer(Modifier.width(8.dp))
            Text(if (playing) "Pause" else "Resume", style = MaterialTheme.typography.titleMedium)
        }
    }
}

/** Pushes a colour toward a saturated mid-tone so it reads as colour, not grey, on a dark page. */
private fun vivid(c: Color): Color {
    val hsv = FloatArray(3)
    android.graphics.Color.colorToHSV(c.toArgb(), hsv)
    hsv[1] = hsv[1].coerceAtLeast(0.6f)
    hsv[2] = hsv[2].coerceIn(0.6f, 0.85f)
    return Color(android.graphics.Color.HSVToColor(hsv))
}

// ─── Carousel ──────────────────────────────────────────────────────────────────────────────────
// Every in-progress book is a big card; swipe between them.

@Composable
internal fun CarouselHome(ui: HomeUi) {
    val scheme = MaterialTheme.colorScheme
    val cont = ui.content.continueListening
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item {
            Row(
                Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.statusBars).padding(start = 20.dp, end = 8.dp, top = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Ohrbit", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                SyncAvatar(ui.openSettings)
            }
        }
        ui.notices(this)
        if (cont.isNotEmpty()) {
            item {
                Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 12.dp), verticalAlignment = Alignment.Bottom) {
                    Text("Continue listening", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                    if (cont.size > 1) Text("${cont.size} in progress", style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant)
                }
            }
            item {
                val state = rememberLazyListState()
                LazyRow(
                    state = state, flingBehavior = rememberSnapFlingBehavior(state),
                    contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    items(cont, key = { it.id }) { card ->
                        CoverThemed(card.id, card.hasCover, card.coverVersion) { CarouselCard(ui, card, Modifier.animateItem()) }
                    }
                }
                if (cont.size > 1) {
                    val current by remember { derivedStateOf { state.firstVisibleItemIndex } }
                    Row(Modifier.fillMaxWidth().padding(top = 14.dp), horizontalArrangement = Arrangement.Center) {
                        cont.indices.forEach { i ->
                            val w by animateFloatAsState(if (i == current) 18f else 6f, MaterialTheme.motionScheme.fastSpatialSpec(), label = "dot")
                            Box(
                                Modifier.padding(horizontal = 3.dp).size(w.dp, 6.dp).clip(CircleShape)
                                    .background(if (i == current) scheme.onSurface else scheme.outlineVariant),
                            )
                        }
                    }
                }
            }
        }
        listOf("Recently added" to ui.content.recentlyAdded, "History" to ui.content.history).filter { it.second.isNotEmpty() }.forEach { (name, books) ->
            item {
                Text(name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 28.dp, bottom = 12.dp))
                Shelf(ui, books, coverSize = 112.dp, shape = { RoundedCornerShape(14.dp) }, caption = { card ->
                    Text(card.displayTitle, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 8.dp, bottom = 4.dp))
                })
            }
        }
    }
}

@Composable
private fun CarouselCard(ui: HomeUi, card: BookCard, modifier: Modifier) {
    val scheme = MaterialTheme.colorScheme
    val progress = ui.progress(card)
    Surface(
        shape = RoundedCornerShape(30.dp), color = scheme.surfaceContainerHigh, contentColor = scheme.onSurface,
        modifier = modifier.then(playingCardTracker(ui, card)).width(286.dp).clip(RoundedCornerShape(30.dp)).bookClick(card) { ui.openBook(card.id) },
    ) {
        Column(Modifier.padding(14.dp)) {
            Box {
                BookCover(card.id, card.displayTitle, card.hasCover, card.coverVersion, Modifier.fillMaxWidth().aspectRatio(1f), RoundedCornerShape(20.dp), thumbnail = false, titleSize = 18.dp)
                FilledIconButton(
                    onClick = { ui.play(card) },
                    modifier = Modifier.align(Alignment.BottomEnd).padding(12.dp).size(60.dp).shadow(6.dp, CircleShape),
                ) { PlayIcon(ui.playing(card), 30.dp) }
            }
            Text(card.displayTitle, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 14.dp))
            Text(card.authorLine, style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (progress != null) {
                Row(Modifier.padding(top = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                    ProgressLine(progress, scheme.primary, scheme.onSurface.copy(alpha = 0.16f), Modifier.weight(1f), active = ui.playing(card))
                    ui.timeLeft(card)?.let { Text(it, style = MaterialTheme.typography.labelMedium, color = scheme.onSurfaceVariant, modifier = Modifier.padding(start = 10.dp)) }
                }
            }
        }
    }
}

// ─── Calm ──────────────────────────────────────────────────────────────────────────────────────
// No containers; history and recently added share one grid behind a chip toggle.

@Composable
internal fun CalmHome(ui: HomeUi) {
    val scheme = MaterialTheme.colorScheme
    val hero = ui.hero
    val others = ui.content.continueListening.drop(1)
    val shelves = listOf("History" to ui.content.history, "Recently added" to ui.content.recentlyAdded).filter { it.second.isNotEmpty() }
    var expanded by rememberSaveable { mutableStateOf(false) }
    var shelf by rememberSaveable { mutableIntStateOf(0) }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item {
            Row(
                Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.statusBars).padding(start = 20.dp, end = 8.dp, top = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Ohrbit", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                SyncAvatar(ui.openSettings)
            }
        }
        ui.notices(this)
        if (hero != null) item { CalmHero(ui, hero) }
        if (others.isNotEmpty()) item {
            Column(Modifier.padding(top = 16.dp)) {
                Row(
                    Modifier.fillMaxWidth().clickable { expanded = !expanded }.padding(horizontal = 20.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy((-8).dp)) {
                        others.take(3).forEach { card ->
                            BookCover(
                                card.id, card.displayTitle, card.hasCover, card.coverVersion,
                                Modifier.size(30.dp).background(scheme.surface, RoundedCornerShape(9.dp)).padding(2.dp), RoundedCornerShape(7.dp),
                            )
                        }
                    }
                    Text(
                        if (others.size == 1) "1 more in progress" else "${others.size} more in progress",
                        style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant, modifier = Modifier.padding(start = 14.dp).weight(1f),
                    )
                    Icon(if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, if (expanded) "Show less" else "Show more", tint = scheme.onSurfaceVariant)
                }
                AnimatedVisibility(expanded) {
                    Column {
                        others.forEach { card ->
                            Row(
                                Modifier.fillMaxWidth().bookClick(card) { ui.openBook(card.id) }.padding(horizontal = 20.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                BookCover(card.id, card.displayTitle, card.hasCover, card.coverVersion, Modifier.size(48.dp), RoundedCornerShape(10.dp))
                                Column(Modifier.padding(start = 14.dp).weight(1f)) {
                                    Text(card.displayTitle, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    ProgressLine(ui.progress(card) ?: 0f, scheme.primary, scheme.surfaceContainerHighest, Modifier.padding(top = 6.dp).fillMaxWidth(0.6f), height = 3.dp, active = ui.playing(card))
                                }
                            }
                        }
                    }
                }
            }
        }
        if (shelves.isNotEmpty()) {
            val picked = shelf.coerceIn(0, shelves.lastIndex)
            item {
                Row(Modifier.padding(start = 20.dp, end = 20.dp, top = 24.dp, bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    shelves.forEachIndexed { i, (name, _) ->
                        FilterChip(
                            selected = i == picked, onClick = { shelf = i }, label = { Text(name) },
                            leadingIcon = if (i == picked) { { Icon(Icons.Rounded.Check, null, Modifier.size(FilterChipDefaults.IconSize)) } } else null,
                        )
                    }
                }
            }
            shelves[picked].second.take(9).chunked(3).forEach { row ->
                item(key = "grid-$picked-${row.first().id}") {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        row.forEach { card ->
                            Column(Modifier.weight(1f).clip(RoundedCornerShape(12.dp)).bookClick(card) { ui.openBook(card.id) }) {
                                BookCover(
                                    card.id, card.displayTitle, card.hasCover, card.coverVersion, Modifier.fillMaxWidth().aspectRatio(1f),
                                    titleSize = 11.dp, progress = ui.progress(card), finished = card.isFinished,
                                )
                                Text(card.displayTitle, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp))
                            }
                        }
                        repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
        }
    }
}

@Composable
private fun CalmHero(ui: HomeUi, hero: BookCard) {
    val scheme = MaterialTheme.colorScheme
    val progress = ui.progress(hero)
    Row(
        playingCardTracker(ui, hero).fillMaxWidth().height(IntrinsicSize.Min).bookClick(hero) { ui.openBook(hero.id) }.padding(start = 20.dp, end = 20.dp, top = 20.dp),
        horizontalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        BookCover(hero.id, hero.displayTitle, hero.hasCover, hero.coverVersion, Modifier.size(164.dp), RoundedCornerShape(16.dp), titleSize = 14.dp)
        Column(Modifier.weight(1f).fillMaxHeight()) {
            Text("Continue", style = MaterialTheme.typography.labelMedium, color = scheme.onSurfaceVariant)
            Text(hero.displayTitle, style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp))
            Text(hero.authorLine, style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.weight(1f).height(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                FilledIconButton(onClick = { ui.play(hero) }, modifier = Modifier.size(52.dp)) { PlayIcon(ui.playing(hero), 28.dp) }
                Column(Modifier.padding(start = 12.dp).weight(1f)) {
                    ui.timeLeft(hero)?.let { Text(it, style = MaterialTheme.typography.labelMedium, color = scheme.onSurfaceVariant, maxLines = 1) }
                    if (progress != null) ProgressLine(progress, scheme.primary, scheme.surfaceContainerHighest, Modifier.padding(top = 6.dp).fillMaxWidth(), height = 3.dp, active = ui.playing(hero))
                }
            }
        }
    }
}

// ─── Tonal / Expressive ────────────────────────────────────────────────────────────────────────
// Material 3 Expressive: tinted containers, mixed cover shapes, a big shaped play button.

private val TonalShapes: List<Shape> = listOf(
    CircleShape,
    RoundedCornerShape(30),
    RoundedCornerShape(topStartPercent = 50, topEndPercent = 50, bottomEndPercent = 50, bottomStartPercent = 14),
    RoundedCornerShape(30),
)

@Composable
internal fun TonalHome(ui: HomeUi) {
    val hero = ui.hero
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item {
            Row(
                Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.statusBars).padding(start = 20.dp, end = 8.dp, top = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Ohrbit", fontSize = 30.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = (-0.5).sp, modifier = Modifier.weight(1f))
                SyncAvatar(ui.openSettings)
            }
        }
        ui.notices(this)
        if (hero != null) item { CoverThemed(hero.id, hero.hasCover, hero.coverVersion) { TonalHero(ui, hero) } }
        listOf(
            "Also in progress" to ui.content.continueListening.drop(1),
            "History" to ui.content.history,
            "Recently added" to ui.content.recentlyAdded,
        ).filter { it.second.isNotEmpty() }.forEach { (name, books) ->
            item {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainer, shape = RoundedCornerShape(32.dp),
                    modifier = Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 12.dp),
                ) {
                    Column(Modifier.padding(vertical = 18.dp)) {
                        Text(name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 20.dp, end = 20.dp, bottom = 14.dp))
                        Shelf(ui, books, coverSize = 100.dp, shape = { TonalShapes[it % TonalShapes.size] }, horizontalPadding = 18.dp, coverProgress = false, caption = { card ->
                            Text(card.displayTitle, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 8.dp))
                        })
                    }
                }
            }
        }
    }
}

@Composable
private fun TonalHero(ui: HomeUi, hero: BookCard) {
    val scheme = MaterialTheme.colorScheme
    val progress = ui.progress(hero)
    val playing = ui.playing(hero)
    Surface(
        shape = RoundedCornerShape(40.dp), color = scheme.primaryContainer, contentColor = scheme.onPrimaryContainer,
        modifier = playingCardTracker(ui, hero).fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 14.dp)
            .clip(RoundedCornerShape(40.dp)).bookClick(hero) { ui.openBook(hero.id) },
    ) {
        Column(Modifier.padding(20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                BookCover(hero.id, hero.displayTitle, hero.hasCover, hero.coverVersion, Modifier.size(132.dp), RoundedCornerShape(38.dp), titleSize = 12.dp)
                Column(Modifier.padding(start = 16.dp).weight(1f)) {
                    Text(
                        "Continue", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.clip(CircleShape).background(scheme.onPrimaryContainer.copy(alpha = 0.12f)).padding(horizontal = 10.dp, vertical = 4.dp),
                    )
                    Text(hero.displayTitle, fontSize = 24.sp, lineHeight = 27.sp, fontWeight = FontWeight.Bold, maxLines = 3, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 10.dp))
                    Text(hero.authorLine, style = MaterialTheme.typography.bodyMedium, color = scheme.onPrimaryContainer.copy(alpha = 0.8f), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp))
                }
            }
            Row(Modifier.padding(top = 20.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    if (progress != null) WavyBar(progress, active = playing, modifier = Modifier.fillMaxWidth(), color = scheme.primary, trackColor = scheme.onPrimaryContainer.copy(alpha = 0.2f))
                    ui.timeLeft(hero)?.let { Text(it, style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 8.dp)) }
                }
                Surface(
                    onClick = { ui.play(hero) }, shape = RoundedCornerShape(28.dp), color = scheme.primary, contentColor = scheme.onPrimary,
                    modifier = Modifier.padding(start = 16.dp).size(80.dp),
                ) { Box(contentAlignment = Alignment.Center) { PlayIcon(playing, 38.dp) } }
            }
        }
    }
}

// ─── Original ──────────────────────────────────────────────────────────────────────────────────

@Composable
internal fun ClassicHome(ui: HomeUi) {
    val hero = ui.hero
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item { PlainHeader(ui.openSettings) }
        ui.notices(this)
        if (hero != null) {
            item { SectionTitle("Continue listening") }
            item {
                CoverThemed(hero.id, hero.hasCover, hero.coverVersion) { ClassicHeroCard(ui, hero) }
                Spacer(Modifier.height(16.dp))
            }
        }
        if (ui.content.history.isNotEmpty()) {
            item { SectionTitle("History") }
            item { CoverRow(ui.content.history, ui.positions, ui.openBook) }
        }
        if (ui.content.recentlyAdded.isNotEmpty()) {
            item { SectionTitle("Recently added") }
            item { CoverRow(ui.content.recentlyAdded, ui.positions, ui.openBook) }
        }
    }
}

@Composable
private fun ClassicHeroCard(ui: HomeUi, card: BookCard) {
    val progress = ui.progress(card)
    val playing = ui.playing(card)
    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = MaterialTheme.colorScheme.onSurface,
        modifier = playingCardTracker(ui, card).fillMaxWidth().padding(horizontal = 16.dp)
            .clip(MaterialTheme.shapes.large).bookClick(card) { ui.openBook(card.id) },
    ) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            BookCover(card.id, card.displayTitle, card.hasCover, card.coverVersion, Modifier.size(104.dp), RoundedCornerShape(14.dp), titleSize = 0.dp, finished = card.isFinished)
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                Text(card.displayTitle, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(card.authorLine, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(12.dp))
                if (progress != null) {
                    WavyBar(progress, active = playing, modifier = Modifier.fillMaxWidth())
                    Spacer(Modifier.height(6.dp))
                    ui.timeLeft(card)?.let {
                        Text(it, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            Spacer(Modifier.width(8.dp))
            FilledIconButton(onClick = { ui.play(card) }, modifier = Modifier.size(56.dp)) { PlayIcon(playing, 30.dp) }
        }
    }
}
