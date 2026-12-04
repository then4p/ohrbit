package com.ohrbit.app.ui.common

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.Color
import androidx.compose.material3.Icon
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.ohrbit.app.R
import com.ohrbit.app.data.Provider

private val Provider.logoRes: Int
    get() = when (this) {
        Provider.BookOrbit -> R.drawable.logo_bookorbit
        Provider.Audiobookshelf -> R.drawable.logo_audiobookshelf
        Provider.Grimmory -> R.drawable.logo_grimmory
    }

/** The shape each logo is drawn in, matching how the service shows it. */
private val Provider.logoShape: Shape
    get() = when (this) {
        Provider.BookOrbit -> RoundedCornerShape(22)
        Provider.Audiobookshelf -> CircleShape
        // The book-shaped mark has its own silhouette; drawn as is.
        Provider.Grimmory -> RectangleShape
    }

/** A provider's own logo. Decorative: always shown next to its name. */
@Composable
fun ProviderLogo(provider: Provider, size: Dp = 40.dp, modifier: Modifier = Modifier) {
    Image(painterResource(provider.logoRes), contentDescription = null, modifier = modifier.size(size).clip(provider.logoShape))
}

/** Ohrbit's own logo in full colour, as on the launcher icon. */
@Composable
fun OhrbitLogo(size: Dp, modifier: Modifier = Modifier) {
    Image(painterResource(R.drawable.logo_ohrbit), contentDescription = null, modifier = modifier.size(size).clip(RoundedCornerShape(26)))
}

/** Ohrbit's mark in one colour, for placeholders and empty states. */
@Composable
fun OhrbitMark(tint: Color, modifier: Modifier = Modifier) {
    Icon(painterResource(R.drawable.logo_ohrbit_mono), contentDescription = null, tint = tint, modifier = modifier)
}
