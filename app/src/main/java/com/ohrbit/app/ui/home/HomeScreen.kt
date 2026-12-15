@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package com.ohrbit.app.ui.home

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
import com.ohrbit.app.ui.player.CoverThemed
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
import com.ohrbit.app.ui.common.WavyBar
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
import com.ohrbit.app.AppContainer
import com.ohrbit.app.data.HomeStyle
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import com.ohrbit.app.data.BookCard
import com.ohrbit.app.data.HomeContent
import com.ohrbit.app.data.LocalPosition
import com.ohrbit.app.ui.common.BookCover
import com.ohrbit.app.ui.common.appContainer
import com.ohrbit.app.ui.common.formatDuration
import com.ohrbit.app.ui.main.Navigator
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class HomeState(val content: HomeContent? = null, val refreshing: Boolean = true)

class HomeViewModel(private val c: AppContainer) : ViewModel() {
    private val _state = MutableStateFlow(HomeState())
    val state = _state.asStateFlow()

    init {
        refresh()
        viewModelScope.launch {
            c.library.changes.collect { change ->
                val patch = { list: List<BookCard> -> list.map(change::apply) }
                // A reset book has no progress or history left, so it leaves those rows.
                val drop = { list: List<BookCard> -> if (change.reset) list.filter { it.id != change.id } else list }
                _state.value = _state.value.let { s ->
                    s.copy(content = s.content?.let { h ->
                        h.copy(continueListening = patch(drop(h.continueListening)), history = patch(drop(h.history)), recentlyAdded = patch(h.recentlyAdded))
                    })
                }
            }
        }
    }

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
    val positions = c.progress.positions.collectAsStateWithLifecycle()
    val nowPlaying by com.ohrbit.app.ui.common.rememberPlayingBook()
    val session by c.sessions.session.collectAsStateWithLifecycle()
    val needsReauth by c.sessions.needsReauth.collectAsStateWithLifecycle()
    val settings by c.settings.settings.collectAsStateWithLifecycle()

    // Re-read progress when playback pauses, so "Continue listening" reorders itself.
    // Waits for the moment after a pause, when the player is usually closing, so the sync's work
    // doesn't land in the middle of that animation; playing again within it skips the sync.
    LaunchedEffect(nowPlaying?.isPlaying) {
        if (nowPlaying?.isPlaying == false && state.content != null) {
            kotlinx.coroutines.delay(PAUSE_SYNC_DELAY_MS)
            vm.refresh()
        }
    }

    val content = state.content
    // Banners go right under each layout's header.
    val notices: LazyListScope.() -> Unit = {
        if (needsReauth) item {
            Banner(
                "You've been signed out",
                "Downloaded books still play. Sign in to stream and sync your progress.",
                action = "Sign in", onAction = navigator.signInAgain,
            )
        } else if (content?.fromCache == true) item {
            Banner("You're offline", "Showing books from your last visit. Downloaded books play as usual.", icon = true)
        }
    }

    val pull = rememberPullToRefreshState()
    val refreshing = state.refreshing && content != null
    PullToRefreshBox(
        isRefreshing = refreshing, onRefresh = { vm.refresh(force = true) }, state = pull, modifier = Modifier.fillMaxSize(),
        // Layouts draw under the status bar, so keep the spinner below it.
        indicator = {
            PullToRefreshDefaults.Indicator(
                state = pull, isRefreshing = refreshing,
                modifier = Modifier.align(Alignment.TopCenter).windowInsetsPadding(WindowInsets.statusBars),
            )
        },
    ) {
        val empty = content != null && content.continueListening.isEmpty() && content.history.isEmpty() && content.recentlyAdded.isEmpty()
        if (content == null || empty) {
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
                item { PlainHeader(navigator.openSettings) }
                notices()
                if (content != null) item { EmptyState("No audiobooks yet", "Audiobooks you add to ${appContainer().activeProvider.value.label} show up here.") }
                else if (!state.refreshing) item { EmptyState("Couldn't reach your server", "Pull down to try again.") }
            }
            return@PullToRefreshBox
        }
        // The book loaded in the player always leads, so the top card and the player are the
        // same book and the mini player can stay hidden while that card is on screen.
        val npId = nowPlaying?.bookId
        val ordered = remember(content, npId) {
            val all = content.continueListening + content.history + content.recentlyAdded
            val current = all.firstOrNull { it.id == npId }
            if (current == null || content.continueListening.firstOrNull()?.id == npId) content
            else content.copy(continueListening = listOf(current) + content.continueListening.filter { it.id != npId })
        }
        val ui = HomeUi(
            content = ordered, positionsState = positions,
            nowPlayingId = nowPlaying?.bookId, isPlaying = nowPlaying?.isPlaying == true,
            openBook = navigator.openBook, openSettings = navigator.openSettings,
            play = { card ->
                if (nowPlaying?.bookId == card.id) {
                    val resuming = nowPlaying?.isPlaying != true
                    c.playback.togglePlayPause()
                    if (resuming) navigator.startedListening()
                } else { c.playback.play(card.id); navigator.startedListening() }
            },
            setPlayingCardVisible = navigator.setPlayingCardVisible,
            notices = notices,
        )
        when (settings.homeStyle) {
            HomeStyle.Editorial -> EditorialHome(ui)
            HomeStyle.Immersive -> ImmersiveHome(ui)
            HomeStyle.Carousel -> CarouselHome(ui)
            HomeStyle.Calm -> CalmHome(ui)
            HomeStyle.Tonal -> TonalHome(ui)
            HomeStyle.Classic -> ClassicHome(ui)
        }
    }
}

/** The original header: app name with its logo, and the account avatar. */
@Composable
internal fun PlainHeader(openSettings: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.statusBars).padding(start = 20.dp, end = 8.dp, top = 8.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        com.ohrbit.app.ui.common.OhrbitLogo(28.dp)
        Spacer(Modifier.width(10.dp))
        Text("Ohrbit", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
        SyncAvatar(onClick = openSettings)
    }
}

@Composable
internal fun SectionTitle(text: String) {
    Text(text, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 24.dp, bottom = 12.dp))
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
fun EmptyState(title: String, body: String, icon: androidx.compose.ui.graphics.vector.ImageVector? = null) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 40.dp, vertical = 72.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(72.dp).background(MaterialTheme.colorScheme.surfaceContainerHigh, CircleShape), contentAlignment = Alignment.Center) {
            if (icon != null) Icon(icon, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(32.dp))
            else com.ohrbit.app.ui.common.OhrbitMark(MaterialTheme.colorScheme.onSurfaceVariant, Modifier.size(40.dp))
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
/** The account avatar that opens Settings, the same in every tab's header. */
@Composable
fun AccountButton(openSettings: () -> Unit) {
    SyncAvatar(openSettings)
}

@Composable
internal fun SyncAvatar(onClick: () -> Unit) {
    val c = appContainer()
    val provider by c.activeProvider.collectAsStateWithLifecycle()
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
            CircularWavyProgressIndicator(Modifier.size(44.dp), color = scheme.primary, trackColor = Color.Transparent, amplitude = com.ohrbit.app.ui.common.indeterminateAmplitude())
        }
        // Accounts have no profile pictures, so the avatar is the server's logo. It steps aside
        // while the cloud is centred over it.
        com.ohrbit.app.ui.common.ProviderLogo(
            provider, 32.dp, Modifier.clip(CircleShape).graphicsLayer { alpha = 1f - pop.value },
        )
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

/** How long Home waits after playback pauses before syncing. */
private const val PAUSE_SYNC_DELAY_MS = 1_500L
