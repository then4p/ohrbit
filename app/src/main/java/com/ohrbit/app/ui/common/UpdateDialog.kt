package com.ohrbit.app.ui.common

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ohrbit.app.BuildConfig
import com.ohrbit.app.update.UpdateState

/** Offers a newer release with its notes, then shows the download until Android's installer takes over. */
@Composable
fun UpdateDialog() {
    val updates = appContainer().updates
    val state by updates.state.collectAsStateWithLifecycle()
    val release = when (val s = state) {
        UpdateState.None -> return
        is UpdateState.Available -> s.release
        is UpdateState.Downloading -> s.release
        is UpdateState.Installing -> s.release
        is UpdateState.Failed -> s.release
    }
    val busy = state is UpdateState.Downloading || state is UpdateState.Installing
    // Without "install unknown apps" Android would ask mid-install and then drop the download, so
    // ask first, and go on by itself once the user comes back having allowed it.
    val context = LocalContext.current
    var awaitingPermission by remember { mutableStateOf(false) }
    LifecycleResumeEffect(awaitingPermission) {
        if (awaitingPermission && context.packageManager.canRequestPackageInstalls()) {
            awaitingPermission = false
            updates.install()
        }
        onPauseOrDispose {}
    }
    val update = {
        if (context.packageManager.canRequestPackageInstalls()) updates.install()
        else {
            awaitingPermission = true
            context.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, "package:${context.packageName}".toUri()))
        }
    }
    AlertDialog(
        onDismissRequest = { if (!busy) updates.dismiss() },
        title = { Text("Ohrbit ${release.version}") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    "You have ${BuildConfig.VERSION_NAME}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (release.notes.isNotBlank()) {
                    Column(
                        Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) { ReleaseNotes(release.notes) }
                }
                when (val s = state) {
                    is UpdateState.Downloading ->
                        if (s.progress == null) LinearProgressIndicator(Modifier.fillMaxWidth())
                        else LinearProgressIndicator(progress = { s.progress }, modifier = Modifier.fillMaxWidth())
                    is UpdateState.Installing -> LinearProgressIndicator(Modifier.fillMaxWidth())
                    is UpdateState.Failed -> Text(s.message, color = MaterialTheme.colorScheme.error)
                    else -> {}
                }
            }
        },
        confirmButton = {
            when (state) {
                is UpdateState.Available -> TextButton(onClick = update) { Text("Update") }
                is UpdateState.Failed -> TextButton(onClick = update) { Text("Try again") }
                is UpdateState.Downloading -> TextButton(onClick = {}, enabled = false) { Text("Downloading…") }
                else -> TextButton(onClick = {}, enabled = false) { Text("Installing…") }
            }
        },
        dismissButton = {
            when (state) {
                is UpdateState.Downloading -> TextButton(onClick = updates::dismiss) { Text("Cancel") }
                is UpdateState.Installing -> {}
                else -> TextButton(onClick = updates::dismiss) { Text("Later") }
            }
        },
    )
}

/** The release notes' Markdown, as the release workflow publishes it: headings, bullets and bold. */
@Composable
private fun ReleaseNotes(markdown: String) {
    val blocks = remember(markdown) { parseNotes(markdown) }
    for (b in blocks) when (b) {
        is NoteBlock.Heading -> Text(b.text, style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 4.dp))
        is NoteBlock.Bullet -> Row {
            Text("•", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(end = 8.dp))
            Text(b.text, style = MaterialTheme.typography.bodyMedium)
        }
        is NoteBlock.Paragraph -> Text(b.text, style = MaterialTheme.typography.bodyMedium)
    }
}

internal sealed interface NoteBlock {
    data class Heading(val text: AnnotatedString) : NoteBlock
    data class Bullet(val text: AnnotatedString) : NoteBlock
    data class Paragraph(val text: AnnotatedString) : NoteBlock
}

internal fun parseNotes(markdown: String): List<NoteBlock> = markdown.lines().mapNotNull { raw ->
    val line = raw.trim()
    when {
        line.isEmpty() -> null
        line.startsWith("#") -> NoteBlock.Heading(inline(line.trimStart('#').trim()))
        line.startsWith("- ") || line.startsWith("* ") -> NoteBlock.Bullet(inline(line.drop(2).trim()))
        else -> NoteBlock.Paragraph(inline(line))
    }
}

/** **bold** becomes bold; `code` and links lose their marks. */
private fun inline(text: String): AnnotatedString {
    val plain = text
        .replace(Regex("\\[([^]]+)]\\([^)]*\\)"), "$1")
        .replace("`", "")
    return buildAnnotatedString {
        val parts = plain.split("**")
        parts.forEachIndexed { i, part ->
            if (i % 2 == 1 && i < parts.lastIndex) withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(part) }
            else append(if (i % 2 == 1) "**$part" else part)
        }
    }
}
