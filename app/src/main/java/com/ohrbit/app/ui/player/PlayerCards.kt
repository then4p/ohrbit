package com.ohrbit.app.ui.player

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.text.HtmlCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ohrbit.app.data.BookCard
import com.ohrbit.app.data.formatSeriesNumber
import com.ohrbit.app.data.seriesPosition
import com.ohrbit.app.media.NowPlaying
import com.ohrbit.app.ui.common.BookCover
import com.ohrbit.app.ui.common.appContainer
import com.ohrbit.app.ui.common.formatClock
import com.ohrbit.app.ui.home.progressOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The player's link to its series (the Links setting): the series' name and the book's number in it. */
@Composable
internal fun SeriesButton(name: String, number: String?, onClick: () -> Unit) {
    FilledTonalButton(onClick = onClick, contentPadding = PaddingValues(start = 14.dp, end = 8.dp), modifier = Modifier.height(36.dp)) {
        Text(
            if (number != null) "$name · Book $number" else name,
            style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, Modifier.size(18.dp))
    }
}

/**
 * Below the scrolling player (the Scroll setting): the book, its series and the chapters around
 * where you are, each leading on to the full page or list.
 */
@Composable
internal fun PlayerCards(np: NowPlaying, card: BookCard?, links: PlayerLinks, onChapters: () -> Unit) {
    val c = appContainer()
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        // The description is saved with the book's details; the server is asked only if it isn't.
        val description by produceState<String?>(null, np.bookId) {
            value = withContext(Dispatchers.IO) {
                c.library.detail(np.bookId, preferCache = true)?.description?.takeIf { it.isNotBlank() }
                    ?.let { HtmlCompat.fromHtml(it, HtmlCompat.FROM_HTML_MODE_COMPACT).toString().trim() }
            }
        }
        Card("About this book", "Open the book's page", onLink = { links.openBook(np.bookId) }) {
            val people = listOfNotNull(np.author.takeIf { it.isNotBlank() }, np.narrator.takeIf { it.isNotBlank() }?.let { "read by $it" })
            if (people.isNotEmpty()) Text(people.joinToString(", "), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            description?.let {
                Spacer(Modifier.height(8.dp))
                Text(it, style = MaterialTheme.typography.bodyMedium, maxLines = 5, overflow = TextOverflow.Ellipsis)
            }
        }

        links.seriesName?.let { name ->
            val books by produceState(
                remember(name) { c.library.snapshot.value.books.values.filter { it.seriesName.equals(name, ignoreCase = true) }.sortedBy { seriesPosition(it) ?: Double.MAX_VALUE } },
                name,
            ) { runCatching { c.library.series(name).first }.getOrNull()?.takeIf { it.isNotEmpty() }?.let { value = it } }
            val positions by c.progress.positions.collectAsStateWithLifecycle()
            Card(name, "See the series", onLink = { links.openSeries(name) }) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    items(books, key = { it.id }) { b ->
                        Column(Modifier.width(112.dp).clip(RoundedCornerShape(16.dp)).clickable { links.openBook(b.id) }) {
                            BookCover(
                                b.id, b.displayTitle, b.hasCover, b.coverVersion, Modifier.size(112.dp), RoundedCornerShape(16.dp),
                                progress = progressOf(b, positions[b.id]), finished = b.isFinished,
                            )
                            val n = seriesPosition(b)?.let(::formatSeriesNumber)
                            Text(
                                listOfNotNull(n, b.displayTitle).joinToString(" · "),
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = if (b.id == np.bookId) FontWeight.SemiBold else FontWeight.Normal,
                                maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp, bottom = 4.dp),
                            )
                        }
                    }
                }
            }
        }

        if (np.chapters.size > 1) {
            // The chapter you're in, one before it and a few after.
            val from = (np.chapterIndex - 1).coerceAtLeast(0)
            val shown = np.chapters.withIndex().toList().subList(from, (from + 5).coerceAtMost(np.chapters.size))
            Card("Chapters", "All ${np.chapters.size} chapters", onLink = onChapters) {
                shown.forEach { (i, ch) ->
                    val current = i == np.chapterIndex
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable { c.playback.seekToGlobal(ch.startMs) }.padding(vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (current) Icon(Icons.Rounded.GraphicEq, "Playing", Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
                        else Text("${i + 1}", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.width(20.dp))
                        Text(
                            ch.title, style = MaterialTheme.typography.bodyLarge, fontWeight = if (current) FontWeight.SemiBold else FontWeight.Normal,
                            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(start = 14.dp),
                        )
                        Text(formatClock(ch.endMs - ch.startMs), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
        Spacer(Modifier.windowInsetsBottomHeight(WindowInsets.navigationBars))
    }
}

@Composable
private fun Card(title: String, link: String, onLink: () -> Unit, content: @Composable () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.7f), shape = RoundedCornerShape(24.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(start = 20.dp, end = 20.dp, top = 18.dp, bottom = 6.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(10.dp))
            content()
            TextButton(onClick = onLink, contentPadding = PaddingValues(horizontal = 0.dp)) {
                Text(link)
                Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, Modifier.size(18.dp))
            }
        }
    }
}
