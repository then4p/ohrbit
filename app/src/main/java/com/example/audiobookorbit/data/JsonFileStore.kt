package com.example.audiobookorbit.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import java.io.File

/**
 * A JSON document on disk, written atomically (temp file + rename) so a crash never corrupts it.
 * The parsed value is kept in memory after the first read: only this process writes the file, and
 * re-parsing it on every access (the manifests file holds every book's chapter list) caused
 * garbage-collection hitches, for example while a book page slid in.
 */
class JsonFileStore<T>(private val file: File, private val serializer: KSerializer<T>, private val default: () -> T) {
    private val mutex = Mutex()
    @Volatile private var memory: Any? = UNREAD

    suspend fun read(): T = mutex.withLock { readUnlocked() }

    /** The value if it's already in memory, without waiting for the disk; null otherwise. */
    @Suppress("UNCHECKED_CAST")
    fun peek(): T? = memory.takeIf { it !== UNREAD } as T?

    suspend fun update(transform: (T) -> T): T = mutex.withLock {
        val current = readUnlocked()
        val next = transform(current)
        if (next == current) return@withLock current // nothing changed: skip the rewrite
        memory = next
        withContext(Dispatchers.IO) {
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.writeText(AppJson.encodeToString(serializer, next))
            if (!tmp.renameTo(file)) {
                file.delete(); tmp.renameTo(file)
            }
        }
        next
    }

    @Suppress("UNCHECKED_CAST")
    private suspend fun readUnlocked(): T {
        memory.takeIf { it !== UNREAD }?.let { return it as T }
        return withContext(Dispatchers.IO) {
            if (!file.exists()) default()
            else runCatching { AppJson.decodeFromString(serializer, file.readText()) }.getOrElse { default() }
        }.also { memory = it }
    }

    private companion object {
        val UNREAD = Any()
    }
}
