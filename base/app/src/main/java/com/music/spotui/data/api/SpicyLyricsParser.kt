package com.music.spotui.data.api

import com.music.spotui.data.entity.AttributionLink
import com.music.spotui.data.entity.LyricLine
import com.music.spotui.data.entity.LyricSyllable
import com.music.spotui.data.entity.Lyrics
import com.music.spotui.data.entity.LyricsAttribution
import org.json.JSONArray
import org.json.JSONObject

/**
 * Parser for `GET https://api.spicylyrics.org/v1/lyrics/{id}`.
 *
 * Shape, verified against captured responses (base/app/src/test/resources/spicy/):
 * `Body.Type` is `Syllable` | `Line` | `Static`.
 * - `Syllable`: `Body.Content[]` holds `{Type, OppositeAligned, Lead, Background[]}`;
 *   `Lead` carries `{StartTime, EndTime, TransliteratedText, Syllables[]}` in **seconds**
 *   (floats), and romanization lives on the syllables (`TransliteratedText`,
 *   `TransliteratedIsPartOfWord`).
 * - `Line`: `Body.Content[]` items are **flat** — `{Type, OppositeAligned, Text,
 *   StartTime, EndTime, TransliteratedText}` with no `Lead` wrapper.
 * - `Static`: `Body.Lines[]` of `{Text}` and no `Content`; returns null so the resolver
 *   falls through to Spotify/LRCLIB, exactly as the spec requires.
 */
internal object SpicyLyricsParser {

    fun parse(body: String): Lyrics? {
        val root = runCatching { JSONObject(body) }.getOrNull() ?: return null
        val payload = root.optJSONObject("Body") ?: return null
        when (payload.optString("Type")) {
            "Static" -> return null
            "Syllable", "Line" -> Unit
            else -> return null
        }
        val content = payload.optJSONArray("Content") ?: return null
        if (content.length() == 0) return null

        val lines = ArrayList<LyricLine>(content.length())
        for (i in 0 until content.length()) {
            val part = content.optJSONObject(i) ?: continue
            // Syllable bodies wrap each line in "Lead"; Line bodies are flat — the
            // text and times sit directly on the Content item (verified against the
            // captured Line payload, yoasobi_yorunikakeru_line.json).
            val lead = part.optJSONObject("Lead") ?: part
            val line = readLine(lead) ?: continue
            lines.add(
                line.copy(
                    background = readBackground(part.optJSONArray("Background")),
                    oppositeAligned = part.optBoolean("OppositeAligned", false),
                ),
            )
        }
        if (lines.isEmpty()) return null

        val attribution = readAttribution(payload)
        return Lyrics(
            lines = lines,
            synced = true,
            provider = attribution?.provider,
            attribution = attribution,
        )
    }

    /** One `Lead`/`Background` object → a line. Null when it carries no timing at all. */
    private fun readLine(o: JSONObject): LyricLine? {
        val syllables = readSyllables(o.optJSONArray("Syllables"))
        val text = syllables?.let { joinSyllables(it) } ?: o.optString("Text").trim()
        val start = seconds(o.optDouble("StartTime"))
        val end = seconds(o.optDouble("EndTime"))
        if (syllables == null && text.isEmpty() && start == 0L) return null
        val translit = o.optString("TransliteratedText").trim().ifEmpty { null }
        return LyricLine(
            timeMs = start,
            text = text,
            endMs = end.takeIf { it > 0L },
            syllables = syllables,
            transliterated = suppressedIfSame(text, translit),
            translated = o.optString("TranslatedText").trim().ifEmpty { null },
        )
    }

    private fun readBackground(array: JSONArray?): List<LyricLine> {
        if (array == null) return emptyList()
        val out = ArrayList<LyricLine>(array.length())
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            readLine(item)?.let { out.add(it) }
        }
        return out
    }

    private fun readSyllables(array: JSONArray?): List<LyricSyllable>? {
        if (array == null || array.length() == 0) return null
        val out = ArrayList<LyricSyllable>(array.length())
        for (i in 0 until array.length()) {
            val s = array.optJSONObject(i) ?: continue
            val partOfWord = s.optBoolean("IsPartOfWord", false)
            out.add(
                LyricSyllable(
                    text = s.optString("Text"),
                    startMs = seconds(s.optDouble("StartTime")),
                    endMs = seconds(s.optDouble("EndTime")),
                    isPartOfWord = partOfWord,
                    transliterated = s.optString("TransliteratedText").trim().ifEmpty { null },
                    // The extension falls back to IsPartOfWord when the romanization
                    // flag is missing, so a romanized syllable stays glued to the word.
                    transliteratedIsPartOfWord = if (s.has("TransliteratedIsPartOfWord")) {
                        s.optBoolean("TransliteratedIsPartOfWord")
                    } else {
                        partOfWord
                    },
                ),
            )
        }
        return out.takeIf { it.isNotEmpty() }
    }

    /**
     * Join rule: append each syllable's text, then a space unless `isPartOfWord` says the
     * syllable continues the word. Verified: "Never" + "gonna" + "give," all word-final
     * (false) → "Never gonna give, …"; hyphenated continuations carry true.
     */
    private fun joinSyllables(syllables: List<LyricSyllable>): String {
        val sb = StringBuilder()
        for (s in syllables) {
            sb.append(s.text)
            if (!s.isPartOfWord) sb.append(' ')
        }
        return sb.toString().trim()
    }

    /**
     * Romanization is dropped when it is the original text again (case, spaces and
     * zero-width characters ignored) — the extension's suppression rule: a row that
     * repeats the line is noise.
     */
    private fun suppressedIfSame(original: String, transliterated: String?): String? {
        val t = transliterated?.trim().orEmpty()
        if (t.isEmpty()) return null
        return if (key(t) == key(original)) null else t
    }

    private fun key(s: String): String = s.lowercase().filter { it.isLetterOrDigit() }

    private fun readAttribution(payload: JSONObject): LyricsAttribution? {
        val writers = payload.optJSONArray("SongWriters")?.let { arr ->
            (0 until arr.length()).mapNotNull { i -> arr.optString(i).trim().ifEmpty { null } }
        } ?: emptyList()
        val community = payload.optJSONObject("UploadAttribution")
        val uploader = community?.optJSONObject("Uploader")?.toLink()
        val maker = community?.optJSONObject("Maker")?.toLink()
        // The API's attribution terms require the provider to always be shown, even when
        // there are no writers and no community upload — so a payload always yields an
        // attribution when its source is known (never a blank block: provider is the floor).
        val source = payload.optString("source")
        val provider = providerFor(source)
        if (writers.isEmpty() && uploader == null && maker == null && source.isBlank()) return null
        return LyricsAttribution(provider = provider, songWriters = writers, uploader = uploader, maker = maker)
    }

    /** A link with no name is not a credit: absent fields must never render as empty rows. */
    private fun JSONObject.toLink(): AttributionLink? {
        val name = optString("username").trim()
        if (name.isEmpty()) return null
        val url = optString("url").trim().ifEmpty { null }
        return AttributionLink(name = name, url = url?.takeIf { it.startsWith("http") })
    }

    private fun providerFor(source: String): String = when (source) {
        "spicy_lyrics" -> "Spicy Lyrics"
        "apple_music" -> "Apple Music"
        "spotify" -> "Spotify"
        else -> source.ifEmpty { "Unknown" }
    }

    /** Seconds (float) → ms. `optDouble` yields NaN for a missing key; that is 0 ms. */
    private fun seconds(value: Double): Long =
        if (value.isNaN() || value <= 0.0) 0L else (value * 1000.0).toLong()
}
