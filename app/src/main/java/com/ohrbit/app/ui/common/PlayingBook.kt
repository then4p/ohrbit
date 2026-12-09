package com.ohrbit.app.ui.common

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle

/** The book in the player, and whether it's playing. */
@Immutable
data class PlayingBook(val bookId: Int, val isPlaying: Boolean)

/**
 * Which book is in the player and whether it's playing. The full playback state changes twice a
 * second while a book plays (its position); this changes only when the book or play/pause does,
 * so a screen that only needs to know which book is playing isn't recomposed with every tick.
 */
@Composable
fun rememberPlayingBook(): State<PlayingBook?> {
    val state = appContainer().playback.state.collectAsStateWithLifecycle()
    return remember(state) { derivedStateOf { state.value?.let { PlayingBook(it.bookId, it.isPlaying) } } }
}
