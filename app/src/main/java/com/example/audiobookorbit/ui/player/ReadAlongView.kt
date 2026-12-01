package com.example.audiobookorbit.ui.player

import androidx.compose.animation.AnimatedVisibility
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
import com.example.audiobookorbit.data.ReadAlongBook
import com.example.audiobookorbit.data.ReadAlongParagraph
import com.example.audiobookorbit.media.NowPlaying
import com.example.audiobookorbit.ui.common.appContainer
import kotlinx.coroutines.delay

private sealed interface SectionText {
    data object Loading : SectionText
    data object Failed : SectionText
    data class Ready(val paragraphs: List<ReadAlongParagraph>) : SectionText
}

/**
 * The book's text, shown like song lyrics: the sentence being read is lit up and kept in view as
 * narration moves on. Scrolling by hand stops the following until "Back to current" is tapped, and
 * tapping a sentence jumps the narration there.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ReadAlongView(book: ReadAlongBook, np: NowPlaying, modifier: Modifier = Modifier) {
    val c = appContainer()
    val timeline = book.timeline
    val pos = rememberSmoothPosition(np)
    // A touch early, so the highlight lands as the sentence starts rather than just after.
    val active = timeline.sentenceAt(pos + 120)
    val activeText = timeline.textSentence(active)
    val section = if (active >= 0) timeline.section(active) else timeline.section(0)

    var retry by remember { mutableIntStateOf(0) }
    val text by produceState<SectionText>(SectionText.Loading, book, section, retry) {
        value = SectionText.Loading
        value = c.readAlong.paragraphs(book, section)?.let { SectionText.Ready(it) } ?: SectionText.Failed
    }

    Box(modifier) {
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
            is SectionText.Ready -> Lyrics(t.paragraphs, activeText, section, onSeekTo = { s ->
                c.playback.seekToGlobal(timeline.start(s))
            })
        }
    }
}

/** The playing position, advanced between the player's twice-a-second updates so the highlight is prompt. */
@Composable
private fun rememberSmoothPosition(np: NowPlaying): Long {
    var shown by remember { mutableLongStateOf(np.positionMs) }
    val running = np.isPlaying && !np.isBuffering && !np.isLoading
    LaunchedEffect(np.positionMs, running, np.speed) {
        val base = np.positionMs
        // Small backward corrections from the player are smoothed over; real seeks jump.
        if (base >= shown || shown - base > 1_500 || !running) shown = base
        if (!running) return@LaunchedEffect
        val t0 = System.nanoTime()
        while (true) {
            delay(50)
            val now = base + ((System.nanoTime() - t0) / 1_000_000 * np.speed).toLong()
            if (now > shown) shown = now
        }
    }
    return shown
}

@Composable
private fun Lyrics(paragraphs: List<ReadAlongParagraph>, activeText: Int, section: Int, onSeekTo: (Int) -> Unit) {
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
    LaunchedEffect(section) { list.scrollToItem(0) }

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

        val style = MaterialTheme.typography.headlineSmall.copy(fontSize = 22.sp, lineHeight = 32.sp, fontWeight = FontWeight.SemiBold)
        val headingStyle = style.copy(fontSize = 26.sp, lineHeight = 34.sp, fontWeight = FontWeight.Bold)
        val dim = scheme.onSurface.copy(alpha = 0.42f)
        val bright = scheme.onSurface
        val highlight = scheme.primary.copy(alpha = 0.16f)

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
                Paragraph(
                    p, litHere, dimHere, { glow.value }, if (p.heading) headingStyle else style, dim, bright, highlight,
                    onTap = { s -> following = true; onSeekTo(s) },
                    onActiveTop = { if (i == activePara) activeTop = it },
                )
            }
        }

        AnimatedVisibility(
            visible = !following,
            enter = fadeIn() + scaleIn(initialScale = 0.8f) + slideInVertically { it / 2 },
            exit = fadeOut() + scaleOut(targetScale = 0.8f) + slideOutVertically { it / 2 },
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 12.dp),
        ) {
            FilledTonalButton(onClick = { following = true }) {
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
    onTap: (Int) -> Unit,
    onActiveTop: (Int) -> Unit,
) {
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    val tap by rememberUpdatedState(onTap)
    val g = if (lit >= 0 || dimming >= 0) glow() else 1f
    val text = buildAnnotatedString {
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
    }
    val litSpans = if (lit >= 0) p.spans.filter { it.sentence == lit } else emptyList()
    val report by rememberUpdatedState(onActiveTop)
    LaunchedEffect(lit, layout) {
        val r = layout ?: return@LaunchedEffect
        litSpans.firstOrNull()?.let { report(r.getLineTop(r.getLineForOffset(it.start)).toInt()) }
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
                    val off = r.getOffsetForPosition(o)
                    p.spans.firstOrNull { off >= it.start && off < it.end }?.let { tap(it.sentence) }
                }
            }
            .drawBehind {
                val r = layout ?: return@drawBehind
                if (litSpans.isEmpty()) return@drawBehind
                val padX = 6.dp.toPx()
                val padY = 1.dp.toPx()
                val radius = CornerRadius(10.dp.toPx())
                val color = highlight.copy(alpha = highlight.alpha * glow())
                for (s in litSpans) {
                    var end = s.end
                    while (end > s.start && p.text[end - 1].isWhitespace()) end--
                    if (end <= s.start) continue
                    val first = r.getLineForOffset(s.start)
                    val last = r.getLineForOffset(end - 1)
                    for (line in first..last) {
                        val left = if (line == first) r.getHorizontalPosition(s.start, true) else r.getLineLeft(line)
                        val right = if (line == last) r.getHorizontalPosition(end, true).let { if (it <= left) r.getLineRight(line) else it } else r.getLineRight(line)
                        val top = r.getLineTop(line) - padY
                        val bottom = r.getLineBottom(line) + padY
                        drawRoundRect(color, Offset(left - padX, top), Size(right - left + 2 * padX, bottom - top), radius)
                    }
                }
            },
    )
}
