package com.ohrbit.app.ui.downloads

import com.ohrbit.app.ui.common.bookClick
import com.ohrbit.app.ui.common.WavyBar
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.rounded.DownloadForOffline
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ohrbit.app.media.BookDownload
import com.ohrbit.app.ui.common.BookCover
import com.ohrbit.app.ui.common.appContainer
import com.ohrbit.app.ui.common.formatBytes
import com.ohrbit.app.ui.home.AccountButton
import com.ohrbit.app.ui.home.EmptyState
import com.ohrbit.app.ui.main.Navigator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun DownloadsScreen(navigator: Navigator) {
    val c = appContainer()
    val downloads by c.downloads.books.collectAsStateWithLifecycle()
    val snapshot by c.library.snapshot.collectAsStateWithLifecycle()
    var confirmRemove by remember { mutableStateOf<Int?>(null) }
    val completedCount = downloads.values.count { it.state == BookDownload.State.Completed }
    val streamBytes by produceState(0L, downloads.size, completedCount) {
        value = withContext(Dispatchers.IO) { c.caches.streamCache.cacheSpace }
    }

    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.statusBars)) {
        androidx.compose.foundation.layout.Row(
            Modifier.fillMaxWidth().height(64.dp).padding(start = 4.dp, end = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            androidx.compose.material3.IconButton(onClick = navigator.back) {
                Icon(androidx.compose.material.icons.Icons.AutoMirrored.Rounded.ArrowBack, "Back")
            }
            Text("Downloads", style = MaterialTheme.typography.titleLarge, fontWeight = androidx.compose.ui.text.font.FontWeight.Medium, modifier = Modifier.weight(1f).padding(start = 4.dp))
            AccountButton(navigator.openSettings)
        }
        val list = remember(downloads, snapshot) {
            downloads.values.sortedWith(compareBy<BookDownload> { it.state == BookDownload.State.Completed }.thenBy { c.library.cachedCard(it.bookId)?.displayTitle })
        }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
            item {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    shape = MaterialTheme.shapes.large,
                    onClick = navigator.openSettings,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                ) {
                    Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.Storage, null, tint = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.width(16.dp))
                        Column(Modifier.weight(1f)) {
                            val downloaded = downloads.values.sumOf { it.bytesDownloaded }
                            Text("${formatBytes(downloaded)} downloaded", style = MaterialTheme.typography.titleSmall)
                            Text(
                                "${formatBytes(streamBytes)} saved while streaming · Manage in Settings",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
            if (list.isEmpty()) item {
                EmptyState(
                    "No downloads yet",
                    "Download a book to listen with no connection at all. Look for the download button on any book.",
                    Icons.Rounded.DownloadForOffline,
                )
            }
            items(list, key = { it.bookId }) { d ->
                val card = snapshot.books[d.bookId] ?: c.library.cachedCard(d.bookId)
                ListItem(
                    modifier = Modifier.animateItem().bookClick(card) { navigator.openBook(d.bookId) }.padding(horizontal = 4.dp),
                    colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surface),
                    leadingContent = {
                        BookCover(d.bookId, card?.displayTitle ?: "", card?.hasCover ?: false, card?.coverVersion, Modifier.size(56.dp), RoundedCornerShape(10.dp), finished = card?.isFinished == true, downloadBadge = false)
                    },
                    supportingContent = {
                        Column {
                            Text(
                                when {
                                    d.state == BookDownload.State.Completed -> "${card?.authorLine?.let { "$it · " } ?: ""}${formatBytes(d.bytesTotal)}"
                                    d.state == BookDownload.State.Failed -> "Download failed · open the book to try again"
                                    d.waitingForWifi -> "Waiting for Wi-Fi"
                                    d.state == BookDownload.State.Queued -> "Queued"
                                    else -> "Downloading · ${(d.fraction * 100).toInt()}% of ${formatBytes(d.bytesTotal)}"
                                },
                                maxLines = 1,
                            )
                            if (d.state != BookDownload.State.Completed) {
                                Spacer(Modifier.height(6.dp))
                                WavyBar(d.fraction, active = d.state == BookDownload.State.Downloading, modifier = Modifier.fillMaxWidth())
                            }
                        }
                    },
                    trailingContent = {
                        IconButton(onClick = { confirmRemove = d.bookId }) { Icon(Icons.Outlined.Delete, "Remove download") }
                    },
                ) { Text(card?.displayTitle ?: "Book ${d.bookId}", maxLines = 1) }
            }
        }
    }

    confirmRemove?.let { id ->
        val title = c.library.cachedCard(id)?.displayTitle ?: "this book"
        AlertDialog(
            onDismissRequest = { confirmRemove = null },
            title = { Text("Remove download?") },
            text = { Text("“$title” will no longer be available offline. Your listening progress is kept.") },
            confirmButton = { TextButton(onClick = { c.downloads.remove(id); confirmRemove = null }) { Text("Remove") } },
            dismissButton = { TextButton(onClick = { confirmRemove = null }) { Text("Cancel") } },
        )
    }
}
