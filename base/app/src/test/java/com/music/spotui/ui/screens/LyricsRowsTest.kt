package com.music.spotui.ui.screens

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

import com.music.spotui.data.entity.LyricLine
import com.music.spotui.data.entity.LyricSyllable

/**
 * The two gating rules for the variant rows: romanization is suppressed when it
 * says nothing new (case/space/zero-width insensitive, per the extension's rule
 * ported exactly), and translation needs both the data and the toggle.
 */
class LyricsRowsTest {

    @Test
    fun romanizationSuppressedWhenEquivalent() {
        // Case- and space-insensitive; trailing spaces must not resurrect a row.
        assertNull(romanizedLineText("Hello World", "hello world  "))
        assertNull(romanizedLineText("Hello, World!", "hello,world!"))
        // Zero-width characters are stripped before comparing.
        assertNull(romanizedLineText("Hello", "H​el​lo"))
    }

    @Test
    fun romanizationKeptWhenDifferent() {
        assertEquals("ハロー", romanizedLineText("Hello", "ハロー"))
        assertEquals("你好", romanizedLineText("Hello", "  你好  "))
    }

    @Test
    fun emptyAndNullNeverRender() {
        assertNull(romanizedLineText("Hello", null))
        assertNull(romanizedLineText("Hello", "  "))
        assertNull(romanizedLineText("Hello", "​​"))
    }

    @Test
    fun translationNeedsBothDataAndToggle() {
        assertTrue(shouldShowTranslation("Bonjour", enabled = true))
        assertFalse(shouldShowTranslation("Bonjour", enabled = false))
        assertFalse(shouldShowTranslation(null, enabled = true))
        assertFalse(shouldShowTranslation(" ", enabled = true))
    }

    @Test
    fun syllablesComposeRomanizationPiecesWithWordBreaks() {
        // Real shape: only syllables carry TransliteratedText. A piece is glued to the
        // previous one while the PREVIOUS piece's TransliteratedIsPartOfWord is true;
        // otherwise it starts a new word and gets a leading space. A syllable with no
        // romanization falls back to its own text.
        val syl = listOf(
            LyricSyllable("チー", 0, 100, isPartOfWord = true, transliterated = "chii", transliteratedIsPartOfWord = true),
            LyricSyllable("ト,", 100, 200, isPartOfWord = false, transliterated = "to,", transliteratedIsPartOfWord = false),
            LyricSyllable("荒", 200, 300, isPartOfWord = true, transliterated = "ara", transliteratedIsPartOfWord = true),
            LyricSyllable("技,", 300, 400, isPartOfWord = false, transliterated = "waza,", transliteratedIsPartOfWord = false),
            LyricSyllable("ア", 400, 500, isPartOfWord = false, transliterated = null, transliteratedIsPartOfWord = false),
        )
        val pieces = syllableRomanizationPieces(syl)
        assertEquals("chii", pieces[0].text)    // first piece, no leading space
        assertEquals("to,", pieces[1].text)     // previous piece is part of the word: glued
        assertEquals(" ara", pieces[2].text)    // previous piece ended the word: new word
        assertEquals("waza,", pieces[3].text)   // previous piece is part of the word: glued
        assertEquals(" ア", pieces[4].text)     // no romanization: own text, previous ended the word
        assertEquals(0L, pieces[0].startMs)
        assertEquals(500L, pieces.last().endMs)
    }

    @Test
    fun syllableRomanizationSuppressedWhenItOnlyRepeatsTheLine() {
        val same = listOf(
            LyricSyllable("Hel", 0, 100, isPartOfWord = true, transliterated = "Hel", transliteratedIsPartOfWord = true),
            LyricSyllable("Lo", 100, 200, isPartOfWord = false, transliterated = "Lo", transliteratedIsPartOfWord = false),
        )
        assertTrue(syllableRomanizationPieces(same).isEmpty())
        assertTrue(syllableRomanizationPieces(emptyList()).isEmpty())
        // No transliteration anywhere: nothing to compose.
        val plain = listOf(LyricSyllable("Hi", 0, 100, isPartOfWord = false))
        assertTrue(syllableRomanizationPieces(plain).isEmpty())
    }

    @Test
    fun lazyItemIndexCountsTheDotsInsertedBeforeEachLine() {
        // AutoFollow scrolls by Lazy item index, but `active` is a line index. Each
        // interlude-dot item before a line shifts that line one slot down.
        val lines = listOf(
            LyricLine(timeMs = 0, text = "one", endMs = 2000),
            LyricLine(timeMs = 8000, text = "two", endMs = 10000),   // dots before this
            LyricLine(timeMs = 12000, text = "three", endMs = 14000), // no gap
            LyricLine(timeMs = 20000, text = "four", endMs = 22000),  // dots before this
        )
        assertEquals(0, lazyItemIndexForLine(lines, 0))
        assertEquals(2, lazyItemIndexForLine(lines, 1)) // line 0, dots, line 1
        assertEquals(3, lazyItemIndexForLine(lines, 2))
        assertEquals(5, lazyItemIndexForLine(lines, 3))
        // Out-of-range requests stay put rather than throwing.
        assertEquals(0, lazyItemIndexForLine(lines, -1))
        assertEquals(5, lazyItemIndexForLine(lines, 99))
    }
}
