@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package com.example.audiobookorbit.ui.home

import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.ui.unit.lerp
import androidx.compose.ui.semantics.Role
import androidx.compose.material3.ripple
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.animation.Crossfade
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.CloudDone
import androidx.compose.foundation.layout.offset
import androidx.compose.animation.togetherWith
import androidx.compose.animation.AnimatedContent
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.runtime.DisposableEffect
import com.example.audiobookorbit.ui.player.CoverThemed
import kotlinx.coroutines.flow.collectLatest
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import kotlinx.coroutines.delay
import androidx.compose.material.icons.rounded.Check
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Color
import androidx.compose.material3.CircularWavyProgressIndicator
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.scaleOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.fadeIn
import androidx.compose.animation.AnimatedVisibility
import com.example.audiobookorbit.ui.common.WavyBar
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.audiobookorbit.AppContainer
import com.example.audiobookorbit.data.BookCard
import com.example.audiobookorbit.data.HomeContent
import com.example.audiobookorbit.data.LocalPosition
import com.example.audiobookorbit.ui.common.BookCover
import com.example.audiobookorbit.ui.common.appContainer
import com.example.audiobookorbit.ui.common.formatDuration
import com.example.audiobookorbit.ui.main.Navigator
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class HomeState(val content: HomeContent? = null, val refreshing: Boolean = true)

class HomeViewModel(private val c: AppContainer) : ViewModel() {
    private val _state = MutableStateFlow(HomeState())
    val state = _state.asStateFlow()

    init { refresh() }

    /**
     * Reloads Home and syncs progress with the server. Automatic refreshes (opening Home, pausing
     * playback) happen at most every 30 minutes and otherwise show what's saved on the phone;
     * pulling down ([force]) always goes to the server.
     */
    private var running: kotlinx.coroutines.Job? = null

    fun refresh(force: Boolean = false) {
        if (running?.isActive == true) return // a sync is already under way; its spinner stays
        val now = android.os.SystemClock.elapsedRealtime()
        if (!force && lastSync != 0L && now - lastSync < AUTO_SYNC_EVERY_MS) {
            if (_state.value.content == null) c.library.savedHome()?.let { _state.value = HomeState(it, refreshing = false) }
            if (_state.value.content != null) {
                // Showing what's saved; nothing is loading, so no spinner.
                _state.value = _state.value.copy(refreshing = false)
                return
            }
        }
        lastSync = now
        _state.value = _state.value.copy(refreshing = true)
        running = viewModelScope.launch {
            // Sync progress both ways alongside the library reload, so the lists reflect it.
            runCatching { c.playback.syncNow() }
            val content = runCatching { c.library.home() }.onFailure { android.util.Log.w("Home", "home failed", it) }.getOrNull()
            _state.value = HomeState(content ?: _state.value.content, refreshing = false)
            // Couldn't reach the server: try again in 5 minutes rather than 30.
            if (content == null || content.fromCache) lastSync = now - AUTO_SYNC_EVERY_MS + 5 * 60_000L
        }
    }

    companion object {
        private const val AUTO_SYNC_EVERY_MS = 30 * 60_000L
        /** Shared by every Home instance in this process, so recreating the screen doesn't resync. */
        @Volatile private var lastSync = 0L
    }
}

/** Progress for a card: this device's position when known (it's newest), else the server's figure. */
fun progressOf(card: BookCard, local: LocalPosition?): Float? =
    local?.fraction?.takeIf { it > 0f } ?: card.readingProgress?.let { (it / 100.0).toFloat() }?.takeIf { it > 0f }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(navigator: Navigator) {
    val c = appContainer()
    val vm: HomeViewModel = viewModel { HomeViewModel(c) }
    val state by vm.state.collectAsStateWithLifecycle()
    val positions by c.progress.positions.collectAsStateWithLifecycle()
    val nowPlaying by c.playback.state.collectAsStateWithLifecycle()
    val session by c.sessions.session.collectAsStateWithLifecycle()
    val needsReauth by c.sessions.needsReauth.collectAsStateWithLifecycle()

    // Re-read progress when playback pauses, so "Continue listening" reorders itself.
    LaunchedEffect(nowPlaying?.isPlaying) { if (nowPlaying?.isPlaying == false && state.content != null) vm.refresh() }

    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.statusBars)) {
        Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 8.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.Headphones, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(26.dp))
            Spacer(Modifier.width(10.dp))
            Text("Ohrbit", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
            SyncAvatar((session?.displayName ?: "?").take(1).uppercase(), onClick = navigator.openSettings)
        }

        PullToRefreshBox(isRefreshing = state.refreshing && state.content != null, onRefresh = { vm.refresh(force = true) }, modifier = Modifier.fillMaxSize()) {
            val content = state.content
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
                if (needsReauth) item {
                    Banner(
                        "You've been signed out",
                        "Downloaded books still play. Sign in to stream and sync your progress.",
                        action = "Sign in", onAction = navigator.signInAgain,
                    )
                } else if (content?.fromCache == true) item {
                    Banner("You're offline", "Showing books from your last visit. Downloaded books play as usual.", icon = true)
                }

                if (content == null) {
                    if (!state.refreshing) item { EmptyState("Couldn't reach your server", "Pull down to try again.") }
                    return@LazyColumn
                }
                val cont = content.continueListening
                if (cont.isEmpty() && content.history.isEmpty() && content.recentlyAdded.isEmpty()) {
                    item { EmptyState("No audiobooks yet", "Audiobooks you add to BookOrbit show up here.") }
                }
                if (cont.isNotEmpty()) {
                    item { SectionTitle("Continue listening") }
                    item {
                        val first = cont.first()
                        val playingThis = nowPlaying?.bookId == first.id && nowPlaying?.isPlaying == true
                        val isCurrent = nowPlaying?.bookId == first.id
                        // Report whether this card (for the current book) is mostly on screen.
                        DisposableEffect(isCurrent) { onDispose { navigator.setPlayingCardVisible(false) } }
                        var shown by remember { mutableStateOf(false) }
                        LaunchedEffect(isCurrent, shown) { navigator.setPlayingCardVisible(isCurrent && shown) }
                        HeroCard(
                            modifier = Modifier.onGloballyPositioned { coords ->
                                val h = coords.size.height.takeIf { it > 0 } ?: return@onGloballyPositioned
                                val fraction = coords.boundsInWindow().height / h
                                // A little hysteresis so the mini player doesn't flicker at the edge.
                                shown = if (shown) fraction > 0.35f else fraction > 0.6f
                            },
                            card = first, local = positions[first.id], playing = playingThis,
                            onOpen = { navigator.openBook(first.id) },
                            onPlay = {
                                if (nowPlaying?.bookId == first.id) c.playback.togglePlayPause()
                                else { c.playback.play(first.id); navigator.openPlayer() }
                            },
                        )
                        Spacer(Modifier.height(16.dp))
                    }
                }
                if (content.history.isNotEmpty()) {
                    item { SectionTitle("History") }
                    item { CoverRow(content.history, positions) { navigator.openBook(it) } }
                }
                if (content.recentlyAdded.isNotEmpty()) {
                    item { SectionTitle("Recently added") }
                    item { CoverRow(content.recentlyAdded, positions) { navigator.openBook(it) } }
                }
            }
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(text, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 24.dp, bottom = 12.dp))
}

@Composable
private fun HeroCard(modifier: Modifier = Modifier, card: BookCard, local: LocalPosition?, playing: Boolean, onOpen: () -> Unit, onPlay: () -> Unit) {
    val progress = progressOf(card, local)
    CoverThemed(card.id, card.hasCover, card.coverVersion) {
    Surface(
        onClick = onOpen,
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = MaterialTheme.colorScheme.onSurface,
        modifier = modifier.fillMaxWidth().padding(horizontal = 16.dp),
    ) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            BookCover(card.id, card.displayTitle, card.hasCover, card.coverVersion, Modifier.size(104.dp), RoundedCornerShape(14.dp), titleSize = 0.dp, finished = card.isFinished)
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                Text(card.displayTitle, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(card.authorLine, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(12.dp))
                if (progress != null) {
                    WavyBar(progress, active = playing, modifier = Modifier.fillMaxWidth())
                    Spacer(Modifier.height(6.dp))
                    val left = local?.let { it.totalMs - it.globalMs }
                    Text(
                        if (left != null && left > 0) "${formatDuration(left)} left" else "${(progress * 100).toInt()}% complete",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
            FilledIconButton(onClick = onPlay, modifier = Modifier.size(56.dp)) {
                Icon(if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, if (playing) "Pause" else "Play", modifier = Modifier.size(30.dp))
            }
        }
    }
    }
}

@Composable
fun CoverRow(books: List<BookCard>, positions: Map<Int, LocalPosition>, onOpen: (Int) -> Unit) {
    LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        items(books, key = { it.id }) { card ->
            Column(Modifier.animateItem().width(132.dp).clip(RoundedCornerShape(12.dp)).clickable { onOpen(card.id) }) {
                Box {
                    BookCover(
                        card.id, card.displayTitle, card.hasCover, card.coverVersion, Modifier.fillMaxWidth().aspectRatio(1f), titleSize = 13.dp,
                        progress = progressOf(card, positions[card.id]), finished = card.isFinished,
                    )
                }
                Text(
                    card.displayTitle, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium,
                    maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 8.dp, start = 2.dp, end = 2.dp),
                )
                Text(
                    card.authorLine, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 2.dp),
                )
                Spacer(Modifier.height(4.dp))
            }
        }
    }
}

@Composable
fun Banner(title: String, body: String, icon: Boolean = false, action: String? = null, onAction: () -> Unit = {}) {
    Surface(
        color = MaterialTheme.colorScheme.secondaryContainer,
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            if (icon) {
                Icon(Icons.Rounded.CloudOff, null, tint = MaterialTheme.colorScheme.onSecondaryContainer)
                Spacer(Modifier.width(14.dp))
            }
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSecondaryContainer)
                Text(body, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSecondaryContainer)
            }
            if (action != null) {
                androidx.compose.material3.TextButton(onClick = onAction) { Text(action) }
            }
        }
    }
}

@Composable
fun EmptyState(title: String, body: String, icon: androidx.compose.ui.graphics.vector.ImageVector = Icons.Rounded.Headphones) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 40.dp, vertical = 72.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(72.dp).background(MaterialTheme.colorScheme.surfaceContainerHigh, CircleShape), contentAlignment = Alignment.Center) {
            Icon(icon, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(32.dp))
        }
        Spacer(Modifier.height(20.dp))
        Text(title, style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(6.dp))
        Text(body, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
    }
}

/**
 * The account avatar doubles as a sync indicator. A wavy ring spins around it while the app talks
 * to the server. When a sync succeeds, a cloud-with-check pops up over the avatar and then glides
 * down into the corner, where it stays as the connection badge. Offline shows a struck-through
 * cloud there instead.
 *
 * Drawn in a 48 dp box that doesn't clip (an IconButton clips its content to a circle, which
 * used to cut the badge off), with the badge kept fully inside the box.
 */
@Composable
private fun SyncAvatar(initial: String, onClick: () -> Unit) {
    val c = appContainer()
    val activity = c.serverActivity
    var spinning by remember { mutableStateOf(false) }
    var spinningSince by remember { mutableLongStateOf(0L) }
    // 0 = the badge sits in its corner; 1 = it's large and centred over the avatar.
    val pop = remember { Animatable(0f) }
    val popScale = remember { Animatable(1f) }
    val motion = MaterialTheme.motionScheme

    LaunchedEffect(activity) {
        // Requests often come in quick bursts (a refresh, then follow-ups). Treat everything
        // until the app has been quiet for a moment as one sync, with a single confirmation.
        var failed = false
        launch { activity.settled.collect { ok -> if (!ok) failed = true } }
        activity.busy.collectLatest { busy ->
            if (busy) {
                if (!spinning) { spinning = true; failed = false; spinningSince = android.os.SystemClock.elapsedRealtime() }
                return@collectLatest
            }
            if (!spinning) return@collectLatest
            val shown = android.os.SystemClock.elapsedRealtime() - spinningSince
            delay(maxOf(700L, 1_200L - shown)) // cancelled if activity resumes meanwhile
            spinning = false
            if (!failed) {
                try {
                    pop.snapTo(1f)
                    popScale.snapTo(0f)
                    popScale.animateTo(1f, motion.fastSpatialSpec()) // appear with a little bounce
                    delay(450)
                    pop.animateTo(0f, motion.slowSpatialSpec()) // glide into the corner
                } finally {
                    pop.snapTo(0f); popScale.snapTo(1f)
                }
            }
        }
    }

    val online by c.connectivity.state.collectAsStateWithLifecycle()
    val reachable by activity.reachable.collectAsStateWithLifecycle()
    val connected = when {
        !online.online || reachable == false -> false
        reachable == true -> true
        else -> null
    }

    val scheme = MaterialTheme.colorScheme
    val interaction = remember { MutableInteractionSource() }
    Box(
        Modifier.size(48.dp).clickable(interaction, ripple(bounded = false, radius = 24.dp), role = Role.Button, onClickLabel = "Settings", onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        AnimatedVisibility(spinning, enter = fadeIn() + scaleIn(initialScale = 0.8f), exit = fadeOut() + scaleOut(targetScale = 1.1f)) {
            CircularWavyProgressIndicator(Modifier.size(44.dp), color = scheme.primary, trackColor = Color.Transparent)
        }
        Box(Modifier.size(32.dp).background(scheme.primaryContainer, CircleShape), contentAlignment = Alignment.Center) {
            // The initial steps aside while the cloud is centred over the avatar.
            Text(
                initial, style = MaterialTheme.typography.titleSmall, color = scheme.onPrimaryContainer,
                modifier = Modifier.graphicsLayer { alpha = 1f - pop.value },
            )
        }
        // Badge: centred on the avatar's lower-right edge (11 dp out from the middle on both
        // axes). At 15 dp it reaches 24 + 11 + 7.5 = 42.5 dp, inside the 48 dp box.
        Crossfade(connected, label = "connection") { state ->
            if (state != null) {
                val t = pop.value
                val size = lerp(15.dp, 22.dp, t)
                Icon(
                    if (state) Icons.Outlined.CloudDone else Icons.Outlined.CloudOff,
                    if (state) "Connected to server" else "Offline",
                    tint = if (state) scheme.primary else scheme.error,
                    modifier = Modifier.size(48.dp).wrapContentSize().offset(x = lerp(11.dp, 0.dp, t), y = lerp(11.dp, 0.dp, t))
                        .size(size).graphicsLayer { val s = popScale.value; scaleX = s; scaleY = s },
                )
            }
        }
    }
}
