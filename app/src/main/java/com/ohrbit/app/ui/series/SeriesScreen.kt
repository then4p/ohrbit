package com.ohrbit.app.ui.series

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.WifiOff
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.ohrbit.app.AppContainer
import com.ohrbit.app.data.BookCard
import com.ohrbit.app.data.seriesPosition
import com.ohrbit.app.ui.common.BookCover
import com.ohrbit.app.ui.common.appContainer
import com.ohrbit.app.ui.common.bookClick
import com.ohrbit.app.ui.home.progressOf
import com.ohrbit.app.ui.main.Navigator
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class SeriesState(val books: List<BookCard> = emptyList(), val loading: Boolean = true, val offline: Boolean = false)

class SeriesViewModel(private val c: AppContainer, private val name: String) : ViewModel() {
    private val _state = MutableStateFlow(SeriesState())
    val state = _state.asStateFlow()

    init {
        viewModelScope.launch {
            // Show what's already known straight away, then the server's full list.
            val known = c.library.snapshot.value.books.values.filter { it.seriesName.equals(name, ignoreCase = true) }
            if (known.isNotEmpty()) _state.value = SeriesState(known.sortedBy { seriesPosition(it) ?: Double.MAX_VALUE }, loading = true)
            val (books, offline) = runCatching { c.library.series(name) }.getOrElse { known to true }
            _state.value = SeriesState(books, loading = false, offline = offline)
        }
    }
}

/** Every book in a series, in reading order, with where you are in each. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun SeriesScreen(name: String, navigator: Navigator) {
    val c = appContainer()
    val vm: SeriesViewModel = viewModel(key = "series-$name") { SeriesViewModel(c, name) }
    val state by vm.state.collectAsStateWithLifecycle()
    val positions by c.progress.positions.collectAsStateWithLifecycle()
    val nowPlaying by c.playback.state.collectAsStateWithLifecycle()
    val scheme = MaterialTheme.colorScheme
    val authors = state.books.flatMap { it.authors }.distinct().joinToString(", ")

    // The series sits to the right of the player, so swiping right goes back to it.
    com.ohrbit.app.ui.player.SwipeToPlayer(playerOnLeft = true, enabled = nowPlaying != null && !navigator.playerBeside, onOpen = { navigator.swipeBackToPlayer(true) }) {
    Column(Modifier.fillMaxSize()) {
        TopAppBar(
            title = {},
            navigationIcon = { IconButton(onClick = navigator.back) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") } },
            actions = { com.ohrbit.app.ui.home.AccountButton(navigator.openSettings) },
            colors = TopAppBarDefaults.topAppBarColors(containerColor = scheme.surface),
        )
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
            item(key = "header") {
                Column(Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, bottom = 20.dp)) {
                    Text("SERIES", style = MaterialTheme.typography.labelLarge, color = scheme.primary, letterSpacing = MaterialTheme.typography.labelLarge.letterSpacing * 4)
                    Spacer(Modifier.height(6.dp))
                    Text(name, style = MaterialTheme.typography.headlineMedium)
                    val facts = listOfNotNull(
                        authors.ifBlank { null },
                        state.books.size.takeIf { it > 0 }?.let { if (it == 1) "1 book" else "$it books" },
                    )
                    if (facts.isNotEmpty()) {
                        Spacer(Modifier.height(4.dp))
                        Text(facts.joinToString(" · "), style = MaterialTheme.typography.bodyLarge, color = scheme.onSurfaceVariant)
                    }
                    if (state.offline) {
                        Row(Modifier.padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Rounded.WifiOff, null, tint = scheme.onSurfaceVariant, modifier = Modifier.size(16.dp))
                            Text(
                                "Offline: showing the books saved on this phone",
                                style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant, modifier = Modifier.padding(start = 6.dp),
                            )
                        }
                    }
                }
            }
            if (state.loading && state.books.isEmpty()) item(key = "loading") {
                LinearWavyProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp))
            }
            itemsIndexed(state.books, key = { _, it -> it.id }) { i, card ->
                val playing = nowPlaying?.bookId == card.id
                SeriesRow(
                    card, number = seriesPosition(card)?.let(::formatNumber) ?: "${i + 1}",
                    progress = progressOf(card, positions[card.id]), current = playing, playing = playing && nowPlaying?.isPlaying == true,
                    modifier = Modifier.animateItem(),
                ) { navigator.openBook(card.id) }
            }
        }
    }
    }
}

private fun formatNumber(n: Double) = if (n % 1.0 == 0.0) n.toLong().toString() else n.toString()

@Composable
private fun SeriesRow(card: BookCard, number: String, progress: Float?, current: Boolean, playing: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Row(
        modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp).clip(RoundedCornerShape(20.dp))
            .then(if (current) Modifier.background(scheme.secondaryContainer) else Modifier)
            .bookClick(card, onClick).padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(36.dp), contentAlignment = Alignment.Center) {
            if (playing) Icon(Icons.Rounded.GraphicEq, "Playing", tint = scheme.primary, modifier = Modifier.size(22.dp))
            else Text(
                number, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Medium,
                color = if (current) scheme.onSecondaryContainer else scheme.primary, maxLines = 1,
            )
        }
        Spacer(Modifier.width(10.dp))
        BookCover(card.id, card.displayTitle, card.hasCover, card.coverVersion, Modifier.size(72.dp), RoundedCornerShape(12.dp), finished = card.isFinished)
        Column(Modifier.padding(start = 14.dp).weight(1f)) {
            Text(card.displayTitle, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            card.subtitle?.takeIf { it.isNotBlank() }?.let {
                Text(it, style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Row(Modifier.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                when {
                    card.isFinished -> {
                        Icon(Icons.Rounded.Check, null, tint = scheme.onSurfaceVariant, modifier = Modifier.size(14.dp))
                        Text("Finished", style = MaterialTheme.typography.labelMedium, color = scheme.onSurfaceVariant, modifier = Modifier.padding(start = 4.dp))
                    }
                    progress != null && progress > 0f -> {
                        Box(Modifier.weight(1f).height(4.dp).clip(CircleShape).background(scheme.surfaceContainerHighest)) {
                            Box(Modifier.fillMaxWidth(progress.coerceIn(0f, 1f)).fillMaxHeight().clip(CircleShape).background(scheme.primary))
                        }
                        Text("${(progress * 100).toInt().coerceAtLeast(1)}%", style = MaterialTheme.typography.labelMedium, color = scheme.onSurfaceVariant, modifier = Modifier.padding(start = 10.dp))
                    }
                    else -> Text("Not started", style = MaterialTheme.typography.labelMedium, color = scheme.onSurfaceVariant)
                }
            }
        }
    }
}
