package com.music.spotui.data.preferences

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The pref objects themselves read Graph.app at class-init (no Android context in a JVM
 * test), so the range-clamping logic the setters rely on lives in top-level functions
 * under test here.
 */
class SpicyLyricsPrefTest {

    @Test
    fun coercionClampsEveryRange() {
        assertEquals(48, clampBlurPx(999))
        assertEquals(0, clampBlurPx(-5))
        assertEquals(48, clampBlurPx(48))
        assertEquals(100, clampLyricsSizePercent(100))
        assertEquals(200, clampLyricsSizePercent(400))
        assertEquals(60, clampLyricsSizePercent(10))
        assertEquals(5000, clampPlaybackOffsetMs(99_999))
        assertEquals(-5000, clampPlaybackOffsetMs(-99_999))
        assertEquals(0, clampPlaybackOffsetMs(0))
    }
}
