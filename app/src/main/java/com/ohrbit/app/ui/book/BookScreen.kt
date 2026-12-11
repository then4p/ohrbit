@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package com.ohrbit.app.ui.book

import kotlinx.coroutines.delay
import androidx.compose.material3.CircularWavyProgressIndicator
import com.ohrbit.app.ui.common.WavyBar
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material.icons.rounded.WifiOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.text.HtmlCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.ohrbit.app.AppContainer
import com.ohrbit.app.data.AudiobookManifest
import com.ohrbit.app.data.BookCard
import com.ohrbit.app.data.BookDetail
import com.ohrbit.app.data.BookTimeline
import com.ohrbit.app.data.formatSeriesLink
import com.ohrbit.app.media.BookDownload
import com.ohrbit.app.ui.common.BookCover
import com.ohrbit.app.ui.common.BookDetailMenu
import com.ohrbit.app.ui.common.ResetProgressDialog
import com.ohrbit.app.ui.common.appContainer
import com.ohrbit.app.ui.common.formatBytes
import com.ohrbit.app.ui.common.formatClock
import com.ohrbit.app.ui.common.formatDuration
import com.ohrbit.app.ui.common.openExternalUrl
import com.ohrbit.app.ui.common.performResetProgress
import com.ohrbit.app.ui.common.performSetListened
import com.ohrbit.app.ui.home.progressOf
import com.ohrbit.app.ui.main.Navigator
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonNull

data class BookState(
    val card: BookCard? = null,
    val detail: BookDetail? = null,
    val manifest: AudiobookManifest? = null,
    val loading: Boolean = true,
    val unavailable: Boolean = false,
)

class BookViewModel(private val c: AppContainer, private val id: Int) : ViewModel() {
    // Whatever the phone already has is there on the first frame, so the page slides in complete
    // instead of re-laying itself out mid-animation.
    private val _state = MutableStateFlow(BookState(card = c.library.cachedCard(id), manifest = c.library.manifestInMemory(id)))
    val state = _state.asStateFlow()

    init {
        viewModelScope.launch {
            c.library.snapshot.collect { snap ->
                snap.books[id]?.let { card ->
                    _state.update { if (it.card == null) it.copy(card = card) else it }
                }
            }
        }
        viewModelScope.launch {
            c.library.changes.collect { change ->
                if (change.id != id) return@collect
                _state.update { s ->
                    val base = s.card ?: c.library.cachedCard(id)
                    if (base != null) s.copy(card = change.apply(base)) else s
                }
            }
        }
        val opened = android.os.SystemClock.elapsedRealtime()
        viewModelScope.launch {
            if (_state.value.manifest == null) c.library.cachedManifest(id)?.let { m -> _state.update { it.copy(manifest = m) } }
            val manifest = c.library.manifest(id)
            val detail = c.library.detail(id)
            // Fresh data from the server waits for the opening slide to finish before it's shown.
            val sinceOpen = android.os.SystemClock.elapsedRealtime() - opened
            if (sinceOpen < SETTLE_MS) delay(SETTLE_MS - sinceOpen)
            _state.update { it.copy(manifest = manifest ?: it.manifest, detail = detail, loading = false, unavailable = manifest == null && it.manifest == null) }
        }
    }

    private companion object {
        const val SETTLE_MS = 500L
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BookScreen(
    bookId: Int,
    navigator: Navigator,
    /** On a tablet, the page in the minimized player's place: a Player button replaces Back. */
    showPlayer: (() -> Unit)? = null,
) {
    val c = appContainer()
    val vm: BookViewModel = viewModel(key = "book-$bookId") { BookViewModel(c, bookId) }
    val state by vm.state.collectAsStateWithLifecycle()
    val positions by c.progress.positions.collectAsStateWithLifecycle()
    // The position changes twice a second while this book plays: only the parts that show it
    // read it (see globalPos), so the rest of the page isn't recomposed with every tick.
    val nowPlayingState = c.playback.state.collectAsStateWithLifecycle()
    val nowPlaying by com.ohrbit.app.ui.common.rememberPlayingBook()
    val downloads by c.downloads.books.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var confirmRemove by remember { mutableStateOf(false) }
    var menuOpen by remember { mutableStateOf(false) }
    var resetCard by remember { mutableStateOf<BookCard?>(null) }

    val manifest = state.manifest
    val timeline = remember(manifest) { manifest?.let(::BookTimeline) }
    val title = state.card?.displayTitle ?: manifest?.book?.title ?: state.detail?.title ?: ""
    val authors = state.card?.authorLine?.ifBlank { null } ?: manifest?.book?.authors?.joinToString(", ").orEmpty()
    val narrators = manifest?.book?.narrators?.joinToString(", ")?.ifBlank { null }
    val seriesName = state.card?.seriesName?.takeIf { it.isNotBlank() } ?: state.detail?.seriesName?.takeIf { it.isNotBlank() }
    val seriesIndex = state.card?.seriesIndex?.takeUnless { it is JsonNull } ?: state.detail?.seriesIndex
    val hasCover = state.card?.hasCover ?: manifest?.book?.hasCover ?: false
    val coverVersion = state.card?.coverVersion ?: state.detail?.coverVersion
    val local = positions[bookId]
    val isCurrent = nowPlaying?.bookId == bookId
    val isPlaying = isCurrent && nowPlaying?.isPlaying == true
    fun globalPos(): Long = nowPlayingState.value?.takeIf { it.bookId == bookId }?.positionMs ?: local?.globalMs ?: 0L
    val progress = state.card?.let { progressOf(it, local) } ?: local?.fraction
    var chaptersOpen by rememberSaveable(bookId) { mutableStateOf(false) }
    val cardFinished = state.card?.isFinished == true
    val cardNotListened = state.card?.readStatus?.status.let { it != null && it != "read" }
    val finished by remember(cardFinished, cardNotListened, timeline, local) {
        derivedStateOf { cardFinished || (!cardNotListened && timeline != null && globalPos().let { it >= timeline.totalMs - 5_000 && it > 0 }) }
    }
    val menuCard = state.card ?: if (manifest != null || state.detail != null) {
        BookCard(
            id = bookId,
            title = title.ifBlank { null },
            subtitle = state.detail?.subtitle,
            authors = manifest?.book?.authors.orEmpty(),
            narrators = manifest?.book?.narrators.orEmpty(),
            seriesName = seriesName,
            seriesIndex = seriesIndex,
            hasCover = hasCover,
            coverVersion = coverVersion.orEmpty(),
        )
    } else null
    val currentChapter by remember(timeline, local) { derivedStateOf { timeline?.chapterIndexAt(globalPos()) ?: -1 } }
    // Shown in minutes, so it changes about once a minute.
    val timeLeft by remember(timeline, local) { derivedStateOf { timeline?.let { formatDuration((it.totalMs - globalPos()).coerceAtLeast(0)) } } }
    val download = downloads[bookId]

    // The player sits to the right of the playing book's page: swiping left brings it back.
    com.ohrbit.app.ui.player.SwipeToPlayer(playerOnLeft = false, enabled = isCurrent && !navigator.playerBeside && showPlayer == null, onOpen = { navigator.swipeBackToPlayer(false) }) {
    Column(Modifier.fillMaxSize()) {
        TopAppBar(
            title = {},
            navigationIcon = {
                if (showPlayer != null) {
                    androidx.compose.material3.FilledTonalButton(
                        onClick = showPlayer,
                        contentPadding = PaddingValues(start = 10.dp, end = 16.dp),
                        modifier = Modifier.padding(start = 8.dp),
                    ) {
                        Icon(Icons.Rounded.KeyboardArrowUp, null)
                        Spacer(Modifier.width(6.dp))
                        Text("Player")
                    }
                } else IconButton(onClick = navigator.back) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
            },
            actions = { com.ohrbit.app.ui.home.AccountButton(navigator.openSettings) },
            colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface),
        )
        // Held sideways the page is short: the cover goes beside the details (or, in a narrow
        // pane, a small one beside the title) instead of filling the screen above them.
        BoxWithConstraints(Modifier.fillMaxSize()) {
        val short = maxHeight < 560.dp && maxWidth > maxHeight
        val split = short && maxWidth >= 600.dp
        val coverSide = minOf(maxHeight - 32.dp, 280.dp)
        val cover: @Composable (Modifier) -> Unit = { m ->
            BookCover(
                bookId, title, hasCover, coverVersion,
                m.aspectRatio(1f).shadow(12.dp, RoundedCornerShape(20.dp)),
                RoundedCornerShape(20.dp), thumbnail = false, titleSize = 18.dp, finished = finished, downloadBadge = false,
            )
        }
        val details: @Composable (Boolean) -> Unit = { centred ->
            val align = if (centred) TextAlign.Center else TextAlign.Start
            Text(title, style = MaterialTheme.typography.headlineSmall, textAlign = align)
            state.detail?.subtitle?.takeIf { it.isNotBlank() }?.let {
                Text(it, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = align)
            }
            Spacer(Modifier.height(6.dp))
            seriesName?.let { series ->
                val label = remember(series, seriesIndex) { formatSeriesLink(series, seriesIndex) }
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(onClickLabel = "Open series") { navigator.openSeries(series) }
                        .padding(start = if (centred) 6.dp else 0.dp, end = 2.dp, top = 2.dp, bottom = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        label,
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    Icon(
                        Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(16.dp),
                    )
                }
                Spacer(Modifier.height(2.dp))
            }
            if (authors.isNotBlank()) Text(authors, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.primary, textAlign = align)
            if (narrators != null) Text("Narrated by $narrators", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = align)
            Spacer(Modifier.height(if (short) 8.dp else 12.dp))
            val facts = buildList {
                timeline?.let { add(formatDuration(it.totalMs)) }
                timeline?.chapters?.size?.takeIf { it > 1 }?.let { add("$it chapters") }
                state.detail?.publishedYear?.let { add(it.toString()) }
            }
            if (facts.isNotEmpty()) Text(facts.joinToString(" · "), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Row(Modifier.fillMaxSize()) {
        if (split) cover(Modifier.padding(start = 24.dp, top = 8.dp).size(coverSide))
        LazyColumn(Modifier.weight(1f).fillMaxHeight(), contentPadding = PaddingValues(bottom = 24.dp)) {
            item {
                when {
                    split -> Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp)) { details(false) }
                    short -> Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp), verticalAlignment = Alignment.CenterVertically) {
                        cover(Modifier.size(112.dp))
                        Spacer(Modifier.width(16.dp))
                        Column(Modifier.weight(1f)) { details(false) }
                    }
                    else -> Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        cover(Modifier.widthIn(max = 260.dp).fillMaxWidth(0.66f))
                        Spacer(Modifier.height(24.dp))
                        details(true)
                    }
                }
            }

            item {
                Column(Modifier.padding(horizontal = 24.dp, vertical = 20.dp)) {
                    if (progress != null && !finished && timeline != null) {
                        WavyBar(progress, active = isCurrent && isPlaying, modifier = Modifier.fillMaxWidth())
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "$timeLeft left",
                            style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(16.dp))
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Button(
                            onClick = {
                                if (isCurrent) {
                                    c.playback.togglePlayPause()
                                    if (!isPlaying) navigator.startedListening()
                                } else { c.playback.play(bookId, if (finished) 0L else null); navigator.startedListening() }
                            },
                            enabled = manifest != null,
                            modifier = Modifier.weight(1f).height(56.dp),
                            contentPadding = ButtonDefaults.ButtonWithIconContentPadding,
                        ) {
                            Icon(
                                when { isPlaying -> Icons.Rounded.Pause; finished -> Icons.Rounded.Replay; else -> Icons.Rounded.PlayArrow },
                                null, Modifier.size(ButtonDefaults.IconSize),
                            )
                            Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                            Text(
                                when {
                                    isPlaying -> "Pause"
                                    finished -> "Listen again"
                                    (progress ?: 0f) > 0f || isCurrent -> "Resume"
                                    else -> "Play"
                                },
                                style = MaterialTheme.typography.titleMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        DownloadButton(
                            download,
                            enabled = manifest != null,
                            onDownload = {
                                navigator.ensureNotificationPermission()
                                val base = c.sessions.current?.baseUrl ?: return@DownloadButton
                                c.downloads.download(bookId, manifest!!, if (finished) 0L else globalPos()) { c.api.assetUrl(base, bookId, it) }
                            },
                            onRemove = { confirmRemove = true },
                        )
                        Box {
                            FilledTonalIconButton(
                                onClick = { menuOpen = true },
                                enabled = menuCard != null,
                                modifier = Modifier.size(56.dp),
                            ) {
                                Icon(Icons.Rounded.MoreVert, "More options")
                            }
                            menuCard?.let { card ->
                                BookDetailMenu(
                                    expanded = menuOpen,
                                    card = card,
                                    onDismiss = { menuOpen = false },
                                    onReset = { resetCard = it },
                                    onOpenInServer = { url -> openExternalUrl(context, url) },
                                    setListened = { book, listened ->
                                        scope.launch { performSetListened(c, context, book, listened) }
                                    },
                                )
                            }
                        }
                    }
                    download?.let { d ->
                        val status = when {
                            d.state == BookDownload.State.Completed -> "Downloaded · ${formatBytes(d.bytesTotal)} · plays without a connection"
                            d.state == BookDownload.State.Failed -> "Download failed — tap the button to try again"
                            d.waitingForWifi -> "Download waits for Wi-Fi (change this in Settings)"
                            else -> "Downloading · ${(d.fraction * 100).toInt()}%"
                        }
                        Text(status, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 10.dp))
                    }
                    if (state.unavailable) {
                        Row(Modifier.padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Rounded.WifiOff, null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("You're offline and this book hasn't been downloaded.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            }

            state.detail?.description?.takeIf { it.isNotBlank() }?.let { html ->
                item { Description(html) }
            }

            if (timeline != null && timeline.chapters.size > 1) {
                // Collapsed by default: the player's chapter list is the main way to jump around.
                item {
                    Row(
                        Modifier.fillMaxWidth().padding(top = 8.dp).clickable { chaptersOpen = !chaptersOpen }.padding(horizontal = 24.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("Chapters", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "  ·  ${timeline.chapters.size}", style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f),
                        )
                        val rotation by animateFloatAsState(if (chaptersOpen) 180f else 0f, label = "chevron")
                        Icon(
                            Icons.Rounded.ExpandMore, if (chaptersOpen) "Hide chapters" else "Show chapters",
                            Modifier.graphicsLayer { rotationZ = rotation },
                        )
                    }
                }
                if (chaptersOpen) itemsIndexed(timeline.chapters, key = { _, ch -> ch.id }) { i, ch ->
                    val current = i == currentChapter && (isCurrent || local != null)
                    Row(
                        Modifier.fillMaxWidth()
                            .clickable { c.playback.play(bookId, ch.startMs); navigator.startedListening() }
                            .padding(horizontal = 24.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(Modifier.width(36.dp)) {
                            if (current && isPlaying) Icon(Icons.Rounded.GraphicEq, "Playing", tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                            else Text("${i + 1}", style = MaterialTheme.typography.labelLarge, color = if (current) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Text(
                            ch.title, modifier = Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.bodyLarge,
                            color = if (current) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                            fontWeight = if (current) FontWeight.Medium else FontWeight.Normal,
                        )
                        Text(formatClock(ch.endMs - ch.startMs), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
        }
        }
    }
    }

    if (confirmRemove) {
        AlertDialog(
            onDismissRequest = { confirmRemove = false },
            title = { Text("Remove download?") },
            text = { Text("This book will no longer be available offline. Your listening progress is kept.") },
            confirmButton = { TextButton(onClick = { c.downloads.remove(bookId); confirmRemove = false }) { Text("Remove") } },
            dismissButton = { TextButton(onClick = { confirmRemove = false }) { Text("Cancel") } },
        )
    }

    resetCard?.let { card ->
        ResetProgressDialog(
            card = card,
            onDismiss = { resetCard = null },
            onConfirm = {
                resetCard = null
                scope.launch { performResetProgress(c, context, card) }
            },
        )
    }
}

@Composable
private fun DownloadButton(download: BookDownload?, enabled: Boolean, onDownload: () -> Unit, onRemove: () -> Unit) {
    when (download?.state) {
        null -> FilledTonalIconButton(onClick = onDownload, enabled = enabled, modifier = Modifier.size(56.dp)) {
            Icon(Icons.Rounded.Download, "Download for offline")
        }
        BookDownload.State.Completed -> FilledTonalIconButton(onClick = onRemove, modifier = Modifier.size(56.dp)) {
            Icon(Icons.Rounded.DownloadDone, "Downloaded. Tap to remove")
        }
        BookDownload.State.Failed -> FilledTonalIconButton(onClick = onDownload, modifier = Modifier.size(56.dp)) {
            Icon(Icons.Rounded.ErrorOutline, "Download failed. Tap to retry", tint = MaterialTheme.colorScheme.error)
        }
        else -> FilledTonalIconButton(onClick = onRemove, modifier = Modifier.size(56.dp)) {
            Box(contentAlignment = Alignment.Center) {
                if (download.state == BookDownload.State.Queued || download.fraction == 0f) CircularWavyProgressIndicator(Modifier.size(40.dp), amplitude = com.ohrbit.app.ui.common.indeterminateAmplitude())
                else {
                    val shown by animateFloatAsState(download.fraction, MaterialTheme.motionScheme.slowEffectsSpec(), label = "download")
                    val waves = com.ohrbit.app.ui.common.wavesOn()
                    CircularWavyProgressIndicator(progress = { shown }, modifier = Modifier.size(40.dp), amplitude = { if (waves) 1f else 0f })
                }
                Icon(Icons.Rounded.Download, "Downloading. Tap to cancel", Modifier.size(16.dp))
            }
        }
    }
}

@Composable
private fun Description(html: String) {
    var expanded by remember { mutableStateOf(false) }
    val text = remember(html) { HtmlCompat.fromHtml(html, HtmlCompat.FROM_HTML_MODE_COMPACT).toString().trim() }
    Column(Modifier.padding(horizontal = 24.dp).animateContentSize()) {
        HorizontalDivider(Modifier.padding(bottom = 16.dp), color = MaterialTheme.colorScheme.outlineVariant)
        Text("About this book", style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(8.dp))
        Text(
            text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = if (expanded) Int.MAX_VALUE else 4, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.clickable { expanded = !expanded },
        )
        if (!expanded && text.length > 220) TextButton(onClick = { expanded = true }, contentPadding = PaddingValues(0.dp)) { Text("More") }
        Spacer(Modifier.height(8.dp))
    }
}
