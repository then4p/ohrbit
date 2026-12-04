package com.ohrbit.app.ui.common

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.material.icons.rounded.RemoveDone
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ohrbit.app.data.BookCard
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BookMenuSheet(
    card: BookCard,
    onDismiss: () -> Unit,
    onPlay: (BookCard) -> Unit,
    onReset: (BookCard) -> Unit,
    onDownload: (BookCard) -> Unit,
    onRemoveDownload: (BookCard) -> Unit,
    setListened: (BookCard, Boolean) -> Unit,
) {
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    fun close(then: () -> Unit = {}) {
        scope.launch { sheet.hide() }.invokeOnCompletion { onDismiss(); then() }
    }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheet) {
        Row(Modifier.padding(horizontal = 24.dp).padding(bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            BookCover(card.id, card.displayTitle, card.hasCover, card.coverVersion, Modifier.size(56.dp), RoundedCornerShape(10.dp), finished = card.isFinished)
            Spacer(Modifier.width(16.dp))
            androidx.compose.foundation.layout.Column(Modifier.weight(1f)) {
                Text(card.displayTitle, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (card.authorLine.isNotBlank()) {
                    Text(card.authorLine, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        val listened = card.isFinished
        val np = appContainer().playback.state.collectAsStateWithLifecycle().value
        val position = appContainer().progress.positions.collectAsStateWithLifecycle().value[card.id]
        val started = np?.bookId == card.id || (position?.fraction ?: 0f) > 0f || (card.readingProgress ?: 0.0) > 0.0
        val playingThis = np?.bookId == card.id && np.isPlaying
        ListItem(
            modifier = Modifier.clickable { close { onPlay(card) } }.padding(horizontal = 8.dp),
            colors = ListItemDefaults.colors(containerColor = androidx.compose.ui.graphics.Color.Transparent),
            leadingContent = { Icon(Icons.Rounded.PlayArrow, null) },
            headlineContent = { Text(if (playingThis) "Open player" else "Play now") },
            supportingContent = if (playingThis) null else ({
                Text(if (started && !listened) "Continue where you left off" else "From the beginning")
            }),
        )
        ListItem(
            modifier = Modifier.clickable { close { setListened(card, !listened) } }.padding(horizontal = 8.dp),
            colors = ListItemDefaults.colors(containerColor = androidx.compose.ui.graphics.Color.Transparent),
            leadingContent = { Icon(if (listened) Icons.Rounded.RemoveDone else Icons.Rounded.CheckCircle, null) },
            headlineContent = { Text(if (listened) "Mark as not listened" else "Mark as listened") },
        )
        val download = appContainer().downloads.books.collectAsStateWithLifecycle().value[card.id]
        val downloading = download?.state == com.ohrbit.app.media.BookDownload.State.Queued || download?.state == com.ohrbit.app.media.BookDownload.State.Downloading
        val downloaded = download?.state == com.ohrbit.app.media.BookDownload.State.Completed
        ListItem(
            modifier = Modifier.clickable { close { if (downloaded || downloading) onRemoveDownload(card) else onDownload(card) } }.padding(horizontal = 8.dp),
            colors = ListItemDefaults.colors(containerColor = androidx.compose.ui.graphics.Color.Transparent),
            leadingContent = {
                Icon(
                    when {
                        downloaded -> Icons.Rounded.Delete
                        downloading -> Icons.Rounded.Close
                        else -> Icons.Rounded.Download
                    }, null,
                )
            },
            headlineContent = { Text(when { downloaded -> "Remove download"; downloading -> "Cancel download"; else -> "Download" }) },
            supportingContent = if (downloading) ({ Text("${(download!!.fraction * 100).toInt()}% downloaded") }) else null,
        )
        // Only when there's something to reset: a position, history, or a status other than unread.
        if (started || listened || card.readStatus?.status.let { it != null && it != "unread" }) {
            ListItem(
                modifier = Modifier.clickable { close { onReset(card) } }.padding(horizontal = 8.dp),
                colors = ListItemDefaults.colors(containerColor = androidx.compose.ui.graphics.Color.Transparent),
                leadingContent = { Icon(Icons.Rounded.RestartAlt, null) },
                headlineContent = { Text("Reset progress") },
            )
        }
        Spacer(Modifier.navigationBarsPadding())
    }
}
