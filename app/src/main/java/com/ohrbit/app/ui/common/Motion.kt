@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.ohrbit.app.ui.common

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.WavyProgressIndicatorDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.compose.collectAsStateWithLifecycle

/**
 * Material 3 Expressive progress bar: wavy while something is actively happening (playing,
 * downloading), settling into a flat line when it isn't.
 */
/** Whether progress lines may ripple ("Wavy progress lines" in Settings). */
@Composable
fun wavesOn(): Boolean = appContainer().settings.settings.collectAsStateWithLifecycle().value.wavyLines

/** The wave height for an indeterminate wavy indicator: Material's default, or flat. */
@Composable
fun indeterminateAmplitude(): Float = if (wavesOn()) 1f else 0f

@Composable
fun WavyBar(
    progress: Float,
    active: Boolean,
    modifier: Modifier = Modifier,
    color: Color = WavyProgressIndicatorDefaults.indicatorColor,
    trackColor: Color = WavyProgressIndicatorDefaults.trackColor,
) {
    val amplitude by animateFloatAsState(if (active && wavesOn()) 1f else 0f, MaterialTheme.motionScheme.slowEffectsSpec(), label = "wave")
    LinearWavyProgressIndicator(
        progress = { progress.coerceIn(0f, 1f) },
        modifier = modifier,
        color = color,
        trackColor = trackColor,
        amplitude = { p -> if (p <= 0f || p >= 1f) 0f else amplitude },
    )
}
