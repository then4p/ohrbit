package com.ohrbit.app.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import kotlin.math.roundToLong

// --- Wire types (Grimmory 3.x, /api/v1). Only what Ohrbit reads; unknown fields are ignored. -----

@Serializable
data class GrimmoryTokens(
    val accessToken: String,
    val refreshToken: String? = null,
    val isDefaultPassword: Boolean = false,
)

@Serializable
data class GrimmoryBook(
    val id: Long,
    val title: String? = null,
    val addedOn: String? = null,
    val lastReadTime: String? = null,
    val readStatus: String? = null,
    val primaryFile: GrimmoryFile? = null,
    val alternativeFormats: List<GrimmoryFile> = emptyList(),
    val metadata: GrimmoryMetadata = GrimmoryMetadata(),
    val audiobookProgress: GrimmoryProgress? = null,
)

@Serializable
data class GrimmoryFile(
    val id: Long = 0,
    val bookType: String? = null,
    val extension: String? = null,
    val fileName: String? = null,
    val fileSizeKb: Long? = null,
)

@Serializable
data class GrimmoryMetadata(
    val title: String? = null,
    val subtitle: String? = null,
    val publisher: String? = null,
    val publishedDate: String? = null,
    val description: String? = null,
    val seriesName: String? = null,
    val seriesNumber: Double? = null,
    val narrator: String? = null,
    val authors: List<String> = emptyList(),
    val audiobookCoverUpdatedOn: String? = null,
)

@Serializable
data class GrimmoryProgress(
    /** From the start of the book, or for a book made of several files, from the start of [trackIndex]. */
    val positionMs: Long? = null,
    val trackIndex: Int? = null,
    val trackPositionMs: Long? = null,
    /** 0–100. */
    val percentage: Double? = null,
)

/** `GET /audiobooks/{id}/info`: a single file has chapters; a folder of files has tracks. */
@Serializable
data class GrimmoryAudioInfo(
    val bookId: Long = 0,
    val bookFileId: Long = 0,
    /** Read from the audio file's own tags; Grimmory leaves an Opus book's metadata authors empty. */
    val author: String? = null,
    val durationMs: Long? = null,
    val totalSizeBytes: Long? = null,
    val folderBased: Boolean = false,
    val chapters: List<GrimmoryChapter>? = null,
    val tracks: List<GrimmoryTrack>? = null,
)

@Serializable
data class GrimmoryChapter(
    val index: Int = 0,
    val title: String? = null,
    val startTimeMs: Long = 0,
    val endTimeMs: Long = 0,
)

@Serializable
data class GrimmoryTrack(
    val index: Int = 0,
    val fileName: String? = null,
    val title: String? = null,
    val durationMs: Long = 0,
    val fileSizeBytes: Long? = null,
    val cumulativeStartMs: Long? = null,
)

// --- Mapping onto Ohrbit's models (pure, so it can be unit tested) -------------------------------

object GrimmoryMapping {
    const val AUDIOBOOK = "AUDIOBOOK"
    /** The asset id of a book that is one audio file. Books made of several files use "track{index}". */
    const val SINGLE_FILE = "file"

    /** The book's audiobook file: its main file, or an audiobook kept alongside an ebook. */
    fun audioFile(book: GrimmoryBook): GrimmoryFile? =
        book.primaryFile?.takeIf { it.bookType == AUDIOBOOK } ?: book.alternativeFormats.firstOrNull { it.bookType == AUDIOBOOK }

    fun hasAudio(book: GrimmoryBook) = audioFile(book) != null

    fun names(joined: String?): List<String> = joined.orEmpty().split(",", ";", " & ").map { it.trim() }.filter { it.isNotEmpty() }

    /** 1.0 → "1", 2.5 → "2.5", as people write series positions. */
    fun seriesIndex(n: Double?): String? = when {
        n == null || n.isNaN() -> null
        n == Math.floor(n) && !n.isInfinite() -> n.toLong().toString()
        else -> n.toString()
    }

    /** Grimmory's read statuses as Ohrbit's ("read", "reading", "unread"); null when unset. */
    fun status(s: String?): String? = when (s) {
        "READ" -> "read"
        "READING", "RE_READING", "PARTIALLY_READ", "PAUSED" -> "reading"
        "UNREAD" -> "unread"
        else -> null
    }

    fun title(book: GrimmoryBook): String? = book.metadata.title?.takeIf { it.isNotBlank() } ?: book.title

    fun hasCover(book: GrimmoryBook) = book.metadata.audiobookCoverUpdatedOn != null

    fun card(book: GrimmoryBook): BookCard {
        val m = book.metadata
        val series = m.seriesName?.takeIf { it.isNotBlank() }
        return BookCard(
            id = book.id.toInt(),
            title = title(book),
            subtitle = m.subtitle,
            authors = m.authors.filter { it.isNotBlank() },
            narrators = names(m.narrator),
            seriesName = series,
            seriesIndex = series?.let { seriesIndex(m.seriesNumber) }?.let(::JsonPrimitive),
            readingProgress = book.audiobookProgress?.percentage?.coerceIn(0.0, 100.0),
            readStatus = status(book.readStatus)?.let(::UserBookStatus),
            addedAt = book.addedOn.orEmpty(),
            hasCover = hasCover(book),
            coverVersion = m.audiobookCoverUpdatedOn.orEmpty(),
        )
    }

    /** A book's place in the in-memory query: started, in progress, and when it was last played. */
    fun entry(book: GrimmoryBook): AbsQuery.Entry {
        val card = card(book)
        val p = book.audiobookProgress
        val started = (p?.positionMs ?: 0) > 0 || (p?.trackIndex ?: 0) > 0 || (p?.percentage ?: 0.0) > 0 || book.readStatus == "READ"
        return AbsQuery.Entry(card, ProgressMerge.parseInstant(book.lastReadTime.orEmpty()), started && !card.isFinished, started)
    }

    fun detail(book: GrimmoryBook): BookDetail {
        val m = book.metadata
        val series = m.seriesName?.takeIf { it.isNotBlank() }
        return BookDetail(
            id = book.id.toInt(),
            title = title(book),
            subtitle = m.subtitle,
            description = m.description,
            publisher = m.publisher,
            publishedYear = m.publishedDate?.take(4)?.toIntOrNull()?.takeIf { it in 1000..2999 },
            seriesName = series,
            seriesIndex = series?.let { seriesIndex(m.seriesNumber) }?.let(::JsonPrimitive),
            hasCover = hasCover(book),
            coverVersion = m.audiobookCoverUpdatedOn.orEmpty(),
        )
    }

    private fun ext(name: String?): String? = name?.substringAfterLast('.', "")?.lowercase()?.takeIf { it.isNotBlank() }

    fun manifest(book: GrimmoryBook, info: GrimmoryAudioInfo): AudiobookManifest {
        val file = audioFile(book)
        val tracks = info.tracks.orEmpty().sortedBy { it.index }
        val assets = if (tracks.isNotEmpty()) {
            tracks.mapIndexed { i, t ->
                ManifestAsset(
                    assetId = "track${t.index}",
                    fileId = t.index,
                    sequence = i,
                    format = ext(t.fileName) ?: file?.extension?.lowercase() ?: "mp3",
                    durationMs = t.durationMs,
                    sizeBytes = t.fileSizeBytes,
                    etag = "${info.bookFileId}-${t.fileSizeBytes ?: 0}-${t.durationMs}",
                )
            }
        } else {
            listOf(
                ManifestAsset(
                    assetId = SINGLE_FILE,
                    fileId = info.bookFileId.toInt(),
                    sequence = 0,
                    format = file?.extension?.lowercase() ?: ext(file?.fileName) ?: "m4b",
                    durationMs = info.durationMs,
                    sizeBytes = info.totalSizeBytes ?: file?.fileSizeKb?.times(1024),
                    etag = "${info.bookFileId}-${info.totalSizeBytes ?: 0}-${info.durationMs ?: 0}",
                )
            )
        }
        val starts = if (tracks.isNotEmpty()) {
            var t = 0L
            tracks.map { tr -> (tr.cumulativeStartMs ?: t).also { t = it + tr.durationMs } }
        } else listOf(0L)
        fun assetAt(ms: Long): Int = starts.indexOfLast { it <= ms }.coerceAtLeast(0)
        val total = info.durationMs?.takeIf { it > 0 } ?: assets.sumOf { it.durationMs ?: 0 }
        val chapters = info.chapters.orEmpty().sortedBy { it.startTimeMs }.mapIndexed { i, c ->
            val a = assetAt(c.startTimeMs)
            ManifestChapter(
                id = c.index.toString(),
                title = c.title?.takeIf { it.isNotBlank() } ?: "Chapter ${i + 1}",
                assetId = assets[a].assetId,
                sequence = i,
                startMs = c.startTimeMs,
                endMs = c.endTimeMs.coerceAtLeast(c.startTimeMs),
                assetOffsetMs = c.startTimeMs - starts[a],
            )
        }.ifEmpty {
            // No chapters: each file is one, as BookOrbit does.
            if (tracks.size < 2) emptyList() else tracks.mapIndexed { i, t ->
                val name = t.title?.takeIf { it.isNotBlank() } ?: t.fileName?.substringBeforeLast('.') ?: "Part ${i + 1}"
                ManifestChapter("track${t.index}", name, assets[i].assetId, i, starts[i], starts[i] + t.durationMs, 0)
            }
        }
        val m = book.metadata
        return AudiobookManifest(
            // Changes only when the audio itself does (not on metadata edits), so saved positions stay valid.
            revision = assets.joinToString("|") { "${it.assetId}:${it.etag}" }.hashCode().toUInt().toString(16),
            book = ManifestBook(
                id = book.id.toInt(),
                title = title(book).orEmpty(),
                authors = m.authors.filter { it.isNotBlank() }.ifEmpty { names(info.author) },
                narrators = names(m.narrator),
                hasCover = hasCover(book),
            ),
            assets = assets,
            chapters = chapters,
            totalDurationMs = total,
        )
    }

    /** The book's detail page in Grimmory's web app. */
    fun bookWebUrl(baseUrl: String, bookId: Int): String = "${baseUrl.trimEnd('/')}/book/$bookId"

    /**
     * When a token becomes valid ("nbf", in epoch seconds), or null. Grimmory's refresh tokens only
     * work from two minutes after they are issued.
     */
    fun notBefore(jwt: String): Long? = runCatching {
        val payload = String(java.util.Base64.getUrlDecoder().decode(jwt.split('.')[1].trimEnd('=')))
        (AppJson.parseToJsonElement(payload).jsonObject["nbf"] as? JsonPrimitive)?.contentOrNull?.toLongOrNull()
    }.getOrNull()

    /** Whether the manifest is one file per track, where Grimmory keeps positions per track. */
    private fun perTrack(manifest: AudiobookManifest) = manifest.assets.firstOrNull()?.assetId != SINGLE_FILE

    /** The server's position as Ohrbit's per-file state; null if the book was never played. */
    fun playbackState(book: GrimmoryBook, manifest: AudiobookManifest): PlaybackState? {
        val p = book.audiobookProgress
        val finished = book.readStatus == "READ"
        if ((p == null || ((p.positionMs ?: 0) <= 0 && (p.trackIndex ?: 0) <= 0)) && !finished) return null
        val timeline = BookTimeline(manifest)
        if (timeline.assets.isEmpty()) return null
        val (idx, local) = if (p == null) {
            timeline.toLocal(timeline.totalMs)
        } else if (perTrack(manifest)) {
            val i = timeline.indexOfAsset("track${p.trackIndex ?: 0}").coerceAtLeast(0)
            i to (p.trackPositionMs ?: p.positionMs ?: 0).coerceIn(0, timeline.durations[i].takeIf { it > 0 } ?: Long.MAX_VALUE)
        } else {
            timeline.toLocal(p.positionMs ?: 0)
        }
        val at = ProgressMerge.parseInstant(book.lastReadTime.orEmpty())
        return PlaybackState(
            assetId = timeline.assets[idx].assetId,
            positionMs = local,
            percentage = p?.percentage ?: if (finished) 100.0 else 0.0,
            completed = finished,
            capturedAt = book.lastReadTime ?: AbsMapping.iso(0),
            revision = (at / 1000).toInt(),
            manifestRevision = manifest.revision,
        )
    }

    /**
     * The body of `POST /books/progress`, as Grimmory's own player sends it: a book made of several
     * files saves the track and the position in it; a single file saves the position in the book.
     */
    fun progressBody(bookId: Long, fileId: Long, manifest: AudiobookManifest, assetIndex: Int, positionMs: Long, percentage: Double): String {
        val pct = percentage.coerceIn(0.0, 100.0)
        val perTrack = perTrack(manifest)
        val timeline = BookTimeline(manifest)
        val position = if (perTrack) positionMs else timeline.toGlobal(assetIndex, positionMs)
        val track = if (perTrack) manifest.assets.sortedBy { it.sequence }[assetIndex].fileId else null
        return buildString {
            append("""{"bookId":$bookId,"audiobookProgress":{"positionMs":$position""")
            if (track != null) append(""","trackIndex":$track""")
            append(""","percentage":$pct},"fileProgress":{"bookFileId":$fileId,"positionData":"$position"""")
            if (track != null) append(""","positionHref":"$track"""")
            append(""","progressPercent":$pct}}""")
        }
    }
}

// --- The client ---------------------------------------------------------------------------------

private val JSON = "application/json".toMediaType()

/** Grimmory's API, mapped onto Ohrbit's models. Grimmory's book ids are used as they are. */
class GrimmoryApi(private val clients: HttpClients, private val sessions: SessionStore) : BackendApi {
    override val provider = Provider.Grimmory

    private val session: Session get() = sessions.sessionFor(provider) ?: throw ApiException(401, "Not signed in")

    private class Catalogue(val books: List<GrimmoryBook>, val at: Long)

    private val lock = Mutex()
    @Volatile private var catalogue: Catalogue? = null
    private val manifests = java.util.concurrent.ConcurrentHashMap<Int, AudiobookManifest>()
    private val infos = java.util.concurrent.ConcurrentHashMap<Int, GrimmoryAudioInfo>()

    override fun refreshTokensBlocking(session: Session): Pair<String, String?> {
        if (session.refreshToken.isBlank()) throw ApiException(401, "Session expired")
        val body = """{"refreshToken":${JsonPrimitive(session.refreshToken)}}"""
        val req = Request.Builder().url(session.baseUrl + API_PREFIX + "/auth/refresh").post(body.toRequestBody(JSON)).build()
        return clients.plain.newCall(req).execute().use { resp ->
            val text = resp.body.string()
            if (!resp.isSuccessful) {
                // Refused only because the refresh token isn't valid yet: try again later rather
                // than signing out (the access token lasts two hours, so this is rare).
                val nbf = GrimmoryMapping.notBefore(session.refreshToken)
                if (nbf != null && nbf * 1000 > System.currentTimeMillis()) throw java.io.IOException("Refresh token not valid yet")
                throw apiError(resp.code, text)
            }
            val t = AppJson.decodeFromString(GrimmoryTokens.serializer(), text)
            t.accessToken to (t.refreshToken ?: session.refreshToken)
        }
    }

    override suspend fun serverInfo(baseUrl: String): ServerInfo = withContext(Dispatchers.IO) {
        // The health check is public and names the version; the public settings (with their OIDC
        // switch) tell Grimmory apart from other servers that happen to answer a health check.
        val health = getJson("$baseUrl$API_PREFIX/healthcheck")
        val data = health["data"] as? JsonObject
        if (data?.get("status") == null) throw ApiException(404, "Not Grimmory")
        val settings = getJson("$baseUrl$API_PREFIX/public-settings")
        if ("oidcEnabled" !in settings) throw ApiException(404, "Not Grimmory")
        val setupDone = runCatching { (getJson("$baseUrl$API_PREFIX/setup/status")["data"] as? JsonPrimitive)?.booleanOrNull }.getOrNull()
        ServerInfo(
            options = LoginOptions(passwordLoginEnabled = true),
            needsSetup = setupDone == false,
            version = (data["version"] as? JsonPrimitive)?.contentOrNull?.removePrefix("v"),
        )
    }

    private suspend fun getJson(url: String): JsonObject {
        val req = Request.Builder().url(url).header("Accept", "application/json").build()
        return clients.probe.newCall(req).await().use { resp ->
            val text = resp.body.string()
            if (!resp.isSuccessful) throw apiError(resp.code, text)
            AppJson.parseToJsonElement(text).jsonObject
        }
    }

    override suspend fun signIn(baseUrl: String, username: String, password: String): SignIn = withContext(Dispatchers.IO) {
        val name = username.trim()
        val body = """{"username":${JsonPrimitive(name)},"password":${JsonPrimitive(password)}}"""
        val req = Request.Builder().url("$baseUrl$API_PREFIX/auth/login").post(body.toRequestBody(JSON)).build()
        val tokens = clients.plain.newCall(req).await().use { resp ->
            val text = resp.body.string()
            if (!resp.isSuccessful) throw apiError(resp.code, text)
            AppJson.decodeFromString(GrimmoryTokens.serializer(), text)
        }
        SignIn(Session(baseUrl, name, name, tokens.accessToken, tokens.refreshToken.orEmpty(), provider))
    }

    override suspend fun logout() {
        val s = sessions.sessionFor(provider)
        if (s != null) runCatching {
            withContext(Dispatchers.IO) {
                // Revokes this device's refresh token.
                val body = """{"refreshToken":${JsonPrimitive(s.refreshToken)}}"""
                val req = Request.Builder().url(s.baseUrl + API_PREFIX + "/auth/logout")
                    .header("Authorization", "Bearer ${s.accessToken}")
                    .post(body.toRequestBody(JSON)).build()
                clients.plain.newCall(req).execute().close()
            }
        }
        catalogue = null; manifests.clear(); infos.clear()
    }

    // --- Catalogue ---

    private suspend fun books(): List<GrimmoryBook> {
        catalogue?.takeIf { now() - it.at < CATALOGUE_TTL }?.let { return it.books }
        return lock.withLock {
            catalogue?.takeIf { now() - it.at < CATALOGUE_TTL }?.let { return@withLock it.books }
            val all = get("/books", kotlinx.serialization.builtins.ListSerializer(GrimmoryBook.serializer())).filter(GrimmoryMapping::hasAudio)
            catalogue = Catalogue(all, now())
            all
        }
    }

    override suspend fun queryBooks(query: BookQuery): BooksPage {
        val books = books()
        // Filtering and sorting the whole catalogue happens here, not on the server: keep it off the main thread.
        return withContext(Dispatchers.Default) { AbsQuery.run(books.map(GrimmoryMapping::entry), query) }
    }

    private suspend fun book(id: Int): GrimmoryBook = get("/books/$id?withDescription=true", GrimmoryBook.serializer())

    /** The book without its description, for reading progress, which is done on every save. */
    private suspend fun progressOf(id: Int): GrimmoryBook = get("/books/$id", GrimmoryBook.serializer())

    override suspend fun bookDetail(id: Int): BookDetail = GrimmoryMapping.detail(book(id))

    private suspend fun info(bookId: Int): GrimmoryAudioInfo =
        get("/audiobooks/$bookId/info?bookType=${GrimmoryMapping.AUDIOBOOK}", GrimmoryAudioInfo.serializer()).also { infos[bookId] = it }

    override suspend fun manifest(bookId: Int): AudiobookManifest =
        AlternativeFormats.pickSmallest(GrimmoryMapping.manifest(book(bookId), info(bookId))).also { manifests[bookId] = it }

    private suspend fun manifestFor(bookId: Int): AudiobookManifest = manifests[bookId] ?: manifest(bookId)

    // --- Progress ---

    override suspend fun playbackState(bookId: Int): PlaybackState? =
        GrimmoryMapping.playbackState(progressOf(bookId), manifestFor(bookId))

    override suspend fun putPlaybackState(bookId: Int, state: PutPlaybackState): PlaybackState {
        val manifest = manifestFor(bookId)
        if (state.manifestRevision != manifest.revision) throw ApiException(412, "The book's files changed")
        val timeline = BookTimeline(manifest)
        val idx = timeline.indexOfAsset(state.assetId)
        if (idx < 0) throw ApiException(412, "The book's files changed")
        val globalMs = timeline.toGlobal(idx, state.positionMs)
        val total = timeline.totalMs.coerceAtLeast(1)
        val finished = total - globalMs < FINISHED_WITHIN_MS
        val pct = if (finished) 100.0 else (globalMs * 100.0 / total).coerceIn(0.0, 100.0)
        val fileId = (infos[bookId] ?: info(bookId)).bookFileId
        // Grimmory saves whatever it is sent, so a device that missed newer progress would drag it
        // back: refuse like BookOrbit does when the server moved past the revision this save is based on.
        val current = playbackState(bookId)?.revision ?: 0
        if (current != state.baseRevision) throw ApiException(409, "Progress changed on the server")
        send("POST", "/books/progress", GrimmoryMapping.progressBody(bookId.toLong(), fileId, manifest, idx, state.positionMs, pct))
        val saved = try { progressOf(bookId) } catch (e: java.io.IOException) { null }
        // Update this one book in the cached catalogue rather than dropping it: the next library
        // query would otherwise download the whole catalogue again.
        catalogue = if (saved != null) catalogue?.let { c -> Catalogue(c.books.map { if (it.id == saved.id) saved else it }, c.at) } else null
        // The revision is the server's own time of this save, which the next sync will compare against.
        saved?.let { GrimmoryMapping.playbackState(it, manifest) }?.let { return it.copy(assetId = state.assetId, positionMs = state.positionMs) }
        val at = ProgressMerge.parseInstant(state.capturedAt).takeIf { it > 0 } ?: now()
        return PlaybackState(state.assetId, state.positionMs, pct, finished, AbsMapping.iso(at), (at / 1000).toInt(), manifest.revision)
    }

    override suspend fun setReadStatus(bookId: Int, status: String) {
        val s = when (status) { "read" -> "READ"; "reading" -> "READING"; else -> "UNREAD" }
        send("POST", "/books/status", """{"bookIds":[$bookId],"status":"$s"}""")
        catalogue = null
    }

    override suspend fun resetReadingState(bookId: Int) {
        send("POST", "/books/reset-progress?type=BOOKLORE", "[$bookId]")
        catalogue = null
    }

    // --- Not supported by Grimmory ---

    override suspend fun mediaOverlay(bookId: Int, fileId: Int): OverlayPlaylist = throw ApiException(404, "No read-along on Grimmory")
    override suspend fun epubText(bookId: Int, fileId: Int, href: String): String = throw ApiException(404, "No read-along on Grimmory")

    // --- URLs ---

    override fun assetUrl(baseUrl: String, bookId: Int, assetId: String): String {
        val path = if (assetId.startsWith("track")) "track/${assetId.removePrefix("track")}/stream" else "stream"
        // Also picks the audiobook when it is kept next to an ebook as another format.
        return "$baseUrl$API_PREFIX/audiobooks/$bookId/$path?bookType=${GrimmoryMapping.AUDIOBOOK}"
    }

    override fun coverUrl(bookId: Int, version: String, thumbnail: Boolean): String? {
        val s = sessions.sessionFor(provider) ?: return null
        val kind = if (thumbnail) "audiobook-thumbnail" else "audiobook-cover"
        return "${s.baseUrl}$API_PREFIX/media/book/$bookId/$kind?v=${java.net.URLEncoder.encode(version, "UTF-8")}"
    }

    override fun bookWebUrl(bookId: Int): String? =
        sessions.sessionFor(provider)?.let { GrimmoryMapping.bookWebUrl(it.baseUrl, bookId) }

    // --- HTTP ---

    /** Parsed off the main thread: catalogue responses can be large. */
    private suspend fun <T> get(path: String, serializer: KSerializer<T>): T {
        val text = send("GET", path, null)
        return withContext(Dispatchers.Default) { AppJson.decodeFromString(serializer, text) }
    }

    private suspend fun send(method: String, path: String, json: String?): String = withContext(Dispatchers.IO) {
        val body = json?.toRequestBody(JSON) ?: if (method == "GET") null else ByteArray(0).toRequestBody(null)
        val req = Request.Builder().url(session.baseUrl + API_PREFIX + path).method(method, body).build()
        clients.authed.newCall(req).await().use { resp ->
            val text = resp.body.string()
            if (!resp.isSuccessful) throw apiError(resp.code, text)
            text
        }
    }

    private fun now() = System.currentTimeMillis()

    private companion object {
        /** Progress comes with the catalogue, so it is only kept briefly. */
        const val CATALOGUE_TTL = 5_000L
        /** Within this much of the end, a book counts as listened to. */
        const val FINISHED_WITHIN_MS = 5_000L
    }
}
