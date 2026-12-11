package com.ohrbit.app.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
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
    /** This provider's library directory. */
    private val dir: File,
    private val api: BackendApi,
    private val scope: CoroutineScope,
) {
    init { dir.mkdirs() }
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

    /**
     * Every audiobook in a series, in reading order. The server search also matches series names,
     * so it narrows the list and the exact name decides. Offline, it uses every book seen before.
     */
    suspend fun series(name: String): Pair<List<BookCard>, Boolean> {
        fun same(card: BookCard) = card.seriesName?.trim().equals(name.trim(), ignoreCase = true)
        val (found, offline) = try {
            val cards = mutableListOf<BookCard>()
            for (page in 0 until 10) {
                val result = api.queryBooks(
                    BookQuery(
                        filter = RuleGroup(rules = listOf(audioOnly)),
                        sort = listOf(SortSpec("title", "asc")),
                        pagination = Pagination(page, 100),
                        q = name,
                    )
                )
                cards += result.items
                if (result.items.isEmpty() || cards.size >= result.total) break
            }
            remember(cards)
            cards.filter(::same) to false
        } catch (e: ApiException) {
            if (e.code < 500) throw e
            _snapshot.value.books.values.filter(::same) to true
        } catch (_: java.io.IOException) {
            _snapshot.value.books.values.filter(::same) to true
        }
        return found.distinctBy(BookCard::id).sortedWith(compareBy({ seriesPosition(it) ?: Double.MAX_VALUE }, { it.displayTitle.lowercase() })) to offline
    }

    suspend fun detail(id: Int, preferCache: Boolean = false): BookDetail? {
        if (preferCache) detailStore.read()[id]?.let { return it }
        return try {
            api.bookDetail(id).also { d -> detailStore.update { it + (id to d) } }
        } catch (e: java.io.IOException) {
            detailStore.read()[id]
        }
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

    internal suspend fun putCachedManifest(bookId: Int, manifest: AudiobookManifest?) {
        manifestStore.update { if (manifest == null) it - bookId else it + (bookId to manifest) }
    }

    /** The saved manifest if it's already in memory (no waiting), for drawing a first frame. */
    fun manifestInMemory(bookId: Int): AudiobookManifest? = manifestStore.peek()?.get(bookId)

    private suspend fun remember(cards: List<BookCard>, extra: (LibrarySnapshot) -> LibrarySnapshot = { it }) {
        _snapshot.value = snapshotStore.update { s -> extra(s.copy(books = s.books + cards.associateBy(BookCard::id))) }
    }

    /** A book's status changed here; [reset] means its progress and history were cleared too. */
    data class BookChange(val id: Int, val status: String, val reset: Boolean = false) {
        fun apply(card: BookCard): BookCard =
            if (card.id != id) card
            else card.copy(readStatus = UserBookStatus(status), readingProgress = if (reset) null else card.readingProgress)
    }

    private val _changes = MutableSharedFlow<BookChange>(extraBufferCapacity = 16)
    /** Screens patch their lists with these instead of reloading. */
    val changes: SharedFlow<BookChange> = _changes.asSharedFlow()

    /** Marks a book listened or not, on the server first, then in what's saved and shown. */
    suspend fun setListened(card: BookCard, listened: Boolean) {
        val status = when {
            listened -> "read"
            (card.readingProgress ?: 0.0) > 0.0 -> "reading"
            else -> "unread"
        }
        api.setReadStatus(card.id, status)
        val change = BookChange(card.id, status)
        remember(listOf(change.apply(_snapshot.value.books[card.id] ?: card)))
        _changes.emit(change)
    }

    /** Resets a book on the server: no progress, no listening history, not listened. */
    suspend fun resetProgress(card: BookCard) {
        api.resetReadingState(card.id)
        val change = BookChange(card.id, "unread", reset = true)
        remember(listOf(change.apply(_snapshot.value.books[card.id] ?: card))) { s ->
            s.copy(inProgressIds = s.inProgressIds - card.id, historyIds = s.historyIds - card.id)
        }
        _changes.emit(change)
    }

    suspend fun clear() {
        snapshotStore.update { LibrarySnapshot() }
        manifestStore.update { emptyMap() }
        detailStore.update { emptyMap() }
        _snapshot.value = LibrarySnapshot()
    }
}

/** A book's number in its series (1, 2, 2.5 …), when it has one. */
fun seriesPosition(index: kotlinx.serialization.json.JsonElement?): Double? =
    (index as? kotlinx.serialization.json.JsonPrimitive)?.content?.toDoubleOrNull()?.takeIf { it.isFinite() }

/** A book's number in its series (1, 2, 2.5 …), when it has one. */
fun seriesPosition(card: BookCard): Double? = seriesPosition(card.seriesIndex)

/** Formats a series number without a trailing ".0" (3.0 → "3", 1.5 → "1.5"). */
fun formatSeriesNumber(n: Double): String = if (n % 1.0 == 0.0) n.toLong().toString() else n.toString()

/** Formats a tappable series link label (e.g. "Dune: 3", or "Dune" when unnumbered). */
fun formatSeriesLink(name: String, number: Double?): String {
    val trimmed = name.trim()
    val num = number?.takeIf { it.isFinite() }?.let(::formatSeriesNumber)
    return if (num != null) "$trimmed: $num" else trimmed
}

/** Formats a tappable series link label from a raw JSON series index (number or string). */
fun formatSeriesLink(name: String, index: kotlinx.serialization.json.JsonElement?): String {
    seriesPosition(index)?.let { return formatSeriesLink(name, it) }
    val trimmed = name.trim()
    val text = (index as? kotlinx.serialization.json.JsonPrimitive)
        ?.takeIf { it.isString }
        ?.content?.trim()?.takeIf { it.isNotEmpty() }
    return if (text != null) "$trimmed: $text" else trimmed
}
