package com.music.spotui.data.preferences

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

// Spicy Lyrics integration settings (docs/superpowers/specs/2026-12-01-spicy-lyrics-design.md).
// The API key lives here and nowhere else: never in the repo, never in the APK, never logged.

private const val PREF = "spicy_lyrics_prefs"

private fun prefs(c: Context) = c.getSharedPreferences(PREF, Context.MODE_PRIVATE)

/** The user's own Spicy Lyrics API key (sl_sk_/sl_pk_), blank until entered in Settings. */
object SpicyKeyPref {
    private const val KEY = "api_key"
    var key by androidx.compose.runtime.mutableStateOf(prefs(com.music.spotui.di.Graph.app).getString(KEY, "") ?: "")
        private set

    fun set(c: Context, value: String) {
        key = value.trim()
        prefs(c).edit().putString(KEY, key).apply()
    }

    fun clear(c: Context) = set(c, "")
}

/**
 * Feature toggles for the Spicy Lyrics renderer. [wordTiming] gates the whole source
 * (off = today's resolution chain, untouched); the rest only affect presentation.
 */
object SpicyLyricsPref {
    enum class Romanization { OFF, UNDER_LINE, REPLACE }

    private const val KEY_WORD_TIMING = "word_timing"
    private const val KEY_ROMANIZATION = "romanization"
    private const val KEY_TRANSLATION = "translation"
    private const val KEY_DYNAMIC_BACKGROUND = "dynamic_background"
    private const val KEY_BLUR_PX = "blur_px"
    private const val KEY_LYRICS_SIZE = "lyrics_size_percent"
    private const val KEY_OFFSET_MS = "playback_offset_ms"

    var wordTiming by androidx.compose.runtime.mutableStateOf(
        prefs(com.music.spotui.di.Graph.app).getBoolean(KEY_WORD_TIMING, true),
    )
        private set

    var romanization by androidx.compose.runtime.mutableStateOf(
        runCatching {
            Romanization.valueOf(
                prefs(com.music.spotui.di.Graph.app).getString(KEY_ROMANIZATION, "") ?: "",
            )
        }.getOrDefault(Romanization.UNDER_LINE),
    )
        private set

    var translation by androidx.compose.runtime.mutableStateOf(
        prefs(com.music.spotui.di.Graph.app).getBoolean(KEY_TRANSLATION, false),
    )
        private set

    var dynamicBackground by androidx.compose.runtime.mutableStateOf(
        prefs(com.music.spotui.di.Graph.app).getBoolean(KEY_DYNAMIC_BACKGROUND, true),
    )
        private set

    var blurPx by androidx.compose.runtime.mutableStateOf(
        clampBlurPx(prefs(com.music.spotui.di.Graph.app).getInt(KEY_BLUR_PX, 24)),
    )
        private set

    var lyricsSizePercent by androidx.compose.runtime.mutableStateOf(
        clampLyricsSizePercent(prefs(com.music.spotui.di.Graph.app).getInt(KEY_LYRICS_SIZE, 100)),
    )
        private set

    var playbackOffsetMs by androidx.compose.runtime.mutableStateOf(
        clampPlaybackOffsetMs(prefs(com.music.spotui.di.Graph.app).getInt(KEY_OFFSET_MS, 0)),
    )
        private set

    fun setWordTiming(c: Context, v: Boolean) {
        wordTiming = v
        prefs(c).edit().putBoolean(KEY_WORD_TIMING, v).apply()
    }
    fun setRomanization(c: Context, v: Romanization) {
        romanization = v
        prefs(c).edit().putString(KEY_ROMANIZATION, v.name).apply()
    }
    fun setTranslation(c: Context, v: Boolean) {
        translation = v
        prefs(c).edit().putBoolean(KEY_TRANSLATION, v).apply()
    }
    fun setDynamicBackground(c: Context, v: Boolean) {
        dynamicBackground = v
        prefs(c).edit().putBoolean(KEY_DYNAMIC_BACKGROUND, v).apply()
    }
    fun setBlurPx(c: Context, v: Int) {
        val clamped = clampBlurPx(v)
        blurPx = clamped
        prefs(c).edit().putInt(KEY_BLUR_PX, clamped).apply()
    }
    fun setLyricsSizePercent(c: Context, v: Int) {
        val clamped = clampLyricsSizePercent(v)
        lyricsSizePercent = clamped
        prefs(c).edit().putInt(KEY_LYRICS_SIZE, clamped).apply()
    }
    fun setPlaybackOffsetMs(c: Context, v: Int) {
        val clamped = clampPlaybackOffsetMs(v)
        playbackOffsetMs = clamped
        prefs(c).edit().putInt(KEY_OFFSET_MS, clamped).apply()
    }
}

/** Background blur radius in dp: 0 (off) to 48. */
internal fun clampBlurPx(v: Int): Int = v.coerceIn(0, 48)

/** Lyrics text size, percent of default: 60 to 200. */
internal fun clampLyricsSizePercent(v: Int): Int = v.coerceIn(60, 200)

/** Manual playback sync correction: ±5000 ms. */
internal fun clampPlaybackOffsetMs(v: Int): Int = v.coerceIn(-5000, 5000)
