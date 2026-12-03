package com.music.spotui.ui.screens

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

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
}
