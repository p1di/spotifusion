package com.music.spotui.ui.screens

import com.music.spotui.data.entity.AttributionLink
import com.music.spotui.data.entity.LyricLine
import com.music.spotui.data.entity.LyricsAttribution
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The three rules around the credits/seek extras: fade compensation only where a
 * sweep exists (line-timed sources must seek exactly to the line), interlude dots
 * only across real gaps in real timing, and attribution rows in the fixed order
 * with no empty or url-less community rows.
 */
class LyricsCreditsTest {

    @Test
    fun seekCompensationOnlyForSyllableSynced() {
        assertEquals(7100L, seekTargetFor(7400, syllableSynced = true))
        // Never below zero.
        assertEquals(0L, seekTargetFor(200, syllableSynced = true))
        // LRCLIB line timing: 300 ms early would land inside the previous line.
        assertEquals(7400L, seekTargetFor(7400, syllableSynced = false))
    }

    @Test
    fun dotsAppearOnlyAcrossRealGaps() {
        val previous = LyricLine(timeMs = 10_000, text = "la", endMs = 15_000)
        assertTrue(interludeDotsBefore(LyricLine(timeMs = 20_000, text = "next"), previous))
        // One millisecond short of the 4 s threshold: no dots.
        assertFalse(interludeDotsBefore(LyricLine(timeMs = 18_999, text = "next"), previous))
        // A line without endMs has no timing to measure a gap from.
        assertFalse(
            interludeDotsBefore(
                LyricLine(timeMs = 20_000, text = "next"),
                LyricLine(timeMs = 0, text = "plain"),
            ),
        )
    }

    @Test
    fun rowOrderIsWritersProviderCommunity() {
        val rows = attributionRows(
            LyricsAttribution(
                provider = "Spicy Lyrics",
                songWriters = listOf("Rick Astley"),
                uploader = AttributionLink("alice", "https://example.org/alice"),
                maker = AttributionLink("bob", "https://example.org/bob"),
            ),
        )
        assertEquals(
            listOf(
                AttributionRowKind.WRITER,
                AttributionRowKind.PROVIDER,
                AttributionRowKind.COMMUNITY,
                AttributionRowKind.COMMUNITY,
            ),
            rows.map { it.kind },
        )
    }

    @Test
    fun noEmptyRows() {
        val providerOnly = attributionRows(LyricsAttribution(provider = "Spicy Lyrics"))
        assertEquals(1, providerOnly.size)
        assertTrue(providerOnly.single().text.isNotBlank())

        // Maker absent: exactly the uploader appears, never an empty maker label.
        val withUploader = attributionRows(
            LyricsAttribution(
                provider = "Spicy Lyrics",
                uploader = AttributionLink("alice", "https://example.org/alice"),
            ),
        )
        val community = withUploader.filter { it.kind == AttributionRowKind.COMMUNITY }
        assertEquals(1, community.size)
        assertTrue(community.single().text.contains("alice"))
    }

    @Test
    fun nonCommunityAttributionHasNoCommunityRows() {
        val rows = attributionRows(LyricsAttribution(provider = "Apple Music"))
        assertTrue(rows.none { it.kind == AttributionRowKind.COMMUNITY })
        assertTrue(rows.none { it.url != null })
    }
}
