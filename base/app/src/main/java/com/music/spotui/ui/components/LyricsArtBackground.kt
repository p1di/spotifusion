package com.music.spotui.ui.components

import android.os.Build
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import com.bumptech.glide.integration.compose.CrossFade
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import com.music.spotui.data.preferences.SpicyLyricsPref

/**
 * The blurred-artwork backdrop behind the fullscreen lyrics: the extension's global
 * treatment (`saturate(2.5) brightness(0.65)`, see [colorMatrixValues]) plus a
 * vertical scrim so text contrast holds ([scrimStops]). Renders nothing when the
 * setting is off or there is no artwork — the palette background underneath then
 * shows through unchanged.
 *
 * API 31+ gets a real blur; older devices (minSdk 29 covers 29–30) fall back to the
 * cheap downscale-and-stretch blur from ShareCard.kt: load at 16×16 and stretch it.
 * Artwork changes cross-fade over 450 ms.
 */
@OptIn(ExperimentalGlideComposeApi::class)
@Composable
fun LyricsArtBackground(coverUrl: String, blurPx: Int, modifier: Modifier = Modifier) {
    if (!SpicyLyricsPref.dynamicBackground || coverUrl.isBlank()) return
    val filter = remember { ColorFilter.colorMatrix(ColorMatrix(colorMatrixValues())) }
    val legacyBlur = Build.VERSION.SDK_INT < 31
    Box(modifier.fillMaxSize()) {
        GlideImage(
            model = coverUrl,
            contentDescription = null,
            modifier = Modifier
                .fillMaxSize()
                .then(if (!legacyBlur && blurPx > 0) Modifier.blur(blurPx.dp) else Modifier),
            contentScale = ContentScale.Crop,
            colorFilter = filter,
            transition = CrossFade(tween(450)),
        ) { builder ->
            // The pre-31 blur substitute: a 16×16 load stretched back over the screen.
            if (legacyBlur) builder.override(16, 16) else builder
        }
        // Scrim over the artwork: clear at the top, ramping from 20 %, black by the bottom.
        val stops = scrimStops()
        Box(
            Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        stops[0] to Color.Transparent,
                        stops[1] to Color.Transparent,
                        stops[2] to Color.Black,
                    ),
                ),
        )
    }
}

/**
 * The extension's artwork treatment as a 20-value Android color matrix (row-major
 * 5×4): luminance-weighted saturation first, then brightness — every RGB row sums
 * to the brightness, so a colour the saturation part leaves alone just dims.
 */
internal fun colorMatrixValues(saturation: Float = 2.5f, brightness: Float = 0.65f): FloatArray {
    val s = saturation
    val m = floatArrayOf(
        0.213f + 0.787f * s, 0.715f - 0.715f * s, 0.072f - 0.072f * s, 0f, 0f,
        0.213f - 0.213f * s, 0.715f + 0.285f * s, 0.072f - 0.072f * s, 0f, 0f,
        0.213f - 0.213f * s, 0.715f - 0.715f * s, 0.072f + 0.928f * s, 0f, 0f,
        0f, 0f, 0f, 1f, 0f,
    )
    for (row in 0..2) {
        for (col in 0..3) m[row * 5 + col] *= brightness
    }
    return m
}

/** Where the scrim ramps: clear at the top, starting at 20 % of the height, black by the bottom. */
internal fun scrimStops(): FloatArray = floatArrayOf(0f, 0.2f, 1f)
