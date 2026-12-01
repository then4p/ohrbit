@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package com.example.audiobookorbit.ui.settings

import androidx.compose.material3.LoadingIndicator
import androidx.compose.material.icons.rounded.Sync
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
import com.example.audiobookorbit.BuildConfigInfo
import com.example.audiobookorbit.data.ReadAhead
import com.example.audiobookorbit.data.SeekBarScope
import com.example.audiobookorbit.ui.common.appContainer
import com.example.audiobookorbit.ui.common.formatBytes
import com.example.audiobookorbit.ui.main.Navigator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class Dialog { SeekBar, ReadAhead, CacheSize, SkipBack, SkipForward, SignOut, ClearCache }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(navigator: Navigator) {
    val c = appContainer()
    val settings by c.settings.settings.collectAsStateWithLifecycle()
    val session by c.sessions.session.collectAsStateWithLifecycle()
    val nowPlaying by c.playback.state.collectAsStateWithLifecycle()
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
        )
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
            session?.let { s ->
                ListItem(
                    leadingContent = {
                        Box(Modifier.size(40.dp).background(MaterialTheme.colorScheme.primaryContainer, CircleShape), contentAlignment = Alignment.Center) {
                            Text(s.displayName.take(1).uppercase(), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onPrimaryContainer)
                        }
                    },
                    headlineContent = { Text(s.displayName) },
                    supportingContent = { Text(s.baseUrl.removePrefix("https://").removePrefix("http://")) },
                )
            }
            run {
                val scope = rememberCoroutineScope()
                var sync by remember { mutableStateOf<Boolean?>(null) } // null idle, true running
                var result by remember { mutableStateOf<String?>(null) }
                ListItem(
                    leadingContent = { Icon(Icons.Rounded.Sync, null) },
                    headlineContent = { Text("Sync now") },
                    supportingContent = { Text(if (sync == true) "Syncing…" else result ?: "Send and fetch listening progress") },
                    trailingContent = { if (sync == true) LoadingIndicator(Modifier.size(28.dp)) },
                    modifier = Modifier.clickable(enabled = sync != true) {
                        sync = true
                        scope.launch {
                            val ok = runCatching { c.playback.syncNow() }.getOrDefault(false)
                            if (ok) runCatching { c.library.home() }
                            result = if (ok) "Up to date" else "Couldn't reach your server"
                            sync = null
                        }
                    },
                )
            }
            Item(Icons.AutoMirrored.Rounded.Logout, "Sign out", "Downloads and cached audio are removed from this phone") { dialog = Dialog.SignOut }

            Header("Playback")
            Item(Icons.Rounded.Replay10, "Skip back", "${settings.skipBackSec} seconds") { dialog = Dialog.SkipBack }
            Item(Icons.Rounded.Forward30, "Skip forward", "${settings.skipForwardSec} seconds") { dialog = Dialog.SkipForward }
            Item(Icons.Rounded.LinearScale, "Seek bar shows", settings.seekBarScope.label) { dialog = Dialog.SeekBar }
            ListItem(
                leadingContent = { Icon(Icons.Rounded.Palette, null) },
                headlineContent = { Text("Color player from cover art") },
                supportingContent = { Text("Blurred cover background and matching colors in the player") },
                trailingContent = { Switch(checked = settings.coverColors, onCheckedChange = null) },
                modifier = Modifier.clickable { c.settings.update { it.copy(coverColors = !it.coverColors) } },
            )

            Header("Offline listening")
            Item(Icons.Rounded.CloudSync, "Save ahead while listening", "${settings.readAhead.label} — ${settings.readAhead.description}") { dialog = Dialog.ReadAhead }
            Item(Icons.Rounded.SdStorage, "Read-ahead cache size", "Up to ${formatBytes(settings.streamCacheMb * 1024L * 1024L)} · ${formatBytes(streamBytes)} used") { dialog = Dialog.CacheSize }
            ListItem(
                leadingContent = { Icon(Icons.Rounded.Wifi, null) },
                headlineContent = { Text("Download on Wi-Fi only") },
                supportingContent = { Text("Book downloads wait for an unmetered connection") },
                trailingContent = { Switch(checked = settings.downloadOnWifiOnly, onCheckedChange = null) },
                modifier = Modifier.clickable { c.settings.update { it.copy(downloadOnWifiOnly = !it.downloadOnWifiOnly) } },
            )
            Item(Icons.Rounded.DeleteSweep, "Clear read-ahead cache", "Downloaded books aren't affected") { dialog = Dialog.ClearCache }

            Header("About")
            ListItem(headlineContent = { Text("Orbit for BookOrbit") }, supportingContent = { Text("Version ${BuildConfigInfo.versionName(c)}") })
            if (nowPlaying == null) Spacer(Modifier.windowInsetsBottomHeight(WindowInsets.navigationBars))
        }
    }

    when (dialog) {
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
        Dialog.SkipBack -> Choice("Skip back", listOf(5, 10, 15, 30), settings.skipBackSec, { "$it seconds" }, { null },
            onPick = { v -> c.settings.update { it.copy(skipBackSec = v) } }, onDismiss = { dialog = null })
        Dialog.SkipForward -> Choice("Skip forward", listOf(10, 15, 30), settings.skipForwardSec, { "$it seconds" }, { null },
            onPick = { v -> c.settings.update { it.copy(skipForwardSec = v) } }, onDismiss = { dialog = null })
        Dialog.SignOut -> AlertDialog(
            onDismissRequest = { dialog = null },
            title = { Text("Sign out?") },
            text = { Text("Your listening progress is safe on your server. Downloads and saved audio will be removed from this phone.") },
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
        headlineContent = { Text(title) },
        supportingContent = subtitle?.let { { Text(it) } },
        modifier = Modifier.clickable(onClick = onClick),
    )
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
