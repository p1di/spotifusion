package com.music.spotui.data.api

import com.music.spotui.data.entity.SyncType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Parser tests against real `GET /v1/lyrics/{id}` responses captured 2026-12-02
 * (see base/app/src/test/resources/spicy/), plus synthetic bodies for the shapes
 * no capture returned yet (Line, Static, romanization).
 */
class SpicyLyricsParserTest {

    private fun fixture(name: String): String =
        requireNotNull(javaClass.getResourceAsStream("/spicy/$name")) { "missing fixture $name" }
            .bufferedReader().use { it.readText() }

    @Test
    fun providerIsCreditedEvenWithoutWritersOrUploader() {
        // The ToS requires the provider to always be shown. A sync whose payload carries
        // no SongWriters and no UploadAttribution must still credit its source.
        val body = """
            {"Body":{"Type":"Syllable","source":"spicy_lyrics","Content":[
              {"Type":"Vocal","OppositeAligned":false,
               "Lead":{"StartTime":1.0,"EndTime":2.0,
                 "Syllables":[{"Text":"Hi","StartTime":1.0,"EndTime":2.0,"IsPartOfWord":false}]}}]},"Status":200}
        """.trimIndent()
        val lyrics = requireNotNull(SpicyLyricsParser.parse(body))
        assertEquals("Spicy Lyrics", lyrics.provider)
        assertEquals("Spicy Lyrics", requireNotNull(lyrics.attribution).provider)
        // Nothing invented: no writers, no community links.
        assertTrue(requireNotNull(lyrics.attribution).songWriters.isEmpty())
        assertNull(lyrics.attribution!!.uploader)
    }

    private val rick = SpicyLyricsParser.parse(fixture("rick-astley_rick-astley.json"))
    private val weeknd = SpicyLyricsParser.parse(fixture("theweeknd_blindinglights.json"))
    private val shallow = SpicyLyricsParser.parse(fixture("ladygaga-bradleycooper_shallow.json"))
    private val idol = SpicyLyricsParser.parse(fixture("yoasobi_idol.json"))

    @Test
    fun capturedSyllableSyncParsesLineTimingAndWords() {
        val lyrics = requireNotNull(rick)
        assertEquals(SyncType.SYLLABLE, lyrics.sync)
        assertEquals(58, lyrics.lines.size)
        val first = lyrics.lines[0]
        assertEquals(19573L, first.timeMs)          // Lead.StartTime 19.573 s → ms
        assertEquals(22908L, first.endMs)           // Lead.EndTime 22.908 s → ms
        assertEquals("We're no strangers to love", first.text)  // join rule, trimmed
        val syl = requireNotNull(first.syllables)
        assertEquals(5, syl.size)
        assertEquals(19573L, syl[0].startMs)
        assertEquals(22908L, syl[4].endMs)
        assertFalse(syl[0].isPartOfWord)            // word-final syllables end the word
    }

    @Test
    fun wordSyncedReflectsSyllableTimings() {
        // Spicy fills `syllables`, never `words` — the flag must still report true,
        // or the resolver log claims word sync is absent on the one source that has it.
        assertTrue(requireNotNull(rick).wordSynced)
        assertTrue(requireNotNull(shallow).wordSynced)
    }

    @Test
    fun backgroundVocalsAttachToTheirLeadLine() {
        val lyrics = requireNotNull(weeknd)
        val withBg = lyrics.lines.filter { it.background.isNotEmpty() }
        assertEquals(6, withBg.size)
        val bg = withBg[0].background[0]
        assertEquals("Oh", bg.text)
        assertEquals(1, requireNotNull(bg.syllables).size)
        // Background lines carry their own timing (109.536), not the lead's (107.093).
        assertEquals(109536L, bg.timeMs)
        assertEquals(110088L, bg.endMs)
    }

    @Test
    fun oppositeAlignedDuetLinesAreMarked() {
        val lyrics = requireNotNull(shallow)
        assertEquals(34, lyrics.lines.size)
        assertEquals(18, lyrics.lines.count { it.oppositeAligned })
        assertEquals(16, lyrics.lines.count { !it.oppositeAligned })
    }

    @Test
    fun communitySourceCarriesAttribution() {
        val attribution = requireNotNull(rick).attribution
        assertNotNull(attribution)
        assertEquals("Spicy Lyrics", attribution!!.provider)
        assertEquals(3, attribution.songWriters.size)
        val uploader = attribution.uploader
        assertNotNull(uploader)
        assertTrue(uploader!!.name.isNotBlank())
        assertTrue(uploader.url!!.startsWith("https://"))
        // Maker is absent/blank on both community captures: never a link.
        assertNull(attribution.maker)

        val weekndAttribution = requireNotNull(weeknd).attribution
        assertNotNull(weekndAttribution)
        assertEquals("Spicy Lyrics", weekndAttribution!!.provider)
        assertEquals(5, weekndAttribution.songWriters.size)
        assertNull(weekndAttribution.maker)
        assertTrue(weekndAttribution.uploader!!.name.isNotBlank())
    }

    @Test
    fun commercialSourceHasNoCommunityLinks() {
        val lyrics = requireNotNull(shallow)
        val attribution = requireNotNull(lyrics.attribution)
        assertEquals("Apple Music", attribution.provider)
        assertNull(attribution.uploader)
        assertNull(attribution.maker)
        assertEquals(4, attribution.songWriters.size)
    }

    @Test
    fun romanizationIsSuppressedWhenIdentical() {
        val body = """
            {"Body":{"Type":"Syllable","source":"spicy_lyrics","Content":[
              {"Type":"Vocal","OppositeAligned":false,
               "Lead":{"StartTime":1.0,"EndTime":2.0,"TransliteratedText":"HELLO  ",
                 "Syllables":[{"Text":"Hello","StartTime":1.0,"EndTime":2.0,"IsPartOfWord":false}]}}]},"Status":200}
        """.trimIndent()
        val line = requireNotNull(SpicyLyricsParser.parse(body)).lines[0]
        assertEquals("Hello", line.text)
        assertNull(line.transliterated)
    }

    @Test
    fun romanizationIsKeptWhenDifferent() {
        val body = """
            {"Body":{"Type":"Syllable","source":"spicy_lyrics","Content":[
              {"Type":"Vocal","OppositeAligned":false,
               "Lead":{"StartTime":1.0,"EndTime":2.0,"TransliteratedText":"ハロー",
                 "Syllables":[{"Text":"アイドル","StartTime":1.0,"EndTime":2.0,"IsPartOfWord":false}]}}]},"Status":200}
        """.trimIndent()
        val line = requireNotNull(SpicyLyricsParser.parse(body)).lines[0]
        assertEquals("ハロー", line.transliterated)
    }

    @Test
    fun staticTypeReturnsNull() {
        val body = """{"Body":{"Type":"Static","Lines":["a","b"]},"Status":200}"""
        assertNull(SpicyLyricsParser.parse(body))
    }

    @Test
    fun capturedLineSyncParsesFlatContent() {
        // Real capture: Line bodies put Text/StartTime/EndTime directly on the
        // Content item — there is no Lead object (unlike Syllable bodies).
        val lyrics = requireNotNull(SpicyLyricsParser.parse(fixture("yoasobi_yorunikakeru_line.json")))
        assertEquals(SyncType.LINE, lyrics.sync)
        assertEquals(58, lyrics.lines.size)
        val first = lyrics.lines[0]
        assertEquals("沈むように溶けてゆくように", first.text)
        assertEquals(1441L, first.timeMs)
        assertEquals(6524L, first.endMs)
        assertNull(first.syllables)
        assertEquals("Apple Music", requireNotNull(lyrics.attribution).provider)
    }

    @Test
    fun lineSyncTypeMapsToLineTiming() {
        // Synthetic Line body in the real flat shape.
        val body = """
            {"Body":{"Type":"Line","source":"spicy_lyrics","Content":[
              {"Type":"Vocal","OppositeAligned":true,"Text":"romaji line",
               "StartTime":1.5,"EndTime":3.0,"TransliteratedText":"romaji line"}]},"Status":200}
        """.trimIndent()
        val lyrics = requireNotNull(SpicyLyricsParser.parse(body))
        assertEquals(SyncType.LINE, lyrics.sync)
        val line = lyrics.lines[0]
        assertEquals(1500L, line.timeMs)
        assertEquals(3000L, line.endMs)
        assertNull(line.syllables)
        assertNull(line.transliterated) // repeats the line: suppressed
        assertTrue(line.oppositeAligned)
    }

    @Test
    fun capturedStaticPayloadFallsThrough() {
        // Real capture: Static bodies have Body.Lines[].Text and no Content at all.
        val lyrics = SpicyLyricsParser.parse(fixture("straykids_godsmenu_static.json"))
        assertNull(lyrics)
    }

    @Test
    fun capturedSyllableRomanizationIsPerSyllable() {
        // Real capture: the romanization lives on the syllables — the Lead has no
        // TransliteratedText of its own — which is why the renderer must compose
        // the row from pieces rather than read a single line-level string.
        val lyrics = requireNotNull(SpicyLyricsParser.parse(fixture("creepynuts_blingbangbangborn.json")))
        assertEquals(SyncType.SYLLABLE, lyrics.sync)
        assertEquals(53, lyrics.lines.size)
        assertNull(lyrics.lines[0].transliterated)
        val pieces = lyrics.lines.filter { l -> requireNotNull(l.syllables).any { it.transliterated != null } }
        assertEquals(40, pieces.size)
        val firstPiece = requireNotNull(pieces[0].syllables)[0]
        assertEquals("チー", firstPiece.text)
        assertEquals("chii", firstPiece.transliterated)
        assertTrue(firstPiece.transliteratedIsPartOfWord)
    }

    @Test
    fun malformedJsonReturnsNull() {
        assertNull(SpicyLyricsParser.parse("not json"))
        assertNull(SpicyLyricsParser.parse(""))
        assertNull(idol?.takeIf { it.sync == SyncType.STATIC })  // captured syncs are never Static
    }
}
