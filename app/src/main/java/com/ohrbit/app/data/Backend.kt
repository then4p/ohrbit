package com.ohrbit.app.data

/**
 * A kind of server Ohrbit can talk to. Each keeps its own sign-in, library, progress, caches and
 * downloads, stored under [id]. Add an entry (plus a [BackendApi] and a download service, see
 * [com.ohrbit.app.ProviderRegistry]) to support another server; nothing else assumes a count.
 */
enum class Provider(
    /** Stable storage id: prefs keys, directories and download index names. Never change it. */
    val id: String,
    val label: String,
    /** The port the server listens on out of the box, as a hint for the address field. */
    val defaultPort: Int,
    val features: BackendFeatures,
    /** Keeps the storage it had before providers existed (unprefixed keys, top-level dirs). */
    val legacyStorage: Boolean = false,
) {
    BookOrbit("bookorbit", "BookOrbit", 3000, BackendFeatures(readAlong = true, singleSignOn = true), legacyStorage = true),
    Audiobookshelf("audiobookshelf", "Audiobookshelf", 13378, BackendFeatures(readAlong = false)),
    Grimmory("grimmory", "Grimmory", 6060, BackendFeatures(readAlong = false));

    companion object {
        /** The provider of installs from before providers existed. */
        val DEFAULT = BookOrbit

        fun of(id: String?): Provider? = entries.firstOrNull { it.id == id || it.name == id }
    }
}

/** What a provider's server can do, so the UI can hide what it can't. */
data class BackendFeatures(
    /** Synced text (EPUB 3 media overlays) next to the audio. */
    val readAlong: Boolean,
    /** Marking a book listened or not, separately from its position. */
    val listenedStatus: Boolean = true,
    /** Clearing a book's progress and history on the server. */
    val resetProgress: Boolean = true,
    /** "Sign in with ..." single sign-on buttons on the login step. */
    val singleSignOn: Boolean = false,
)

/** What the setup wizard learns about a server before signing in. */
data class ServerInfo(
    val options: LoginOptions,
    /** The server has no accounts yet: it has to be set up in a browser first. */
    val needsSetup: Boolean = false,
    val version: String? = null,
)

/** A successful sign-in. Not saved yet: the caller decides (see [com.ohrbit.app.AppContainer.signIn]). */
data class SignIn(
    val session: Session,
    /** BookOrbit accounts still on their temporary password can't be used from the app. */
    val isDefaultPassword: Boolean = false,
)

/**
 * One provider's server API, as the repositories and the player use it. Book ids are the app's
 * [Int] ids: BookOrbit's own, or ids mapped from another server's string ids (see [IdMap]).
 * Every call runs on the IO dispatcher and throws [java.io.IOException]s ([ApiException] for
 * answers the server gave).
 */
interface BackendApi {
    val provider: Provider
    val features: BackendFeatures get() = provider.features

    /** Asks the server at [baseUrl] who it is. Throws if it isn't this provider's server. */
    suspend fun serverInfo(baseUrl: String): ServerInfo

    suspend fun signIn(baseUrl: String, username: String, password: String): SignIn

    /** Best effort: ends this device's session on the server. Never throws. */
    suspend fun logout()

    suspend fun queryBooks(query: BookQuery): BooksPage
    suspend fun bookDetail(id: Int): BookDetail
    suspend fun manifest(bookId: Int): AudiobookManifest

    /** Null when this user has never played the book. */
    suspend fun playbackState(bookId: Int): PlaybackState?
    suspend fun putPlaybackState(bookId: Int, state: PutPlaybackState): PlaybackState

    /** Sets this user's read status for a book ("read", "reading", "unread"). */
    suspend fun setReadStatus(bookId: Int, status: String)

    /**
     * Moves a read-along EPUB's narration marker (and with it the text position, never backwards).
     * Only needed where the server can't do it from the audio position itself.
     */
    suspend fun saveNarrationPosition(fileId: Int, position: NarrationPosition) {}

    /** Records time spent listening, for the server's stats and streaks. Servers without them ignore it. */
    suspend fun saveListeningSession(session: ListeningSession) {}

    /** Clears this user's progress, history and read status for a book. */
    suspend fun resetReadingState(bookId: Int)

    suspend fun mediaOverlay(bookId: Int, fileId: Int): OverlayPlaylist
    suspend fun epubText(bookId: Int, fileId: Int, href: String): String

    /**
     * New (access, refresh) tokens for [session], called from OkHttp's authenticator thread, so it
     * blocks. Throws [ApiException] 401/403 when the user has to sign in again.
     */
    fun refreshTokensBlocking(session: Session): Pair<String, String?>

    fun assetUrl(baseUrl: String, bookId: Int, assetId: String): String
    fun coverUrl(bookId: Int, version: String, thumbnail: Boolean): String?
    /** The book's detail page in the server's web app, or null when not signed in or unknown. */
    fun bookWebUrl(bookId: Int): String? = null
}
