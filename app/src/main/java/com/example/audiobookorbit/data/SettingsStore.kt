package com.example.audiobookorbit.data

import android.content.Context
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** How much audio to keep on disk ahead of the playhead, so a dropped connection doesn't stop playback. */
enum class ReadAhead(val label: String, val description: String) {
    Smart("Smart", "The next 2 hours on Wi-Fi, the next 30 minutes on mobile data, topped up in batches"),
    WholeBook("Whole book", "Always cache the rest of the book while you listen"),
    Minimal("Next 30 minutes", "Use as little storage and data as possible"),
}

/** What the big player's seek bar spans. Whole-book makes long jumps easier in long books. */
enum class SeekBarScope(val label: String, val description: String) {
    Chapter("Current chapter", "Fine control within the chapter you're in"),
    Book("Whole book", "Jump anywhere in the book, with chapter marks"),
}

data class Settings(
    val readAhead: ReadAhead = ReadAhead.Smart,
    val streamCacheMb: Int = 500,
    val downloadOnWifiOnly: Boolean = true,
    val skipBackSec: Int = 10,
    val skipForwardSec: Int = 30,
    val speed: Float = 1.0f,
    val librarySort: LibrarySort = LibrarySort.RecentlyAdded,
    val seekBarScope: SeekBarScope = SeekBarScope.Chapter,
    val coverColors: Boolean = true,
)

class SettingsStore(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val _settings = MutableStateFlow(read())
    val settings: StateFlow<Settings> = _settings.asStateFlow()
    val current: Settings get() = _settings.value

    fun update(transform: (Settings) -> Settings) {
        val next = transform(_settings.value)
        prefs.edit {
            putString("read_ahead", next.readAhead.name)
            putInt("stream_cache_mb", next.streamCacheMb)
            putBoolean("download_wifi_only", next.downloadOnWifiOnly)
            putInt("skip_back", next.skipBackSec)
            putInt("skip_forward", next.skipForwardSec)
            putFloat("speed", next.speed)
            putString("library_sort", next.librarySort.name)
            putString("seek_bar_scope", next.seekBarScope.name)
            putBoolean("cover_colors", next.coverColors)
        }
        _settings.value = next
    }

    private fun read() = Settings(
        readAhead = enumOr(prefs.getString("read_ahead", null), ReadAhead.Smart),
        streamCacheMb = prefs.getInt("stream_cache_mb", 500),
        downloadOnWifiOnly = prefs.getBoolean("download_wifi_only", true),
        skipBackSec = prefs.getInt("skip_back", 10),
        skipForwardSec = prefs.getInt("skip_forward", 30),
        speed = prefs.getFloat("speed", 1.0f),
        librarySort = enumOr(prefs.getString("library_sort", null), LibrarySort.RecentlyAdded),
        seekBarScope = enumOr(prefs.getString("seek_bar_scope", null), SeekBarScope.Chapter),
        coverColors = prefs.getBoolean("cover_colors", true),
    )

    private inline fun <reified E : Enum<E>> enumOr(name: String?, default: E): E =
        name?.let { n -> enumValues<E>().firstOrNull { it.name == n } } ?: default
}
