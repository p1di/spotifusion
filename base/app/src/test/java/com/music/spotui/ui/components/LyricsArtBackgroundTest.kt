package com.music.spotui.ui.components

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The two measured tokens of the dynamic background: the saturation/brightness
 * colour matrix (20-value Android ColorMatrix, spec's 2.5 / 0.65) and the scrim
 * gradient stops that keep lyrics legible over the blurred artwork.
 */
class LyricsArtBackgroundTest {

    @Test
    fun colorMatrixMatchesTheSpecTreatment() {
        val m = colorMatrixValues() // defaults: saturation 2.5, brightness 0.65
        assertEquals(20, m.size)

        val s = 2.5f
        val b = 0.65f
        // The S coefficient row of the saturation matrix, scaled by brightness.
        assertEquals((0.213f + 0.787f * s) * b, m[0], 0.001f)
        assertEquals((0.715f - 0.715f * s) * b, m[1], 0.001f)
        assertEquals((0.072f - 0.072f * s) * b, m[2], 0.001f)

        // Every RGB row sums to the brightness: a colour left unchanged by the
        // saturation part would sum to 1.0, then be dimmed to 0.65.
        for (row in 0..2) {
            val sum = (0..3).sumOf { m[row * 5 + it].toDouble() }.toFloat()
            assertEquals("row $row", b, sum, 0.001f)
        }

        // Alpha passes through untouched.
        assertEquals(1f, m[18], 0.001f)
        assertEquals(0f, m[19], 0.001f)
    }

    @Test
    fun scrimKeepsTextLegibleAtBottom() {
        val stops = scrimStops()
        assertEquals(3, stops.size)
        assertEquals(0f, stops[0], 0f)
        // The mask starts ramping at 20 % of the height.
        assertEquals(0.2f, stops[1], 0f)
        assertEquals(1f, stops[2], 0f)
    }
}
