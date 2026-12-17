package com.ohrbit.app.update

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import com.ohrbit.app.BuildConfig
import com.ohrbit.app.DiagLog
import com.ohrbit.app.data.AppJson
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import kotlinx.coroutines.currentCoroutineContext

/** A newer Ohrbit on GitHub, with the APK that fits this build. */
data class AppRelease(val version: String, val notes: String, val apkUrl: String, val apkSize: Long)

/**
 * Which APK of a GitHub release a build updates itself with: the dev build takes `-dev.apk`, the
 * release build the plain one. Debug and profile builds are signed with the debug key, so neither
 * APK would install over them: they don't look for updates.
 */
enum class UpdateChannel(val buildType: String) {
    Release("release"), Dev("dev");

    fun matches(assetName: String): Boolean = assetName.endsWith(".apk") && when (this) {
        Release -> !assetName.endsWith("-dev.apk")
        Dev -> assetName.endsWith("-dev.apk")
    }

    companion object {
        fun forBuildType(type: String): UpdateChannel? = entries.firstOrNull { it.buildType == type }
    }
}

@Serializable
internal data class GitHubRelease(
    @SerialName("tag_name") val tagName: String,
    val body: String? = null,
    val draft: Boolean = false,
    val prerelease: Boolean = false,
    val assets: List<GitHubAsset> = emptyList(),
)

@Serializable
internal data class GitHubAsset(
    val name: String,
    @SerialName("browser_download_url") val url: String,
    val size: Long = 0,
)

object Versions {
    /** "v0.11.4" or "0.11.4-rc1" → [0, 11, 4]; null if it doesn't start with a number. */
    fun parse(v: String): List<Int>? {
        val core = v.trim().removePrefix("v").substringBefore('-').substringBefore('+')
        val parts = core.split('.').map { it.toIntOrNull() ?: return null }
        return parts.takeIf { it.isNotEmpty() }
    }

    /** Whether [candidate] is a later version than [current]. Unparseable versions never are. */
    fun isNewer(candidate: String, current: String): Boolean {
        val a = parse(candidate) ?: return false
        val b = parse(current) ?: return false
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { 0 }
            val y = b.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }
}

/** Asks GitHub for the latest release. [apiBase] is swappable for tests. */
class UpdateChecker(
    private val http: OkHttpClient,
    private val repo: String = REPO,
    private val apiBase: String = "https://api.github.com",
) {
    /** The latest release if it is newer than [currentVersion] and carries an APK for [channel]. */
    suspend fun latest(currentVersion: String, channel: UpdateChannel): AppRelease? = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url("$apiBase/repos/$repo/releases/latest")
            .header("Accept", "application/vnd.github+json")
            .build()
        val release = http.newCall(req).execute().use { res ->
            if (!res.isSuccessful) throw IOException("GitHub answered ${res.code}")
            AppJson.decodeFromString(GitHubRelease.serializer(), res.body.string())
        }
        pick(release, currentVersion, channel)
    }

    internal fun pick(release: GitHubRelease, currentVersion: String, channel: UpdateChannel): AppRelease? {
        if (release.draft || release.prerelease) return null
        if (!Versions.isNewer(release.tagName, currentVersion)) return null
        val apk = release.assets.firstOrNull { channel.matches(it.name) } ?: return null
        return AppRelease(release.tagName.removePrefix("v"), release.body.orEmpty().trim(), apk.url, apk.size)
    }

    companion object {
        const val REPO = "then4p/ohrbit"
    }
}

sealed interface UpdateState {
    data object None : UpdateState
    data class Available(val release: AppRelease) : UpdateState
    /** [progress] is 0..1, or null while the size is unknown. */
    data class Downloading(val release: AppRelease, val progress: Float?) : UpdateState
    /** Handed to Android's installer, which asks the user to confirm. */
    data class Installing(val release: AppRelease) : UpdateState
    data class Failed(val release: AppRelease, val message: String) : UpdateState
}

/**
 * Looks for a newer release when the app starts and installs it when asked: the APK is streamed
 * straight into a [PackageInstaller] session, and Android asks the user to confirm. Android itself
 * refuses an APK not signed with the installed app's key.
 */
class AppUpdater(
    private val app: Context,
    http: OkHttpClient,
    private val scope: CoroutineScope,
    private val currentVersion: String = BuildConfig.VERSION_NAME,
    private val channel: UpdateChannel? = UpdateChannel.forBuildType(BuildConfig.BUILD_TYPE),
) {
    private val checker = UpdateChecker(http)
    private val downloader = http
    private val _state = MutableStateFlow<UpdateState>(UpdateState.None)
    val state: StateFlow<UpdateState> = _state.asStateFlow()

    /** Whether this build can update itself at all. */
    val enabled: Boolean get() = channel != null

    private var lastCheck = 0L
    private var job: Job? = null

    /** Whenever the app comes to the front: looks at most once an hour ([RECHECK_MS]), quietly. */
    fun checkOnStart() {
        val now = System.currentTimeMillis()
        if (now - lastCheck < RECHECK_MS) return
        lastCheck = now
        scope.launch { check() }
    }

    /**
     * Looks now. Returns the release found, or null when this is the latest or the check failed
     * (then [onError] hears why). Shows the update if there is one.
     */
    suspend fun check(onError: (Throwable) -> Unit = {}): AppRelease? {
        val channel = channel ?: return null
        if (_state.value is UpdateState.Downloading || _state.value is UpdateState.Installing) return null
        lastCheck = System.currentTimeMillis()
        val found = try {
            checker.latest(currentVersion, channel)
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            DiagLog.w("Update", "check failed: $e")
            onError(e)
            return null
        }
        DiagLog.i("Update", "latest for $channel $currentVersion: ${found?.version ?: "none newer"}")
        if (found != null) _state.value = UpdateState.Available(found)
        return found
    }

    fun dismiss() {
        job?.cancel()
        _state.value = UpdateState.None
    }

    fun install() {
        val release = when (val s = _state.value) {
            is UpdateState.Available -> s.release
            is UpdateState.Failed -> s.release
            else -> return
        }
        job?.cancel()
        _state.value = UpdateState.Downloading(release, null)
        job = scope.launch {
            try {
                val sessionId = withContext(Dispatchers.IO) { download(release) }
                _state.value = UpdateState.Installing(release)
                commit(sessionId)
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) {
                    if (_state.value is UpdateState.Downloading) _state.value = UpdateState.None
                    throw e
                }
                DiagLog.w("Update", "install failed: $e")
                _state.value = UpdateState.Failed(release, "Couldn't download the update")
            }
        }
    }

    /** Streams the APK into a new installer session and returns its id. */
    private suspend fun download(release: AppRelease): Int {
        val installer = app.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(app.packageName)
            if (release.apkSize > 0) setSize(release.apkSize)
            if (android.os.Build.VERSION.SDK_INT >= 34) setRequestUpdateOwnership(true)
        }
        val id = installer.createSession(params)
        try {
            installer.openSession(id).use { session ->
                downloader.newCall(Request.Builder().url(release.apkUrl).build()).execute().use { res ->
                    if (!res.isSuccessful) throw IOException("Download answered ${res.code}")
                    val total = res.body.contentLength().takeIf { it > 0 } ?: release.apkSize
                    session.openWrite("ohrbit.apk", 0, total.takeIf { it > 0 } ?: -1).use { out ->
                        res.body.byteStream().use { input ->
                            val buf = ByteArray(64 * 1024)
                            var done = 0L
                            var shown = -1
                            while (true) {
                                currentCoroutineContext().ensureActive()
                                val n = input.read(buf)
                                if (n < 0) break
                                out.write(buf, 0, n)
                                done += n
                                if (total > 0) {
                                    val pct = (done * 100 / total).toInt()
                                    if (pct != shown) {
                                        shown = pct
                                        _state.value = UpdateState.Downloading(release, (done.toFloat() / total).coerceIn(0f, 1f))
                                    }
                                }
                            }
                        }
                        session.fsync(out)
                    }
                }
            }
            return id
        } catch (e: Throwable) {
            runCatching { installer.abandonSession(id) }
            throw e
        }
    }

    private fun commit(sessionId: Int) {
        val intent = Intent(app, UpdateInstallReceiver::class.java)
        // Mutable: the installer adds the status and the confirmation screen to it.
        val pending = PendingIntent.getBroadcast(
            app, sessionId, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
        )
        app.packageManager.packageInstaller.openSession(sessionId).use { it.commit(pending.intentSender) }
    }

    /** The installer's answer, from [UpdateInstallReceiver]. */
    internal fun onInstallStatus(context: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val release = (_state.value as? UpdateState.Installing)?.release
        DiagLog.i("Update", "installer status $status ${intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)}")
        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
                context.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            // On success this process is replaced; nothing to do.
            PackageInstaller.STATUS_SUCCESS -> _state.value = UpdateState.None
            PackageInstaller.STATUS_FAILURE_ABORTED -> _state.value = release?.let { UpdateState.Available(it) } ?: UpdateState.None
            else -> _state.value = release?.let {
                UpdateState.Failed(
                    it,
                    when (status) {
                        PackageInstaller.STATUS_FAILURE_CONFLICT, PackageInstaller.STATUS_FAILURE_INCOMPATIBLE ->
                            "This update can't replace the installed app"
                        PackageInstaller.STATUS_FAILURE_STORAGE -> "Not enough storage for the update"
                        else -> "The update couldn't be installed"
                    },
                )
            } ?: UpdateState.None
        }
    }

    private companion object {
        const val RECHECK_MS = 60 * 60 * 1000L
    }
}
