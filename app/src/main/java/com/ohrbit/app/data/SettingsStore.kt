package com.ohrbit.app.data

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
    Window("Time window", "A stretch of time around where you are up close, the rest of the book squeezed at the ends"),
    Zoomed("Zoomed", "Your chapter (or hour) up close, the rest of the book squeezed at the ends"),
    Chapter("Current chapter", "Fine control within the chapter you're in"),
    Book("Entire book", "Jump anywhere in the book, with chapter marks"),
}

/** How the home screen is laid out. Picked in Settings, where each one has a preview. */
enum class HomeStyle(val label: String, val description: String) {
    Editorial("Editorial", "Big type and open space, with no cards"),
    Immersive("Immersive", "Your current book fills the top, in its cover's colours"),
    Carousel("Carousel", "Swipe between every book you're listening to"),
    Calm("Calm", "The fewest elements, with shelves in a grid"),
    Tonal("Expressive", "Bold shapes and tinted containers"),
    Classic("Classic", "The first Ohrbit home screen"),
}

/** How the library lays out books. Shelves (grouping by series) is a separate toggle on the screen itself. */
enum class LibraryLayout(val label: String, val description: String) {
    Wall("Cover wall", "Covers in a grid; pinch to fit 2, 3 or 4 in a row"),
    List("List", "One book per row with author, narrator and progress"),
}

/** How a phone held sideways lays out the player. Tablets in landscape always keep it beside the pages. */
enum class LandscapeLayout(val label: String, val description: String) {
    PlayerPane("Player beside pages", "The player stays open on the right while you browse"),
    FullScreen("Full-screen player", "The player covers the screen, with its cover beside the controls"),
}

/** How the phone's full player leads to its book's page and series. Being tried out: one will stay. */
enum class PlayerNav(val label: String, val description: String) {
    Links("Links", "Tap the title for the book's page, the series button for the series"),
    Scroll("Scroll", "Scroll down past the controls for the book, its series and chapters"),
    Swipes("Swipes", "Swipe right for the book's page, left for the series"),
}

data class Settings(
    val readAhead: ReadAhead = ReadAhead.Smart,
    val streamCacheMb: Int = 500,
    val downloadOnWifiOnly: Boolean = true,
    val skipBackSec: Int = 10,
    val skipForwardSec: Int = 30,
    val speed: Float = 1.0f,
    val librarySort: LibrarySort = LibrarySort.RecentlyAdded,
    val seekBarScope: SeekBarScope = SeekBarScope.Window,
    /** How much of the book the "Time window" seek bar zooms in on, in minutes. */
    val seekWindowMin: Int = 40,
    val coverColors: Boolean = true,
    val homeStyle: HomeStyle = HomeStyle.Editorial,
    val libraryLayout: LibraryLayout = LibraryLayout.Wall,
    /** Covers per row on the cover wall, 2 to 4. */
    val libraryColumns: Int = 3,
    /** Group the library by series (or by author for books outside a series). */
    val libraryShelves: Boolean = true,
    /** Starting a book (or resuming it from Home or its page) opens the full player. */
    val openPlayerOnPlay: Boolean = true,
    /** Progress lines ripple while playing or downloading. Off for a calmer look. */
    val wavyLines: Boolean = true,
    val landscapeLayout: LandscapeLayout = LandscapeLayout.PlayerPane,
    val playerNav: PlayerNav = PlayerNav.Links,
)

/** The lengths the "Time window" seek bar can zoom in on, in minutes. */
val SEEK_WINDOW_CHOICES = listOf(20, 30, 40, 60, 90)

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
            // Saved only when the listener picks it, so a later change of default reaches
            // everyone who never chose.
            if (next.seekBarScope != _settings.value.seekBarScope) putString("seek_bar_scope_v3", next.seekBarScope.name)
            putInt("seek_window_min", next.seekWindowMin)
            putBoolean("cover_colors", next.coverColors)
            putString("home_style", next.homeStyle.name)
            putString("library_layout", next.libraryLayout.name)
            putInt("library_columns", next.libraryColumns)
            putBoolean("library_shelves", next.libraryShelves)
            putBoolean("open_player_on_play", next.openPlayerOnPlay)
            putBoolean("wavy_lines", next.wavyLines)
            putString("landscape_layout", next.landscapeLayout.name)
            putString("player_nav", next.playerNav.name)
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
        // A new key since 0.3.0: 0.2.0 and older saved this whenever any setting changed, so
        // their stored value says nothing about a real choice.
        seekBarScope = enumOr(prefs.getString("seek_bar_scope_v3", null), SeekBarScope.Window),
        seekWindowMin = prefs.getInt("seek_window_min", 40).takeIf { it in SEEK_WINDOW_CHOICES } ?: 40,
        coverColors = prefs.getBoolean("cover_colors", true),
        homeStyle = enumOr(prefs.getString("home_style", null), HomeStyle.Editorial),
        libraryLayout = enumOr(prefs.getString("library_layout", null), LibraryLayout.Wall),
        libraryColumns = prefs.getInt("library_columns", 3).coerceIn(2, 4),
        libraryShelves = prefs.getBoolean("library_shelves", true),
        openPlayerOnPlay = prefs.getBoolean("open_player_on_play", true),
        wavyLines = prefs.getBoolean("wavy_lines", true),
        landscapeLayout = enumOr(prefs.getString("landscape_layout", null), LandscapeLayout.PlayerPane),
        playerNav = enumOr(prefs.getString("player_nav", null), PlayerNav.Links),
    )

    private inline fun <reified E : Enum<E>> enumOr(name: String?, default: E): E =
        name?.let { n -> enumValues<E>().firstOrNull { it.name == n } } ?: default
}
