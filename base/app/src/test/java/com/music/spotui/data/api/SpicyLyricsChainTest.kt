package com.music.spotui.data.api

import com.music.spotui.data.entity.LyricLine
import com.music.spotui.data.entity.Lyrics
import com.music.spotui.data.entity.LyricsColors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import kotlinx.coroutines.runBlocking
import org.junit.Test

/**
 * The splice rule between Spicy Lyrics and the existing chain: only a real sync wins;
 * every other outcome must hand back the fallback's own object (its provider/colours
 * intact) — and the fallback must not even run when Spicy answered.
 */
class SpicyLyricsChainTest {

    private val spicyLyrics = Lyrics(
        lines = listOf(LyricLine(0, "hello")),
        synced = true,
        provider = "Spicy Lyrics",
    )

    private val fallbackLyrics = Lyrics(
        lines = listOf(LyricLine(0, "plain line")),
        synced = false,
        provider = "LRCLIB",
        colors = LyricsColors(background = 1, text = 2, highlight = 3),
    )

    @Test
    fun syncedOutcomeWinsAndFallbackNeverRuns() {
        val result = runBlocking { selectSpicy(SpicyLyricsApi.Outcome.Synced(spicyLyrics)) {
            throw AssertionError("fallback must not run when Spicy has a sync")
        } }
        assertSame(spicyLyrics, result)
    }

    @Test
    fun noSyncReturnsTheFallbackObjectItself() {
        val result = runBlocking { selectSpicy(SpicyLyricsApi.Outcome.NoSync) { fallbackLyrics } }
        assertSame(fallbackLyrics, result)
        // The fallback's own identity survives: provider and colours untouched.
        assertEquals("LRCLIB", result?.provider)
        assertEquals(3, result?.colors?.highlight)
    }

    @Test
    fun unavailableFallsBackToo() {
        for (reason in SpicyLyricsApi.Reason.entries) {
            val outcome = SpicyLyricsApi.Outcome.Unavailable(reason, retryAfterSec = 60)
            assertSame(reason.name, fallbackLyrics, runBlocking { selectSpicy(outcome) { fallbackLyrics } })
        }
    }

    @Test
    fun nullOutcomeTakesTheFallbackPath() {
        // wordTiming off → resolve passes null → same as NoSync.
        assertSame(fallbackLyrics, runBlocking { selectSpicy(null) { fallbackLyrics } })
    }

    @Test
    fun emptyFallbackStaysEmpty() {
        assertNull(runBlocking { selectSpicy(SpicyLyricsApi.Outcome.NoSync) { null } })
    }
}
