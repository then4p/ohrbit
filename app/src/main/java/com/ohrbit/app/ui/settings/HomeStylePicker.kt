package com.ohrbit.app.ui.settings

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ohrbit.app.data.HomeStyle

/** Sample "covers" for the previews, so each sketch reads like a real home screen. */
private val Covers = listOf(
    Color(0xFF1D5C63) to Color(0xFFF2A65A),
    Color(0xFF7A2828) to Color(0xFFF4D6A0),
    Color(0xFF5B6F7A) to Color(0xFFE8EEF0),
    Color(0xFF2C2150) to Color(0xFF7BE0B8),
    Color(0xFF4E5D3C) to Color(0xFFD8C9A2),
    Color(0xFFC4953A) to Color(0xFF2D4A3E),
)

/**
 * A row of small home-screen sketches, one per [HomeStyle]. They're drawn with the app's own
 * colours, so what you see here is roughly what you'll get.
 */
@Composable
fun HomeStylePicker(selected: HomeStyle, onPick: (HomeStyle) -> Unit) {
    val styles = HomeStyle.entries
    val state = rememberLazyListState()
    LaunchedEffect(Unit) { state.scrollToItem((styles.indexOf(selected) - 1).coerceAtLeast(0)) }
    LazyRow(
        state = state,
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        items(styles) { style ->
            val isSelected = style == selected
            val ring by animateDpAsState(if (isSelected) 3.dp else 1.dp, label = "ring")
            Column(
                Modifier.width(112.dp).clip(RoundedCornerShape(16.dp))
                    .selectable(isSelected, role = Role.RadioButton) { onPick(style) }
                    .padding(4.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(
                    Modifier.fillMaxWidth().aspectRatio(0.52f)
                        .border(ring, if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(16.dp))
                        .padding(if (isSelected) 5.dp else 3.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(MaterialTheme.colorScheme.surface),
                ) { HomeStylePreview(style) }
                Text(
                    style.label, style = MaterialTheme.typography.labelLarge,
                    color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
        }
    }
}

// ─── Sketch pieces ─────────────────────────────────────────────────────────────────────────────

@Composable
private fun Cover(i: Int, size: Dp, shape: Shape = RoundedCornerShape(3.dp), modifier: Modifier = Modifier) {
    val (bg, dot) = Covers[i % Covers.size]
    Box(modifier.size(size).clip(shape).background(Brush.linearGradient(listOf(bg, bg.copy(alpha = 0.7f).compositeOverBlack())))) {
        Box(Modifier.align(Alignment.TopEnd).padding(size * 0.14f).size(size * 0.3f).clip(CircleShape).background(dot))
    }
}

private fun Color.compositeOverBlack() = Color(red * alpha, green * alpha, blue * alpha)

/** A grey text line. */
@Composable
private fun Line(width: Dp, height: Dp = 3.dp, color: Color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f), modifier: Modifier = Modifier) {
    Box(modifier.size(width, height).clip(CircleShape).background(color))
}

@Composable
private fun Bar(fraction: Float, color: Color, track: Color, modifier: Modifier = Modifier, height: Dp = 2.dp) {
    Box(modifier.height(height).clip(CircleShape).background(track)) {
        Box(Modifier.fillMaxWidth(fraction).fillMaxHeight().background(color))
    }
}

@Composable
private fun CoverRow(start: Int, size: Dp, gap: Dp, shapes: (Int) -> Shape = { RoundedCornerShape(3.dp) }, captions: Boolean = true) {
    Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
        repeat(4) { k ->
            Column {
                Cover(start + k, size, shapes(k))
                if (captions) Line(size * 0.8f, 2.dp, modifier = Modifier.padding(top = 2.dp))
            }
        }
    }
}

@Composable
private fun Avatar(modifier: Modifier = Modifier) {
    Box(modifier.size(7.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primaryContainer))
}

@Composable
private fun BoxScope.HomeStylePreview(style: HomeStyle) {
    val s = MaterialTheme.colorScheme
    when (style) {
        HomeStyle.Editorial -> Column(Modifier.padding(7.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) { Line(16.dp, 2.dp); Spacer(Modifier.weight(1f)); Avatar() }
            Text("Good evening.", fontSize = 9.sp, lineHeight = 10.sp, color = s.onSurface, modifier = Modifier.padding(top = 5.dp))
            Line(56.dp, 2.dp, modifier = Modifier.padding(top = 3.dp))
            Row(Modifier.padding(top = 8.dp)) {
                Cover(0, 38.dp)
                Column(Modifier.padding(start = 5.dp).height(38.dp)) {
                    Line(18.dp, 2.dp, s.primary)
                    Line(30.dp, 3.dp, s.onSurface.copy(alpha = 0.7f), Modifier.padding(top = 3.dp))
                    Spacer(Modifier.weight(1f))
                    Bar(0.6f, s.primary, s.outlineVariant, Modifier.width(36.dp), 1.dp)
                    Box(Modifier.padding(top = 3.dp).size(20.dp, 7.dp).clip(CircleShape).background(s.primary))
                }
            }
            repeat(2) { r ->
                Box(Modifier.padding(top = 9.dp).fillMaxWidth().height(0.5.dp).background(s.outlineVariant))
                Line(24.dp, 3.dp, s.onSurface.copy(alpha = 0.6f), Modifier.padding(top = 5.dp, bottom = 4.dp))
                CoverRow(1 + r * 2, 20.dp, 4.dp)
            }
        }

        HomeStyle.Immersive -> Column(Modifier.fillMaxSize()) {
            Column(
                Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(Covers[0].first, s.surface))).padding(7.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) { Line(14.dp, 2.dp, Color.White.copy(alpha = 0.6f)); Spacer(Modifier.weight(1f)); Avatar() }
                Cover(0, 58.dp, RoundedCornerShape(7.dp), Modifier.padding(top = 6.dp))
                Line(40.dp, 3.dp, s.onSurface.copy(alpha = 0.8f), Modifier.padding(top = 6.dp))
                Line(26.dp, 2.dp, modifier = Modifier.padding(top = 3.dp))
                Bar(0.6f, Covers[0].second, s.onSurface.copy(alpha = 0.2f), Modifier.padding(top = 6.dp).width(70.dp))
                Box(Modifier.padding(top = 6.dp).size(34.dp, 11.dp).clip(CircleShape).background(Covers[0].second))
            }
            Column(Modifier.padding(horizontal = 7.dp)) {
                Line(22.dp, 3.dp, s.onSurface.copy(alpha = 0.6f), Modifier.padding(top = 4.dp, bottom = 4.dp))
                CoverRow(2, 21.dp, 4.dp)
            }
        }

        HomeStyle.Carousel -> Column(Modifier.padding(vertical = 7.dp)) {
            Row(Modifier.padding(horizontal = 7.dp), verticalAlignment = Alignment.CenterVertically) { Line(22.dp, 4.dp, s.onSurface.copy(alpha = 0.8f)); Spacer(Modifier.weight(1f)); Avatar() }
            Line(30.dp, 3.dp, s.onSurface.copy(alpha = 0.6f), Modifier.padding(start = 7.dp, top = 7.dp, bottom = 4.dp))
            Row(Modifier.padding(start = 5.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                repeat(2) { k ->
                    Column(Modifier.clip(RoundedCornerShape(8.dp)).background(s.surfaceContainerHigh).padding(3.dp)) {
                        Box {
                            Cover(k, 70.dp, RoundedCornerShape(6.dp))
                            Box(Modifier.align(Alignment.BottomEnd).padding(3.dp).size(14.dp).clip(CircleShape).background(Covers[k].second))
                        }
                        Line(40.dp, 3.dp, s.onSurface.copy(alpha = 0.7f), Modifier.padding(top = 4.dp))
                        Bar(0.5f, Covers[k].second, s.onSurface.copy(alpha = 0.16f), Modifier.padding(top = 4.dp, bottom = 2.dp).width(60.dp))
                    }
                }
            }
            Row(Modifier.fillMaxWidth().padding(top = 5.dp), horizontalArrangement = Arrangement.Center) {
                Box(Modifier.size(7.dp, 2.dp).clip(CircleShape).background(s.onSurface))
                repeat(3) { Box(Modifier.padding(start = 2.dp).size(2.dp).clip(CircleShape).background(s.outlineVariant)) }
            }
            Line(24.dp, 3.dp, s.onSurface.copy(alpha = 0.6f), Modifier.padding(start = 7.dp, top = 8.dp, bottom = 4.dp))
            Box(Modifier.padding(start = 7.dp)) { CoverRow(2, 21.dp, 4.dp) }
        }

        HomeStyle.Calm -> Column(Modifier.padding(7.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) { Line(18.dp, 3.dp, s.onSurface.copy(alpha = 0.7f)); Spacer(Modifier.weight(1f)); Avatar() }
            Row(Modifier.padding(top = 8.dp)) {
                Cover(0, 42.dp, RoundedCornerShape(5.dp))
                Column(Modifier.padding(start = 5.dp).height(42.dp)) {
                    Line(30.dp, 3.dp, s.onSurface.copy(alpha = 0.7f))
                    Line(20.dp, 2.dp, modifier = Modifier.padding(top = 3.dp))
                    Spacer(Modifier.weight(1f))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(11.dp).clip(CircleShape).background(s.primary))
                        Bar(0.6f, s.primary, s.surfaceContainerHighest, Modifier.padding(start = 3.dp).width(26.dp), 1.5.dp)
                    }
                }
            }
            Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                repeat(3) { Cover(it + 1, 8.dp, RoundedCornerShape(2.dp), Modifier.offset(x = (-2 * it).dp)) }
                Line(30.dp, 2.dp, modifier = Modifier.padding(start = 2.dp))
            }
            Row(Modifier.padding(top = 9.dp, bottom = 5.dp), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                Box(Modifier.size(20.dp, 7.dp).clip(RoundedCornerShape(2.dp)).background(s.secondaryContainer))
                Box(Modifier.size(26.dp, 7.dp).border(0.5.dp, s.outline, RoundedCornerShape(2.dp)))
            }
            repeat(2) { r ->
                Row(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    repeat(3) { k -> Cover(3 + r * 3 + k, 26.dp, RoundedCornerShape(3.dp)) }
                }
            }
        }

        HomeStyle.Tonal -> Column(Modifier.padding(5.dp)) {
            Row(Modifier.padding(horizontal = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Ohrbit", fontSize = 9.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.ExtraBold, color = s.onSurface)
                Spacer(Modifier.weight(1f)); Avatar()
            }
            Column(Modifier.padding(top = 5.dp).fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(s.primaryContainer).padding(6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Cover(0, 32.dp, RoundedCornerShape(10.dp))
                    Column(Modifier.padding(start = 5.dp)) {
                        Line(16.dp, 4.dp, s.onPrimaryContainer.copy(alpha = 0.25f))
                        Line(32.dp, 4.dp, s.onPrimaryContainer.copy(alpha = 0.85f), Modifier.padding(top = 3.dp))
                    }
                }
                Row(Modifier.padding(top = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                    Bar(0.6f, s.primary, s.onPrimaryContainer.copy(alpha = 0.2f), Modifier.weight(1f))
                    Box(Modifier.padding(start = 5.dp).size(18.dp).clip(RoundedCornerShape(6.dp)).background(s.primary))
                }
            }
            repeat(2) { r ->
                Column(Modifier.padding(top = 4.dp).fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(s.surfaceContainer).padding(5.dp)) {
                    Line(24.dp, 3.dp, s.onSurface.copy(alpha = 0.7f), Modifier.padding(bottom = 4.dp))
                    CoverRow(1 + r * 2, 19.dp, 3.dp, shapes = { listOf<Shape>(CircleShape, RoundedCornerShape(30), RoundedCornerShape(50, 50, 50, 14), RoundedCornerShape(30))[it] }, captions = false)
                }
            }
        }

        HomeStyle.Classic -> Column(Modifier.padding(7.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(6.dp).clip(CircleShape).background(s.primary))
                Line(18.dp, 3.dp, s.onSurface.copy(alpha = 0.7f), Modifier.padding(start = 3.dp))
                Spacer(Modifier.weight(1f)); Avatar()
            }
            Line(30.dp, 3.dp, s.onSurface.copy(alpha = 0.6f), Modifier.padding(top = 8.dp, bottom = 4.dp))
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp)).background(s.surfaceContainerHigh).padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                Cover(0, 24.dp, RoundedCornerShape(4.dp))
                Column(Modifier.padding(start = 4.dp).weight(1f)) {
                    Line(26.dp, 3.dp, s.onSurface.copy(alpha = 0.7f))
                    Bar(0.6f, s.primary, s.surfaceContainerHighest, Modifier.padding(top = 4.dp).fillMaxWidth())
                }
                Box(Modifier.padding(start = 4.dp).size(13.dp).clip(CircleShape).background(s.primary))
            }
            repeat(2) { r ->
                Line(22.dp, 3.dp, s.onSurface.copy(alpha = 0.6f), Modifier.padding(top = 8.dp, bottom = 4.dp))
                CoverRow(1 + r * 2, 25.dp, 4.dp)
            }
        }
    }
}
