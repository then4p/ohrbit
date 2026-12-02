package com.ohrbit.app.data

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.SerializationException
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

/** What the setup wizard learned about a server address. */
sealed interface ProbeResult {
    data class Found(
        val baseUrl: String,
        val options: LoginOptions,
        /** Plain http to something that is not a LAN/loopback address. */
        val insecure: Boolean,
        val provider: Provider = Provider.DEFAULT,
        val version: String? = null,
    ) : ProbeResult

    data class Problem(
        val title: String,
        val detail: String,
        /** The address is a server of this other provider: the UI can offer to switch to it. */
        val otherProvider: Provider? = null,
    ) : ProbeResult
}

object ServerAddress {
    /**
     * Turns whatever the user typed into the base URLs to try, most-preferred first. Accepts bare
     * hosts ("books.example.com"), host:port, full URLs, and pasted web-app links such as
     * "https://host/library/3" or ".../api/v1". Without a scheme, https is tried before http.
     */
    fun candidates(input: String): List<String> {
        var text = input.trim().trimEnd('/')
        if (text.isEmpty()) return emptyList()
        val hasScheme = text.startsWith("http://", true) || text.startsWith("https://", true)
        val schemes = if (hasScheme) listOf("") else listOf("https://", "http://")
        return schemes.mapNotNull { prefix ->
            val url = (prefix + text).toHttpUrlOrNull() ?: return@mapNotNull null
            normalize(url)
        }.distinct()
    }

    private fun normalize(url: HttpUrl): String {
        // Keep a sub-path for reverse-proxy installs (https://host/bookorbit), but drop the API
        // suffix and anything after it, plus obvious web-app routes.
        val segments = url.pathSegments.filter { it.isNotEmpty() }
        val apiIdx = segments.indexOf("api")
        val webRoutes = setOf("library", "libraries", "books", "book", "login", "dashboard", "settings", "series", "authors", "collections")
        val kept = when {
            apiIdx >= 0 -> segments.take(apiIdx)
            else -> segments.takeWhile { it !in webRoutes }
        }
        val builder = url.newBuilder().query(null).fragment(null).encodedPath("/")
        kept.forEach { builder.addPathSegment(it) }
        return builder.build().toString().trimEnd('/')
    }

    /** Loopback, RFC 1918, link-local, CGNAT (Tailscale) and mDNS names count as private. */
    fun isPrivateHost(host: String): Boolean {
        val h = host.lowercase()
        if (h == "localhost" || h.endsWith(".local") || h.endsWith(".lan") || h.endsWith(".home.arpa") || h.endsWith(".ts.net")) return true
        val parts = h.split('.').mapNotNull { it.toIntOrNull() }
        if (parts.size != 4) return h.startsWith("[fd") || h.startsWith("[fe80") || h == "[::1]"
        val (a, b) = parts[0] to parts[1]
        return a == 10 || a == 127 || (a == 192 && b == 168) || (a == 172 && b in 16..31) ||
            (a == 169 && b == 254) || (a == 100 && b in 64..127)
    }
}

/** Checks an address before signing in. [apiFor] gives each provider's API (see [com.ohrbit.app.AppContainer.apiFor]). */
class ServerProbe(private val apiFor: (Provider) -> BackendApi) {

    suspend fun probe(input: String, provider: Provider = Provider.DEFAULT): ProbeResult {
        val candidates = ServerAddress.candidates(input)
        if (candidates.isEmpty()) {
            return ProbeResult.Problem(
                "That doesn't look like an address",
                "Enter something like books.example.com or 192.168.1.20:${provider.defaultPort}.",
            )
        }
        // Try every candidate at once (https and http), then take the most preferred that worked.
        // If none did, explain the first (https) failure, unless another candidate reached a different server.
        val results = coroutineScope { candidates.map { base -> async { probeOne(base, provider) } }.awaitAll() }
        results.firstOrNull { it is ProbeResult.Found }?.let { return it }
        val problems = results.filterIsInstance<ProbeResult.Problem>()
        // A candidate that reached some other server says more than an https handshake failure.
        val first = problems.firstOrNull { it.notThisProvider } ?: return problems.first()
        // Something answered but not this provider: say so if it is one of the others.
        val other = coroutineScope {
            Provider.entries.filter { it != provider }.map { p ->
                async { p.takeIf { candidates.any { base -> runCatching { apiFor(p).serverInfo(base) }.isSuccess } } }
            }.awaitAll().firstOrNull { it != null }
        } ?: return first
        return ProbeResult.Problem(
            "This is ${other.label}",
            "The server at this address is ${other.label}, not ${provider.label}. Switch to ${other.label} to sign in to it.",
            otherProvider = other,
        )
    }

    private val ProbeResult.Problem.notThisProvider get() = title.startsWith("That isn't a")

    private suspend fun probeOne(base: String, provider: Provider): ProbeResult = try {
        val info = apiFor(provider).serverInfo(base)
        if (info.needsSetup) {
            ProbeResult.Problem(
                "This server isn't set up yet",
                "Open $base in a browser to create the first account, then come back here.",
            )
        } else {
            val url = base.toHttpUrlOrNull()!!
            ProbeResult.Found(base, info.options, insecure = !url.isHttps && !ServerAddress.isPrivateHost(url.host), provider = provider, version = info.version)
        }
    } catch (e: Exception) {
        android.util.Log.w("ServerProbe", "Probe of $base failed", e)
        explain(base, e, provider.label)
    }

    private fun explain(base: String, e: Exception, name: String): ProbeResult.Problem = when (e) {
        is UnknownHostException -> ProbeResult.Problem(
            "Couldn't find that server",
            "Check the spelling of the address. If it's only reachable at home or over a VPN, make sure this phone is connected to it.",
        )
        is SocketTimeoutException, is ConnectException, is java.io.InterruptedIOException -> ProbeResult.Problem(
            "The server didn't respond",
            "Check the address and port, and that $name is running and reachable from this phone.",
        )
        is SSLException -> ProbeResult.Problem(
            "Secure connection failed",
            "The server's certificate isn't trusted. If you use your own certificate authority, install it in Android settings under Security › Encryption & credentials.",
        )
        // The probe endpoints are public: 401/403 there means some other app guards that path.
        is ApiException -> if (e.code == 404 || e.code == 401 || e.code == 403) ProbeResult.Problem(
            "That isn't a $name server",
            "Something answered at $base, but not $name. If $name runs under a sub-path, include it (for example example.com/${name.lowercase()}).",
        ) else ProbeResult.Problem("The server returned an error", "${e.message} (HTTP ${e.code})")
        is SerializationException, is IllegalArgumentException -> ProbeResult.Problem(
            "That isn't a $name server",
            "Something answered at $base, but it didn't respond like $name.",
        )
        is IOException -> ProbeResult.Problem("Couldn't connect", e.message ?: "Network error")
        else -> ProbeResult.Problem("Couldn't connect", e.message ?: e.javaClass.simpleName)
    }
}
