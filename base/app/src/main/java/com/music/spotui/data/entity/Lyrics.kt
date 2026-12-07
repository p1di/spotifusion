package com.music.spotui.data.entity

/** One word (or syllable) of word-synced lyrics; [endMs] 0 = until the next word. */
data class LyricWord(
    val startMs: Long,
    val endMs: Long,
    val text: String,
)

/**
 * One syllable of a word-synced line, with its own timing. [isPartOfWord] is true when the
 * syllable continues into the next one (no space after it) — the Spicy Lyrics `IsPartOfWord`.
 */
data class LyricSyllable(
    val text: String,
    val startMs: Long,
    val endMs: Long,
    val isPartOfWord: Boolean,
    val transliterated: String? = null,
    val transliteratedIsPartOfWord: Boolean = false,
)

/**
 * One line of lyrics. [timeMs] is the start time in ms (0 for unsynced lyrics);
 * [words] is set only when the source is word-synced (karaoke-style highlight).
 *
 * The Spicy Lyrics fields ([endMs], [syllables], [transliterated], [translated],
 * [background], [oppositeAligned]) default to the plain-line shape, so LRCLIB/Spotify/
 * NetEase/Genius callers compile and behave exactly as before.
 */
data class LyricLine(
    val timeMs: Long,
    val text: String,
    val words: List<LyricWord>? = null,
    /** End of the line in ms, when the source gives one. */
    val endMs: Long? = null,
    /** Per-syllable timing for the sweep highlight; null when only line timing exists. */
    val syllables: List<LyricSyllable>? = null,
    /** Romanization of this line; null when absent or identical to [text]. */
    val transliterated: String? = null,
    /** Translation of this line, when the source provides one. */
    val translated: String? = null,
    /** Background vocal lines sung under this line. */
    val background: List<LyricLine> = emptyList(),
    /** Right-aligned duet line (Spicy Lyrics `OppositeAligned`). */
    val oppositeAligned: Boolean = false,
)

/** Spotify's per-track lyrics colours (color-lyrics `colors`), ARGB ints. */
data class LyricsColors(
    val background: Int,
    val text: Int,
    val highlight: Int,
)

/** How precise the timing of a [Lyrics] is. */
enum class SyncType { SYLLABLE, LINE, STATIC }

/** A credited person: name plus a profile link (absent links are never rendered). */
data class AttributionLink(
    val name: String,
    val url: String? = null,
)

/**
 * Who provided the lyrics. [provider] is always set; the community fields exist only when
 * the source is Spicy Lyrics — never render a row for an absent field.
 */
data class LyricsAttribution(
    val provider: String,
    val songWriters: List<String> = emptyList(),
    val uploader: AttributionLink? = null,
    val maker: AttributionLink? = null,
)

/**
 * Lyrics for a track. When [synced] is true [lines] carry real timestamps and the
 * UI highlights/scrolls in time with playback; otherwise [lines] are just the
 * plain lyric lines (timeMs = 0) shown statically.
 */
data class Lyrics(
    val lines: List<LyricLine>,
    val synced: Boolean,
    val language: String? = null,
    /** Who provides the text, as Spotify credits it ("Musixmatch"), or our source name. */
    val provider: String? = null,
    val colors: LyricsColors? = null,
    /** False when Spotify only gives a preview (Free cap): the card says "Aperçu des paroles". */
    val uncapped: Boolean = true,
    /** Spicy Lyrics community/commercial credit block; null when there is nothing to credit. */
    val attribution: LyricsAttribution? = null,
    /** Precision the source declared; null derives it from the data (see [sync]). */
    val syncType: SyncType? = null,
) {
    val isEmpty: Boolean get() = lines.isEmpty()

    /**
     * True when any line carries per-word timing — either representation: `words`
     * (Spotify/NetEase karaoke) or `syllables` (Spicy Lyrics sweep).
     */
    val wordSynced: Boolean get() = lines.any { it.words != null || it.syllables != null }

    /** The precision this payload actually carries, whether or not the source declared it. */
    val sync: SyncType
        get() = syncType ?: when {
            !synced -> SyncType.STATIC
            lines.any { it.syllables != null } -> SyncType.SYLLABLE
            else -> SyncType.LINE
        }
}
