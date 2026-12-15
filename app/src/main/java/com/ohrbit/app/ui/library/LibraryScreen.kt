@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package com.ohrbit.app.ui.library

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Sort
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.OfflinePin
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SearchOff
import androidx.compose.material.icons.rounded.ViewAgenda
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.ohrbit.app.ui.common.bookClick
import com.ohrbit.app.AppContainer
import com.ohrbit.app.data.BookCard
import com.ohrbit.app.data.LibraryLayout
import com.ohrbit.app.data.LibrarySort
import com.ohrbit.app.data.LocalPosition
import com.ohrbit.app.data.ProgressFilter
import com.ohrbit.app.media.BookDownload
import com.ohrbit.app.ui.common.BookCover
import com.ohrbit.app.ui.common.appContainer
import com.ohrbit.app.ui.home.AccountButton
import com.ohrbit.app.ui.home.EmptyState
import com.ohrbit.app.ui.home.progressOf
import com.ohrbit.app.ui.main.Navigator
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

data class LibraryState(
    val books: List<BookCard> = emptyList(),
    val total: Int = 0,
    val loading: Boolean = true,
    val endReached: Boolean = false,
    val offline: Boolean = false,
    val query: String = "",
    val filter: ProgressFilter = ProgressFilter.All,
    val sort: LibrarySort = LibrarySort.RecentlyAdded,
)

class LibraryViewModel(private val c: AppContainer) : ViewModel() {
    private val _state = MutableStateFlow(LibraryState(sort = c.settings.current.librarySort))
    val state = _state.asStateFlow()
    private var job: Job? = null
    private var page = 0

    init {
        reload()
        viewModelScope.launch {
            c.library.changes.collect { change ->
                _state.update { s -> s.copy(books = s.books.map(change::apply)) }
            }
        }
    }

    fun setQuery(q: String) {
        _state.update { it.copy(query = q) }
        reload(debounce = true)
    }

    fun setFilter(f: ProgressFilter) { _state.update { it.copy(filter = f) }; reload() }

    fun setSort(s: LibrarySort) {
        c.settings.update { it.copy(librarySort = s) }
        _state.update { it.copy(sort = s) }
        reload()
    }

    fun reload(debounce: Boolean = false) {
        job?.cancel()
        page = 0
        _state.update { it.copy(loading = true, endReached = false) }
        job = viewModelScope.launch {
            if (debounce) delay(300)
            val s = _state.value
            val (result, offline) = c.library.page(s.sort, s.query, s.filter, 0)
            _state.update { it.copy(books = result.items, total = result.total, loading = false, offline = offline, endReached = result.items.size >= result.total) }
        }
    }

    fun loadMore() {
        val s = _state.value
        if (s.loading || s.endReached) return
        _state.update { it.copy(loading = true) }
        job = viewModelScope.launch {
            val next = page + 1
            val (result, offline) = c.library.page(s.sort, s.query, s.filter, next)
            page = next
            _state.update {
                val books = (it.books + result.items).distinctBy(BookCard::id)
                it.copy(books = books, loading = false, offline = offline, endReached = result.items.isEmpty() || books.size >= result.total)
            }
        }
    }
}

/** What every library layout needs. */
private class LibraryUi(
    val state: LibraryState,
    /** Read by each tile, not by the screen: saving a position then redraws that book's tile only. */
    val positions: State<Map<Int, LocalPosition>>,
    val downloads: Map<Int, BookDownload>,
    val open: (Int) -> Unit,
) {
    fun progress(card: BookCard): Float? = progressOf(card, positions.value[card.id])
    fun downloaded(card: BookCard) = downloads[card.id]?.state == BookDownload.State.Completed
}

@Composable
fun LibraryScreen(navigator: Navigator) {
    val c = appContainer()
    val vm: LibraryViewModel = viewModel { LibraryViewModel(c) }
    val state by vm.state.collectAsStateWithLifecycle()
    val positions = c.progress.positions.collectAsStateWithLifecycle()
    val downloads by c.downloads.books.collectAsStateWithLifecycle()
    val settings by c.settings.settings.collectAsStateWithLifecycle()
    val ui = LibraryUi(state, positions, downloads, navigator.openBook)
    val setColumns: (Int) -> Unit = { cols -> c.settings.update { it.copy(libraryColumns = cols) } }

    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.statusBars)) {
        LibraryHeader(
            state = state, onQuery = vm::setQuery, onSort = vm::setSort, openSettings = navigator.openSettings,
        )
        FilterPills(state.filter, vm::setFilter)
        if (state.loading && state.books.isEmpty()) {
            LinearWavyProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), amplitude = com.ohrbit.app.ui.common.indeterminateAmplitude())
        }
        Box(Modifier.weight(1f)) {
            when {
                settings.libraryLayout == LibraryLayout.List -> ListView(ui, settings.libraryShelves, vm::loadMore)
                settings.libraryShelves -> ShelvesView(ui, settings.libraryColumns, vm::loadMore, setColumns)
                else -> WallView(ui, settings.libraryColumns, vm::loadMore, setColumns)
            }
        }
    }
}

// ─── Shared header and filters ─────────────────────────────────────────────────────────────────

/** "Library 128" with search, shelves and sort as icons; search expands in place. */
@Composable
private fun LibraryHeader(state: LibraryState, onQuery: (String) -> Unit, onSort: (LibrarySort) -> Unit, openSettings: () -> Unit) {
    var searching by rememberSaveable { mutableStateOf(state.query.isNotEmpty()) }
    val focus = LocalFocusManager.current
    Row(Modifier.fillMaxWidth().height(64.dp).padding(start = 20.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        if (searching) {
            val requester = remember { FocusRequester() }
            LaunchedEffect(Unit) { if (state.query.isEmpty()) requester.requestFocus() }
            TextField(
                value = state.query, onValueChange = onQuery,
                placeholder = { Text("Search your library") },
                leadingIcon = {
                    IconButton(onClick = { onQuery(""); searching = false; focus.clearFocus() }) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Close search") }
                },
                trailingIcon = if (state.query.isNotEmpty()) ({ IconButton(onClick = { onQuery("") }) { Icon(Icons.Rounded.Close, "Clear search") } }) else null,
                singleLine = true, shape = CircleShape,
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
                ),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
                modifier = Modifier.weight(1f).padding(end = 4.dp).focusRequester(requester),
            )
        } else {
            Text("Library", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Medium)
            if (state.total > 0) {
                Text(
                    "${state.total}", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 8.dp, top = 3.dp),
                )
            }
            Spacer(Modifier.weight(1f))
            IconButton(onClick = { searching = true }) { Icon(Icons.Rounded.Search, "Search your library") }
        }
        SortMenu(state.sort, onSort)
        AccountButton(openSettings)
    }
}

@Composable
private fun SortMenu(sort: LibrarySort, onSort: (LibrarySort) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) { Icon(Icons.AutoMirrored.Rounded.Sort, "Sort: ${sort.label}") }
        DropdownMenu(open, onDismissRequest = { open = false }) {
            Text(
                "Sort by", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
            LibrarySort.entries.forEach { s ->
                DropdownMenuItem(
                    text = { Text(s.label) },
                    onClick = { open = false; onSort(s) },
                    trailingIcon = if (s == sort) ({ Icon(Icons.Rounded.Check, null) }) else null,
                )
            }
        }
    }
}

/** Small pill filters; the selected one is filled with the text colour. */
@Composable
private fun FilterPills(selected: ProgressFilter, onPick: (ProgressFilter) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    LazyRow(contentPadding = PaddingValues(start = 12.dp, end = 12.dp, bottom = 10.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        items(ProgressFilter.entries) { f ->
            val on = f == selected
            val bg by animateColorAsState(if (on) scheme.onSurface else scheme.surfaceContainerHigh, label = "pill")
            val fg by animateColorAsState(if (on) scheme.surface else scheme.onSurfaceVariant, label = "pillText")
            Surface(onClick = { onPick(f) }, shape = CircleShape, color = bg, contentColor = fg, modifier = Modifier.height(32.dp)) {
                Box(Modifier.padding(horizontal = 14.dp), contentAlignment = Alignment.Center) {
                    Text(f.label, style = MaterialTheme.typography.labelLarge, fontWeight = if (on) FontWeight.SemiBold else FontWeight.Medium)
                }
            }
        }
    }
}

/** Offline note and empty states, the same in every layout. */
@Composable
private fun Notices(ui: LibraryUi) {
    if (ui.state.offline) {
        Text(
            "Offline — showing books you've opened before", style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
        )
    }
    if (!ui.state.loading && ui.state.books.isEmpty()) {
        if (ui.state.query.isNotBlank()) EmptyState("No results", "Nothing matches “${ui.state.query}”.", Icons.Rounded.SearchOff)
        else EmptyState("Nothing here", "No audiobooks match this filter.")
    }
}

@Composable
private fun LoadMoreWhenNearEnd(count: Int, lastVisible: () -> Int?, total: () -> Int, loadMore: () -> Unit) {
    val nearEnd by remember { derivedStateOf { lastVisible()?.let { it >= total() - 8 } ?: false } }
    LaunchedEffect(nearEnd, count) { if (nearEnd) loadMore() }
}

// ─── Cover wall ────────────────────────────────────────────────────────────────────────────────

/** Pinch to step between 2, 3 and 4 covers per row; a "3 per row" label shows briefly. */
@Composable
private fun PinchColumns(columns: Int, setColumns: (Int) -> Unit, content: @Composable (Modifier) -> Unit) {
    var hint by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(hint) { if (hint != null) { delay(900); hint = null } }
    val cols by rememberUpdatedState(columns)
    val set by rememberUpdatedState(setColumns)
    Box(Modifier.fillMaxSize()) {
        content(
            Modifier.fillMaxSize().pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    var zoom = 1f
                    do {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        if (event.changes.count { it.pressed } >= 2) {
                            zoom *= event.calculateZoom()
                            event.changes.forEach { it.consume() }
                            val next = when {
                                zoom > 1.25f -> cols - 1
                                zoom < 0.8f -> cols + 1
                                else -> cols
                            }.coerceIn(2, 4)
                            if (next != cols) { set(next); hint = next; zoom = 1f }
                        }
                    } while (event.changes.any { it.pressed })
                }
            },
        )
        AnimatedVisibility(hint != null, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.align(Alignment.Center)) {
            Surface(shape = CircleShape, color = MaterialTheme.colorScheme.inverseSurface, contentColor = MaterialTheme.colorScheme.inverseOnSurface) {
                Text("${hint ?: columns} per row", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
            }
        }
    }
}

private fun gapFor(columns: Int) = when (columns) { 2 -> 16.dp; 3 -> 10.dp; else -> 6.dp }

/**
 * Covers in a grid that snaps between 2, 3 and 4 per row. At 2 the covers get serif titles
 * underneath, at 3 a short title, and at 4 it's covers only.
 */
@Composable
private fun WallView(ui: LibraryUi, columns: Int, loadMore: () -> Unit, setColumns: (Int) -> Unit) {
    val grid = rememberLazyGridState()
    LoadMoreWhenNearEnd(ui.state.books.size, { grid.layoutInfo.visibleItemsInfo.lastOrNull()?.index }, { grid.layoutInfo.totalItemsCount }, loadMore)
    val gap by animateDpAsState(gapFor(columns), label = "gap")
    PinchColumns(columns, setColumns) { pinch ->
        LazyVerticalGrid(
            state = grid,
            columns = GridCells.Fixed(columns),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 2.dp, bottom = 24.dp),
            horizontalArrangement = Arrangement.spacedBy(gap),
            verticalArrangement = Arrangement.spacedBy(gap),
            modifier = pinch,
        ) {
            item(span = { GridItemSpan(maxLineSpan) }, key = "notices") { Notices(ui) }
            items(ui.state.books, key = { it.id }) { card ->
                Box(Modifier.animateItem()) { WallTile(ui, card, columns) }
            }
        }
    }
}

@Composable
private fun WallTile(ui: LibraryUi, card: BookCard, columns: Int, badge: String? = null) {
    val scheme = MaterialTheme.colorScheme
    val radius = when (columns) { 2 -> 8.dp; 3 -> 8.dp; else -> 6.dp }
    val progress = rememberProgress(ui, card).value
    Column(Modifier.clip(RoundedCornerShape(radius)).bookClick(card) { ui.open(card.id) }) {
        Box(Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(radius))) {
            BookCover(
                card.id, card.displayTitle, card.hasCover, card.coverVersion,
                Modifier.fillMaxSize().alpha(if (card.isFinished) 0.55f else 1f), RoundedCornerShape(radius),
                thumbnail = columns > 2, titleSize = if (columns == 4) 9.dp else 12.dp,
            )
            if (!card.isFinished && progress != null && progress > 0f) {
                Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(3.dp).background(Color.Black.copy(alpha = 0.45f))) {
                    Box(Modifier.fillMaxWidth(progress.coerceIn(0f, 1f)).fillMaxHeight().background(scheme.primary))
                }
            }
            if (ui.downloaded(card)) {
                Box(
                    Modifier.align(Alignment.TopEnd).padding(5.dp).size(11.dp).clip(CircleShape).background(scheme.surface)
                        .padding(2.dp).clip(CircleShape).background(scheme.primary),
                )
            }
            if (badge != null) {
                Text(
                    badge, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold, color = scheme.onSurface,
                    modifier = Modifier.align(Alignment.TopStart).padding(5.dp).clip(CircleShape)
                        .background(scheme.surface.copy(alpha = 0.85f)).padding(horizontal = 6.dp, vertical = 1.dp),
                )
            }
            if (card.isFinished) {
                Box(
                    Modifier.align(Alignment.BottomStart).padding(5.dp).size(20.dp).clip(CircleShape).background(scheme.surface.copy(alpha = 0.85f)),
                    contentAlignment = Alignment.Center,
                ) { Icon(Icons.Rounded.Check, "Finished", tint = scheme.onSurface, modifier = Modifier.size(14.dp)) }
            }
        }
        when (columns) {
            2 -> {
                Text(
                    card.displayTitle, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium, maxLines = 2,
                    overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 8.dp, start = 2.dp, end = 2.dp),
                )
                Text(
                    card.authorLine, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 2.dp, end = 2.dp, bottom = 2.dp),
                )
            }
            3 -> Text(
                card.displayTitle, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium, maxLines = 1,
                overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp, start = 2.dp, end = 2.dp, bottom = 2.dp),
            )
            else -> {}
        }
    }
}

// ─── List ──────────────────────────────────────────────────────────────────────────────────────

@Composable
private fun ListView(ui: LibraryUi, grouped: Boolean, loadMore: () -> Unit) {
    val list = rememberLazyListState()
    val shelves = remember(ui.state.books, grouped) { if (grouped) shelvesOf(ui.state.books) else emptyList() }
    LoadMoreWhenNearEnd(ui.state.books.size, { list.layoutInfo.visibleItemsInfo.lastOrNull()?.index }, { list.layoutInfo.totalItemsCount }, loadMore)
    LazyColumn(state = list, contentPadding = PaddingValues(bottom = 24.dp), modifier = Modifier.fillMaxSize()) {
        item(key = "notices") { Notices(ui) }
        if (grouped) shelves.forEach { shelf ->
            item(key = "h:" + (if (shelf.isSeries) "s:" else "a:") + shelf.name) { Box(Modifier.animateItem()) { ShelfTitle(shelf) } }
            items(shelf.books, key = { it.id }) { card -> ListRow(ui, card, Modifier.animateItem()) }
        } else items(ui.state.books, key = { it.id }) { card -> ListRow(ui, card, Modifier.animateItem()) }
    }
}

@Composable
private fun ListRow(ui: LibraryUi, card: BookCard, modifier: Modifier) {
    val scheme = MaterialTheme.colorScheme
    val progress = rememberProgress(ui, card).value
    val download = ui.downloads[card.id]
    Row(
        modifier.fillMaxWidth().bookClick(card) { ui.open(card.id) }.padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BookCover(card.id, card.displayTitle, card.hasCover, card.coverVersion, Modifier.size(76.dp), RoundedCornerShape(8.dp))
        Column(Modifier.padding(start = 14.dp).weight(1f)) {
            Text(card.displayTitle, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(card.authorLine, style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val meta = listOfNotNull(
                card.narrators.takeIf { it.isNotEmpty() }?.let { "Read by ${it.joinToString(", ")}" },
                card.seriesName?.takeIf { it.isNotBlank() }?.let { name -> seriesNumber(card)?.let { "$name #$it" } ?: name },
            ).joinToString(" · ")
            if (meta.isNotEmpty()) Text(meta, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Row(Modifier.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                when {
                    card.isFinished -> {
                        Icon(Icons.Rounded.Check, null, tint = scheme.onSurfaceVariant, modifier = Modifier.size(14.dp))
                        Text("Finished", style = MaterialTheme.typography.labelMedium, color = scheme.onSurfaceVariant, modifier = Modifier.padding(start = 4.dp))
                    }
                    progress != null && progress > 0f -> {
                        Box(Modifier.weight(1f).height(3.dp).clip(CircleShape).background(scheme.surfaceContainerHighest)) {
                            Box(Modifier.fillMaxWidth(progress).fillMaxHeight().clip(CircleShape).background(scheme.primary))
                        }
                        Text("${(progress * 100).toInt()}%", style = MaterialTheme.typography.labelMedium, color = scheme.onSurfaceVariant, modifier = Modifier.padding(start = 10.dp))
                    }
                    else -> Text("New", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold, color = scheme.primary)
                }
            }
        }
        Box(Modifier.padding(start = 8.dp).size(32.dp), contentAlignment = Alignment.Center) {
            when (download?.state) {
                BookDownload.State.Completed -> Icon(Icons.Rounded.OfflinePin, "Downloaded", tint = scheme.primary, modifier = Modifier.size(22.dp))
                BookDownload.State.Downloading, BookDownload.State.Queued ->
                    CircularProgressIndicator(progress = { download.fraction }, strokeWidth = 2.5.dp, modifier = Modifier.size(20.dp))
                else -> {}
            }
        }
    }
}

// ─── Shelves ───────────────────────────────────────────────────────────────────────────────────

private class Shelf(val name: String, val isSeries: Boolean, val books: List<BookCard>)

private fun seriesNumber(card: BookCard): String? {
    val n = (card.seriesIndex as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull() ?: return null
    return if (n % 1.0 == 0.0) n.toLong().toString() else n.toString()
}

/** Books grouped by series, or by first author when a book isn't in one, in the order they're sorted. */
private fun shelvesOf(books: List<BookCard>): List<Shelf> =
    books.groupBy { card ->
        card.seriesName?.takeIf { it.isNotBlank() }?.let { "s:$it" } ?: "a:${card.authors.firstOrNull() ?: "Unknown author"}"
    }.map { (key, group) ->
        val isSeries = key.startsWith("s:")
        Shelf(
            key.drop(2), isSeries,
            if (isSeries) group.sortedBy { (it.seriesIndex as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull() ?: Double.MAX_VALUE } else group,
        )
    }

@Composable
private fun ShelfTitle(shelf: Shelf) {
    Row(Modifier.padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 10.dp), verticalAlignment = Alignment.Bottom) {
        Text(shelf.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
        Text(
            (if (shelf.isSeries) "Series" else "Author") + " · ${shelf.books.size}",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 8.dp, bottom = 2.dp),
        )
    }
}

/** Shelves of covers that scroll sideways. Pinching sizes the covers so 2, 3 or 4 fit across. */
@Composable
private fun ShelvesView(ui: LibraryUi, columns: Int, loadMore: () -> Unit, setColumns: (Int) -> Unit) {
    val list = rememberLazyListState()
    val shelves = remember(ui.state.books) { shelvesOf(ui.state.books) }
    LoadMoreWhenNearEnd(ui.state.books.size, { list.layoutInfo.visibleItemsInfo.lastOrNull()?.index }, { list.layoutInfo.totalItemsCount + 6 }, loadMore)
    val gap by animateDpAsState(gapFor(columns), label = "gap")
    PinchColumns(columns, setColumns) { pinch ->
        androidx.compose.foundation.layout.BoxWithConstraints(pinch) {
            // A sliver of the next cover peeks in, so it's clear the shelf scrolls.
            val tile by animateDpAsState((maxWidth - 32.dp - gapFor(columns) * columns) / (columns + 0.2f), label = "tile")
            LazyColumn(state = list, contentPadding = PaddingValues(bottom = 24.dp), modifier = Modifier.fillMaxSize()) {
                item(key = "notices") { Notices(ui) }
                items(shelves, key = { (if (it.isSeries) "s:" else "a:") + it.name }) { shelf ->
                    Column(Modifier.animateItem().padding(bottom = 4.dp)) {
                        ShelfTitle(shelf)
                        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(gap)) {
                            items(shelf.books, key = { it.id }) { card ->
                                Box(Modifier.width(tile)) {
                                    WallTile(ui, card, columns, badge = if (shelf.isSeries) seriesNumber(card)?.let { "#$it" } else null)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** [card]'s progress, changing only when that book's does, not when another book's position is saved. */
@Composable
private fun rememberProgress(ui: LibraryUi, card: BookCard): State<Float?> =
    remember(ui.positions, card) { derivedStateOf { ui.progress(card) } }
