package com.ohrbit.app

import android.util.Log
import java.io.File
import java.io.FileWriter
import java.time.Instant
import java.util.concurrent.Executors

/**
 * Lightweight rolling diagnostic log active only in `debug` and `dev` builds ([BuildConfig.DIAG_LOGGING]).
 * Writes to logcat (`Ohrbit.<tag>`) and appends to `logs/ohrbit.log` in the app's external files
 * (`adb pull /sdcard/Android/data/com.ohrbit.app/files/logs`; capped at 2 × 256 KB)
 * on a background thread so playback and progress issues can be diagnosed after the fact.
 */
object DiagLog {
    private const val MAX_FILE_BYTES = 256L * 1024L
    private const val LOG_NAME = "ohrbit.log"
    private const val BACKUP_NAME = "ohrbit.log.1"

    @Volatile private var dirSource: (() -> File)? = null
    /** Only touched on [writer]. */
    private var dir: File? = null
    private val writer = Executors.newSingleThreadExecutor { r ->
        Thread(r, "ohrbit-diag-log").apply { isDaemon = true }
    }

    val enabled: Boolean get() = BuildConfig.DIAG_LOGGING

    /** [logDir] is looked up on the log's own thread, as finding it can touch the disk. */
    fun init(logDir: () -> File) {
        if (!enabled) return
        dirSource = logDir
        i("App", "DiagLog initialized (${BuildConfig.BUILD_TYPE} ${BuildConfig.VERSION_NAME}/${BuildConfig.VERSION_CODE})")
    }

    fun i(tag: String, message: String) {
        if (!enabled) return
        runCatching { Log.i("Ohrbit.$tag", message) }
        append("I", tag, message)
    }

    fun w(tag: String, message: String, error: Throwable? = null) {
        if (!enabled) return
        val full = if (error != null) "$message: ${error::class.java.simpleName}: ${error.message}" else message
        runCatching { Log.w("Ohrbit.$tag", full) }
        append("W", tag, full)
    }

    private fun append(level: String, tag: String, message: String) {
        val source = dirSource ?: return
        val line = "${Instant.now()} $level/$tag: $message\n"
        writer.execute {
            runCatching {
                val logDir = dir ?: source().also { dir = it }
                logDir.mkdirs()
                val file = File(logDir, LOG_NAME)
                if (file.exists() && file.length() + line.length > MAX_FILE_BYTES) {
                    val backup = File(logDir, BACKUP_NAME)
                    backup.delete()
                    file.renameTo(backup)
                }
                FileWriter(file, true).use { it.write(line) }
            }
        }
    }
}
