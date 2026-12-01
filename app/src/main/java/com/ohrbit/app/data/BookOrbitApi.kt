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
class HttpClients(private val sessions: SessionStore, activity: ServerActivity? = null) {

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
        .apply { activity?.let { addInterceptor(it.interceptor) } }
        .addInterceptor(AuthInterceptor())
        .authenticator(TokenRefreshAuthenticator())
        .build()

    private inner class AuthInterceptor : Interceptor {
        override fun intercept(chain: Interceptor.Chain): Response {
            val req = chain.request()
            val session = sessions.current
            if (session == null || req.header("Authorization") != null || !req.url.toString().startsWith(session.baseUrl)) {
                return chain.proceed(req)
            }
            return chain.proceed(req.newBuilder().header("Authorization", "Bearer ${session.accessToken}").build())
        }
    }

    private inner class TokenRefreshAuthenticator : Authenticator {
        private val lock = Any()

        override fun authenticate(route: Route?, response: Response): Request? {
            if (response.priorResponse != null) return null // already retried once
            val sent = response.request.header("Authorization")?.removePrefix("Bearer ") ?: return null
            synchronized(lock) {
                val session = sessions.current ?: return null
                // Another request refreshed while this one was in flight: just retry with the new token.
                if (session.accessToken != sent) {
                    return response.request.newBuilder().header("Authorization", "Bearer ${session.accessToken}").build()
                }
                val refreshed = try {
                    refreshBlocking(session)
                } catch (e: ApiException) {
                    if (e.code == 401 || e.code == 403) sessions.markNeedsReauth()
                    return null
                } catch (_: IOException) {
                    return null
                }
                sessions.updateTokens(refreshed.accessToken, refreshed.refreshToken)
                return response.request.newBuilder().header("Authorization", "Bearer ${refreshed.accessToken}").build()
            }
        }
    }

    private fun refreshBlocking(session: Session): NativeAuthResponse {
        val body = AppJson.encodeToString(RefreshRequest.serializer(), RefreshRequest(session.refreshToken))
        val req = Request.Builder()
            .url(session.baseUrl + API_PREFIX + "/auth/refresh")
            .post(body.toRequestBody(JSON_TYPE))
            .build()
        plain.newCall(req).execute().use { resp ->
            val text = resp.body.string()
            if (!resp.isSuccessful) throw apiError(resp.code, text)
            return AppJson.decodeFromString(NativeAuthResponse.serializer(), text)
        }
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
class BookOrbitApi(private val clients: HttpClients, private val sessions: SessionStore) {

    private val base: String
        get() = (sessions.current ?: throw ApiException(401, "Not signed in")).baseUrl + API_PREFIX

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

    suspend fun logout() {
        val s = sessions.current ?: return
        runCatching {
            withContext(Dispatchers.IO) {
                val body = AppJson.encodeToString(RefreshRequest.serializer(), RefreshRequest(s.refreshToken))
                val req = Request.Builder().url(s.baseUrl + API_PREFIX + "/auth/logout").post(body.toRequestBody(JSON_TYPE)).build()
                clients.plain.newCall(req).execute().close()
            }
        }
    }

    suspend fun me(): AuthUser = get("/auth/me", AuthUser.serializer())

    suspend fun queryBooks(query: BookQuery): BooksPage =
        send("POST", "/books/query", AppJson.encodeToString(BookQuery.serializer(), query), BooksPage.serializer())!!

    suspend fun bookDetail(id: Int): BookDetail = get("/books/$id", BookDetail.serializer())

    suspend fun manifest(bookId: Int): AudiobookManifest = get("/audiobooks/$bookId/manifest", AudiobookManifest.serializer())

    /** The server answers `null` when this user has never played the book. */
    suspend fun playbackState(bookId: Int): PlaybackState? =
        send("GET", "/audiobooks/$bookId/playback-state", null, PlaybackState.serializer())

    suspend fun putPlaybackState(bookId: Int, state: PutPlaybackState): PlaybackState =
        send("PUT", "/audiobooks/$bookId/playback-state", AppJson.encodeToString(PutPlaybackState.serializer(), state), PlaybackState.serializer())!!

    /** Sets this user's read status for a book ("read", "reading", "unread", ...). */
    suspend fun setReadStatus(bookId: Int, status: String) {
        send("PATCH", "/books/$bookId/status", """{"status":"$status"}""", kotlinx.serialization.json.JsonElement.serializer())
    }

    /** Clears this user's progress, listening history and read status for a book (back to unread). */
    suspend fun resetReadingState(bookId: Int) {
        send("POST", "/books/$bookId/reset-reading-state", "{}", kotlinx.serialization.json.JsonElement.serializer())
    }

    suspend fun mediaOverlay(bookId: Int, fileId: Int): OverlayPlaylist =
        get("/epub/$bookId/media-overlay?fileId=$fileId", OverlayPlaylist.serializer())

    /** A file inside a book's EPUB (a chapter's XHTML, for example), as text. */
    suspend fun epubText(bookId: Int, fileId: Int, href: String): String = withContext(Dispatchers.IO) {
        val path = href.split('/').joinToString("/") { java.net.URLEncoder.encode(it, "UTF-8").replace("+", "%20") }
        val req = Request.Builder().url("$base/epub/$bookId/file/$path?fileId=$fileId").build()
        clients.authed.newCall(req).await().use { resp ->
            val text = resp.body.string()
            if (!resp.isSuccessful) throw apiError(resp.code, text)
            text
        }
    }

    fun assetUrl(baseUrl: String, bookId: Int, assetId: String) = "$baseUrl$API_PREFIX/audiobooks/$bookId/assets/$assetId/content"

    fun coverUrl(bookId: Int, version: String, thumbnail: Boolean): String? {
        val s = sessions.current ?: return null
        val kind = if (thumbnail) "thumbnail" else "cover"
        return "${s.baseUrl}$API_PREFIX/books/$bookId/$kind?t=${java.net.URLEncoder.encode(version, "UTF-8")}"
    }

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
