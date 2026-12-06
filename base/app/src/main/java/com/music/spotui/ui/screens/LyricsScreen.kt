package com.music.spotui.ui.screens

import com.music.spotui.ui.components.pressable
import androidx.compose.ui.res.stringResource

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.OpenInFull
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.music.spotui.data.api.LyricsApi
import com.music.spotui.data.entity.LyricLine
import com.music.spotui.data.entity.LyricSyllable
import com.music.spotui.data.entity.Lyrics
import com.music.spotui.data.entity.LyricsAttribution
import com.music.spotui.data.entity.SyncType
import com.music.spotui.data.preferences.SpicyLyricsPref
import com.music.spotui.data.preferences.getLyricTranslateLang
import com.music.spotui.data.preferences.isLyricsExtraSources
import com.music.spotui.data.preferences.setLyricsExtraSources
import com.music.spotui.di.SongPlayer
import com.music.spotui.ui.components.LyricsArtBackground
import com.music.spotui.ui.components.rememberFrameClock
import com.music.spotui.ui.viewmodel.LyricsViewModel
import app.myspoti.engine.R
import kotlinx.coroutines.delay
import java.util.Locale

/**
 * Spotify's lyrics, as the official Android app shows them: the lyrics card in the
 * Now Playing scroll and the full-screen view, both on the track's own colour
 * (color-lyrics `colors`). Sung and current lines are in the highlight colour,
 * upcoming lines in the text colour; tapping a line seeks to it.
 */

/** The three colours of a lyrics view: background, upcoming text, sung / current text. */
private data class LyricsPalette(val background: Color, val text: Color, val highlight: Color)

private fun paletteFor(lyrics: Lyrics?, accent: Color): LyricsPalette {
    lyrics?.colors?.let { return LyricsPalette(Color(it.background), Color(it.text), Color(it.highlight)) }
    // No Spotify colours (fallback source): the artwork colour, like Spotify's own fallback.
    val bg = lerp(accent, Color.Black, 0.15f)
    // B23: upcoming lines were black at 55 % — invisible on a dark (AMOLED) card. On a dark
    // background they are drawn in a slightly dimmed white instead, the sung lines staying
    // the full highlight colour.
    val text = if (bg.luminance() > 0.35f) Color.Black.copy(alpha = 0.8f) else Color.White.copy(alpha = 0.72f)
    return LyricsPalette(bg, text, Color.White)
}

/** Playback position, re-read on every frame while playing (smooth word highlight). */
@Composable
private fun rememberPosition(running: Boolean): () -> Long {
    val frame = rememberFrameClock(running, fps = 30)
    return remember(frame) {
        // The user's playback offset shifts what the lyrics consider "now" (spec's ±5000 ms).
        { frame.value; (SongPlayer.getCurrentPosition() + SpicyLyricsPref.playbackOffsetMs).coerceAtLeast(0L) }
    }
}

private fun activeIndexFor(lyrics: Lyrics, positionMs: Long): Int {
    if (!lyrics.synced) return -1
    // Binary search: last line starting at or before the position.
    var lo = 0
    var hi = lyrics.lines.size - 1
    var found = -1
    while (lo <= hi) {
        val mid = (lo + hi) ushr 1
        if (lyrics.lines[mid].timeMs <= positionMs + 150) { found = mid; lo = mid + 1 } else hi = mid - 1
    }
    return found
}

/** Seek to a tapped synced line and make sure we're playing. */
private fun jumpTo(timeMs: Long, syllableSynced: Boolean) {
    com.music.spotui.di.Haptics.click()
    // Fade compensation first, then mirror the playback offset (position + offset == line).
    val target = seekTargetFor(timeMs, syllableSynced) - SpicyLyricsPref.playbackOffsetMs
    SongPlayer.seekTo(target.coerceAtLeast(0L))
    if (!SongPlayer.isPlaying()) SongPlayer.play()
}

private fun shareLyrics(context: Context, title: String, artist: String, line: String?) {
    val id = SongPlayer.currentTrackId
    val text = buildString {
        if (!line.isNullOrBlank() && line != "♪") append("« ").append(line).append(" »\n")
        append(title).append(" · ").append(artist)
        if (id.isNotBlank()) append("\nhttps://open.spotify.com/track/").append(id)
    }
    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
    context.startActivity(Intent.createChooser(send, context.getString(R.string.lyrics_share)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}

@Composable
private fun rememberLyricsState(vm: LyricsViewModel, title: String, artist: String): LyricsViewModel.State {
    LaunchedEffect(title, artist, SongPlayer.currentTrackId) {
        SongPlayer.currentLyricsTrack()?.let { vm.load(it) }
    }
    return vm.state.collectAsState().value
}

/**
 * Keeps the active line about a third down the view, like Spotify. A manual scroll
 * pauses the follow for 3 s.
 */
@Composable
private fun AutoFollow(
    listState: LazyListState,
    activeIndex: Int,
    itemIndex: (Int) -> Int,
    offsetPx: Int,
    enabled: Boolean,
) {
    var userScrollAt by remember { mutableLongStateOf(0L) }
    LaunchedEffect(listState) {
        listState.interactionSource.interactions.collect {
            if (it is DragInteraction.Start || it is DragInteraction.Stop) userScrollAt = System.currentTimeMillis()
        }
    }
    LaunchedEffect(activeIndex, enabled) {
        if (!enabled || activeIndex < 0) return@LaunchedEffect
        val wait = 3000 - (System.currentTimeMillis() - userScrollAt)
        if (wait > 0) delay(wait)
        listState.animateScrollToItem(itemIndex(activeIndex), -offsetPx)
    }
}

/**
 * One lyric line. Word-synced lines fill word by word; syllable-synced lines sweep
 * highlight through the current syllable; others switch colour as a whole when they
 * become current. Line-state opacities and the active-line scale follow the spec's
 * tokens (0.51 / 0.497 / 1.0, 1.05 over 200 ms). Duet lines ([LyricLine.oppositeAligned])
 * sit against the right edge with a 5% inset; background vocals and the romanization /
 * translation rows hang under the lead at the spec's reduced sizes.
 */
@Composable
private fun LyricLineText(
    line: LyricLine,
    state: Int, // -1 sung, 0 current, 1 upcoming, 2 unsynced
    palette: LyricsPalette,
    fontSize: TextUnit,
    position: () -> Long,
    translation: String?,
    onTap: (() -> Unit)?,
) {
    val target = when (state) {
        1 -> palette.text.copy(alpha = 0.51f)
        -1 -> palette.highlight.copy(alpha = 0.497f)
        else -> palette.highlight
    }
    val color by animateColorAsState(target, tween(220), label = "lyricColor")
    // The active line grows a touch while it is current (spec: 1.05 over 200 ms).
    val lineScale by animateFloatAsState(
        if (state == 0) 1.05f else 1f,
        tween(200, easing = LINE_EASE),
        label = "lyricLineScale",
    )
    val fs = fontSize * (SpicyLyricsPref.lyricsSizePercent / 100f)

    // Romanization: REPLACE swaps the lead, UNDER_LINE adds a row, OFF does nothing.
    // Real payloads carry it per syllable; line-level text exists only for some
    // sources, so the line-level string is the fallback, not the primary.
    val romanMode = SpicyLyricsPref.romanization
    val syllableRoman = remember(line.syllables) { line.syllables?.let(::syllableRomanizationPieces).orEmpty() }
    val romanized = romanizedLineText(line.text, line.transliterated)
        ?: syllableRoman.takeIf { it.isNotEmpty() }?.joinToString("") { it.text }
    val replaceMode = romanMode == SpicyLyricsPref.Romanization.REPLACE
    val replaceLead = replaceMode && romanized != null
    val leadText = if (replaceMode && romanized != null) romanized else line.text
    // The existing (Spotify) translation is pre-gated by its own toggle; Spicy's
    // per-line translation carries its own — the first available one shows.
    val shownTranslation = translation
        ?: line.translated?.takeIf { shouldShowTranslation(it, SpicyLyricsPref.translation) }
    val duet = line.oppositeAligned
    val rowModifier = if (duet) Modifier.fillMaxWidth() else Modifier
    val rowAlign = if (duet) TextAlign.End else TextAlign.Start

    val modifier = Modifier
        .fillMaxWidth(if (duet) 0.95f else 1f)
        .graphicsLayer { scaleX = lineScale; scaleY = lineScale }
        .then(
            if (onTap != null) Modifier.clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) { onTap() } else Modifier
        )
    Column(modifier, horizontalAlignment = if (duet) Alignment.End else Alignment.Start) {
        val syllables = line.syllables
        val words = line.words
        val perSyllableRoman = syllableRoman.isNotEmpty()
        when {
            // REPLACE with per-syllable romanization sweeps the romanized pieces in
            // place of the lead, keeping the line's timing; line-level-only REPLACE
            // cannot sweep, so it renders the romanized lead as plain text.
            state == 0 && syllables != null && !replaceMode ->
                SyllableSweepLine(
                    syllables, palette, fs, position,
                    substitute = false, rightAligned = duet,
                )
            state == 0 && syllables != null && replaceMode && perSyllableRoman ->
                SyllableSweepLine(
                    syllables, palette, fs, position,
                    substitute = true, rightAligned = duet,
                )
            state == 0 && words != null && !replaceLead -> {
                // Only this line follows the clock: count of words already sung.
                val sung by remember(line) {
                    derivedStateOf { val p = position(); words.count { it.startMs <= p } }
                }
                Text(
                    text = buildAnnotatedString {
                        words.forEachIndexed { i, w ->
                            withStyle(SpanStyle(color = if (i < sung) palette.highlight else palette.text)) { append(w.text) }
                        }
                    },
                    fontSize = fs,
                    lineHeight = fs * 1.25f,
                    fontWeight = FontWeight.Bold,
                    textAlign = rowAlign,
                    modifier = rowModifier,
                )
            }
            else -> Text(
                text = leadText,
                color = color,
                fontSize = fs,
                lineHeight = fs * 1.25f,
                fontWeight = FontWeight.Bold,
                textAlign = rowAlign,
                modifier = rowModifier,
            )
        }
        // Background vocals: same timing model, smaller and dimmer under their lead.
        line.background.forEach { bg ->
            Text(
                text = bg.text,
                color = color.copy(alpha = color.alpha * 0.6f),
                fontSize = fs * 0.75f,
                lineHeight = fs * 0.75f * 1.25f,
                fontWeight = FontWeight.SemiBold,
                textAlign = rowAlign,
                modifier = rowModifier,
            )
        }
        if (romanized != null && romanMode == SpicyLyricsPref.Romanization.UNDER_LINE) {
            if (perSyllableRoman && state == 0) {
                // The active syllable line's row follows its own pieces, lit piece by
                // piece off the same clock (spec: pieces share the sweep position).
                RomanizedSweepRow(syllableRoman, palette, fs * 0.6f, position, rowModifier, rowAlign)
            } else {
                Text(
                    text = romanized,
                    color = color.copy(alpha = color.alpha * 0.65f),
                    fontSize = fs * 0.6f,
                    lineHeight = fs * 0.6f * 1.25f,
                    fontWeight = FontWeight.Normal,
                    textAlign = rowAlign,
                    modifier = Modifier.padding(top = 2.dp).then(rowModifier),
                )
            }
        }
        AnimatedVisibility(
            visible = !shownTranslation.isNullOrBlank(),
            enter = expandVertically(tween(260)) + fadeIn(tween(260)),
            exit = shrinkVertically(tween(260)) + fadeOut(tween(260)),
        ) {
            Text(
                text = shownTranslation.orEmpty(),
                color = color.copy(alpha = color.alpha * 0.7f),
                // Scales with the lyrics-size setting (0.62× the lead), like the other rows.
                fontSize = fs * 0.62f,
                fontWeight = FontWeight.Normal,
                textAlign = rowAlign,
                modifier = Modifier.padding(top = 2.dp).then(rowModifier),
            )
        }
    }
}

/**
 * The romanization row while its line is sung: every piece is a word-level item so it
 * wraps like the lead and lights over its own syllable's window with [sweepFraction] —
 * the piece-level twin of [SyllableSweepLine], at the row's smaller size.
 */
@Composable
private fun RomanizedSweepRow(
    pieces: List<RomanizedPiece>,
    palette: LyricsPalette,
    fontSize: TextUnit,
    position: () -> Long,
    modifier: Modifier = Modifier,
    align: TextAlign,
) {
    val p = position()
    FlowRow(modifier = modifier.padding(top = 2.dp)) {
        pieces.forEach { piece ->
            val raw = piece.text
            val startsWord = raw.startsWith(" ")
            val text = buildAnnotatedString {
                val c = if (p < piece.startMs) palette.text.copy(alpha = 0.65f)
                else lerp(palette.text, palette.highlight, sweepFraction(p, piece.startMs, piece.endMs))
                    .copy(alpha = 0.65f)
                withStyle(SpanStyle(color = c)) { append(raw.trim()) }
            }
            Text(
                text = text,
                fontSize = fontSize,
                lineHeight = fontSize * 1.25f,
                fontWeight = FontWeight.Normal,
                textAlign = align,
                modifier = Modifier.padding(start = if (startsWord) 4.dp else 0.dp),
            )
        }
    }
}

/**
 * The credits block under the lyrics: writers, provider and community rows in the
 * fixed order, each a Text — rows carrying a profile URL open it in the browser.
 * Sizes follow the spec's tokens (writers 1.0×/0.6α, provider 0.85×/0.5α,
 * community 0.9×), scaled with the lyrics-size setting.
 */
@Composable
private fun AttributionBlock(
    attribution: LyricsAttribution,
    palette: LyricsPalette,
    baseSize: TextUnit,
    context: Context,
) {
    val fs = baseSize * (SpicyLyricsPref.lyricsSizePercent / 100f)
    Column(Modifier.padding(top = 24.dp)) {
        attributionRows(attribution).forEach { row ->
            val url = row.url
            val size = when (row.kind) {
                AttributionRowKind.WRITER -> fs
                AttributionRowKind.PROVIDER -> fs * 0.85f
                AttributionRowKind.COMMUNITY -> fs * 0.9f
            }
            val alpha = when (row.kind) {
                AttributionRowKind.WRITER -> 0.6f
                AttributionRowKind.PROVIDER -> 0.5f
                AttributionRowKind.COMMUNITY -> 0.6f
            }
            val weight = when (row.kind) {
                AttributionRowKind.WRITER -> FontWeight.SemiBold
                AttributionRowKind.PROVIDER -> FontWeight.Normal
                AttributionRowKind.COMMUNITY -> FontWeight.SemiBold
            }
            Text(
                text = row.text,
                color = palette.highlight.copy(alpha = alpha),
                fontSize = size,
                fontWeight = weight,
                modifier = if (url != null) {
                    Modifier.clickable {
                        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
                    }
                } else {
                    Modifier
                },
            )
        }
    }
}

/**
 * The active line when the source has per-syllable timing: words laid out for wrapping,
 * each painted from its syllables — past ones highlight, the current one lerping
 * text → highlight with [sweepFraction], future ones text — and only the word being
 * sung scales ([wordScale] via `graphicsLayer`). Rebuilt every frame off the existing
 * 30 fps clock; unchanged words keep equality and skip recomposition.
 */
@Composable
private fun SyllableSweepLine(
    syllables: List<LyricSyllable>,
    palette: LyricsPalette,
    fontSize: TextUnit,
    position: () -> Long,
    substitute: Boolean, // REPLACE mode: paint each syllable's romanized piece
    rightAligned: Boolean, // duet line: words pack to the right edge
) {
    val p = position() // subscribes this line to the frame clock while it is active
    val grouped = remember(syllables) { groupSyllablesIntoWords(syllables) }
    val currentSyllable = syllables.lastOrNull { p >= it.startMs }
    val currentWordIndex = if (currentSyllable == null) {
        -1
    } else {
        grouped.indexOfFirst { word -> word.any { it === currentSyllable } }
    }
    val f = currentSyllable?.let { sweepFraction(p, it.startMs, it.endMs) } ?: 0f

    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (rightAligned) Arrangement.End else Arrangement.Start,
    ) {
        grouped.forEachIndexed { wordIndex, word ->
            val wordText = buildAnnotatedString {
                word.forEach { s ->
                    val c = if (p < s.startMs) palette.text
                    else lerp(palette.text, palette.highlight, sweepFraction(p, s.startMs, s.endMs))
                    val piece = if (substitute) (s.transliterated ?: s.text) else s.text
                    withStyle(SpanStyle(color = c)) { append(piece) }
                }
                // Word separator: a no-break space survives as an item's trailing width.
                if (wordIndex < grouped.lastIndex) append('\u00A0')
            }
            Text(
                text = wordText,
                color = palette.text, // base only; the spans paint every syllable
                fontSize = fontSize,
                lineHeight = fontSize * 1.25f,
                fontWeight = FontWeight.Bold,
                modifier = if (wordIndex == currentWordIndex) {
                    Modifier.graphicsLayer { scaleX = wordScale(f); scaleY = wordScale(f) }
                } else {
                    Modifier
                },
            )
        }
    }
}

private fun lineState(lyrics: Lyrics, index: Int, active: Int): Int = when {
    !lyrics.synced -> 2
    index < active -> -1
    index == active -> 0
    else -> 1
}

/**
 * How much of the current syllable has elapsed, 0..1. A zero- or negative-length
 * syllable (`endMs <= startMs`, seen in real TTML-derived data) reads as fully lit —
 * never NaN, never a stuck half-lit word.
 */
internal fun sweepFraction(positionMs: Long, startMs: Long, endMs: Long): Float {
    if (endMs <= startMs) return 1f
    val raw = (positionMs - startMs).toFloat() / (endMs - startMs)
    return raw.coerceIn(0f, 1f)
}

/**
 * Where the lit/unlit boundary sits across the line, as a fraction of width:
 * the sweep starts 20% left of the line and lands at 100% (spec's -20% → 100%).
 */
internal fun sweepBoundary(fraction: Float): Float = -0.2f + 1.2f * fraction

/**
 * Pop scale of the word being sung: 0.95 at the start, peaking at 1.05 when the
 * syllable is 70% through, settling back to 1.0 when it ends (spec's tokens).
 */
internal fun wordScale(fraction: Float): Float = when {
    fraction <= 0.7f -> 0.95f + (0.10f * fraction / 0.7f)
    else -> 1.05f - (0.05f * (fraction - 0.7f) / 0.3f)
}

/** The spec's active-line easing, `cubic-bezier(.37,0,.63,1)`. */
private val LINE_EASE = CubicBezierEasing(0.37f, 0f, 0.63f, 1f)

/**
 * Group a line's syllables into words: a syllable with [LyricSyllable.isPartOfWord]
 * continues into the next one (Spicy Lyrics' `IsPartOfWord`), so a word ends at the
 * first syllable that does not — the same rule the parser uses to join [LyricLine.text].
 * A dangling final part-word is flushed as its own word.
 */
internal fun groupSyllablesIntoWords(syllables: List<LyricSyllable>): List<List<LyricSyllable>> {
    val words = ArrayList<List<LyricSyllable>>()
    var current = ArrayList<LyricSyllable>()
    for (s in syllables) {
        current.add(s)
        if (!s.isPartOfWord) {
            words.add(current)
            current = ArrayList()
        }
    }
    if (current.isNotEmpty()) words.add(current)
    return words
}

/**
 * The romanized form of [original] to render, or null when there is nothing to show:
 * no data, blank data, or data that says the same thing — the extension's suppression
 * rule ported exactly: case, whitespace and zero-width characters are ignored when
 * comparing, but the returned string keeps its own spelling.
 */
internal fun romanizedLineText(original: String, transliterated: String?): String? {
    val trimmed = transliterated?.trim() ?: return null
    val normalized = normalizeForCompare(trimmed)
    if (normalized.isEmpty()) return null
    if (normalized == normalizeForCompare(original)) return null
    return trimmed
}

/** Case-, whitespace- and zero-width-insensitive form, used only for equivalence. */
private fun normalizeForCompare(s: String): String = buildString {
    for (c in s) {
        when {
            c.isWhitespace() -> Unit
            c == '\u200B' || c == '\u200C' || c == '\u200D' ||
            c == '\u2060' || c == '\uFEFF' -> Unit
            else -> append(c.lowercaseChar())
        }
    }
}

/** One romanized piece of a syllable line: its text and the window it covers. */
internal data class RomanizedPiece(val text: String, val startMs: Long, val endMs: Long)

/**
 * Compose the romanization row of a syllable line from its pieces, ported from the
 * extension's `AppendSyllableRomanization`: a syllable with no romanization falls back
 * to its own text; word breaks follow the *romanization's* flags (a snippet glued while
 * `TransliteratedIsPartOfWord`), and a piece starting a new word gets a leading space.
 * Null-safe empty list when no syllable carries romanization, or when the composed row
 * only repeats the line (the suppression rule).
 */
internal fun syllableRomanizationPieces(syllables: List<LyricSyllable>): List<RomanizedPiece> {
    if (syllables.isEmpty()) return emptyList()
    if (syllables.none { !it.transliterated.isNullOrBlank() }) return emptyList()
    val original = syllables.joinToString("") { it.text }
    val pieces = ArrayList<RomanizedPiece>(syllables.size)
    var gluedToPrevious = false
    for (s in syllables) {
        val raw = s.transliterated ?: s.text
        val text = raw.trim()
        val startsWord = !gluedToPrevious || raw.firstOrNull()?.isWhitespace() == true
        gluedToPrevious = s.transliteratedIsPartOfWord && !raw.lastOrNull().let { it != null && it.isWhitespace() }
        if (text.isEmpty()) continue
        pieces.add(RomanizedPiece(if (pieces.isNotEmpty() && startsWord) " $text" else text, s.startMs, s.endMs))
    }
    if (pieces.isEmpty()) return emptyList()
    if (normalizeForCompare(pieces.joinToString("") { it.text }) == normalizeForCompare(original)) return emptyList()
    return pieces
}

/**
 * A translation row needs both the data and the toggle: blank data never renders,
 * even with the toggle on.
 */
internal fun shouldShowTranslation(translated: String?, enabled: Boolean): Boolean =
    enabled && !translated.isNullOrBlank()

/** Spotify's fade-in after a seek would clip the first syllable; seek that much early. */
private const val SEEK_FADE_COMPENSATION_MS = 300L

/** Silence between lines that reads as an interlude (spec: 4 s). */
private const val INTERLUDE_GAP_MS = 4000L

/**
 * Where a tapped line should seek. The fade compensation only exists for the
 * syllable sweep; line-timed sources (LRCLIB) must seek exactly to the line or
 * the player lands inside the previous one.
 */
internal fun seekTargetFor(lineStartMs: Long, syllableSynced: Boolean): Long =
    if (syllableSynced) (lineStartMs - SEEK_FADE_COMPENSATION_MS).coerceAtLeast(0L) else lineStartMs

/**
 * Show interlude dots between [previous] and [next] only when both carry real
 * timing and the gap is at least [INTERLUDE_GAP_MS] — a line without [LyricLine.endMs]
 * has nothing to measure from.
 */
internal fun interludeDotsBefore(next: LyricLine, previous: LyricLine): Boolean {
    val previousEnd = previous.endMs ?: return false
    return next.timeMs - previousEnd >= INTERLUDE_GAP_MS
}

/**
 * The Lazy item index of [lineIndex], counting the interlude-dot items the lyrics list
 * inserts before gapped lines. Auto-follow needs this because it scrolls by item index
 * while the active line is a line index — without it every gap pushes the view up one row.
 */
internal fun lazyItemIndexForLine(lines: List<LyricLine>, lineIndex: Int): Int {
    if (lines.isEmpty()) return 0
    val target = lineIndex.coerceIn(0, lines.lastIndex)
    if (target == 0) return 0
    var dots = 0
    for (i in 1..target) {
        if (interludeDotsBefore(lines[i], lines[i - 1])) dots++
    }
    return target + dots
}

/** What kind of credit a row carries; drives its size and weight when rendered. */
enum class AttributionRowKind { WRITER, PROVIDER, COMMUNITY }

/** One credits line. [url] is set only for tappable community rows; text is never blank. */
data class AttributionRow(
    val kind: AttributionRowKind,
    val text: String,
    val url: String? = null,
)

/**
 * The credits block in the fixed row order — writers, provider, community — omitting
 * every row with no data (the API forbids empty attribution fields). The provider row
 * is unconditional: the API's attribution terms require it to always show, even when
 * the community rows follow.
 */
internal fun attributionRows(a: LyricsAttribution): List<AttributionRow> = buildList {
    val writers = a.songWriters.filter { it.isNotBlank() }
    if (writers.isNotEmpty()) {
        add(AttributionRow(AttributionRowKind.WRITER, "Written by " + writers.joinToString(", ")))
    }
    if (a.provider.isNotBlank()) {
        add(AttributionRow(AttributionRowKind.PROVIDER, "Provided by " + a.provider))
    }
    a.uploader?.takeIf { it.name.isNotBlank() }?.let {
        add(AttributionRow(AttributionRowKind.COMMUNITY, "Community lyrics · " + it.name, it.url))
    }
    a.maker?.takeIf { it.name.isNotBlank() }?.let {
        add(AttributionRow(AttributionRowKind.COMMUNITY, "Community lyrics · " + it.name, it.url))
    }
}

/** Full-screen lyrics (Spotify's "Lyrics" view). */
@Composable
fun LyricsScreen(
    title: String,
    artist: String,
    album: String,
    accentColor: Color,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val vm: LyricsViewModel = viewModel()
    val state = rememberLyricsState(vm, title, artist)
    val lyrics = (state as? LyricsViewModel.State.Loaded)?.lyrics
    val palette = paletteFor(lyrics, accentColor)
    val bg by animateColorAsState(palette.background, tween(300), label = "lyricsBg")
    val playing = com.music.spotui.di.Graph.currentSongState.playingState.value
    val position = rememberPosition(playing)
    val targetLanguage = getLyricTranslateLang(context).ifBlank { Locale.getDefault().language.ifBlank { "en" } }
    var menu by remember { mutableStateOf(false) }

    Box(Modifier.fillMaxSize()) {
        // Palette colour under the artwork; the art layer renders nothing when the
        // dynamic background is off, so this colour always shows through.
        Box(Modifier.fillMaxSize().background(bg))
        LyricsArtBackground(
            coverUrl = com.music.spotui.di.Graph.currentSongState.coverUri.value,
            blurPx = SpicyLyricsPref.blurPx,
        )
        Column(
            modifier = Modifier
                .fillMaxSize()
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = {})
                .statusBarsPadding()
                .navigationBarsPadding(),
        ) {
            // ── Header: close, title / artist, more ──
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().height(64.dp).padding(horizontal = 4.dp),
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier.size(48.dp).clickable(
                        interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onClose,
                    ),
                ) {
                    Icon(Icons.Default.KeyboardArrowDown, contentDescription = stringResource(R.string.lyrics_fullscreen_close_button_readout_value), tint = palette.highlight, modifier = Modifier.size(32.dp))
                }
                Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.weight(1f)) {
                    Text(title, color = palette.highlight, fontSize = 14.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(artist, color = palette.highlight.copy(alpha = 0.75f), fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Box {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier.size(48.dp).clickable(
                            interactionSource = remember { MutableInteractionSource() }, indication = null,
                        ) { menu = true },
                    ) {
                        Icon(Icons.Default.MoreVert, contentDescription = stringResource(R.string.content_description_context_menu), tint = palette.highlight)
                    }
                    LyricsMenu(
                        expanded = menu,
                        onDismiss = { menu = false },
                        canTranslate = state is LyricsViewModel.State.Loaded,
                        translating = (state as? LyricsViewModel.State.Loaded)?.showTranslation == true,
                        onTranslate = { vm.toggleTranslation(targetLanguage) },
                        onReload = { SongPlayer.currentLyricsTrack()?.let { vm.load(it, force = true) } },
                    )
                }
            }

            when (state) {
                is LyricsViewModel.State.Loading ->
                    Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = palette.highlight)
                    }
                is LyricsViewModel.State.NotFound ->
                    Box(Modifier.weight(1f).fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                        Text(stringResource(R.string.lyrics_fullscreen_no_lyrics_error_version_two), color = palette.highlight, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                    }
                is LyricsViewModel.State.Loaded -> {
                    val l = state.lyrics
                    // Translation is requested by onTranslate; do not upload lyrics on screen entry.
                    val active by remember(l) { derivedStateOf { activeIndexFor(l, position()) } }
                    val listState = rememberLazyListState()
                    BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                        val offsetPx = with(LocalDensity.current) { (maxHeight * 0.28f).roundToPx() }
                        AutoFollow(listState, active, { lazyItemIndexForLine(l.lines, it) }, offsetPx, enabled = l.synced)
                        LazyColumn(
                            state = listState,
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(24.dp, 8.dp, 24.dp, 48.dp),
                            verticalArrangement = Arrangement.spacedBy(14.dp),
                        ) {
                            if (!l.synced) item {
                                Text(
                                    stringResource(R.string.lyrics_fullscreen_unsynced),
                                    color = palette.highlight.copy(alpha = 0.8f),
                                    fontSize = 13.sp,
                                    modifier = Modifier.padding(bottom = 8.dp),
                                )
                            }
                            for ((i, line) in l.lines.withIndex()) {
                                if (i > 0 && interludeDotsBefore(line, l.lines[i - 1])) {
                                    item(key = "dots-$i") {
                                        Text(
                                            "•••",
                                            color = palette.highlight.copy(alpha = 0.4f),
                                            fontSize = 14.sp,
                                            textAlign = TextAlign.Center,
                                            modifier = Modifier.fillMaxWidth(),
                                        )
                                    }
                                }
                                item(key = i) {
                                    LyricLineText(
                                        line = line,
                                        state = lineState(l, i, active),
                                        palette = palette,
                                        fontSize = 24.sp,
                                        position = position,
                                        translation = if (state.showTranslation) state.translations?.getOrNull(i) else null,
                                        onTap = if (l.synced) ({
                                            jumpTo(line.timeMs, l.sync == SyncType.SYLLABLE)
                                        }) else null,
                                    )
                                }
                            }
                            val attribution = l.attribution
                            if (attribution != null) {
                                // The attribution block carries the provider itself; the generic
                                // note would credit the same source twice.
                                item(key = "credits") {
                                    AttributionBlock(attribution, palette, 24.sp, context)
                                }
                            } else {
                                l.provider?.let { p ->
                                    item {
                                        Text(
                                            stringResource(R.string.lyrics_credential_note, p),
                                            color = palette.highlight.copy(alpha = 0.8f),
                                            fontSize = 12.sp,
                                            modifier = Modifier.padding(top = 24.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                    val sameLanguage = state.sourceLanguage?.substringBefore('-')
                        ?.equals(targetLanguage.substringBefore('-'), ignoreCase = true) == true
                    LyricsControls(
                        palette = palette,
                        position = position,
                        showTranslate = state.translationChecked && !sameLanguage,
                        translationActive = state.showTranslation,
                        translating = state.translating && state.translationRequested,
                        onTranslate = { vm.toggleTranslation(targetLanguage) },
                        onShare = { shareLyrics(context, title, artist, l.lines.getOrNull(active)?.text) },
                    )
                }
            }
        }
    }
}

@Composable
private fun LyricsMenu(
    expanded: Boolean,
    onDismiss: () -> Unit,
    canTranslate: Boolean,
    translating: Boolean,
    onTranslate: () -> Unit,
    onReload: () -> Unit,
) {
    val context = LocalContext.current
    var extra by remember { mutableStateOf(isLyricsExtraSources(context)) }
    DropdownMenu(expanded = expanded, onDismissRequest = onDismiss) {
        if (canTranslate) DropdownMenuItem(
            text = { Text(stringResource(if (translating) R.string.lyrics_fullscreen_translate_button_enabled_readout_value else R.string.lyrics_fullscreen_context_menu_main_page_translate_lyrics_action)) },
            onClick = { onDismiss(); onTranslate() },
        )
        DropdownMenuItem(
            text = {
                Column {
                    Text(stringResource(R.string.lyrics_extra_title))
                    Text(stringResource(R.string.lyrics_extra_summary), fontSize = 12.sp, color = Color.Gray)
                }
            },
            trailingIcon = { if (extra) Icon(Icons.Default.Check, contentDescription = null) },
            onClick = {
                extra = !extra
                setLyricsExtraSources(context, extra)
                LyricsApi.extraSources = extra
                onDismiss()
                onReload()
            },
        )
        DropdownMenuItem(text = { Text(stringResource(R.string.lyrics_reload)) }, onClick = { onDismiss(); onReload() })
    }
}

@Composable
private fun LyricsChip(label: String, icon: Int, active: Boolean, loading: Boolean, palette: LyricsPalette, onClick: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(if (active) palette.highlight else Color.Black.copy(alpha = 0.22f))
            .clickable(enabled = !loading, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 7.dp),
    ) {
        if (loading) CircularProgressIndicator(color = palette.highlight, strokeWidth = 2.dp, modifier = Modifier.size(14.dp))
        else Icon(painterResource(icon), contentDescription = null, tint = if (active) palette.background else palette.highlight, modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(6.dp))
        Text(label, color = if (active) palette.background else palette.highlight, fontSize = 13.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun LyricsControls(
    palette: LyricsPalette,
    position: () -> Long,
    showTranslate: Boolean,
    translationActive: Boolean,
    translating: Boolean,
    onTranslate: () -> Unit,
    onShare: () -> Unit,
) {
    val durationMs = SongPlayer.getDuration().coerceAtLeast(0L)
    val playing = com.music.spotui.di.Graph.currentSongState.playingState.value
    Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 8.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(bottom = 10.dp)) {
            LyricsChip(stringResource(R.string.lyrics_fullscreen_chip_label_share), R.drawable.ic_share, false, false, palette, onShare)
            if (showTranslate) LyricsChip(stringResource(R.string.lyrics_fullscreen_chip_label_translate), R.drawable.ic_translate_lyrics, translationActive, translating, palette, onTranslate)
        }
        LyricsSeekBar(
            progress = { if (durationMs > 0) (position().toFloat() / durationMs).coerceIn(0f, 1f) else 0f },
            color = palette.highlight,
            onSeek = { SongPlayer.seekTo((durationMs * it).toLong()) },
        )
        Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
            val pos by remember { derivedStateOf { position() / 1000 } }
            Text(formatLyricsTime(pos * 1000), color = palette.highlight.copy(alpha = 0.75f), fontSize = 12.sp)
            Text(formatLyricsTime(durationMs), color = palette.highlight.copy(alpha = 0.75f), fontSize = 12.sp)
        }
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .align(Alignment.CenterHorizontally)
                .padding(top = 4.dp)
                .size(60.dp)
                .clip(CircleShape)
                .background(palette.highlight)
                .pressable(0.92f) { if (SongPlayer.isPlaying()) SongPlayer.pause() else SongPlayer.play() },
        ) {
            com.music.spotui.ui.components.PlayPauseIcon(
                playing = playing,
                contentDescription = if (playing) stringResource(R.string.content_description_pause_button) else stringResource(R.string.content_description_play_button),
                tint = palette.background,
                modifier = Modifier.size(30.dp),
            )
        }
    }
}

@Composable
private fun LyricsSeekBar(progress: () -> Float, color: Color, onSeek: (Float) -> Unit) {
    var widthPx by remember { mutableStateOf(1f) }
    var dragging by remember { mutableStateOf(false) }
    var dragValue by remember { mutableStateOf(0f) }
    val dragState = rememberDraggableState { delta -> dragValue = (dragValue + delta / widthPx).coerceIn(0f, 1f) }
    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .height(24.dp)
            .onSizeChanged { widthPx = it.width.toFloat().coerceAtLeast(1f) }
            .pointerInput(widthPx) {
                detectTapGestures { onSeek((it.x / widthPx).coerceIn(0f, 1f)) }
            }
            .draggable(
                state = dragState,
                orientation = Orientation.Horizontal,
                onDragStarted = { dragging = true; dragValue = progress() },
                onDragStopped = { dragging = false; onSeek(dragValue) },
            ),
    ) {
        val value = if (dragging) dragValue else progress()
        val h = 3.dp.toPx()
        val y = size.height / 2f
        drawRoundRect(color.copy(alpha = 0.3f), Offset(0f, y - h / 2), Size(size.width, h), CornerRadius(h / 2))
        drawRoundRect(color, Offset(0f, y - h / 2), Size(size.width * value, h), CornerRadius(h / 2))
        drawCircle(color, radius = 6.dp.toPx(), center = Offset(size.width * value, y))
    }
}

private fun formatLyricsTime(timeMs: Long): String {
    val totalSeconds = timeMs.coerceAtLeast(0L) / 1000L
    return "%d:%02d".format(totalSeconds / 60L, totalSeconds % 60L)
}

/** Height of the lines window in the Now Playing card. */
private val CARD_LINES_HEIGHT = 296.dp

/**
 * The lyrics card in the Now Playing scroll. Hidden while loading and when the
 * track has no lyrics, as in the official app.
 */
@Composable
fun InlineLyrics(
    title: String,
    artist: String,
    album: String,
    accentColor: Color,
    onExpand: () -> Unit,
) {
    val context = LocalContext.current
    val vm: LyricsViewModel = viewModel()
    val state = rememberLyricsState(vm, title, artist)
    val s = state as? LyricsViewModel.State.Loaded ?: return
    val l = s.lyrics
    val palette = paletteFor(l, accentColor)
    val position = rememberPosition(com.music.spotui.di.Graph.currentSongState.playingState.value)
    val active by remember(l) { derivedStateOf { activeIndexFor(l, position()) } }
    val listState = rememberLazyListState()
    LaunchedEffect(active, l) {
        if (l.synced && active >= 0) listState.animateScrollToItem((active - 1).coerceAtLeast(0))
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(16.dp, 8.dp, 16.dp, 40.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(palette.background)
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { onExpand() }
            .padding(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Text(
                stringResource(if (l.uncapped) R.string.lyrics_card_title else R.string.lyrics_card_title_preview),
                color = palette.highlight,
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f),
            )
            CardIconButton(palette, stringResource(R.string.lyrics_share), { Icon(painterResource(R.drawable.ic_share), null, tint = palette.highlight, modifier = Modifier.size(16.dp)) }) {
                shareLyrics(context, title, artist, l.lines.getOrNull(active)?.text)
            }
            Spacer(Modifier.width(8.dp))
            CardIconButton(palette, stringResource(R.string.lyrics_fullscreen), { Icon(Icons.Default.OpenInFull, null, tint = palette.highlight, modifier = Modifier.size(16.dp)) }, onExpand)
        }
        Spacer(Modifier.height(12.dp))
        LazyColumn(
            state = listState,
            userScrollEnabled = false,
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.fillMaxWidth().height(CARD_LINES_HEIGHT),
        ) {
            itemsIndexed(l.lines, key = { i, _ -> i }) { i, line ->
                LyricLineText(
                    line = line,
                    state = lineState(l, i, active),
                    palette = palette,
                    fontSize = 22.sp,
                    position = position,
                    translation = null,
                    onTap = null,
                )
            }
        }
        if (!l.uncapped) {
            Spacer(Modifier.height(16.dp))
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(palette.highlight)
                    .clickable { onExpand() }
                    .padding(16.dp, 8.dp),
            ) {
                Text(stringResource(R.string.lyrics_card_show_lyrics_button), color = palette.background, fontSize = 13.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
private fun CardIconButton(palette: LyricsPalette, description: String, icon: @Composable () -> Unit, onClick: () -> Unit) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(32.dp)
            .clip(CircleShape)
            .background(Color.Black.copy(alpha = 0.25f))
            .clickable(onClick = onClick),
    ) { icon() }
}

/**
 * Current synced lyric line displayed right below the artwork on the Now Playing screen,
 * matching the official Spotify player layout, with a fly-out-to-the-top transition.
 */
@Composable
fun ArtworkCurrentLyricLine(
    title: String,
    artist: String,
    onClick: () -> Unit,
    vm: LyricsViewModel = viewModel(),
) {
    if (!com.music.spotui.data.preferences.LyricsUnderCoverPref.on) return
    val state = rememberLyricsState(vm, title, artist)
    val loaded = state as? LyricsViewModel.State.Loaded ?: return
    val l = loaded.lyrics
    if (l.lines.isEmpty()) return
    val position = rememberPosition(running = l.synced)
    val active by remember(l) { derivedStateOf { activeIndexFor(l, position()) } }
    val currentLine = when {
        !l.synced -> l.lines.firstOrNull { it.text.isNotBlank() && it.text != "♪" }
        active >= 0 -> l.lines.getOrNull(active)?.takeIf { it.text.isNotBlank() && it.text != "♪" }
        else -> l.lines.firstOrNull { it.text.isNotBlank() && it.text != "♪" }
    } ?: return

    androidx.compose.animation.AnimatedContent(
        targetState = currentLine.text,
        transitionSpec = {
            androidx.compose.animation.ContentTransform(
                targetContentEnter = androidx.compose.animation.slideInVertically(
                    animationSpec = androidx.compose.animation.core.tween(300),
                    initialOffsetY = { fullHeight -> fullHeight },
                ) + androidx.compose.animation.fadeIn(
                    animationSpec = androidx.compose.animation.core.tween(300),
                ),
                initialContentExit = androidx.compose.animation.slideOutVertically(
                    animationSpec = androidx.compose.animation.core.tween(280),
                    targetOffsetY = { fullHeight -> -fullHeight },
                ) + androidx.compose.animation.fadeOut(
                    animationSpec = androidx.compose.animation.core.tween(220),
                ),
                sizeTransform = androidx.compose.animation.SizeTransform(clip = true),
            )
        },
        label = "lyricUnderCoverFlyUp",
        modifier = Modifier
            .fillMaxWidth()
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick,
            )
            .padding(horizontal = 24.dp, vertical = 6.dp),
    ) { lineText ->
        Text(
            text = lineText,
            color = Color.White,
            fontSize = 16.sp,
            lineHeight = 20.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}
