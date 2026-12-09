package com.ohrbit.app

import android.content.ContextWrapper
import android.database.sqlite.SQLiteDatabase
import android.os.Build
import android.os.Looper
import androidx.core.net.toUri
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.exoplayer.offline.DefaultDownloadIndex
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadProgress
import androidx.media3.exoplayer.offline.DownloadRequest
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.ohrbit.app.media.AppDownloadService
import com.ohrbit.app.media.BookDownload
import com.ohrbit.app.media.DownloadTracker
import com.ohrbit.app.media.MediaCaches
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

@androidx.annotation.OptIn(UnstableApi::class)
@RunWith(AndroidJUnit4::class)
class DownloadTrackerThreadTest {

    @Before
    fun emulatorOnly() {
        assumeTrue("Download tracker device test only runs on an emulator", isEmulator())
    }

    /**
     * DownloadTracker.refresh() is triggered on the main thread from DownloadManager.Listener and
     * ProviderDownloadService.getForegroundNotification(); it must offload SQLite reads off Main
     * and still populate [DownloadTracker.books] with the stored downloads.
     */
    @Test
    fun refresh_offloadsSqliteFromMainThreadAndPopulatesBooks() = runBlocking {
        val baseContext = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext
        val tmpDir = File(baseContext.cacheDir, "dl-thread-test-${System.nanoTime()}").apply { mkdirs() }
        // Give this test its own SQLite database file inside tmpDir so it never leaves tables behind
        // in the app's real media database.
        val dbContext = object : ContextWrapper(baseContext) {
            override fun getDatabasePath(name: String): File = File(tmpDir, name)
            override fun openOrCreateDatabase(name: String, mode: Int, factory: SQLiteDatabase.CursorFactory?): SQLiteDatabase =
                SQLiteDatabase.openOrCreateDatabase(getDatabasePath(name), factory)
            override fun openOrCreateDatabase(
                name: String,
                mode: Int,
                factory: SQLiteDatabase.CursorFactory?,
                errorHandler: android.database.DatabaseErrorHandler?,
            ): SQLiteDatabase = SQLiteDatabase.openOrCreateDatabase(getDatabasePath(name).path, factory, errorHandler)
        }
        val mainThreadDbReads = AtomicInteger(0)
        val checkingDb = object : StandaloneDatabaseProvider(dbContext) {
            override fun getReadableDatabase(): SQLiteDatabase {
                if (Looper.myLooper() == Looper.getMainLooper()) {
                    mainThreadDbReads.incrementAndGet()
                }
                return super.getReadableDatabase()
            }
        }
        val indexName = "dltest"
        // Seed a completed download on IO before starting DownloadTracker so we prove refresh() actually reads it.
        withContext(Dispatchers.IO) {
            val request = DownloadRequest.Builder(DownloadTracker.downloadId(77, "a1"), "http://localhost/a1".toUri()).build()
            val progress = DownloadProgress().apply { bytesDownloaded = 1234L }
            val download = Download(
                request,
                Download.STATE_COMPLETED,
                /* startTimeMs = */ 1L,
                /* updateTimeMs = */ 2L,
                /* contentLength = */ 1234L,
                Download.STOP_REASON_NONE,
                Download.FAILURE_REASON_NONE,
                progress,
            )
            DefaultDownloadIndex(checkingDb, indexName).putDownload(download)
        }

        val job = SupervisorJob()
        val scope = CoroutineScope(job + Dispatchers.Main.immediate)
        val caches = MediaCaches(tmpDir, checkingDb, OkHttpClient(), 16L * 1024 * 1024)
        var tracker: DownloadTracker? = null

        try {
            mainThreadDbReads.set(0)
            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                tracker = DownloadTracker(
                    context = baseContext,
                    caches = caches,
                    scope = scope,
                    wifiOnly = false,
                    indexName = indexName,
                    service = AppDownloadService::class.java,
                ).also { it.refresh() }
            }

            val loaded = withTimeout(3_000) {
                tracker!!.books.first { it[77]?.state == BookDownload.State.Completed }
            }
            assertEquals(
                "DownloadTracker.refresh() must not query SQLite on the Main thread",
                0,
                mainThreadDbReads.get(),
            )
            assertEquals(1234L, loaded.getValue(77).bytesDownloaded)
            assertEquals(1234L, loaded.getValue(77).bytesTotal)
        } finally {
            job.cancelAndJoin()
            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                tracker?.manager?.release()
            }
            caches.streamCache.release()
            caches.downloadCache.release()
            checkingDb.close()
            tmpDir.deleteRecursively()
        }
    }

    private fun isEmulator() =
        Build.HARDWARE in setOf("ranchu", "goldfish") || Build.PRODUCT.startsWith("sdk_") || Build.FINGERPRINT.contains("emulator")
}
