package com.music.spotui.ui.screens

import com.music.spotui.data.entity.LyricSyllable
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The sweep math behind the syllable highlight (spec's animation tokens):
 * fraction of the current syllable elapsed, its boundary offset (-20% → 100%),
 * and the word's pop scale. Pure functions, so they are tested without a renderer.
 */
class LyricsSweepTest {

    private val eps = 0.001f

    @Test
    fun fractionClampsToBounds() {
        assertEquals(0f, sweepFraction(0, 1000, 2000), eps)
        assertEquals(0.5f, sweepFraction(1500, 1000, 2000), eps)
        assertEquals(1f, sweepFraction(9999, 1000, 2000), eps)
        assertEquals(0f, sweepFraction(-500, 1000, 2000), eps)
    }

    @Test
    fun zeroLengthSyllableIsFullyLitNotNaN() {
        // endMs <= startMs happens in real TTML-derived data: must clamp to 1, never NaN.
        assertEquals(1f, sweepFraction(1500, 1000, 1000), eps)
        assertEquals(1f, sweepFraction(1000, 1000, 999), eps)
        assertEquals(1f, sweepFraction(0, 5000, 5000), eps)
    }

    @Test
    fun boundarySpansMinusTwentyToHundred() {
        assertEquals(-0.2f, sweepBoundary(0f), eps)
        assertEquals(1f, sweepBoundary(1f), eps)
        assertEquals(0.4f, sweepBoundary(0.5f), eps)
    }

    @Test
    fun wordScaleHitsPeakAtSeventyPercent() {
        assertEquals(0.95f, wordScale(0f), eps)
        assertEquals(1.05f, wordScale(0.7f), eps)
        assertEquals(1.0f, wordScale(1f), eps)
        // Monotonic up to the peak, down after it.
        assertTrue(wordScale(0.2f) < wordScale(0.5f))
        assertTrue(wordScale(0.5f) < wordScale(0.7f))
        assertTrue(wordScale(0.8f) < wordScale(0.7f))
        assertTrue(wordScale(0.95f) < wordScale(0.8f))
    }

    @Test
    fun sweepNeverExitsUnitRange() {
        for (p in listOf(-10_000L, 0L, 1234L, 99_999L)) {
            for ((s, e) in listOf(0L to 1000L, 1234L to 1234L, 5000L to 1000L)) {
                val f = sweepFraction(p, s, e)
                assertTrue("f=$f for p=$p s=$s e=$e", f in 0f..1f)
            }
        }
        for (f in listOf(0f, 0.33f, 0.7f, 1f)) {
            val b = sweepBoundary(f)
            assertTrue(b >= -0.2f && b <= 1f)
            val w = wordScale(f)
            assertTrue(w in 0.95f..1.05f)
        }
    }

    @Test
    fun syllablesGroupIntoWordsOnIsPartOfWord() {
        val sin = syll("sin", 0, 100, partOfWord = true)
        val gers = syll("gers", 100, 200, partOfWord = false)
        val tonight = syll("tonight", 200, 400, partOfWord = false)
        val words = groupSyllablesIntoWords(listOf(sin, gers, tonight))
        assertEquals(2, words.size)
        assertEquals(listOf(sin, gers), words[0])
        assertEquals(listOf(tonight), words[1])
    }

    @Test
    fun danglingPartWordIsFlushedAndEmptyStaysEmpty() {
        val a = syll("ooh", 0, 100, partOfWord = true)
        assertEquals(listOf(listOf(a)), groupSyllablesIntoWords(listOf(a)))
        assertEquals(emptyList<List<LyricSyllable>>(), groupSyllablesIntoWords(emptyList()))
    }

    private fun syll(text: String, startMs: Long, endMs: Long, partOfWord: Boolean) =
        LyricSyllable(text = text, startMs = startMs, endMs = endMs, isPartOfWord = partOfWord)
}
