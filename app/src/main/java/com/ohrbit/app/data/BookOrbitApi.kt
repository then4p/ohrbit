package com.ohrbit.app.data

import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.Authenticator
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.Route
import java.io.IOException
import java.util.concurrent.TimeUnit

val AppJson = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
    encodeDefaults = true
    coerceInputValues = true
}

class ApiException(val code: Int, message: String, val errorCode: String? = null) : IOException(message)

private val JSON_TYPE = "application/json".toMediaType()
const val API_PREFIX = "/api/v1"

/**
 * One OkHttp client shared by the API, cover images and the audio data sources, so every request
 * carries the current access token and a 401 anywhere triggers one token refresh.
 */
class HttpClients(private val sessions: AuthSessions, activity: ServerActivity? = null) {

    /** Plain client for unauthenticated calls (server probing, login, refresh). */
    val plain: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    /** Short timeouts for probing addresses during setup: a wrong guess (https on an http port) must fail fast. */
    val probe: OkHttpClient = plain.newBuilder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS)
        .callTimeout(8, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false)
        .build()

    val authed: OkHttpClient = plain.newBuilder()
        .addInterceptor(SignedOutInterceptor())
        .apply { activity?.let { addInterceptor(it.interceptor) } }
        .addInterceptor(AuthInterceptor())
        .authenticator(TokenRefreshAuthenticator())
        .build()

    /** The stored sign-in whose server [url] belongs to (any provider, so background work for one keeps working while another is shown). */
    private fun sessionForUrl(url: String): Session? =
        sessions.current?.takeIf { url.isUnder(it.baseUrl) } ?: sessions.all().firstOrNull { url.isUnder(it.baseUrl) }

    private fun String.isUnder(base: String) = startsWith(base) && (length == base.length || this[base.length] in "/?#")

    private inner class AuthInterceptor : Interceptor {
        override fun intercept(chain: Interceptor.Chain): Response {
            val req = chain.request()
            val session = sessionForUrl(req.url.toString())
            if (session == null || req.header("Authorization") != null) return chain.proceed(req)
            return chain.proceed(req.newBuilder().header("Authorization", "Bearer ${session.accessToken}").build())
        }
    }

    /** Set while a call's 401 stands only because the refresh couldn't reach the server. */
    private val refreshUnreachable = ThreadLocal<Boolean>()

    /**
     * A 401 that is still there after [TokenRefreshAuthenticator] had its go means the server no
     * longer accepts this device's sign-in: mark it, which tells the user (a notification that
     * leads to signing in again). Not when the refresh merely failed for want of a network.
     */
    private inner class SignedOutInterceptor : Interceptor {
        override fun intercept(chain: Interceptor.Chain): Response {
            refreshUnreachable.set(false)
            val response = chain.proceed(chain.request())
            if (response.code == 401 && refreshUnreachable.get() != true) {
                sessionForUrl(chain.request().url.toString())?.let { sessions.markNeedsReauth(it.provider) }
            }
            refreshUnreachable.remove()
            return response
        }
    }

    private inner class TokenRefreshAuthenticator : Authenticator {
        private val lock = Any()
        private val lastFailure = mutableMapOf<Provider, Pair<String, Long>>()

        override fun authenticate(route: Route?, response: Response): Request? {
            // Stop only if we already retried an auth failure (redirects also populate priorResponse).
            var prior = response.priorResponse
            while (prior != null) {
                if (prior.code == 401) return null
                prior = prior.priorResponse
            }
            val sent = response.request.header("Authorization")?.removePrefix("Bearer ") ?: return null
            synchronized(lock) {
                val session = sessionForUrl(response.request.url.toString()) ?: return null
                // Another request already discovered this sign-in was revoked: don't replay the dead token.
                if (sessions.needsReauthFor(session.provider)) return null
                // Another request refreshed while this one was in flight: just retry with the new token.
                if (session.accessToken != sent) {
                    return response.request.newBuilder().header("Authorization", "Bearer ${session.accessToken}").build()
                }
                // Another request's refresh for this same token just failed due to network/5xx: don't pile on another retry storm.
                val prev = lastFailure[session.provider]
                if (prev != null && prev.first == sent && clockMs() - prev.second < REFRESH_FAILURE_COOLDOWN_MS) {
                    refreshUnreachable.set(true)
                    return null
                }
                val refreshed = try {
                    refreshWithRetries(session)
                } catch (e: ApiException) {
                    if (e.code == 401 || e.code == 403) sessions.markNeedsReauth(session.provider)
                    else {
                        lastFailure[session.provider] = sent to clockMs()
                        refreshUnreachable.set(true) // the server is having trouble, not refusing us
                    }
                    return null
                } catch (_: IOException) {
                    lastFailure[session.provider] = sent to clockMs()
                    refreshUnreachable.set(true)
                    return null
                }
                lastFailure.remove(session.provider)
                sessions.updateTokens(refreshed.first, refreshed.second, session.provider)
                return response.request.newBuilder().header("Authorization", "Bearer ${refreshed.first}").build()
            }
        }
    }

    /**
     * Refreshes, retrying a few times within seconds when the network fails. The server may have
     * rotated the refresh token even though its answer never arrived; BookOrbit accepts the old
     * token again only for 30 seconds before treating it as stolen and revoking the sign-in.
     */
    private fun refreshWithRetries(session: Session): Pair<String, String?> {
        var last: IOException? = null
        for (wait in refreshRetryDelaysMs) {
            if (wait > 0) Thread.sleep(wait)
            try {
                return refreshBlocking(session)
            } catch (e: ApiException) {
                throw e
            } catch (e: IOException) {
                last = e
            }
        }
        throw last!!
    }

    /** New (access, refresh) tokens for [session], from its provider's API. Replaceable in tests. */
    @Volatile var refreshBlocking: (Session) -> Pair<String, String?> = { session ->
        (backendFor(session.provider) ?: throw IOException("No API for ${session.provider}")).refreshTokensBlocking(session)
    }

    /** How long to wait before each refresh attempt; see [refreshWithRetries]. Shortened in tests. */
    @Volatile var refreshRetryDelaysMs = longArrayOf(0, 1_000, 3_000, 6_000)

    /** Clock for refresh-failure cooldown. Replaceable in tests. */
    @Volatile var clockMs: () -> Long = System::currentTimeMillis

    /** Each provider's API, for token refresh. Set once by the container (the APIs need this class first). */
    @Volatile var backendFor: (Provider) -> BackendApi? = { null }

    companion object {
        const val REFRESH_FAILURE_COOLDOWN_MS = 5_000L
    }
}

internal fun apiError(code: Int, body: String): ApiException {
    val parsed = runCatching { AppJson.decodeFromString(ApiError.serializer(), body) }.getOrNull()
    val msg = when (val m = parsed?.message) {
        is JsonPrimitive -> m.contentOrNull
        is JsonArray -> m.joinToString("; ") { (it as? JsonPrimitive)?.contentOrNull.orEmpty() }
        else -> null
    } ?: "HTTP $code"
    return ApiException(code, msg, parsed?.errorCode)
}

/** Typed BookOrbit endpoints. All calls run on the IO dispatcher and throw [IOException]s. */
class BookOrbitApi(private val clients: HttpClients, private val sessions: SessionStore) : BackendApi {

    override val provider = Provider.BookOrbit

    private val session: Session? get() = sessions.sessionFor(Provider.BookOrbit)

    private val base: String
        get() = (session ?: throw ApiException(401, "Not signed in")).baseUrl + API_PREFIX

    override fun refreshTokensBlocking(session: Session): Pair<String, String?> {
        val body = AppJson.encodeToString(RefreshRequest.serializer(), RefreshRequest(session.refreshToken))
        val req = Request.Builder()
            .url(session.baseUrl + API_PREFIX + "/auth/refresh")
            .post(body.toRequestBody(JSON_TYPE))
            .build()
        return clients.plain.newCall(req).execute().use { resp ->
            val text = resp.body.string()
            if (!resp.isSuccessful) throw apiError(resp.code, text)
            val r = AppJson.decodeFromString(NativeAuthResponse.serializer(), text)
            r.accessToken to r.refreshToken
        }
    }

    override suspend fun serverInfo(baseUrl: String): ServerInfo {
        val options = loginOptions(baseUrl)
        val setup = runCatching { setupStatus(baseUrl) }.getOrNull()
        return ServerInfo(options, needsSetup = setup?.needsSetup == true)
    }

    override suspend fun signIn(baseUrl: String, username: String, password: String): SignIn {
        val auth = login(baseUrl, username, password)
        val user = auth.user
        if (user?.isDefaultPassword == true) {
            return SignIn(Session(baseUrl, user.username, user.name, "", "", provider), isDefaultPassword = true)
        }
        val refresh = auth.refreshToken ?: throw ApiException(500, "The server didn't issue a device token.")
        val name = user?.username ?: username.trim()
        return SignIn(Session(baseUrl, name, user?.name?.ifBlank { null } ?: name, auth.accessToken, refresh, provider))
    }

    suspend fun loginOptions(baseUrl: String): LoginOptions =
        getPlain(baseUrl + API_PREFIX + "/auth/login-options", LoginOptions.serializer())

    suspend fun setupStatus(baseUrl: String): SetupStatus =
        getPlain(baseUrl + API_PREFIX + "/auth/setup-status", SetupStatus.serializer())

    suspend fun login(baseUrl: String, username: String, password: String): NativeAuthResponse = withContext(Dispatchers.IO) {
        val label = "Ohrbit on ${Build.MANUFACTURER.replaceFirstChar { it.uppercase() }} ${Build.MODEL}".take(100)
        val body = AppJson.encodeToString(LoginRequest.serializer(), LoginRequest(username.trim(), password, deviceLabel = label))
        val req = Request.Builder().url(baseUrl + API_PREFIX + "/auth/login").post(body.toRequestBody(JSON_TYPE)).build()
        clients.plain.newCall(req).await().use { resp ->
            val text = resp.body.string()
            if (!resp.isSuccessful) throw apiError(resp.code, text)
            AppJson.decodeFromString(NativeAuthResponse.serializer(), text)
        }
    }

    override suspend fun logout() {
        val s = session ?: return
        runCatching {
            withContext(Dispatchers.IO) {
                val body = AppJson.encodeToString(RefreshRequest.serializer(), RefreshRequest(s.refreshToken))
                val req = Request.Builder().url(s.baseUrl + API_PREFIX + "/auth/logout").post(body.toRequestBody(JSON_TYPE)).build()
                clients.plain.newCall(req).execute().close()
            }
        }
    }

    suspend fun me(): AuthUser = get("/auth/me", AuthUser.serializer())

    override suspend fun queryBooks(query: BookQuery): BooksPage =
        send("POST", "/books/query", AppJson.encodeToString(BookQuery.serializer(), query), BooksPage.serializer())!!

    override suspend fun bookDetail(id: Int): BookDetail = get("/books/$id", BookDetail.serializer())

    override suspend fun manifest(bookId: Int): AudiobookManifest = AlternativeFormats.pickSmallest(get("/audiobooks/$bookId/manifest", AudiobookManifest.serializer()))

    /** The server answers `null` when this user has never played the book. */
    override suspend fun playbackState(bookId: Int): PlaybackState? =
        send("GET", "/audiobooks/$bookId/playback-state", null, PlaybackState.serializer())

    override suspend fun putPlaybackState(bookId: Int, state: PutPlaybackState): PlaybackState {
        val saved = send("PUT", "/audiobooks/$bookId/playback-state", AppJson.encodeToString(PutPlaybackState.serializer(), state), PlaybackState.serializer())!!
        val percent = state.bookPercent ?: return saved
        val fileId = state.fileId ?: return saved
        if (kotlin.math.abs(saved.percentage - percent) < BookOrbitVersions.PERCENT_TOLERANCE) return saved
        // BookOrbit counts a book kept in two formats as twice as long, so the percentage it worked
        // out is off. This sets the right one on the same record (the one its web app and lists show).
        send("PATCH", "/books/$bookId/audio-progress", BookOrbitVersions.audioProgressBody(percent, fileId, state.positionMs),
            kotlinx.serialization.json.JsonElement.serializer())
        return playbackState(bookId) ?: saved
    }

    override suspend fun saveNarrationPosition(fileId: Int, position: NarrationPosition) {
        send("POST", "/books/files/$fileId/progress", BookOrbitVersions.narrationBody(position), kotlinx.serialization.json.JsonElement.serializer())
    }

    /** Sets this user's read status for a book ("read", "reading", "unread", ...). */
    override suspend fun setReadStatus(bookId: Int, status: String) {
        send("PATCH", "/books/$bookId/status", """{"status":"$status"}""", kotlinx.serialization.json.JsonElement.serializer())
    }

    /** A "listen" session from an Android client, which BookOrbit counts toward listening time and streaks. */
    override suspend fun saveListeningSession(session: ListeningSession) {
        send("POST", "/books/files/${session.fileId}/sessions", BookOrbitSessions.body(session), kotlinx.serialization.json.JsonElement.serializer())
    }

    /** Clears this user's progress, listening history and read status for a book (back to unread). */
    override suspend fun resetReadingState(bookId: Int) {
        send("POST", "/books/$bookId/reset-reading-state", "{}", kotlinx.serialization.json.JsonElement.serializer())
    }

    override suspend fun mediaOverlay(bookId: Int, fileId: Int): OverlayPlaylist =
        get("/epub/$bookId/media-overlay?fileId=$fileId", OverlayPlaylist.serializer())

    /** A file inside a book's EPUB (a chapter's XHTML, for example), as text. */
    override suspend fun epubText(bookId: Int, fileId: Int, href: String): String = withContext(Dispatchers.IO) {
        val path = href.split('/').joinToString("/") { java.net.URLEncoder.encode(it, "UTF-8").replace("+", "%20") }
        val req = Request.Builder().url("$base/epub/$bookId/file/$path?fileId=$fileId").build()
        clients.authed.newCall(req).await().use { resp ->
            val text = resp.body.string()
            if (!resp.isSuccessful) throw apiError(resp.code, text)
            text
        }
    }

    override fun assetUrl(baseUrl: String, bookId: Int, assetId: String) = "$baseUrl$API_PREFIX/audiobooks/$bookId/assets/$assetId/content"

    override fun coverUrl(bookId: Int, version: String, thumbnail: Boolean): String? {
        val s = session ?: return null
        val kind = if (thumbnail) "thumbnail" else "cover"
        // A book merged from an ebook and an audiobook can have a cover for each. Ask for the
        // audiobook's; the server falls back to the ebook cover when there is none. The version
        // stamps both covers, so the cached image refreshes when either one changes.
        return "${s.baseUrl}$API_PREFIX/books/$bookId/$kind?medium=audio&t=${java.net.URLEncoder.encode(version, "UTF-8")}"
    }

    override fun bookWebUrl(bookId: Int): String? = session?.let { bookOrbitWebUrl(it.baseUrl, bookId) }

    private suspend fun <T> get(path: String, serializer: kotlinx.serialization.KSerializer<T>): T =
        send("GET", path, null, serializer) ?: throw ApiException(204, "Empty response")

    private suspend fun <T> send(method: String, path: String, json: String?, serializer: kotlinx.serialization.KSerializer<T>): T? =
        withContext(Dispatchers.IO) {
            val req = Request.Builder().url(base + path).method(method, json?.toRequestBody(JSON_TYPE)).build()
            clients.authed.newCall(req).await().use { resp ->
                val text = resp.body.string()
                if (!resp.isSuccessful) throw apiError(resp.code, text)
                if (text.isBlank() || text == "null") null else AppJson.decodeFromString(serializer, text)
            }
        }

    private suspend fun <T> getPlain(url: String, serializer: kotlinx.serialization.KSerializer<T>): T = withContext(Dispatchers.IO) {
        val req = Request.Builder().url(url).header("Accept", "application/json").build()
        clients.probe.newCall(req).await().use { resp ->
            val text = resp.body.string()
            if (!resp.isSuccessful) throw apiError(resp.code, text)
            AppJson.decodeFromString(serializer, text)
        }
    }
}

/**
 * Runs the call without blocking a thread, and cancels the HTTP request when the coroutine is
 * cancelled (for example by a timeout or when the screen that asked for it goes away).
 */
internal suspend fun okhttp3.Call.await(): okhttp3.Response = kotlinx.coroutines.suspendCancellableCoroutine { cont ->
    cont.invokeOnCancellation { runCatching { cancel() } }
    enqueue(object : okhttp3.Callback {
        override fun onResponse(call: okhttp3.Call, response: okhttp3.Response) {
            cont.resume(response) { _, r, _ -> r.close() }
        }
        override fun onFailure(call: okhttp3.Call, e: java.io.IOException) {
            if (!cont.isCancelled) cont.resumeWith(Result.failure(e))
        }
    })
}

/** The book's detail page in BookOrbit's web app. */
fun bookOrbitWebUrl(baseUrl: String, bookId: Int): String = "${baseUrl.trimEnd('/')}/book/$bookId"

/** BookOrbit's listening-session request body (pure, so it can be unit tested). */
object BookOrbitSessions {
    fun body(s: ListeningSession): String = kotlinx.serialization.json.buildJsonObject {
        put("sessionId", kotlinx.serialization.json.JsonPrimitive(s.sessionId))
        put("startedAt", kotlinx.serialization.json.JsonPrimitive(java.time.Instant.ofEpochMilli(s.startedAt).toString()))
        put("endedAt", kotlinx.serialization.json.JsonPrimitive(java.time.Instant.ofEpochMilli(s.endedAt).toString()))
        put("durationSeconds", kotlinx.serialization.json.JsonPrimitive(s.durationSeconds))
        s.progressDelta?.let { put("progressDelta", kotlinx.serialization.json.JsonPrimitive(it)) }
        s.endProgress?.let { put("endProgress", kotlinx.serialization.json.JsonPrimitive(it)) }
        put("sessionType", kotlinx.serialization.json.JsonPrimitive("listen"))
        put("source", kotlinx.serialization.json.JsonPrimitive("android"))
    }.toString()
}

/** Request bodies for keeping every version of a book in step (pure, so they can be unit tested). */
object BookOrbitVersions {
    /** Differences smaller than this are rounding, not a miscounted book. */
    const val PERCENT_TOLERANCE = 0.5

    fun audioProgressBody(percent: Double, fileId: Int, positionMs: Long): String = kotlinx.serialization.json.buildJsonObject {
        put("percentage", kotlinx.serialization.json.JsonPrimitive(percent.coerceIn(0.0, 100.0)))
        put("currentFileId", kotlinx.serialization.json.JsonPrimitive(fileId))
        put("positionSeconds", kotlinx.serialization.json.JsonPrimitive(positionMs.coerceAtLeast(0) / 1000.0))
    }.toString()

    fun narrationBody(p: NarrationPosition): String = kotlinx.serialization.json.buildJsonObject {
        put("source", kotlinx.serialization.json.JsonPrimitive("narration"))
        put("percentage", kotlinx.serialization.json.JsonPrimitive(p.percent.coerceIn(0.0, 100.0)))
        put("positionSeconds", kotlinx.serialization.json.JsonPrimitive(p.seconds.coerceAtLeast(0.0)))
        put("mediaOverlayFragment", kotlinx.serialization.json.JsonPrimitive(p.fragment))
        put("mediaOverlaySectionIndex", kotlinx.serialization.json.JsonPrimitive(p.sectionIndex))
    }.toString()
}
