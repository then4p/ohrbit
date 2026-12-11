package com.ohrbit.app.ui.common

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import android.widget.Toast
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.RemoveDone
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ohrbit.app.AppContainer
import com.ohrbit.app.data.BookCard
import com.ohrbit.app.media.BookDownload
import kotlinx.coroutines.launch

/** Opens the long-press menu for a book. Provided once by MainScreen, used by every book item. */
val LocalBookMenu = staticCompositionLocalOf<(BookCard) -> Unit> { {} }

/** Tap opens the book; long press opens its menu (when the card is known). */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun Modifier.bookClick(card: BookCard?, onClick: () -> Unit): Modifier {
    if (card == null) return clickable(onClick = onClick)
    val menu = LocalBookMenu.current
    val haptics = LocalHapticFeedback.current
    return combinedClickable(
        onClick = onClick,
        onLongClickLabel = "Book options",
        onLongClick = { haptics.performHapticFeedback(HapticFeedbackType.LongPress); menu(card) },
    )
}

fun openExternalUrl(context: Context, url: String) {
    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
        if (context !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    runCatching { context.startActivity(intent) }.onFailure {
        Log.w("BookMenu", "couldn't open $url", it)
        Toast.makeText(context, "Couldn't open link", Toast.LENGTH_SHORT).show()
    }
}

suspend fun performSetListened(c: AppContainer, context: Context, card: BookCard, listened: Boolean) {
    runCatching { c.library.setListened(card, listened) }.onFailure {
        Log.w("BookMenu", "set status failed", it)
        Toast.makeText(context, "Couldn't reach the server", Toast.LENGTH_SHORT).show()
    }
}

suspend fun performResetProgress(c: AppContainer, context: Context, card: BookCard) {
    // Stop and forget locally first, so the player can't save the old position back.
    c.playback.unload(card.id)
    c.progress.forget(card.id)
    runCatching { c.library.resetProgress(card) }.onFailure {
        Log.w("BookMenu", "reset failed", it)
        Toast.makeText(context, "Couldn't reach the server", Toast.LENGTH_SHORT).show()
    }
}

@Composable
fun ResetProgressDialog(card: BookCard, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Reset progress?") },
        text = { Text("Your position, listening history and listened status for “${card.displayTitle}” will be cleared on this phone and the server.") },
        confirmButton = { TextButton(onClick = onConfirm) { Text("Reset") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

private data class BookMenuState(
    val listened: Boolean,
    val playingThis: Boolean,
    val canReset: Boolean,
    val playTitle: String,
    val playSubtitle: String?,
    val listenedTitle: String,
    val providerLabel: String,
    val webUrl: String?,
)

@Composable
private fun rememberBookMenuState(card: BookCard): BookMenuState {
    val c = appContainer()
    val np = rememberPlayingBook().value
    val position = c.progress.positions.collectAsStateWithLifecycle().value[card.id]
    val listened = card.isFinished
    val started = np?.bookId == card.id || (position?.fraction ?: 0f) > 0f || (card.readingProgress ?: 0.0) > 0.0
    val playingThis = np?.bookId == card.id && np.isPlaying
    // Only when there's something to reset: a position, history, or a status other than unread.
    val canReset = started || listened || card.readStatus?.status.let { it != null && it != "unread" }
    return BookMenuState(
        listened = listened,
        playingThis = playingThis,
        canReset = canReset,
        playTitle = if (playingThis) "Open player" else "Play now",
        playSubtitle = if (playingThis) null else if (started && !listened) "Continue where you left off" else "From the beginning",
        listenedTitle = if (listened) "Mark as not listened" else "Mark as listened",
        providerLabel = c.api.provider.label,
        webUrl = c.api.bookWebUrl(card.id),
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BookMenuSheet(
    card: BookCard,
    onDismiss: () -> Unit,
    onPlay: (BookCard) -> Unit,
    onReset: (BookCard) -> Unit,
    onDownload: (BookCard) -> Unit,
    onRemoveDownload: (BookCard) -> Unit,
    onOpenInServer: (String) -> Unit,
    setListened: (BookCard, Boolean) -> Unit,
) {
    val sheet = com.ohrbit.app.ui.player.rememberSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    fun close(then: () -> Unit = {}) {
        scope.launch { sheet.hide() }.invokeOnCompletion { onDismiss(); then() }
    }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheet) {
        Row(Modifier.padding(horizontal = 24.dp).padding(bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            BookCover(card.id, card.displayTitle, card.hasCover, card.coverVersion, Modifier.size(56.dp), RoundedCornerShape(10.dp), finished = card.isFinished)
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                Text(card.displayTitle, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (card.authorLine.isNotBlank()) {
                    Text(card.authorLine, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        val state = rememberBookMenuState(card)
        ListItem(
            modifier = Modifier.clickable { close { onPlay(card) } }.padding(horizontal = 8.dp),
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
            leadingContent = { Icon(Icons.Rounded.PlayArrow, null) },
            supportingContent = state.playSubtitle?.let { subtitle -> { Text(subtitle) } },
        ) { Text(state.playTitle) }
        ListItem(
            modifier = Modifier.clickable { close { setListened(card, !state.listened) } }.padding(horizontal = 8.dp),
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
            leadingContent = { Icon(if (state.listened) Icons.Rounded.RemoveDone else Icons.Rounded.CheckCircle, null) },
        ) { Text(state.listenedTitle) }
        val download = appContainer().downloads.books.collectAsStateWithLifecycle().value[card.id]
        val downloading = download?.state == BookDownload.State.Queued || download?.state == BookDownload.State.Downloading
        val downloaded = download?.state == BookDownload.State.Completed
        ListItem(
            modifier = Modifier.clickable { close { if (downloaded || downloading) onRemoveDownload(card) else onDownload(card) } }.padding(horizontal = 8.dp),
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
            leadingContent = {
                Icon(
                    when {
                        downloaded -> Icons.Rounded.Delete
                        downloading -> Icons.Rounded.Close
                        else -> Icons.Rounded.Download
                    }, null,
                )
            },
            supportingContent = if (downloading) ({ Text("${(download.fraction * 100).toInt()}% downloaded") }) else null,
        ) { Text(when { downloaded -> "Remove download"; downloading -> "Cancel download"; else -> "Download" }) }
        if (state.canReset) {
            ListItem(
                modifier = Modifier.clickable { close { onReset(card) } }.padding(horizontal = 8.dp),
                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                leadingContent = { Icon(Icons.Rounded.RestartAlt, null) },
            ) { Text("Reset progress") }
        }
        state.webUrl?.let { url ->
            ListItem(
                modifier = Modifier.clickable { close { onOpenInServer(url) } }.padding(horizontal = 8.dp),
                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                leadingContent = { Icon(Icons.AutoMirrored.Rounded.OpenInNew, null) },
            ) { Text("Open in ${state.providerLabel}") }
        }
        Spacer(Modifier.navigationBarsPadding())
    }
}

/** Overflow context menu for the book detail screen (same actions as [BookMenuSheet], minus play and downloads). */
@Composable
fun BookDetailMenu(
    expanded: Boolean,
    card: BookCard,
    onDismiss: () -> Unit,
    onReset: (BookCard) -> Unit,
    onOpenInServer: (String) -> Unit,
    setListened: (BookCard, Boolean) -> Unit,
) {
    val state = rememberBookMenuState(card)
    DropdownMenu(expanded = expanded, onDismissRequest = onDismiss) {
        DropdownMenuItem(
            text = { Text(state.listenedTitle) },
            leadingIcon = { Icon(if (state.listened) Icons.Rounded.RemoveDone else Icons.Rounded.CheckCircle, null) },
            onClick = { onDismiss(); setListened(card, !state.listened) },
        )
        if (state.canReset) {
            DropdownMenuItem(
                text = { Text("Reset progress") },
                leadingIcon = { Icon(Icons.Rounded.RestartAlt, null) },
                onClick = { onDismiss(); onReset(card) },
            )
        }
        state.webUrl?.let { url ->
            DropdownMenuItem(
                text = { Text("Open in ${state.providerLabel}") },
                leadingIcon = { Icon(Icons.AutoMirrored.Rounded.OpenInNew, null) },
                onClick = { onDismiss(); onOpenInServer(url) },
            )
        }
    }
}
