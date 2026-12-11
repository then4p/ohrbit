package com.ohrbit.app.data

import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

// Wire types for the BookOrbit REST API (/api/v1). Only the fields this app reads are declared;
// the JSON parser ignores the rest, so newer servers adding fields never break decoding.

@Serializable
data class LoginOptions(
    val passwordLoginEnabled: Boolean = true,
    val allowRegistration: Boolean = false,
    val oidcProviders: List<OidcProvider> = emptyList(),
)

@Serializable
data class OidcProvider(val slug: String, val displayName: String, val enabled: Boolean = true)

@Serializable
data class SetupStatus(val needsSetup: Boolean = false)

@Serializable
data class LoginRequest(
    val username: String,
    val password: String,
    val clientKind: String = "native",
    val deviceLabel: String,
)

@Serializable
data class RefreshRequest(val refreshToken: String)

@Serializable
data class AuthUser(
    val id: Int,
    val username: String,
    val name: String = "",
    val isDefaultPassword: Boolean = false,
)

@Serializable
data class NativeAuthResponse(
    val accessToken: String,
    val accessTokenExpiresAt: String,
    val refreshToken: String? = null,
    val refreshTokenExpiresAt: String? = null,
    val user: AuthUser? = null,
)

@Serializable
data class BookFileRef(val id: Int, val format: String? = null, val sizeBytes: Long? = null)

@Serializable
data class BookCard(
    val id: Int,
    val title: String? = null,
    val subtitle: String? = null,
    val authors: List<String> = emptyList(),
    val narrators: List<String> = emptyList(),
    val seriesName: String? = null,
    val seriesIndex: JsonElement? = null,
    val files: List<BookFileRef> = emptyList(),
    val readingProgress: Double? = null,
    val readStatus: UserBookStatus? = null,
    val addedAt: String = "",
    val hasCover: Boolean = false,
    val coverVersion: String = "",
) {
    val displayTitle: String get() = title?.takeIf { it.isNotBlank() } ?: "Untitled"
    val authorLine: String get() = authors.joinToString(", ")
    /** Marked read, or (with no status set) listened to the end. Marking a book not listened overrides its progress. */
    val isFinished: Boolean get() = when (readStatus?.status) {
        "read" -> true
        null -> (readingProgress ?: 0.0) >= 99.5
        else -> false
    }
}

@Serializable
data class UserBookStatus(val status: String? = null)

@Serializable
data class BooksPage(
    val items: List<BookCard> = emptyList(),
    val total: Int = 0,
    val page: Int = 0,
    val size: Int = 0,
)

@Serializable
data class BookDetail(
    val id: Int,
    val title: String? = null,
    val subtitle: String? = null,
    val description: String? = null,
    val publisher: String? = null,
    val publishedYear: Int? = null,
    val seriesName: String? = null,
    val seriesIndex: JsonElement? = null,
    val hasCover: Boolean = false,
    val coverVersion: String = "",
    val files: List<BookDetailFile> = emptyList(),
    /** Which file holds the read-along sync, when the server has matched one to the audio. */
    val readAloudSync: ReadAloudSync? = null,
    /** Other book records shown as the same title (for example the ebook kept in another library). */
    val linkedBooks: List<LinkedBook> = emptyList(),
)

@Serializable
data class ReadAloudSync(val overlayFileId: Int? = null, val state: String? = null)

@Serializable
data class LinkedBook(val bookId: Int, val formats: List<String> = emptyList())

@Serializable
data class BookDetailFile(
    val id: Int,
    val format: String? = null,
    val fileHash: String? = null,
    val contentVersion: String? = null,
    /** `{ "available": true, ... }` on current servers; read loosely so another shape can't break book details. */
    val mediaOverlay: JsonElement? = null,
) {
    /** What the server says about synced narration: true, false, or null when it doesn't say. */
    val overlayAvailable: Boolean? get() = when (val m = mediaOverlay) {
        null, JsonNull -> null
        is JsonObject -> (m["available"] as? JsonPrimitive)?.booleanOrNull
        is JsonPrimitive -> m.booleanOrNull
        else -> null
    }

    /** An EPUB 3 with narration synced to its text (a "read-along", for example made by Storyteller). */
    val isReadAlong: Boolean get() = format.equals("epub", ignoreCase = true) && overlayAvailable == true
}

// --- Read-along (EPUB 3 media overlays) ---------------------------------------------------------

/** The server's parsed media overlay: one item per narrated sentence, in reading order. */
@Serializable
data class OverlayPlaylist(
    val items: List<OverlayItem> = emptyList(),
    val sections: List<OverlaySection> = emptyList(),
)

@Serializable
data class OverlayItem(
    val sectionIndex: Int,
    val textHref: String,
    val textFragment: String? = null,
    val audioHref: String,
    val clipBeginSeconds: Double = 0.0,
    val clipEndSeconds: Double? = null,
)

@Serializable
data class OverlaySection(val index: Int, val href: String, val label: String? = null)

// --- Book queries -------------------------------------------------------------------------------

@Serializable
data class BookQuery(
    val filter: QueryFilter? = null,
    val sort: List<SortSpec>,
    val pagination: Pagination,
    val q: String? = null,
)

/** A BookOrbit filter tree node. Serialized with a "type" of "group" or "rule", as the server expects. */
@Serializable
sealed interface QueryFilter

@Serializable
@SerialName("group")
data class RuleGroup(
    val join: String = "AND",
    val rules: List<QueryFilter>,
) : QueryFilter

@Serializable
@SerialName("rule")
data class Rule(
    val field: String,
    val operator: String,
    val value: List<String>? = null,
) : QueryFilter

@Serializable
data class SortSpec(val field: String, val dir: String)

@Serializable
data class Pagination(val page: Int, val size: Int)

// --- Audiobook manifest & playback state --------------------------------------------------------

@Serializable
data class AudiobookManifest(
    val revision: String,
    val book: ManifestBook,
    val assets: List<ManifestAsset>,
    val chapters: List<ManifestChapter> = emptyList(),
    val totalDurationMs: Long = 0,
    /**
     * The server lists this book in more than one format and only the smallest is played (see
     * [AlternativeFormats]). The server then counts the book as twice as long, so its percentage
     * and its read-along sync are off, and Ohrbit tells it the right ones.
     */
    val alternativesDropped: Boolean = false,
)

@Serializable
data class ManifestBook(
    val id: Int,
    val title: String,
    val authors: List<String> = emptyList(),
    val narrators: List<String> = emptyList(),
    val hasCover: Boolean = false,
)

@Serializable
data class ManifestAsset(
    val assetId: String,
    val fileId: Int,
    val sequence: Int,
    val format: String,
    val durationMs: Long? = null,
    val sizeBytes: Long? = null,
    val etag: String,
) {
    /** Cache key: changes whenever the file's bytes change, so stale audio is never replayed. */
    val cacheKey: String get() = "asset:$assetId:$etag"
}

@Serializable
data class ManifestChapter(
    val id: String,
    val title: String,
    val assetId: String,
    val sequence: Int,
    val startMs: Long,
    val endMs: Long,
    val assetOffsetMs: Long,
)

@Serializable
data class PlaybackState(
    val assetId: String,
    val positionMs: Long,
    val percentage: Double = 0.0,
    val completed: Boolean = false,
    val capturedAt: String,
    val revision: Int,
    val manifestRevision: String,
)

/** Time spent listening to a book, for the server's listening stats and streaks. */
@Serializable
data class ListeningSession(
    /** Stays the same for checkpoints of one session; the server keeps the longest. */
    val sessionId: String,
    val bookId: Int,
    /** The server's id of the audio file the session started in. */
    val fileId: Int,
    /** Epoch millis. */
    val startedAt: Long,
    val endedAt: Long,
    /** Time actually spent playing. */
    val durationSeconds: Long,
    /** Change in the book's percentage over the session. */
    val progressDelta: Double? = null,
    /** The book's percentage (0–100) at the end. */
    val endProgress: Double? = null,
)

@Serializable
data class PutPlaybackState(
    val assetId: String,
    val positionMs: Long,
    val capturedAt: String,
    val operationId: String,
    val baseRevision: Int,
    val manifestRevision: String,
    /**
     * The book's real percentage, when the server can't work it out (a book kept in two formats).
     * Not part of the request body: a server that needs it gets it some other way.
     */
    @kotlinx.serialization.Transient val bookPercent: Double? = null,
    /** The server's id of [assetId]'s file; sent with [bookPercent]. */
    @kotlinx.serialization.Transient val fileId: Int? = null,
)

/** Where narration of a read-along EPUB has got to: the sentence being read. */
data class NarrationPosition(
    /** The sentence, as `chapter.xhtml#sentence-id`. */
    val fragment: String,
    /** The EPUB's index of the chapter (spine item) the sentence is in. */
    val sectionIndex: Int,
    /** Narration time from the book's start. */
    val seconds: Double,
    /** 0–100. */
    val percent: Double,
)

@Serializable
data class ApiError(
    val statusCode: Int? = null,
    val message: JsonElement? = null,
    val errorCode: String? = null,
)

/** Formats BookOrbit streams as audiobook assets. */
val AUDIO_FORMATS = listOf("m4b", "m4a", "mp3", "opus", "ogg", "flac")

@Serializable
enum class LibrarySort(val label: String, val field: String, val dir: String) {
    @SerialName("recent") RecentlyPlayed("Recently played", "lastReadAt", "desc"),
    @SerialName("added") RecentlyAdded("Recently added", "addedAt", "desc"),
    @SerialName("title") Title("Title", "title", "asc"),
    @SerialName("author") Author("Author", "author", "asc"),
}
