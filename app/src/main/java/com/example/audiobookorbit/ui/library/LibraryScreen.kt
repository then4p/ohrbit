@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package com.example.audiobookorbit.ui.library

import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Sort
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.OfflinePin
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SearchOff
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.audiobookorbit.AppContainer
import com.example.audiobookorbit.data.BookCard
import com.example.audiobookorbit.data.LibrarySort
import com.example.audiobookorbit.data.ProgressFilter
import com.example.audiobookorbit.media.BookDownload
import com.example.audiobookorbit.ui.common.BookCover
import com.example.audiobookorbit.ui.common.appContainer
import com.example.audiobookorbit.ui.home.EmptyState
import com.example.audiobookorbit.ui.home.progressOf
import com.example.audiobookorbit.ui.main.Navigator
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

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

    init { reload() }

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

@Composable
fun LibraryScreen(navigator: Navigator) {
    val c = appContainer()
    val vm: LibraryViewModel = viewModel { LibraryViewModel(c) }
    val state by vm.state.collectAsStateWithLifecycle()
    val positions by c.progress.positions.collectAsStateWithLifecycle()
    val downloads by c.downloads.books.collectAsStateWithLifecycle()
    val grid = rememberLazyGridState()
    val focus = LocalFocusManager.current

    val nearEnd by remember { derivedStateOf { grid.layoutInfo.visibleItemsInfo.lastOrNull()?.index?.let { it >= grid.layoutInfo.totalItemsCount - 8 } ?: false } }
    LaunchedEffect(nearEnd, state.books.size) { if (nearEnd) vm.loadMore() }

    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.statusBars)) {
        SearchField(state.query, vm::setQuery, onSearch = { focus.clearFocus() })
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            LazyRow(
                Modifier.weight(1f),
                contentPadding = PaddingValues(start = 16.dp, end = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(ProgressFilter.entries) { f ->
                    val selected = state.filter == f
                    FilterChip(
                        selected = selected,
                        onClick = { vm.setFilter(f) },
                        label = { Text(f.label) },
                        leadingIcon = if (selected) ({ Icon(Icons.Rounded.Check, null, Modifier.size(FilterChipDefaults.IconSize)) }) else null,
                    )
                }
            }
            SortMenu(state.sort, vm::setSort)
        }
        if (state.loading && state.books.isEmpty()) {
            LinearWavyProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp))
        }
        LazyVerticalGrid(
            state = grid,
            columns = GridCells.Adaptive(118.dp),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            if (state.offline) item(span = { GridItemSpan(maxLineSpan) }) {
                Text(
                    "Offline — showing books you've opened before",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (!state.loading && state.books.isEmpty()) item(span = { GridItemSpan(maxLineSpan) }) {
                if (state.query.isNotBlank()) EmptyState("No results", "Nothing matches “${state.query}”.", Icons.Rounded.SearchOff)
                else EmptyState("Nothing here", "No audiobooks match this filter.")
            }
            items(state.books, key = { it.id }) { card ->
                Box(Modifier.animateItem()) {
                    GridBook(card, progressOf(card, positions[card.id]), downloads[card.id]) { navigator.openBook(card.id) }
                }
            }
        }
    }
}

@Composable
private fun SearchField(value: String, onChange: (String) -> Unit, onSearch: () -> Unit) {
    TextField(
        value = value,
        onValueChange = onChange,
        placeholder = { Text("Search your library") },
        leadingIcon = { Icon(Icons.Rounded.Search, null) },
        trailingIcon = if (value.isNotEmpty()) ({ IconButton(onClick = { onChange("") }) { Icon(Icons.Rounded.Close, "Clear search") } }) else null,
        singleLine = true,
        shape = CircleShape,
        colors = TextFieldDefaults.colors(
            focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            focusedIndicatorColor = Color.Transparent,
            unfocusedIndicatorColor = Color.Transparent,
        ),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { onSearch() }),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).height(56.dp),
    )
}

@Composable
private fun SortMenu(sort: LibrarySort, onSort: (LibrarySort) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box(Modifier.padding(end = 8.dp)) {
        TextButton(onClick = { open = true }) {
            Icon(Icons.AutoMirrored.Rounded.Sort, null, Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text(sort.label)
        }
        DropdownMenu(open, onDismissRequest = { open = false }) {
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

@Composable
private fun GridBook(card: BookCard, progress: Float?, download: BookDownload?, onClick: () -> Unit) {
    Column(Modifier.clip(RoundedCornerShape(12.dp)).clickable(onClick = onClick)) {
        Box {
            BookCover(
                card.id, card.displayTitle, card.hasCover, card.coverVersion, Modifier.fillMaxWidth().aspectRatio(1f), titleSize = 12.dp,
                progress = progress, finished = card.isFinished,
            )
            if (download?.state == BookDownload.State.Completed) {
                Surface(shape = CircleShape, color = MaterialTheme.colorScheme.primary, modifier = Modifier.align(Alignment.TopEnd).padding(6.dp)) {
                    Icon(Icons.Rounded.OfflinePin, "Downloaded", tint = MaterialTheme.colorScheme.onPrimary, modifier = Modifier.padding(3.dp).size(16.dp))
                }
            }
        }
        Text(
            card.displayTitle, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, maxLines = 2,
            overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 8.dp, start = 2.dp, end = 2.dp),
        )
        Text(
            card.authorLine,
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 2.dp),
        )
        Spacer(Modifier.height(2.dp))
    }
}
