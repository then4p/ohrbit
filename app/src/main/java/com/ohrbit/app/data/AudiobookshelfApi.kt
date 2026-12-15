package com.ohrbit.app.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.time.Instant
import kotlin.math.roundToLong

// --- Wire types (Audiobookshelf 2.x). Only what Ohrbit reads; unknown fields are ignored. --------

@Serializable
data class AbsStatus(
    val app: String? = null,
    val serverVersion: String? = null,
    val isInit: Boolean = true,
    val authMethods: List<String> = listOf("local"),
)

@Serializable
data class AbsLoginResponse(val user: AbsUser)

@Serializable
data class AbsUser(
    val id: String = "",
    val username: String = "",
    /** The long-lived token older servers issue (and newer ones still include). */
    val token: String? = null,
    /** Short-lived token plus refresh token: only sent when the login asks with `x-return-tokens`. */
    val accessToken: String? = null,
    val refreshToken: String? = null,
    val mediaProgress: List<AbsProgress> = emptyList(),
)

@Serializable
data class AbsLibraries(val libraries: List<AbsLibrary> = emptyList())

@Serializable
data class AbsLibrary(val id: String, val name: String = "", val mediaType: String = "book")

@Serializable
data class AbsItemsPage(val results: List<AbsItem> = emptyList(), val total: Int = 0)

@Serializable
data class AbsItem(
    val id: String,
    val mediaType: String = "book",
    val addedAt: Long = 0,
    val updatedAt: Long = 0,
    val isMissing: Boolean = false,
    val isInvalid: Boolean = false,
    val media: AbsMedia = AbsMedia(),
)

@Serializable
data class AbsMedia(
    val metadata: AbsMetadata = AbsMetadata(),
    val coverPath: String? = null,
    val numAudioFiles: Int = 0,
    val numChapters: Int = 0,
    val duration: Double = 0.0,
    val chapters: List<AbsChapter> = emptyList(),
    val tracks: List<AbsTrack> = emptyList(),
    val audioFiles: List<AbsTrack> = emptyList(),
)

@Serializable
data class AbsMetadata(
    val title: String? = null,
    val subtitle: String? = null,
    val authorName: String? = null,
    val narratorName: String? = null,
    val seriesName: String? = null,
    val authors: List<AbsNamed> = emptyList(),
    val narrators: List<String> = emptyList(),
    val series: List<AbsSeries> = emptyList(),
    val publishedYear: String? = null,
    val publisher: String? = null,
    val description: String? = null,
)

@Serializable
data class AbsNamed(val name: String = "")

@Serializable
data class AbsSeries(val name: String = "", val sequence: String? = null)

@Serializable
data class AbsChapter(val id: Int = 0, val start: Double = 0.0, val end: Double = 0.0, val title: String = "")

/** A playable track (`media.tracks`) or, on older servers, an audio file (`media.audioFiles`). */
@Serializable
data class AbsTrack(
    val index: Int = 0,
    val ino: String? = null,
    val startOffset: Double? = null,
    val duration: Double = 0.0,
    val mimeType: String? = null,
    val exclude: Boolean = false,
    val metadata: AbsFileMeta? = null,
)

@Serializable
data class AbsFileMeta(val filename: String? = null, val ext: String? = null, val size: Long? = null, val mtimeMs: Long? = null)

@Serializable
data class AbsProgress(
    val id: String = "",
    val libraryItemId: String = "",
    val episodeId: String? = null,
    val duration: Double = 0.0,
    val progress: Double = 0.0,
    val currentTime: Double = 0.0,
    val isFinished: Boolean = false,
    val lastUpdate: Long = 0,
)

// --- Mapping onto Ohrbit's models (pure, so it can be unit tested) -------------------------------

object AbsMapping {
    fun hasAudio(item: AbsItem) = item.mediaType == "book" && !item.isMissing && !item.isInvalid &&
        (item.media.numAudioFiles > 0 || item.media.tracks.isNotEmpty() || item.media.duration > 0)

    private fun names(joined: String?): List<String> =
        joined.orEmpty().split(", ").map { it.trim() }.filter { it.isNotEmpty() }

    /** "Dungeon Crawler Carl #1" → ("Dungeon Crawler Carl", "1"). */
    fun series(m: AbsMetadata): Pair<String, String?>? {
        m.series.firstOrNull { it.name.isNotBlank() }?.let { return it.name to it.sequence?.takeIf { s -> s.isNotBlank() } }
        val s = m.seriesName?.takeIf { it.isNotBlank() } ?: return null
        val hash = s.lastIndexOf(" #")
        return if (hash > 0) s.substring(0, hash) to s.substring(hash + 2).takeIf { it.isNotBlank() } else s to null
    }

    fun iso(ms: Long): String = Instant.ofEpochMilli(ms).toString()

    fun card(id: Int, item: AbsItem, progress: AbsProgress?): BookCard {
        val m = item.media.metadata
        val series = series(m)
        return BookCard(
            id = id,
            title = m.title,
            subtitle = m.subtitle,
            authors = m.authors.map { it.name }.filter { it.isNotBlank() }.ifEmpty { names(m.authorName) },
            narrators = m.narrators.filter { it.isNotBlank() }.ifEmpty { names(m.narratorName) },
            seriesName = series?.first,
            seriesIndex = series?.second?.let(::JsonPrimitive),
            readingProgress = progress?.let { (it.progress * 100).coerceIn(0.0, 100.0) },
            readStatus = if (progress?.isFinished == true) UserBookStatus("read") else null,
            addedAt = iso(item.addedAt),
            hasCover = item.media.coverPath != null,
            coverVersion = item.updatedAt.toString(),
        )
    }

    fun detail(id: Int, item: AbsItem): BookDetail {
        val m = item.media.metadata
        val series = series(m)
        return BookDetail(
            id = id,
            title = m.title,
            subtitle = m.subtitle,
            description = m.description,
            publisher = m.publisher,
            publishedYear = m.publishedYear?.toIntOrNull()?.takeIf { it in 1000..2999 },
            seriesName = series?.first,
            seriesIndex = series?.second?.let(::JsonPrimitive),
            hasCover = item.media.coverPath != null,
            coverVersion = item.updatedAt.toString(),
        )
    }

    /** The tracks in play order, each with where it starts in the book (seconds). */
    fun tracks(item: AbsItem): List<Pair<AbsTrack, Double>> {
        val source = item.media.tracks.ifEmpty { item.media.audioFiles.filter { !it.exclude } }.sortedBy { it.index }
        var t = 0.0
        return source.map { tr -> val start = tr.startOffset ?: t; t = start + tr.duration; tr to start }
    }

    fun assetId(track: AbsTrack): String = track.ino ?: "track${track.index}"

    fun manifest(id: Int, item: AbsItem): AudiobookManifest {
        val tracks = tracks(item)
        val assets = tracks.mapIndexed { i, (tr, _) ->
            val meta = tr.metadata
            val format = meta?.ext?.removePrefix(".")?.lowercase()?.takeIf { it.isNotBlank() }
                ?: tr.mimeType?.substringAfter('/')?.let { if (it == "mpeg") "mp3" else it } ?: "mp3"
            ManifestAsset(
                assetId = assetId(tr),
                fileId = tr.index,
                sequence = i,
                format = format,
                durationMs = (tr.duration * 1000).roundToLong(),
                sizeBytes = meta?.size,
                etag = "${meta?.size ?: 0}-${meta?.mtimeMs ?: 0}",
            )
        }
        val starts = tracks.map { (it.second * 1000).roundToLong() }
        fun assetAt(ms: Long): Int = starts.indexOfLast { it <= ms }.coerceAtLeast(0)
        val total = (item.media.duration * 1000).roundToLong().takeIf { it > 0 } ?: assets.sumOf { it.durationMs ?: 0 }
        val chapters = item.media.chapters.sortedBy { it.start }.mapIndexed { i, c ->
            val start = (c.start * 1000).roundToLong()
            val a = assetAt(start)
            ManifestChapter(
                id = c.id.toString(),
                title = c.title.ifBlank { "Chapter ${i + 1}" },
                assetId = assets.getOrNull(a)?.assetId.orEmpty(),
                sequence = i,
                startMs = start,
                endMs = (c.end * 1000).roundToLong().coerceAtLeast(start),
                assetOffsetMs = start - (starts.getOrNull(a) ?: 0L),
            )
        }.ifEmpty {
            // No chapters: each file is one, as BookOrbit does.
            if (assets.size < 2) emptyList() else assets.mapIndexed { i, a ->
                val file = tracks[i].first.metadata?.filename?.substringBeforeLast('.')
                ManifestChapter("file$i", file ?: "Part ${i + 1}", a.assetId, i, starts[i], starts[i] + (a.durationMs ?: 0), 0)
            }
        }
        val m = item.media.metadata
        return AudiobookManifest(
            // Changes only when the audio itself does (not on metadata edits), so saved positions stay valid.
            revision = assets.joinToString("|") { "${it.assetId}:${it.etag}:${it.durationMs}" }.hashCode().toUInt().toString(16),
            book = ManifestBook(
                id = id,
                title = m.title.orEmpty(),
                authors = m.authors.map { it.name }.ifEmpty { names(m.authorName) },
                narrators = m.narrators.ifEmpty { names(m.narratorName) },
                hasCover = item.media.coverPath != null,
            ),
            assets = assets,
            chapters = chapters,
            totalDurationMs = total,
        )
    }

    /** The book's detail page in Audiobookshelf's web app. */
    fun bookWebUrl(baseUrl: String, itemId: String): String = "${baseUrl.trimEnd('/')}/item/$itemId"

    /** The server's position as Ohrbit's per-file state; null if the book has no audio. */
    fun playbackState(p: AbsProgress, manifest: AudiobookManifest): PlaybackState? {
        val timeline = BookTimeline(manifest)
        if (timeline.assets.isEmpty()) return null
        val (idx, local) = timeline.toLocal((p.currentTime * 1000).roundToLong())
        return PlaybackState(
            assetId = timeline.assets[idx].assetId,
            positionMs = local,
            percentage = p.progress * 100,
            completed = p.isFinished,
            capturedAt = iso(p.lastUpdate),
            revision = (p.lastUpdate / 1000).toInt(),
            manifestRevision = manifest.revision,
        )
    }
}

/**
 * Evaluates Ohrbit's BookOrbit-shaped [BookQuery] (filter tree, sort, page, search) against the
 * whole catalogue in memory, since Audiobookshelf's and Grimmory's own filters work differently.
 */
object AbsQuery {
    data class Entry(val card: BookCard, val lastUpdate: Long, val inProgress: Boolean, val started: Boolean)

    fun entry(card: BookCard, p: AbsProgress?): Entry {
        val finished = card.isFinished
        val started = p != null && (p.currentTime > 0 || p.progress > 0 || p.isFinished)
        return Entry(card, p?.lastUpdate ?: 0, started && !finished, started)
    }

    fun run(all: List<Entry>, query: BookQuery): BooksPage {
        val q = query.q?.trim()?.lowercase().orEmpty()
        val matched = all.filter { e -> query.filter?.let { matches(it, e) } ?: true }
            .filter { e ->
                q.isEmpty() || listOfNotNull(e.card.title, e.card.subtitle, e.card.seriesName).plus(e.card.authors).plus(e.card.narrators)
                    .any { it.lowercase().contains(q) }
            }
        val sorted = matched.sortedWith(comparator(query.sort))
        val size = query.pagination.size.coerceAtLeast(1)
        val page = query.pagination.page.coerceAtLeast(0)
        return BooksPage(sorted.drop(page * size).take(size).map { it.card }, matched.size, page, size)
    }

    fun matches(f: QueryFilter, e: Entry): Boolean = when (f) {
        is RuleGroup -> if (f.join.equals("OR", true)) f.rules.any { matches(it, e) } else f.rules.all { matches(it, e) }
        is Rule -> when (f.field) {
            "format" -> true // the catalogue only holds books with audio
            "readProgress" -> when (f.operator) {
                "isInProgress" -> e.started && (e.card.readingProgress ?: 0.0) < 99.5 && e.card.readStatus?.status != "read"
                "isUnread" -> !e.started
                "isFinished" -> (e.card.readingProgress ?: 0.0) >= 99.5 || e.card.readStatus?.status == "read"
                else -> true
            }
            "readStatus" -> {
                val read = e.card.readStatus?.status == "read"
                val wantsRead = f.value.orEmpty().contains("read")
                when (f.operator) {
                    "includesAny" -> wantsRead && read
                    "excludesAll" -> !(wantsRead && read)
                    else -> true
                }
            }
            else -> true
        }
    }

    private fun comparator(specs: List<SortSpec>): Comparator<Entry> {
        val parts = specs.map { s ->
            val c: Comparator<Entry> = when (s.field) {
                "lastReadAt" -> compareBy { it.lastUpdate }
                "addedAt" -> compareBy { it.card.addedAt }
                "author" -> compareBy { it.card.authorLine.lowercase() }
                else -> compareBy { it.card.displayTitle.lowercase() }
            }
            if (s.dir.equals("desc", true)) c.reversed() else c
        }
        return parts.reduceOrNull { a, b -> a.then(b) } ?: compareBy { it.card.displayTitle.lowercase() }
    }
}

/**
 * Gives a server's string ids stable [Int] ids, so the rest of the app (downloads, progress,
 * navigation) keeps using the ids it always has. Persisted, so ids never change for a book.
 */
class IdMap(private val file: File) {
    private val toInt = HashMap<String, Int>()
    private val toKey = HashMap<Int, String>()

    init {
        runCatching { AppJson.decodeFromString(SERIALIZER, file.readText()) }.getOrNull()?.forEach { (k, v) -> toInt[k] = v; toKey[v] = k }
    }

    @Synchronized fun idOf(key: String): Int = idsOf(listOf(key)).getValue(key)

    /** Ids for [keys], assigning new ones as needed with one write. */
    @Synchronized fun idsOf(keys: Collection<String>): Map<String, Int> {
        var next = (toKey.keys.maxOrNull() ?: 0) + 1
        var added = false
        for (k in keys) if (k !in toInt) { toInt[k] = next; toKey[next] = k; next++; added = true }
        if (added) save()
        return keys.associateWith { toInt.getValue(it) }
    }

    @Synchronized fun keyOf(id: Int): String? = toKey[id]

    private fun save() {
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(AppJson.encodeToString(SERIALIZER, toInt))
        if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
    }

    private companion object {
        val SERIALIZER = MapSerializer(String.serializer(), Int.serializer())
    }
}

// --- The client ---------------------------------------------------------------------------------

private val JSON = "application/json".toMediaType()

/** Audiobookshelf's API, mapped onto Ohrbit's models. Book ids are mapped with [ids]. */
class AudiobookshelfApi(
    private val clients: HttpClients,
    private val sessions: SessionStore,
    private val ids: IdMap,
) : BackendApi {
    override val provider = Provider.Audiobookshelf

    private val session: Session get() = sessions.sessionFor(provider) ?: throw ApiException(401, "Not signed in")

    private class Catalogue(val items: List<AbsItem>, val at: Long)
    private class Progress(val byItem: Map<String, AbsProgress>, val at: Long)

    private val lock = Mutex()
    @Volatile private var catalogue: Catalogue? = null
    @Volatile private var progress: Progress? = null
    private val manifests = java.util.concurrent.ConcurrentHashMap<Int, AudiobookManifest>()

    override fun refreshTokensBlocking(session: Session): Pair<String, String?> {
        // A single long-lived token (older servers, or no refresh token issued) can't be refreshed.
        if (session.refreshToken.isBlank()) throw ApiException(401, "Session expired")
        val req = Request.Builder()
            .url(session.baseUrl + "/auth/refresh")
            .header("x-refresh-token", session.refreshToken)
            .post(ByteArray(0).toRequestBody(null))
            .build()
        return clients.plain.newCall(req).execute().use { resp ->
            val text = resp.body.string()
            if (!resp.isSuccessful) throw ApiException(resp.code, "HTTP ${resp.code}")
            val user = AppJson.decodeFromString(AbsLoginResponse.serializer(), text).user
            val access = user.accessToken ?: user.token ?: throw ApiException(500, "No token in refresh response")
            access to (user.refreshToken ?: session.refreshToken)
        }
    }

    override suspend fun serverInfo(baseUrl: String): ServerInfo = withContext(Dispatchers.IO) {
        val req = Request.Builder().url("$baseUrl/status").header("Accept", "application/json").build()
        val status = clients.probe.newCall(req).await().use { resp ->
            val text = resp.body.string()
            if (!resp.isSuccessful) throw ApiException(resp.code, "HTTP ${resp.code}")
            AppJson.decodeFromString(AbsStatus.serializer(), text)
        }
        if (status.app != null && status.app != "audiobookshelf") throw ApiException(404, "Not Audiobookshelf")
        if (status.serverVersion == null && status.app == null) throw ApiException(404, "Not Audiobookshelf")
        ServerInfo(
            options = LoginOptions(passwordLoginEnabled = "local" in status.authMethods),
            needsSetup = !status.isInit,
            version = status.serverVersion,
        )
    }

    override suspend fun signIn(baseUrl: String, username: String, password: String): SignIn = withContext(Dispatchers.IO) {
        val body = """{"username":${JsonPrimitive(username.trim())},"password":${JsonPrimitive(password)}}"""
        val req = Request.Builder().url("$baseUrl/login")
            .header("x-return-tokens", "true")
            .post(body.toRequestBody(JSON)).build()
        val user = clients.plain.newCall(req).await().use { resp ->
            val text = resp.body.string()
            // Audiobookshelf answers a wrong password with a plain-text 401.
            if (!resp.isSuccessful) throw ApiException(resp.code, text.takeIf { it.length in 1..200 && !it.startsWith("<") } ?: "HTTP ${resp.code}")
            AppJson.decodeFromString(AbsLoginResponse.serializer(), text).user
        }
        val access = user.accessToken ?: user.token ?: throw ApiException(500, "The server didn't issue a token.")
        val name = user.username.ifBlank { username.trim() }
        SignIn(Session(baseUrl, name, name, access, if (user.accessToken != null) user.refreshToken.orEmpty() else "", provider))
    }

    override suspend fun logout() {
        val s = sessions.sessionFor(provider) ?: return
        runCatching {
            withContext(Dispatchers.IO) {
                val req = Request.Builder().url(s.baseUrl + "/logout")
                    .header("Authorization", "Bearer ${s.accessToken}")
                    .apply { if (s.refreshToken.isNotBlank()) header("x-refresh-token", s.refreshToken) }
                    .post(ByteArray(0).toRequestBody(null)).build()
                clients.plain.newCall(req).execute().close()
            }
        }
        catalogue = null; progress = null; manifests.clear()
    }

    // --- Catalogue ---

    private suspend fun items(): List<AbsItem> {
        catalogue?.takeIf { now() - it.at < CATALOGUE_TTL }?.let { return it.items }
        return lock.withLock {
            catalogue?.takeIf { now() - it.at < CATALOGUE_TTL }?.let { return@withLock it.items }
            val libs = get("/api/libraries", AbsLibraries.serializer()).libraries.filter { it.mediaType == "book" }
            val all = libs.flatMap { get("/api/libraries/${it.id}/items?limit=0", AbsItemsPage.serializer()).results }.filter(AbsMapping::hasAudio)
            ids.idsOf(all.map { it.id })
            catalogue = Catalogue(all, now())
            all
        }
    }

    private suspend fun progressMap(): Map<String, AbsProgress> {
        progress?.takeIf { now() - it.at < PROGRESS_TTL }?.let { return it.byItem }
        val me = get("/api/me", AbsUser.serializer())
        val map = me.mediaProgress.filter { it.episodeId == null }.associateBy { it.libraryItemId }
        progress = Progress(map, now())
        return map
    }

    override suspend fun queryBooks(query: BookQuery): BooksPage {
        val items = items()
        val prog = progressMap()
        val idMap = ids.idsOf(items.map { it.id })
        // Filtering and sorting the whole catalogue happens here, not on the server: keep it off the main thread.
        return withContext(Dispatchers.Default) {
            val entries = items.map { item ->
                val p = prog[item.id]
                AbsQuery.entry(AbsMapping.card(idMap.getValue(item.id), item, p), p)
            }
            AbsQuery.run(entries, query)
        }
    }

    private fun key(id: Int): String = ids.keyOf(id) ?: throw ApiException(404, "Unknown book")

    private suspend fun item(id: Int): AbsItem = get("/api/items/${key(id)}?expanded=1", AbsItem.serializer())

    override suspend fun bookDetail(id: Int): BookDetail = AbsMapping.detail(id, item(id))

    override suspend fun manifest(bookId: Int): AudiobookManifest =
        AlternativeFormats.pickSmallest(AbsMapping.manifest(bookId, item(bookId))).also { manifests[bookId] = it }

    private suspend fun manifestFor(bookId: Int): AudiobookManifest = manifests[bookId] ?: manifest(bookId)

    // --- Progress ---

    private suspend fun serverProgress(bookId: Int): AbsProgress? = try {
        get("/api/me/progress/${key(bookId)}", AbsProgress.serializer())
    } catch (e: ApiException) {
        if (e.code == 404) null else throw e
    }

    override suspend fun playbackState(bookId: Int): PlaybackState? {
        val p = serverProgress(bookId) ?: return null
        if (p.currentTime <= 0 && !p.isFinished) return null
        return AbsMapping.playbackState(p, manifestFor(bookId))
    }

    override suspend fun putPlaybackState(bookId: Int, state: PutPlaybackState): PlaybackState {
        val manifest = manifestFor(bookId)
        if (state.manifestRevision != manifest.revision) throw ApiException(412, "The book's files changed")
        val timeline = BookTimeline(manifest)
        val idx = timeline.indexOfAsset(state.assetId)
        if (idx < 0) throw ApiException(412, "The book's files changed")
        val globalMs = timeline.toGlobal(idx, state.positionMs)
        val total = timeline.totalMs.coerceAtLeast(1)
        val fraction = (globalMs.toDouble() / total).coerceIn(0.0, 1.0)
        val finished = total - globalMs < FINISHED_WITHIN_MS
        val at = ProgressMerge.parseInstant(state.capturedAt).takeIf { it > 0 } ?: now()
        // Audiobookshelf saves whatever it is sent, so a device that missed newer progress would
        // drag it back: refuse like BookOrbit does when the server moved past the revision this save is based on.
        val before = serverProgress(bookId)
        val current = before?.takeIf { it.currentTime > 0 || it.isFinished }?.let { (it.lastUpdate / 1000).toInt() } ?: 0
        if (current != state.baseRevision) throw ApiException(409, "Progress changed on the server")
        val itemKey = key(bookId)
        val cached = before ?: progress?.byItem?.get(itemKey)
        // Send isFinished:true at the end, and isFinished:false only when restarting a book that
        // was already finished before this position was captured; omit it otherwise so a stale
        // queued offline push doesn't un-finish a book marked finished on another device.
        val includeFinished = finished || (cached?.isFinished == true && cached.lastUpdate < at)
        val finishedJson = if (includeFinished) ""","isFinished":$finished""" else ""
        val body = """{"currentTime":${globalMs / 1000.0},"duration":${total / 1000.0},"progress":$fraction$finishedJson}"""
        send("PATCH", "/api/me/progress/$itemKey", body)
        // The revision is the server's own time of this save, which the next sync will compare against.
        val saved = try { serverProgress(bookId) } catch (e: java.io.IOException) { null }
        // Update this one book in the cached progress rather than dropping it all: the next library
        // query would otherwise download every book's progress again.
        progress = if (saved != null) progress?.let { Progress(it.byItem + (itemKey to saved), it.at) } else null
        val savedAt = saved?.lastUpdate ?: at
        return PlaybackState(state.assetId, state.positionMs, fraction * 100, finished, AbsMapping.iso(savedAt), (savedAt / 1000).toInt(), manifest.revision)
    }

    override suspend fun setReadStatus(bookId: Int, status: String) {
        send("PATCH", "/api/me/progress/${key(bookId)}", """{"isFinished":${status == "read"}}""")
        progress = null
    }

    override suspend fun resetReadingState(bookId: Int) {
        serverProgress(bookId)?.let { send("DELETE", "/api/me/progress/${it.id}", null) }
        progress = null
    }

    // --- Not supported by Audiobookshelf ---

    override suspend fun mediaOverlay(bookId: Int, fileId: Int): OverlayPlaylist = throw ApiException(404, "No read-along on Audiobookshelf")
    override suspend fun epubText(bookId: Int, fileId: Int, href: String): String = throw ApiException(404, "No read-along on Audiobookshelf")

    // --- URLs ---

    override fun assetUrl(baseUrl: String, bookId: Int, assetId: String): String = "$baseUrl/api/items/${ids.keyOf(bookId)}/file/$assetId"

    override fun coverUrl(bookId: Int, version: String, thumbnail: Boolean): String? {
        val s = sessions.sessionFor(provider) ?: return null
        val key = ids.keyOf(bookId) ?: return null
        val size = if (thumbnail) "&width=400&format=webp" else ""
        return "${s.baseUrl}/api/items/$key/cover?ts=${java.net.URLEncoder.encode(version, "UTF-8")}$size"
    }

    override fun bookWebUrl(bookId: Int): String? {
        val s = sessions.sessionFor(provider) ?: return null
        val key = ids.keyOf(bookId) ?: return null
        return AbsMapping.bookWebUrl(s.baseUrl, key)
    }

    // --- HTTP ---

    /** Parsed off the main thread: catalogue responses can be large. */
    private suspend fun <T> get(path: String, serializer: KSerializer<T>): T {
        val text = send("GET", path, null)
        return withContext(Dispatchers.Default) { AppJson.decodeFromString(serializer, text) }
    }

    private suspend fun send(method: String, path: String, json: String?): String = withContext(Dispatchers.IO) {
        val body = json?.toRequestBody(JSON) ?: if (method == "GET") null else ByteArray(0).toRequestBody(null)
        val req = Request.Builder().url(session.baseUrl + path).method(method, body).build()
        clients.authed.newCall(req).await().use { resp ->
            val text = resp.body.string()
            if (!resp.isSuccessful) throw ApiException(resp.code, text.takeIf { it.length in 1..200 && !it.startsWith("<") } ?: "HTTP ${resp.code}")
            text
        }
    }

    private fun now() = System.currentTimeMillis()

    private companion object {
        const val CATALOGUE_TTL = 60_000L
        const val PROGRESS_TTL = 5_000L
        /** Within this much of the end, a book counts as listened to (as Audiobookshelf's own apps do). */
        const val FINISHED_WITHIN_MS = 5_000L
    }
}

