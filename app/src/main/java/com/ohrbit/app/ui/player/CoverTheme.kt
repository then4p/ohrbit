package com.ohrbit.app.ui.player

import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.remember
import androidx.compose.material3.MaterialTheme
import androidx.compose.animation.animateColorAsState
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.core.graphics.ColorUtils
import androidx.core.view.WindowCompat
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.toBitmap
import com.ohrbit.app.ui.common.appContainer
import com.ohrbit.app.ui.common.coverModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The cover's most characterful colour, or null while loading or when the book has no cover. */
@Composable
fun rememberCoverColor(bookId: Int, hasCover: Boolean, coverVersion: String?): Color? {
    val c = appContainer()
    val context = LocalContext.current
    val key = "$bookId/$coverVersion"
    val color by produceState(knownColors[key], bookId, hasCover, coverVersion) {
        knownColors[key]?.let { value = it; return@produceState }
        if (!hasCover) value = null // no server cover: untinted unless the audio file has one
        val url = c.coverModel(bookId, hasCover, coverVersion, thumbnail = true) ?: return@produceState
        val request = ImageRequest.Builder(context).data(url).size(64).allowHardware(false).build()
        val bitmap = (c.imageLoader.execute(request) as? SuccessResult)?.image?.toBitmap() ?: return@produceState
        value = withContext(Dispatchers.Default) { dominantColor(bitmap) }.also { knownColors[key] = it }
    }
    return color
}

/** Colours already worked out, so a card or the mini player is tinted from its first frame. */
private val knownColors = java.util.concurrent.ConcurrentHashMap<String, Color>()

/**
 * Themes [content] from the book's cover when "Color player from cover art" is on; otherwise
 * leaves the app theme alone. Colours cross-fade when the cover's colour arrives or changes.
 */
@Composable
fun CoverThemed(bookId: Int, hasCover: Boolean, coverVersion: String?, content: @Composable () -> Unit) {
    val settings by appContainer().settings.settings.collectAsStateWithLifecycle()
    val color = if (settings.coverColors) rememberCoverColor(bookId, hasCover, coverVersion) else null
    val target = remember(color) { color?.let(::coverColorScheme) }
    if (target == null) { content(); return }
    val spec = MaterialTheme.motionScheme.slowEffectsSpec<Color>()
    @Composable fun Color.animated() = animateColorAsState(this, spec, label = "coverColor").value
    val scheme = target.copy(
        primary = target.primary.animated(), onPrimary = target.onPrimary.animated(),
        secondaryContainer = target.secondaryContainer.animated(), onSecondaryContainer = target.onSecondaryContainer.animated(),
        surfaceContainerHigh = target.surfaceContainerHigh.animated(), onSurface = target.onSurface.animated(),
        onSurfaceVariant = target.onSurfaceVariant.animated(),
    )
    MaterialTheme(colorScheme = scheme, content = content)
}

/**
 * Picks the hue that covers the most vivid area of the image (so a small bright logo doesn't
 * win over a large coloured field) and averages the pixels in it. Grey covers fall back to
 * their average colour.
 */
internal fun dominantColor(bitmap: Bitmap): Color {
    val w = bitmap.width; val h = bitmap.height
    val pixels = IntArray(w * h).also { bitmap.getPixels(it, 0, w, 0, 0, w, h) }
    // The colour that covers the most area wins, not the most vivid one: a cover's mood comes
    // from its background, and a small bright title (yellow lettering on a dark red scene)
    // shouldn't take over. Any pixel with a clear tint gets a full vote; greys and near-black
    // don't vote. Neighbouring hues (±10°) pool, but no wider, so distinct colours never blend.
    val bins = 36
    val votes = FloatArray(bins); val r = FloatArray(bins); val g = FloatArray(bins); val b = FloatArray(bins)
    var ar = 0f; var ag = 0f; var ab = 0f
    val hsv = FloatArray(3)
    for (p in pixels) {
        val pr = (p shr 16) and 0xFF; val pg = (p shr 8) and 0xFF; val pb = p and 0xFF
        ar += pr; ag += pg; ab += pb
        val max = maxOf(pr, pg, pb) / 255f
        val chroma = max - minOf(pr, pg, pb) / 255f
        if (chroma < 0.10f || max < 0.12f) continue
        android.graphics.Color.RGBToHSV(pr, pg, pb, hsv)
        val weight = (chroma / 0.12f).coerceAtMost(1f)
        val bin = ((hsv[0] / 360f) * bins).toInt().mod(bins)
        votes[bin] += weight; r[bin] += pr * weight; g[bin] += pg * weight; b[bin] += pb * weight
    }
    fun around(i: Int) = (-1..1).map { (i + it).mod(bins) }
    val best = (0 until bins).maxBy { i -> around(i).sumOf { votes[it].toDouble() } }
    val total = around(best).sumOf { votes[it].toDouble() }.toFloat()
    if (total < pixels.size * 0.05f) { // essentially black and white: use the average
        val n = pixels.size.toFloat()
        return Color(ar / n / 255f, ag / n / 255f, ab / n / 255f)
    }
    val sr = around(best).sumOf { r[it].toDouble() }.toFloat()
    val sg = around(best).sumOf { g[it].toDouble() }.toFloat()
    val sb = around(best).sumOf { b[it].toDouble() }.toFloat()
    return Color(sr / total / 255f, sg / total / 255f, sb / total / 255f)
}

/** A dark scheme tinted with the cover colour: deep background, light accents, white text. */
fun coverColorScheme(seed: Color): ColorScheme {
    val hsl = FloatArray(3).also { ColorUtils.colorToHSL(seed.toArgb(), it) }
    val sat = hsl[1].coerceAtMost(0.65f)
    fun tone(lightness: Float, saturation: Float = sat) =
        Color(ColorUtils.HSLToColor(floatArrayOf(hsl[0], saturation.coerceIn(0f, 1f), lightness)))
    return darkColorScheme(
        primary = tone(0.80f), onPrimary = tone(0.16f),
        primaryContainer = tone(0.30f), onPrimaryContainer = tone(0.92f),
        secondary = tone(0.78f, sat * 0.6f), onSecondary = tone(0.18f),
        secondaryContainer = tone(0.28f, sat * 0.6f), onSecondaryContainer = tone(0.92f, sat * 0.5f),
        tertiary = tone(0.80f), onTertiary = tone(0.16f),
        background = tone(0.11f, sat * 0.7f), onBackground = Color.White,
        surface = tone(0.11f, sat * 0.7f), onSurface = Color.White,
        onSurfaceVariant = tone(0.84f, sat * 0.3f),
        surfaceContainerLowest = tone(0.08f, sat * 0.6f),
        surfaceContainerLow = tone(0.14f, sat * 0.6f),
        surfaceContainer = tone(0.16f, sat * 0.6f),
        surfaceContainerHigh = tone(0.19f, sat * 0.6f),
        surfaceContainerHighest = tone(0.30f, sat * 0.5f),
        outline = tone(0.55f, sat * 0.4f), outlineVariant = tone(0.30f, sat * 0.4f),
    )
}

/** Light status/navigation bar icons while a dark, cover-coloured player is on screen. */
@Composable
fun LightSystemBarIcons(enabled: Boolean) {
    val view = LocalView.current
    val dark = isSystemInDarkTheme()
    DisposableEffect(enabled, dark) {
        val window = view.context.findActivity()?.window
        val controller = window?.let { WindowCompat.getInsetsController(it, view) }
        if (enabled && controller != null) {
            controller.isAppearanceLightStatusBars = false
            controller.isAppearanceLightNavigationBars = false
        }
        onDispose {
            controller?.isAppearanceLightStatusBars = !dark
            controller?.isAppearanceLightNavigationBars = !dark
        }
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
