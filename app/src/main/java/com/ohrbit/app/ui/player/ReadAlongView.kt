package com.ohrbit.app.ui.player

import androidx.compose.animation.AnimatedVisibility
import androidx.activity.compose.BackHandler
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ohrbit.app.data.ReadAlongBook
import com.ohrbit.app.data.ReadAlongParagraph
import com.ohrbit.app.data.ReadAlongRepository
import com.ohrbit.app.data.TextHit
import com.ohrbit.app.media.NowPlaying
import com.ohrbit.app.ui.common.appContainer
import kotlinx.coroutines.delay

private sealed interface SectionText {
    data object Loading : SectionText
    data object Failed : SectionText
    data class Ready(val section: Int, val paragraphs: List<ReadAlongParagraph>) : SectionText
}

/**
 * The book's text, shown like song lyrics: the sentence being read is lit up and kept in view as
 * narration moves on. Scrolling by hand stops the following until "Back to current" is tapped, and
 * tapping a sentence jumps the narration there.
 *
 * Search finds a phrase anywhere in the book and shows it highlighted, without moving the
 * narration: only tapping a highlighted phrase jumps there.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ReadAlongView(book: ReadAlongBook, np: NowPlaying, modifier: Modifier = Modifier) {
    val c = appContainer()
    val timeline = book.timeline
    val posState = rememberSmoothPosition(np)
    // A touch early, so the highlight lands as the sentence starts rather than just after.
    // Derived so ReadAlongView only recomposes when the active sentence changes, not every 50ms.
    val active by remember(timeline) { androidx.compose.runtime.derivedStateOf { timeline.sentenceAt(posState.value + 120) } }
    val activeText = timeline.textSentence(active)
    val section = if (active >= 0) timeline.section(active) else timeline.section(0)

    var searching by rememberSaveable(book.bookId) { mutableStateOf(false) }
    var query by rememberSaveable(book.bookId) { mutableStateOf("") }
    var hits by remember(book) { mutableStateOf<List<TextHit>?>(emptyList()) }
    var current by remember(book) { mutableIntStateOf(0) }
    LaunchedEffect(book, query, searching) {
        if (!searching || query.isBlank()) { hits = emptyList(); return@LaunchedEffect }
        delay(250) // typing
        hits = null
        val found = c.readAlong.search(book, query)
        // Start at the first match from where the narration is, so search reads forward like a book.
        current = found.indexOfFirst { it.sentence >= active }.takeIf { it >= 0 } ?: 0
        hits = found
    }
    val focus = if (searching) hits?.getOrNull(current) else null
    val shown = focus?.section ?: section
    val keyboard = LocalSoftwareKeyboardController.current
    fun closeSearch() { searching = false; keyboard?.hide() }
    BackHandler(enabled = searching) { closeSearch() }

    var retry by remember { mutableIntStateOf(0) }
    val text by produceState<SectionText>(SectionText.Loading, book, shown, retry) {
        value = SectionText.Loading
        value = c.readAlong.paragraphs(book, shown)?.let { SectionText.Ready(shown, it) } ?: SectionText.Failed
    }

    Column(modifier) {
        AnimatedVisibility(
            visible = searching,
            enter = fadeIn() + expandVertically(),
            exit = fadeOut() + shrinkVertically(),
        ) {
            SearchBar(
                query = query,
                onQuery = { query = it },
                hits = hits,
                current = current,
                onStep = { d -> hits?.size?.takeIf { it > 0 }?.let { n -> current = (current + d + n) % n }; keyboard?.hide() },
                onClose = { closeSearch() },
            )
        }
    Box(Modifier.weight(1f).fillMaxWidth()) {
        when (val t = text) {
            SectionText.Loading -> LoadingIndicator(Modifier.align(Alignment.Center).size(56.dp))
            SectionText.Failed -> {
                // Keep trying quietly: the text arrives as soon as the connection is back.
                LaunchedEffect(Unit) { delay(5_000); retry++ }
                Text(
                    "The text for this part isn't saved on this phone yet. It will appear when you're back online.",
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.align(Alignment.Center).padding(24.dp),
                )
            }
            is SectionText.Ready -> {
                val sectionMarks = remember(searching, hits, t.section) {
                    if (searching) hits.orEmpty().filter { it.section == t.section } else emptyList()
                }
                Lyrics(
                    t.paragraphs, activeText, t.section,
                    marks = sectionMarks,
                    focus = focus?.takeIf { it.section == t.section },
                    searching = searching,
                    onSeekTo = { s -> c.playback.seekToGlobal(timeline.start(s)) },
                    onHit = { h -> c.playback.seekToGlobal(timeline.start(h.sentence)); closeSearch() },
                    onBackToCurrent = { closeSearch() },
                )
            }
        }
        // Search sits in the empty space above the resting line, out of the text's way.
        androidx.compose.animation.AnimatedVisibility(
            visible = !searching,
            enter = fadeIn() + scaleIn(initialScale = 0.6f),
            exit = fadeOut() + scaleOut(targetScale = 0.6f),
            modifier = Modifier.align(Alignment.TopEnd),
        ) {
            IconButton(onClick = { searching = true }) { Icon(Icons.Rounded.Search, "Search the book") }
        }
    }
    }
}

@Composable
private fun SearchBar(
    query: String,
    onQuery: (String) -> Unit,
    hits: List<TextHit>?,
    current: Int,
    onStep: (Int) -> Unit,
    onClose: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    Column(Modifier.fillMaxWidth().padding(bottom = 4.dp)) {
        Surface(shape = RoundedCornerShape(28.dp), color = scheme.surfaceContainerHigh, modifier = Modifier.fillMaxWidth()) {
            Row(Modifier.height(56.dp).padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.Search, null, tint = scheme.onSurfaceVariant)
                Spacer(Modifier.width(12.dp))
                Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                    if (query.isEmpty()) Text("Find a phrase", style = MaterialTheme.typography.bodyLarge, color = scheme.onSurfaceVariant)
                    BasicTextField(
                        value = query,
                        onValueChange = onQuery,
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodyLarge.copy(color = scheme.onSurface),
                        cursorBrush = SolidColor(scheme.primary),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { onStep(0) }),
                        modifier = Modifier.fillMaxWidth().focusRequester(focus),
                    )
                }
                // One X: clears the phrase first, then closes. Back closes at any time.
                IconButton(onClick = { if (query.isNotEmpty()) { onQuery(""); focus.requestFocus() } else onClose() }) {
                    Icon(Icons.Rounded.Close, if (query.isNotEmpty()) "Clear" else "Close search")
                }
            }
        }
        Row(Modifier.fillMaxWidth().height(40.dp).padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            val n = hits?.size ?: 0
            Text(
                when {
                    query.isBlank() -> "Search the whole book"
                    hits == null -> "Searching…"
                    n == 0 -> "No matches"
                    else -> "${current + 1} of $n${if (n >= ReadAlongRepository.MAX_HITS) "+" else ""} · tap the phrase to jump there"
                },
                style = MaterialTheme.typography.labelLarge,
                color = scheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (n > 1) {
                IconButton(onClick = { onStep(-1) }) { Icon(Icons.Rounded.KeyboardArrowUp, "Previous match") }
                IconButton(onClick = { onStep(1) }) { Icon(Icons.Rounded.KeyboardArrowDown, "Next match") }
            }
        }
    }
}

/** The playing position, advanced between the player's twice-a-second updates so the highlight is prompt. */
@Composable
private fun rememberSmoothPosition(np: NowPlaying): androidx.compose.runtime.State<Long> {
    val shown = remember { mutableLongStateOf(np.positionMs) }
    val running = np.isPlaying && !np.isBuffering && !np.isLoading
    LaunchedEffect(np.positionMs, running, np.speed) {
        val base = np.positionMs
        // Small backward corrections from the player are smoothed over; real seeks jump.
        if (base >= shown.longValue || shown.longValue - base > 1_500 || !running) shown.longValue = base
        if (!running) return@LaunchedEffect
        val t0 = System.nanoTime()
        while (true) {
            delay(50)
            val now = base + ((System.nanoTime() - t0) / 1_000_000 * np.speed).toLong()
            if (now > shown.longValue) shown.longValue = now
        }
    }
    return shown
}

@Composable
private fun Lyrics(
    paragraphs: List<ReadAlongParagraph>,
    activeText: Int,
    section: Int,
    marks: List<TextHit>,
    focus: TextHit?,
    searching: Boolean,
    onSeekTo: (Int) -> Unit,
    onHit: (TextHit) -> Unit,
    onBackToCurrent: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val density = LocalDensity.current
    val list = rememberLazyListState()
    var following by remember { mutableStateOf(true) }
    val paraOf = remember(paragraphs) {
        HashMap<Int, Int>().apply { paragraphs.forEachIndexed { i, p -> p.spans.forEach { putIfAbsent(it.sentence, i) } } }
    }
    val activePara = paraOf[activeText] ?: -1
    // Where the active sentence's first line sits inside its paragraph, reported after layout.
    var activeTop by remember { mutableIntStateOf(0) }

    // Fade from the previous sentence to the new one.
    val glow = remember { Animatable(1f) }
    var lit by remember { mutableIntStateOf(activeText) }
    var dimming by remember { mutableIntStateOf(-1) }
    LaunchedEffect(activeText) {
        if (activeText == lit) return@LaunchedEffect
        dimming = lit; lit = activeText
        glow.snapTo(0f)
        glow.animateTo(1f, tween(380))
        dimming = -1
    }

    LaunchedEffect(list) {
        list.interactionSource.interactions.collect { if (it is DragInteraction.Start) following = false }
    }
    LaunchedEffect(section) { if (focus == null) list.scrollToItem(0) }
    // Leaving search hands the view back to the narration.
    LaunchedEffect(searching) { if (!searching) following = true }
    val marksByPara = remember(marks) { marks.groupBy { it.paragraph } }
    // Where the focused match's line sits inside its paragraph, tagged with the match it belongs to.
    var focusTop by remember { mutableStateOf<Pair<TextHit, Int>?>(null) }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val viewport = with(density) { maxHeight.roundToPx() }
        val anchor = (viewport * 0.28f).toInt() // where the active line rests, like synced lyrics
        LaunchedEffect(activePara, activeTop, following, paragraphs) {
            if (!following || activePara < 0) return@LaunchedEffect
            val item = list.layoutInfo.visibleItemsInfo.firstOrNull { it.index == activePara }
            val lineGap = with(density) { 8.dp.roundToPx() }
            // Item offsets count from below the top padding, which is exactly where the line should rest.
            if (item != null) {
                val delta = (item.offset + activeTop - lineGap).toFloat()
                if (kotlin.math.abs(delta) > 2f) list.animateScrollBy(delta, tween(650, easing = FastOutSlowInEasing))
            } else {
                list.scrollToItem(activePara, (activeTop - lineGap).coerceAtLeast(0))
            }
        }
        // A search match rests where the narrated line would.
        val top = focusTop?.takeIf { it.first == focus }?.second
        LaunchedEffect(focus, top) {
            if (focus == null) return@LaunchedEffect
            following = false
            val item = list.layoutInfo.visibleItemsInfo.firstOrNull { it.index == focus.paragraph }
            val lineGap = with(density) { 8.dp.roundToPx() }
            if (item == null) list.scrollToItem(focus.paragraph) // its line is reported once it's laid out
            else if (top != null) {
                val delta = (item.offset + top - lineGap).toFloat()
                if (kotlin.math.abs(delta) > 2f) list.animateScrollBy(delta, tween(450, easing = FastOutSlowInEasing))
            }
        }

        val style = MaterialTheme.typography.headlineSmall.copy(fontSize = 22.sp, lineHeight = 32.sp, fontWeight = FontWeight.SemiBold)
        val headingStyle = style.copy(fontSize = 26.sp, lineHeight = 34.sp, fontWeight = FontWeight.Bold)
        val dim = scheme.onSurface.copy(alpha = 0.42f)
        val bright = scheme.onSurface
        val highlight = scheme.primary.copy(alpha = 0.16f)
        val found = Found(scheme.tertiary.copy(alpha = 0.22f), bright, scheme.tertiary, scheme.onTertiary)

        LazyColumn(
            state = list,
            contentPadding = PaddingValues(top = with(density) { anchor.toDp() }, bottom = maxHeight * 0.6f),
            verticalArrangement = Arrangement.spacedBy(18.dp),
            modifier = Modifier.fillMaxSize()
                // Lines fade in and out at the edges instead of being cut off.
                .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
                .drawWithContent {
                    drawContent()
                    drawRect(
                        Brush.verticalGradient(0f to Color.Transparent, 0.1f to Color.Black, 0.85f to Color.Black, 1f to Color.Transparent),
                        blendMode = BlendMode.DstIn,
                    )
                },
        ) {
            itemsIndexed(paragraphs, key = { i, _ -> "$section/$i" }) { i, p ->
                val sentences = p.spans
                val litHere = if (sentences.any { it.sentence == lit }) lit else -1
                val dimHere = if (sentences.any { it.sentence == dimming }) dimming else -1
                val here = marksByPara[i].orEmpty()
                Paragraph(
                    p, litHere, dimHere, { glow.value }, if (p.heading) headingStyle else style, dim, bright, highlight,
                    marks = here, focus = focus?.takeIf { it.paragraph == i }, found = found,
                    onTap = { off ->
                        if (searching) here.firstOrNull { off >= it.start && off < it.end }?.let(onHit)
                        else p.spans.firstOrNull { off >= it.start && off < it.end }?.let { following = true; onSeekTo(it.sentence) }
                    },
                    onActiveTop = { if (i == activePara) activeTop = it },
                    onFocusTop = { h, y -> focusTop = h to y },
                )
            }
        }

        AnimatedVisibility(
            visible = !following && !searching, // while searching, X and Back lead back instead
            enter = fadeIn() + scaleIn(initialScale = 0.8f) + slideInVertically { it / 2 },
            exit = fadeOut() + scaleOut(targetScale = 0.8f) + slideOutVertically { it / 2 },
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 12.dp),
        ) {
            FilledTonalButton(onClick = { following = true; onBackToCurrent() }) {
                Icon(Icons.Rounded.MyLocation, null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Back to current")
            }
        }
    }
}

@Composable
private fun Paragraph(
    p: ReadAlongParagraph,
    lit: Int,
    dimming: Int,
    glow: () -> Float,
    style: androidx.compose.ui.text.TextStyle,
    dim: Color,
    bright: Color,
    highlight: Color,
    marks: List<TextHit>,
    focus: TextHit?,
    found: Found,
    onTap: (Int) -> Unit,
    onActiveTop: (Int) -> Unit,
    onFocusTop: (TextHit, Int) -> Unit,
) {
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    val tap by rememberUpdatedState(onTap)
    val g = if (lit >= 0 || dimming >= 0) glow() else 1f
    val text = remember(p, lit, dimming, g, marks, focus, dim, bright, found) {
        buildAnnotatedString {
            append(p.text)
            addStyle(SpanStyle(color = dim), 0, p.text.length)
            for (s in p.spans) {
                val color = when (s.sentence) {
                    lit -> lerp(dim, bright, g)
                    dimming -> lerp(bright, dim, g)
                    else -> continue
                }
                addStyle(SpanStyle(color = color), s.start, s.end)
            }
            for (m in marks) addStyle(SpanStyle(color = if (m == focus) found.onFocus else found.onMark), m.start, m.end)
        }
    }
    val litSpans = remember(p, lit) { if (lit >= 0) p.spans.filter { it.sentence == lit } else emptyList() }
    val report by rememberUpdatedState(onActiveTop)
    LaunchedEffect(lit, layout) {
        val r = layout ?: return@LaunchedEffect
        litSpans.firstOrNull()?.let { report(r.getLineTop(r.getLineForOffset(it.start)).toInt()) }
    }
    val reportFocus by rememberUpdatedState(onFocusTop)
    LaunchedEffect(focus, layout) {
        val r = layout ?: return@LaunchedEffect
        val f = focus ?: return@LaunchedEffect
        reportFocus(f, r.getLineTop(r.getLineForOffset(f.start)).toInt())
    }
    androidx.compose.material3.Text(
        text,
        style = style,
        onTextLayout = { layout = it },
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp)
            .pointerInput(p) {
                detectTapGestures { o ->
                    val r = layout ?: return@detectTapGestures
                    tap(r.getOffsetForPosition(o))
                }
            }
            .drawBehind {
                val r = layout ?: return@drawBehind
                if (litSpans.isNotEmpty()) {
                    val color = highlight.copy(alpha = highlight.alpha * glow())
                    for (s in litSpans) pill(r, p.text, s.start, s.end, color, 6.dp.toPx(), 1.dp.toPx(), 10.dp.toPx())
                }
                for (m in marks) pill(r, p.text, m.start, m.end, if (m == focus) found.focus else found.mark, 3.dp.toPx(), 0f, 8.dp.toPx())
            },
    )
}

/** Search-match colours: every match, and the one being looked at. */
private class Found(val mark: Color, val onMark: Color, val focus: Color, val onFocus: Color)

/** Rounded highlight behind text [start, end), one piece per line, ignoring trailing spaces. */
private fun DrawScope.pill(r: TextLayoutResult, text: String, start: Int, end0: Int, color: Color, padX: Float, padY: Float, radius: Float) {
    var end = end0
    while (end > start && text[end - 1].isWhitespace()) end--
    if (end <= start) return
    val first = r.getLineForOffset(start)
    val last = r.getLineForOffset(end - 1)
    for (line in first..last) {
        val left = if (line == first) r.getHorizontalPosition(start, true) else r.getLineLeft(line)
        val right = if (line == last) r.getHorizontalPosition(end, true).let { if (it <= left) r.getLineRight(line) else it } else r.getLineRight(line)
        val top = r.getLineTop(line) - padY
        val bottom = r.getLineBottom(line) + padY
        drawRoundRect(color, Offset(left - padX, top), Size(right - left + 2 * padX, bottom - top), CornerRadius(radius))
    }
}
