@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package com.ohrbit.app.ui.settings

import androidx.compose.material3.LoadingIndicator
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.Waves
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.OpenInFull
import androidx.compose.material.icons.rounded.DownloadForOffline
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.rounded.CloudSync
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Forward30
import androidx.compose.material.icons.rounded.LinearScale
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Replay10
import androidx.compose.material.icons.rounded.SdStorage
import androidx.compose.material.icons.rounded.ScreenRotation
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ohrbit.app.BuildConfigInfo
import com.ohrbit.app.data.LibraryLayout
import com.ohrbit.app.data.LandscapeLayout
import com.ohrbit.app.data.ReadAhead
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.ViewAgenda
import com.ohrbit.app.data.SeekBarScope
import com.ohrbit.app.data.SEEK_WINDOW_CHOICES
import androidx.compose.material.icons.rounded.Timelapse
import com.ohrbit.app.ui.common.appContainer
import com.ohrbit.app.ui.common.ProviderLogo
import com.ohrbit.app.data.Provider
import androidx.compose.foundation.selection.selectableGroup
import com.ohrbit.app.ui.common.formatBytes
import com.ohrbit.app.ui.main.Navigator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class Dialog { LibraryLayout, LandscapeLayout, SeekBar, ReadAhead, CacheSize, SkipBack, SkipForward, SignOut, ClearCache, SeekWindow, SwitchServer, PlayerNav }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(navigator: Navigator) {
    val c = appContainer()
    val settings by c.settings.settings.collectAsStateWithLifecycle()
    val session by c.sessions.session.collectAsStateWithLifecycle()
    val provider by c.activeProvider.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var dialog by remember { mutableStateOf<Dialog?>(null) }
    var cacheRefresh by remember { mutableIntStateOf(0) }
    val streamBytes by produceState(0L, cacheRefresh) { value = withContext(Dispatchers.IO) { c.caches.streamCache.cacheSpace } }

    Column(Modifier.fillMaxSize()) {
        TopAppBar(
            title = { Text("Settings") },
            navigationIcon = {
                IconButton(onClick = navigator.back) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
            },
            // The same avatar as every other screen, for its sync and connection badge.
            actions = { com.ohrbit.app.ui.home.AccountButton(navigator.openSettings) },
        )
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
            session?.let { s ->
                ListItem(
                    leadingContent = {
                        Box(Modifier.size(40.dp).background(MaterialTheme.colorScheme.primaryContainer, CircleShape), contentAlignment = Alignment.Center) {
                            Text(s.displayName.take(1).uppercase(), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onPrimaryContainer)
                        }
                    },
                    supportingContent = { Text(s.baseUrl.removePrefix("https://").removePrefix("http://")) },
                ) { Text(s.displayName) }
            }
            run {
                val scope = rememberCoroutineScope()
                var sync by remember { mutableStateOf<Boolean?>(null) } // null idle, true running
                var result by remember { mutableStateOf<String?>(null) }
                ListItem(
                    leadingContent = { Icon(Icons.Rounded.Sync, null) },
                    // No description: the spinner shows it's working, and a short result appears for a few seconds.
                    trailingContent = {
                        if (sync == true) LoadingIndicator(Modifier.size(28.dp))
                        else result?.let { Text(it, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    },
                    modifier = Modifier.clickable(enabled = sync != true) {
                        sync = true
                        scope.launch {
                            val ok = runCatching { c.playback.syncNow() }.getOrDefault(false)
                            if (ok) runCatching { c.library.home() }
                            result = if (ok) "Up to date" else "Couldn't connect"
                            sync = null
                            kotlinx.coroutines.delay(3000)
                            result = null
                        }
                    },
                ) { Text("Sync now") }
            }
            ListItem(
                leadingContent = { ProviderLogo(provider, 24.dp) },
                supportingContent = { Text(provider.label) },
                modifier = Modifier.clickable { dialog = Dialog.SwitchServer },
            ) { Text("Switch server") }
            Item(Icons.AutoMirrored.Rounded.Logout, "Sign out", null) { dialog = Dialog.SignOut }

            Header("Appearance")
            Text(
                "Home screen", style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 8.dp),
            )
            HomeStylePicker(settings.homeStyle) { v -> c.settings.update { it.copy(homeStyle = v) } }
            Item(Icons.Rounded.GridView, "Library layout", settings.libraryLayout.label) { dialog = Dialog.LibraryLayout }
            // Tablets always keep the player beside the pages in landscape, so only phones get a choice.
            if (androidx.compose.ui.platform.LocalConfiguration.current.smallestScreenWidthDp < 600) {
                Item(Icons.Rounded.ScreenRotation, "Landscape layout", settings.landscapeLayout.label) { dialog = Dialog.LandscapeLayout }
            }
            ListItem(
                leadingContent = { Icon(Icons.Rounded.ViewAgenda, null) },
                trailingContent = { Switch(checked = settings.libraryShelves, onCheckedChange = null) },
                modifier = Modifier.clickable { c.settings.update { it.copy(libraryShelves = !it.libraryShelves) } },
            ) { Text("Group library by series") }
            ListItem(
                leadingContent = { Icon(Icons.Rounded.Palette, null) },
                trailingContent = { Switch(checked = settings.coverColors, onCheckedChange = null) },
                modifier = Modifier.clickable { c.settings.update { it.copy(coverColors = !it.coverColors) } },
            ) { Text("Style player from cover art") }

            ListItem(
                leadingContent = { Icon(Icons.Rounded.Waves, null) },
                trailingContent = { Switch(checked = settings.wavyLines, onCheckedChange = null) },
                modifier = Modifier.clickable { c.settings.update { it.copy(wavyLines = !it.wavyLines) } },
            ) { Text("Wavy progress lines") }

            Header("Playback")
            ListItem(
                leadingContent = { Icon(Icons.Rounded.OpenInFull, null) },
                trailingContent = { Switch(checked = settings.openPlayerOnPlay, onCheckedChange = null) },
                modifier = Modifier.clickable { c.settings.update { it.copy(openPlayerOnPlay = !it.openPlayerOnPlay) } },
            ) { Text("Open player when listening") }
            Item(Icons.Rounded.Explore, "Book and series from the player", settings.playerNav.label) { dialog = Dialog.PlayerNav }
            Item(Icons.Rounded.Replay10, "Skip back", "${settings.skipBackSec} seconds") { dialog = Dialog.SkipBack }
            Item(Icons.Rounded.Forward30, "Skip forward", "${settings.skipForwardSec} seconds") { dialog = Dialog.SkipForward }
            Item(Icons.Rounded.LinearScale, "Seek bar shows", settings.seekBarScope.label) { dialog = Dialog.SeekBar }
            if (settings.seekBarScope == SeekBarScope.Window) {
                Item(Icons.Rounded.Timelapse, "Time window", "${settings.seekWindowMin} minutes around where you are") { dialog = Dialog.SeekWindow }
            }

            Header("Offline listening")
            Item(Icons.Rounded.DownloadForOffline, "Downloads", "Books saved on this phone") { navigator.openDownloads() }
            Item(Icons.Rounded.CloudSync, "Save ahead while listening", settings.readAhead.label) { dialog = Dialog.ReadAhead }
            Item(Icons.Rounded.SdStorage, "Read-ahead cache size", formatBytes(settings.streamCacheMb * 1024L * 1024L)) { dialog = Dialog.CacheSize }
            ListItem(
                leadingContent = { Icon(Icons.Rounded.Wifi, null) },
                trailingContent = { Switch(checked = settings.downloadOnWifiOnly, onCheckedChange = null) },
                modifier = Modifier.clickable { c.settings.update { it.copy(downloadOnWifiOnly = !it.downloadOnWifiOnly) } },
            ) { Text("Download on Wi-Fi only") }
            Item(Icons.Rounded.DeleteSweep, "Clear read-ahead cache", null) { dialog = Dialog.ClearCache }

            Header("About")
            val context = androidx.compose.ui.platform.LocalContext.current
            ListItem(
                supportingContent = { Text("Version ${BuildConfigInfo.versionName(c)}") },
                // Release and dev builds: tap to look for an update now.
                modifier = if (!c.updates.enabled) Modifier else Modifier.clickable {
                    scope.launch {
                        var failed = false
                        val found = c.updates.check(onError = { failed = true })
                        if (found == null) android.widget.Toast.makeText(
                            context, if (failed) "Couldn't check for updates" else "Ohrbit is up to date", android.widget.Toast.LENGTH_SHORT,
                        ).show()
                    }
                },
            ) { Text("Ohrbit") }
        }
    }

    when (dialog) {
        Dialog.LibraryLayout -> Choice(
            "Library layout", LibraryLayout.entries, settings.libraryLayout, { it.label }, { it.description },
            onPick = { v -> c.settings.update { it.copy(libraryLayout = v) } }, onDismiss = { dialog = null },
        )
        Dialog.LandscapeLayout -> Choice(
            "Landscape layout", LandscapeLayout.entries, settings.landscapeLayout, { it.label }, { it.description },
            onPick = { v -> c.settings.update { it.copy(landscapeLayout = v) } }, onDismiss = { dialog = null },
        )
        Dialog.PlayerNav -> Choice(
            "Book and series from the player", com.ohrbit.app.data.PlayerNav.entries, settings.playerNav, { it.label }, { it.description },
            onPick = { v -> c.settings.update { it.copy(playerNav = v) } }, onDismiss = { dialog = null },
        )
        Dialog.SeekBar -> Choice(
            "Seek bar shows", SeekBarScope.entries, settings.seekBarScope, { it.label }, { it.description },
            onPick = { v -> c.settings.update { it.copy(seekBarScope = v) } }, onDismiss = { dialog = null },
        )
        Dialog.ReadAhead -> Choice(
            "Save ahead while listening", ReadAhead.entries, settings.readAhead, { it.label }, { it.description },
            onPick = { v -> c.settings.update { it.copy(readAhead = v) } }, onDismiss = { dialog = null },
        )
        Dialog.CacheSize -> Choice(
            "Read-ahead cache size", listOf(250, 500, 1024, 2048, 5120), settings.streamCacheMb,
            { formatBytes(it * 1024L * 1024L) }, { null },
            onPick = { v -> c.settings.update { it.copy(streamCacheMb = v) }; cacheRefresh++ }, onDismiss = { dialog = null },
        )
        Dialog.SeekWindow -> Choice("Time window", SEEK_WINDOW_CHOICES, settings.seekWindowMin, { "$it minutes" }, { null },
            onPick = { v -> c.settings.update { it.copy(seekWindowMin = v) } }, onDismiss = { dialog = null })
        Dialog.SkipBack -> Choice("Skip back", listOf(5, 10, 15, 30), settings.skipBackSec, { "$it seconds" }, { null },
            onPick = { v -> c.settings.update { it.copy(skipBackSec = v) } }, onDismiss = { dialog = null })
        Dialog.SkipForward -> Choice("Skip forward", listOf(10, 15, 30), settings.skipForwardSec, { "$it seconds" }, { null },
            onPick = { v -> c.settings.update { it.copy(skipForwardSec = v) } }, onDismiss = { dialog = null })
        Dialog.SignOut -> AlertDialog(
            onDismissRequest = { dialog = null },
            title = { Text("Sign out of ${provider.label}?") },
            text = { Text("Your listening progress is safe on your server. Downloads and saved audio from ${provider.label} will be removed from this phone.") },
            confirmButton = {
                TextButton(onClick = {
                    dialog = null
                    scope.launch {
                        c.downloads.books.value.keys.forEach(c.downloads::remove)
                        withContext(Dispatchers.IO) { c.progress.pushAll() }
                        c.signOut()
                    }
                }) { Text("Sign out") }
            },
            dismissButton = { TextButton(onClick = { dialog = null }) { Text("Cancel") } },
        )
        Dialog.ClearCache -> AlertDialog(
            onDismissRequest = { dialog = null },
            title = { Text("Clear read-ahead cache?") },
            text = { Text("Frees ${formatBytes(streamBytes)}. Audio is saved again as you listen.") },
            confirmButton = {
                TextButton(onClick = {
                    dialog = null
                    scope.launch { withContext(Dispatchers.IO) { c.caches.clearStreamCache() }; cacheRefresh++ }
                }) { Text("Clear") }
            },
            dismissButton = { TextButton(onClick = { dialog = null }) { Text("Cancel") } },
        )
        Dialog.SwitchServer -> AlertDialog(
            onDismissRequest = { dialog = null },
            title = { Text("Switch server") },
            text = {
                Column(Modifier.selectableGroup()) {
                    Provider.entries.forEach { p ->
                        val account = c.sessionFor(p)
                        Row(
                            Modifier.fillMaxWidth().selectable(p == provider, role = Role.RadioButton) {
                                dialog = null
                                scope.launch { c.switchProvider(p) }
                            }.padding(vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            ProviderLogo(p, 32.dp)
                            Column(Modifier.weight(1f).padding(horizontal = 16.dp)) {
                                Text(p.label, style = MaterialTheme.typography.bodyLarge)
                                // Says what tapping it does: go back to an account, or set one up.
                                Text(
                                    account?.displayName ?: "Not set up yet",
                                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            RadioButton(selected = p == provider, onClick = null)
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { dialog = null }) { Text("Cancel") } },
        )
        null -> {}
    }
}

@Composable
private fun Header(text: String) {
    Text(text, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 24.dp, bottom = 4.dp))
}

@Composable
private fun Item(icon: ImageVector, title: String, subtitle: String?, onClick: () -> Unit) {
    ListItem(
        leadingContent = { Icon(icon, null) },
        supportingContent = subtitle?.let { { Text(it) } },
        modifier = Modifier.clickable(onClick = onClick),
    ) { Text(title) }
}

@Composable
private fun <T> Choice(
    title: String, options: List<T>, selected: T, label: (T) -> String, description: (T) -> String?,
    onPick: (T) -> Unit, onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column {
                options.forEach { o ->
                    Row(
                        Modifier.fillMaxWidth().selectable(o == selected, role = Role.RadioButton) { onPick(o); onDismiss() }.padding(vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = o == selected, onClick = null)
                        Column(Modifier.padding(start = 16.dp)) {
                            Text(label(o), style = MaterialTheme.typography.bodyLarge)
                            description(o)?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
