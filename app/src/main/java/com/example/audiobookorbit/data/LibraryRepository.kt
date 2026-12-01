package com.example.audiobookorbit.data

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import java.io.File

@Serializable
data class LibrarySnapshot(
    val books: Map<Int, BookCard> = emptyMap(),
    val inProgressIds: List<Int> = emptyList(),
    val historyIds: List<Int> = emptyList(),
    val recentIds: List<Int> = emptyList(),
    val total: Int = 0,
)

// "Finished" follows the book's read status (which the user can also set by hand in BookOrbit),
// not just the listening percentage, so it matches the checkmark shown on covers.
private val markedRead = Rule("readStatus", "includesAny", listOf("read"))
private val notMarkedRead = Rule("readStatus", "excludesAll", listOf("read"))

enum class ProgressFilter(val label: String, val rule: QueryFilter?) {
    All("All", null),
    Unfinished("Unfinished", notMarkedRead),
    InProgress("In progress", RuleGroup(rules = listOf(Rule("readProgress", "isInProgress"), notMarkedRead))),
    NotStarted("Not started", RuleGroup(rules = listOf(Rule("readProgress", "isUnread"), notMarkedRead))),
    Finished("Finished", RuleGroup(join = "OR", rules = listOf(markedRead, Rule("readProgress", "isFinished")))),
}

data class HomeContent(
    val continueListening: List<BookCard>,
    /** Books recently read or listened to (any format activity), limited to ones that have audio. */
    val history: List<BookCard>,
    val recentlyAdded: List<BookCard>,
    val fromCache: Boolean,
)

/**
 * Network-first access to the audiobook catalogue. Everything fetched is mirrored on disk so the
 * home screen, library and downloaded books still work with no connection.
 */
class LibraryRepository(
    context: Context,
    private val api: BookOrbitApi,
    private val scope: CoroutineScope,
) {
    private val dir = File(context.filesDir, "library").apply { mkdirs() }
    private val snapshotStore = JsonFileStore(File(dir, "snapshot.json"), LibrarySnapshot.serializer()) { LibrarySnapshot() }
    private val manifestStore = JsonFileStore(
        File(dir, "manifests.json"),
        MapSerializer(Int.serializer(), AudiobookManifest.serializer()),
    ) { emptyMap() }
    private val detailStore = JsonFileStore(File(dir, "details.json"), MapSerializer(Int.serializer(), BookDetail.serializer())) { emptyMap() }

    private val _snapshot = MutableStateFlow(LibrarySnapshot())
    val snapshot: StateFlow<LibrarySnapshot> = _snapshot.asStateFlow()

    init {
        scope.launch { _snapshot.value = snapshotStore.read() }
    }

    private val audioOnly = Rule(field = "format", operator = "includesAny", value = AUDIO_FORMATS)

    suspend fun home(): HomeContent = try {
        val inProgress = api.queryBooks(
            BookQuery(
                filter = RuleGroup(rules = listOf(audioOnly, Rule(field = "readProgress", operator = "isInProgress"), notMarkedRead)),
                sort = listOf(SortSpec("lastReadAt", "desc")),
                pagination = Pagination(0, 20),
            )
        )
        val history = api.queryBooks(
            BookQuery(
                filter = RuleGroup(
                    rules = listOf(
                        audioOnly,
                        RuleGroup(join = "OR", rules = listOf(Rule(field = "readProgress", operator = "isInProgress"), Rule(field = "readProgress", operator = "isFinished"), markedRead)),
                    )
                ),
                sort = listOf(SortSpec("lastReadAt", "desc")),
                pagination = Pagination(0, 20),
            )
        )
        val recent = api.queryBooks(
            BookQuery(filter = RuleGroup(rules = listOf(audioOnly)), sort = listOf(SortSpec("addedAt", "desc")), pagination = Pagination(0, 20))
        )
        remember(inProgress.items + history.items + recent.items) {
            it.copy(
                inProgressIds = inProgress.items.map(BookCard::id),
                historyIds = history.items.map(BookCard::id),
                recentIds = recent.items.map(BookCard::id),
                total = recent.total,
            )
        }
        HomeContent(inProgress.items, history.items, recent.items, fromCache = false)
    } catch (e: ApiException) {
        if (e.code < 500) throw e // a real answer from the server, not an outage
        cachedHome()
    } catch (_: java.io.IOException) {
        cachedHome()
    }

    /** Home as last loaded from the server, without contacting it; null if never loaded. */
    fun savedHome(): HomeContent? = cachedHome().takeIf { h ->
        h.continueListening.isNotEmpty() || h.history.isNotEmpty() || h.recentlyAdded.isNotEmpty()
    }?.copy(fromCache = false)

    private fun cachedHome(): HomeContent {
        val s = _snapshot.value
        return HomeContent(s.inProgressIds.mapNotNull(s.books::get), s.historyIds.mapNotNull(s.books::get), s.recentIds.mapNotNull(s.books::get), fromCache = true)
    }

    /** One page of the full audiobook list. Offline, pages come from every book seen before. */
    suspend fun page(sort: LibrarySort, search: String?, filter: ProgressFilter, page: Int, size: Int = 60): Pair<BooksPage, Boolean> = try {
        val rules = listOfNotNull(audioOnly, filter.rule)
        val result = api.queryBooks(
            BookQuery(
                filter = RuleGroup(rules = rules),
                sort = listOf(SortSpec(sort.field, sort.dir), SortSpec("title", "asc")),
                pagination = Pagination(page, size),
                q = search?.takeIf { it.isNotBlank() },
            )
        )
        remember(result.items) { if (search.isNullOrBlank() && filter == ProgressFilter.All) it.copy(total = result.total) else it }
        result to false
    } catch (e: ApiException) {
        if (e.code < 500) throw e // a real answer from the server, not an outage
        offlinePage(sort, search, filter, page, size) to true
    } catch (_: java.io.IOException) {
        offlinePage(sort, search, filter, page, size) to true
    }

    private fun offlinePage(sort: LibrarySort, search: String?, filter: ProgressFilter, page: Int, size: Int): BooksPage {
        val q = search?.trim()?.lowercase().orEmpty()
        val all = _snapshot.value.books.values
            .filter { q.isEmpty() || it.displayTitle.lowercase().contains(q) || it.authorLine.lowercase().contains(q) }
            .filter {
                val p = it.readingProgress ?: 0.0
                when (filter) {
                    ProgressFilter.All -> true
                    ProgressFilter.Unfinished -> !it.isFinished
                    ProgressFilter.InProgress -> p > 0 && !it.isFinished
                    ProgressFilter.NotStarted -> p <= 0.0 && !it.isFinished
                    ProgressFilter.Finished -> it.isFinished
                }
            }
            .let { list ->
                when (sort) {
                    LibrarySort.Title -> list.sortedBy { it.displayTitle.lowercase() }
                    LibrarySort.Author -> list.sortedBy { it.authorLine.lowercase() }
                    LibrarySort.RecentlyAdded -> list.sortedByDescending { it.addedAt }
                    LibrarySort.RecentlyPlayed -> {
                        val order = _snapshot.value.inProgressIds
                        list.sortedBy { order.indexOf(it.id).let { i -> if (i < 0) Int.MAX_VALUE else i } }
                    }
                }
            }
        return BooksPage(all.drop(page * size).take(size), all.size, page, size)
    }

    fun cachedCard(id: Int): BookCard? = _snapshot.value.books[id]

    suspend fun detail(id: Int): BookDetail? = try {
        api.bookDetail(id).also { d -> detailStore.update { it + (id to d) } }
    } catch (e: java.io.IOException) {
        detailStore.read()[id]
    }

    /** Fresh manifest when online; the last one seen when not. Null only if never fetched and offline. */
    suspend fun manifest(bookId: Int, preferCache: Boolean = false): AudiobookManifest? {
        if (preferCache) manifestStore.read()[bookId]?.let { return it }
        return try {
            api.manifest(bookId).also { m -> manifestStore.update { it + (bookId to m) } }
        } catch (e: java.io.IOException) {
            manifestStore.read()[bookId]
        }
    }

    suspend fun cachedManifest(bookId: Int): AudiobookManifest? = manifestStore.read()[bookId]

    /** The saved manifest if it's already in memory (no waiting), for drawing a first frame. */
    fun manifestInMemory(bookId: Int): AudiobookManifest? = manifestStore.peek()?.get(bookId)

    private suspend fun remember(cards: List<BookCard>, extra: (LibrarySnapshot) -> LibrarySnapshot = { it }) {
        _snapshot.value = snapshotStore.update { s -> extra(s.copy(books = s.books + cards.associateBy(BookCard::id))) }
    }

    suspend fun clear() {
        snapshotStore.update { LibrarySnapshot() }
        manifestStore.update { emptyMap() }
        detailStore.update { emptyMap() }
        _snapshot.value = LibrarySnapshot()
    }
}
