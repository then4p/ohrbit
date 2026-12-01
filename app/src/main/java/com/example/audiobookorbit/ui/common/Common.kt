package com.example.audiobookorbit.ui.common

import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Surface
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.example.audiobookorbit.AppContainer
import com.example.audiobookorbit.AudiobookOrbitApp
import kotlin.math.abs

@Composable
fun appContainer(): AppContainer = (LocalContext.current.applicationContext as AudiobookOrbitApp).container

/**
 * A book's cover, or — when the server has none — a generated tonal cover with the title, so a
 * library without artwork still looks intentional.
 */
@Composable
fun BookCover(
    bookId: Int,
    title: String,
    hasCover: Boolean,
    coverVersion: String?,
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(12.dp),
    thumbnail: Boolean = true,
    titleSize: Dp = 0.dp,
    /** Listening progress, drawn as a thin bar along the cover's bottom edge. */
    progress: Float? = null,
    /** Shows a checkmark badge (and no progress bar). */
    finished: Boolean = false,
) {
    Box(modifier.clip(shape)) {
        CoverImage(bookId, title, hasCover, coverVersion, thumbnail, titleSize)
        CoverOverlays(progress, finished)
    }
}

@Composable
private fun androidx.compose.foundation.layout.BoxScope.CoverOverlays(progress: Float?, finished: Boolean) {
    if (finished) {
        Surface(shape = CircleShape, color = MaterialTheme.colorScheme.primary, modifier = Modifier.align(Alignment.TopStart).padding(6.dp)) {
            Icon(Icons.Rounded.Check, "Finished", tint = MaterialTheme.colorScheme.onPrimary, modifier = Modifier.padding(3.dp).size(16.dp))
        }
    } else if (progress != null && progress > 0f) {
        Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(4.dp).background(Color.Black.copy(alpha = 0.3f))) {
            Box(Modifier.fillMaxWidth(progress.coerceIn(0f, 1f)).fillMaxHeight().background(MaterialTheme.colorScheme.primary))
        }
    }
}

@Composable
private fun CoverImage(bookId: Int, title: String, hasCover: Boolean, coverVersion: String?, thumbnail: Boolean, titleSize: Dp) {
    val container = appContainer()
    var failed by remember(bookId, coverVersion) { mutableStateOf(false) }
    Box(Modifier.fillMaxSize()) {
        if (!hasCover || failed) {
            GeneratedCover(title, Modifier.fillMaxSize(), titleSize)
        } else {
            AsyncImage(
                model = container.api.coverUrl(bookId, coverVersion.orEmpty(), thumbnail),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                onError = { failed = true },
                modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceContainerHighest),
            )
        }
    }
}

@Composable
private fun GeneratedCover(title: String, modifier: Modifier, titleSize: Dp) {
    val scheme = MaterialTheme.colorScheme
    val pairs = listOf(
        scheme.primaryContainer to scheme.onPrimaryContainer,
        scheme.secondaryContainer to scheme.onSecondaryContainer,
        scheme.tertiaryContainer to scheme.onTertiaryContainer,
    )
    val (bg, fg) = pairs[abs(title.hashCode()) % pairs.size]
    Box(
        modifier.background(Brush.linearGradient(listOf(bg, lerp(bg, fg, 0.12f)))),
        contentAlignment = Alignment.Center,
    ) {
        if (titleSize > 0.dp) {
            Column(Modifier.padding(12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(Icons.Rounded.Headphones, null, tint = fg.copy(alpha = 0.7f), modifier = Modifier.size(titleSize * 1.4f))
                Text(
                    title,
                    color = fg,
                    textAlign = TextAlign.Center,
                    fontWeight = FontWeight.Medium,
                    fontSize = (titleSize.value).sp,
                    lineHeight = (titleSize.value * 1.2f).sp,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
        } else {
            Icon(Icons.Rounded.Headphones, null, tint = fg.copy(alpha = 0.7f), modifier = Modifier.fillMaxSize(0.4f))
        }
    }
}

/** "4 h 12 min", "12 min", "45 s". */
fun formatDuration(ms: Long): String {
    val totalMin = ms / 60_000
    val h = totalMin / 60
    val m = totalMin % 60
    return when {
        h > 0 && m > 0 -> "$h h $m min"
        h > 0 -> "$h h"
        m > 0 -> "$m min"
        else -> "${(ms / 1000).coerceAtLeast(0)} s"
    }
}

/** "1:02:03" or "2:03". */
fun formatClock(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    val h = s / 3600
    val m = (s % 3600) / 60
    val sec = s % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%d:%02d".format(m, sec)
}

fun formatBytes(bytes: Long): String = when {
    bytes >= 1L shl 30 -> "%.1f GB".format(bytes / (1L shl 30).toDouble())
    bytes >= 1L shl 20 -> "%.0f MB".format(bytes / (1L shl 20).toDouble())
    else -> "%.0f KB".format(bytes / 1024.0)
}

val Color.Companion.Scrim get() = Color(0x66000000)
