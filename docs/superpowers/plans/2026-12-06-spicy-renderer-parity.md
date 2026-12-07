# Spicy Renderer Parity (Spring + Bloom) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Make the Spicy Lyrics port render 1-to-1 with the extension: the **Spring** renderer (default) and **Bloom** behind a Renderer setting.

**Architecture:** All visual decisions live in pure Kotlin helpers (`ui/lyrics/`) with JUnit tests; the two composables only assemble them. The renderer is selected per line by data ownership (`isSpicyLine`), so the Spotify/LRCLIB path stays byte-for-byte the same rendering. Spring draws one measured text layout twice (dim + edge-clipped bright); Bloom draws per-grapheme texts only for the active line.

**Tech Stack:** Kotlin 2.4.0, Jetpack Compose (BOM 2026.06.01), JUnit 4, `org.json`. No new dependencies.

**Spec:** `docs/superpowers/specs/2026-12-06-spicy-renderer-parity-design.md` (read it with this plan; the numbers below are copied from it)

## Global Constraints

- No AGPL code copied. The spring integrator math is reimplemented in Kotlin from the MIT `spr` algorithm cited in the spec.
- No new Gradle dependencies, no instrumented test module. All tests are `src/test` JVM JUnit 4.
- **Anti-goal:** plain-source lines (Spotify/LRCLIB/NetEase/Genius, no `syllables`, no `endMs`) must render exactly as today — this includes `InlineLyrics` in `PlayerScreen`.
- Restyle applies only to lines where `isSpicyLine(line)` is true.
- Settings rows use the existing patterns in `SettingsScreen.kt`: `OptionRow`, `SpicyValueRow`/`DevFilterChip`, `Section`.
- Every string goes in `base/app/src/main/res/values/myspoti_strings.xml` with a `spicy_` prefix.
- Gate per task: `cd /home/blitzedzz/spotifusion/base && ./gradlew :app:testDebugUnitTest --tests "<pattern>"` green, then `./gradlew :app:assembleDebug`.
- Commit each task on `feat/spicy-lyrics` (PR p1di/spotifusion#61 is open; commits append to it). Push with `git push https://github.com/Blitzedzz-3/spotifusion.git feat/spicy-lyrics`.
- `git add` only the files that task touched. Never `git add -A`.
- Keep `sweepFraction`, `sweepBoundary`, `wordScale`, `groupSyllablesIntoWords`, `romanizedLineText`, `attributionRows` and their tests intact.
- Zero-width chars must be written as escapes (`'\u200B'`), never as literals.

## Review Focus

Inputs the spec leaves implicit, each pinned to a test in the owning task:

1. A Spicy `Line`-type payload (timing, **no syllables**) mid-song — must sweep proportionally, never index an empty syllable list (Task 6).
2. A line with a real end followed by a 60 s gap — must become **Sung** at the end, so Bloom frees its letters (Task 5, Task 9).
3. Whitespace-only / zero-width-only text — `isRtlText` and grapheme clustering must not loop or crash (Task 4).
4. A duet whose `OppositeAligned` flips mid-song and one with RTL text — inset and edge must mirror, not double-flip (Task 5, Task 6, Task 10).
5. Romanization `UNDER_LINE` on the active line — the romanized row keeps sweeping with the same clock after the renderer swap (Task 8, Task 9).

---

### Task 1: Renderer and duet-padding preferences

**Files:**
- Modify: `base/app/src/main/java/com/music/spotui/data/preferences/SpicyLyricsPref.kt`
- Test: `base/app/src/test/java/com/music/spotui/data/preferences/SpicyPrefParseTest.kt` (create; follows the `SpicyLyricsCacheTest` style — pure helpers only, no `Graph.app`)

**Interfaces:**
- Produces: `SpicyLyricsPref.Renderer { SPRING, BLOOM }`; `SpicyLyricsPref.renderer: Renderer` (default `SPRING`); `SpicyLyricsPref.duetLinePadding: Boolean` (default `duetLinePaddingDefault()`); `setRenderer(c, v)`, `setDuetLinePadding(c, v)`; `internal fun rendererFromStored(raw: String?): Renderer`; `internal fun duetLinePaddingDefault(): Boolean`.

- [ ] **Step 1: Write the failing test**

```kotlin
class SpicyPrefParseTest {
    @Test fun missingRendererFallsBackToSpring() {
        assertEquals(SpicyLyricsPref.Renderer.SPRING, rendererFromStored(null))
        assertEquals(SpicyLyricsPref.Renderer.SPRING, rendererFromStored(""))
        assertEquals(SpicyLyricsPref.Renderer.SPRING, rendererFromStored("garbage"))
    }
    @Test fun storedBloomIsBloom() {
        assertEquals(SpicyLyricsPref.Renderer.BLOOM, rendererFromStored("BLOOM"))
    }
}
```

- [ ] **Step 2: Run it — expect `Unresolved reference: rendererFromStored`**

Run: `./gradlew :app:testDebugUnitTest --tests "com.music.spotui.data.preferences.SpicyPrefParseTest"`

- [ ] **Step 3: Implement in `SpicyLyricsPref.kt`**

- Add `enum class Renderer { SPRING, BLOOM }` inside `SpicyLyricsPref`.
- Add `internal fun rendererFromStored(raw: String?): Renderer = runCatching { Renderer.valueOf(raw ?: "") }.getOrDefault(Renderer.SPRING)` at file level (below the clamps).
- Add `internal fun duetLinePaddingDefault(): Boolean = true` at file level; use it as the stored default.
- Add keys `"renderer"` and `"duet_line_padding"`, state via `mutableStateOf`, and setters mirroring `setTranslation` (persist enum as `v.name`).

- [ ] **Step 4: Run the test** — `SpicyPrefParseTest` (Task 1's two cases plus Task 7's `duetPaddingDefaultsOn`) is green, which proves both the parse fallback and the default.

Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add base/app/src/main/java/com/music/spotui/data/preferences/SpicyLyricsPref.kt base/app/src/test/java/com/music/spotui/data/preferences/SpicyPrefParseTest.kt
git commit -m "feat(lyrics): renderer and duet-padding preferences"
```

---

### Task 2: Style constants

**Files:**
- Create: `base/app/src/main/java/com/music/spotui/ui/lyrics/SpicyStyle.kt`
- Test: `base/app/src/test/java/com/music/spotui/ui/lyrics/SpicyStyleTest.kt`

**Interfaces:**
- Produces: `internal object SpicyStyle` with the members below. Every later task reads only this object for numbers.

```kotlin
internal object SpicyStyle {
    const val LINE_HEIGHT = 1.1818f
    const val LINE_SPACING_CW = 0.01f        // 1cqw of width
    const val FONT_WEIGHT_SYNCED = 700
    const val FONT_WEIGHT_STATIC = 500
    const val ACTIVE_SCALE = 1.05f
    const val ACTIVE_SCALE_MS = 200
    const val SPRING_SUNG_ALPHA = 0.85f
    const val SPRING_UNSUNG_ALPHA = 0.50f
    const val SPRING_FADE_RATIO = 0.20f
    const val BLOOM_SUNG_ALPHA = 1.00f
    const val BLOOM_UNSUNG_ALPHA = 0.30f
    const val BLOOM_FADE_EM = 0.882f
    const val OPACITY_SUNG = 0.497f
    const val OPACITY_UPCOMING = 0.51f
    const val OPACITY_BLOOM_SUNG = 0.35f
    const val OPACITY_BLOOM_UPCOMING = 0.45f
    const val DUET_GAP_CH = 0.32f
    const val DUET_INSET_ON_CW = 0.15f
    const val DUET_INSET_OFF_CW = 0.05f
    const val DOT_SIZE_RATIO = 1.3f
    const val DOT_REST_OPACITY = 0.35f
    const val DOT_REST_SCALE = 0.75f
    const val CREDITS_WEIGHT = 600
    // splines: scale/opacity keyframes at t = 0 / 0.7 / 1 (peak at 0.7)
    const val WORD_SCALE_START = 0.95f
    const val WORD_SCALE_PEAK = 1.04f
    const val LETTER_SCALE_START = 0.95f
    const val LETTER_SCALE_PEAK = 1.07f
    const val SCALE_PEAK_AT = 0.70f
    // spring integrator parameters (spec table)
    const val SCALE_FREQUENCY = 0.88f
    const val SCALE_DAMPING = 0.64f
    const val Y_FREQUENCY = 1.45f
    const val Y_DAMPING_SPRING = 0.40f
    const val Y_DAMPING_BLOOM_LETTER = 0.75f
    const val Y_START_EM = 0.01f
    const val Y_TROUGH_SPRING_EM = -(1f / 60f)
    const val Y_TROUGH_BLOOM_EM = -(1f / 33f)
}
```

- [ ] **Step 1: Write the failing test** — pin the spec's numbers and the ordering invariants:

```kotlin
@Test fun springAlphasDescend() {
    assertTrue(SpicyStyle.SPRING_SUNG_ALPHA > SpicyStyle.SPRING_UNSUNG_ALPHA)
    assertTrue(SpicyStyle.BLOOM_SUNG_ALPHA > SpicyStyle.BLOOM_UNSUNG_ALPHA)
    assertEquals(1.1818f, SpicyStyle.LINE_HEIGHT, 0.0001f)
    assertEquals(0.497f, SpicyStyle.OPACITY_SUNG, 0.0001f)
    assertEquals(0.51f, SpicyStyle.OPACITY_UPCOMING, 0.0001f)
    assertEquals(0.35f, SpicyStyle.OPACITY_BLOOM_SUNG, 0.0001f)
    assertEquals(0.45f, SpicyStyle.OPACITY_BLOOM_UPCOMING, 0.0001f)
    assertEquals(1.05f, SpicyStyle.ACTIVE_SCALE, 0.0001f)
}
@Test fun duetPaddingMakesTheInsetWider() {
    assertTrue(SpicyStyle.DUET_INSET_ON_CW > SpicyStyle.DUET_INSET_OFF_CW)
    assertEquals(0.15f, SpicyStyle.DUET_INSET_ON_CW, 0.0001f)
}
```

- [ ] **Step 2: Run it — expect unresolved `SpicyStyle`**
- [ ] **Step 3: Create `SpicyStyle.kt`** exactly as above.
- [ ] **Step 4: Run it — expect PASS**
- [ ] **Step 5: Commit**

```bash
git add base/app/src/main/java/com/music/spotui/ui/lyrics/SpicyStyle.kt base/app/src/test/java/com/music/spotui/ui/lyrics/SpicyStyleTest.kt
git commit -m "feat(lyrics): Spicy style constants pinned to the extension"
```

---

### Task 3: Spring integrator

**Files:**
- Create: `base/app/src/main/java/com/music/spotui/ui/lyrics/SpicySpring.kt`
- Test: `base/app/src/test/java/com/music/spotui/ui/lyrics/SpicySpringTest.kt`

**Interfaces:**
- Produces: `internal class SpicySpring(start: Float, frequency: Float, damping: Float)`; `fun step(dtSeconds: Float): Float`; `fun setGoal(goal: Float, snap: Boolean = false)`; `fun isSettled(): Boolean`; `val value: Float`.

- [ ] **Step 1: Write the failing test**

```kotlin
@Test fun criticallyDampedSettlesWithoutOvershoot() {
    val s = SpicySpring(0f, SpicyStyle.SCALE_FREQUENCY, 1f)
    s.setGoal(1f)
    var v = 0f
    repeat(200) { v = s.step(1f / 60f) }
    assertEquals(1f, v, 0.001f)
    assertTrue(v <= 1.0001f)              // never passes the goal
    assertTrue(s.isSettled())
}

@Test fun underdampedOvershootsThenSettles() {
    val s = SpicySpring(0f, SpicyStyle.SCALE_FREQUENCY, SpicyStyle.SCALE_DAMPING)
    s.setGoal(1f)
    var peak = 0f
    var v = 0f
    repeat(240) { v = s.step(1f / 60f); if (v > peak) peak = v }
    assertTrue(peak > 1f)                  // real overshoot
    assertEquals(1f, v, 0.001f)
}

@Test fun overdampedNeverPassesGoal() {
    val s = SpicySpring(0f, SpicyStyle.Y_FREQUENCY, 1.5f)
    s.setGoal(1f)
    var v = 0f
    repeat(300) { v = s.step(1f / 60f); assertTrue(v <= 1.0001f) }
}

@Test fun snapJumpsToGoal() {
    val s = SpicySpring(0f, 1f, 1f)
    s.setGoal(0.5f, snap = true)
    assertEquals(0.5f, s.value, 0.0001f)
}

@Test fun zeroAndHugeDtAreFinite() {
    val s = SpicySpring(0f, 1f, 0.64f)
    s.setGoal(1f)
    assertTrue(s.step(0f).isFinite())
    assertTrue(s.step(10f).isFinite())
}
```

- [ ] **Step 2: Run it — expect unresolved `SpicySpring`**
- [ ] **Step 3: Implement the integrator.** Port the MIT `spr` math (three branches, `d == 1`, `d < 1`, `d > 1`) with `f = frequency * 2π`. Use the epsilon guards from the source (`EPS = 1e-5`) for the `sin/cos` short-circuit. `isSettled()` mirrors `CanSleep`: `v² <= 1e-4` and `(p-g)² <= (1/3840)²`. Guard `dt <= 0` by returning the current value unchanged.
- [ ] **Step 4: Run it — expect PASS**
- [ ] **Step 5: Commit**

```bash
git add base/app/src/main/java/com/music/spotui/ui/lyrics/SpicySpring.kt base/app/src/test/java/com/music/spotui/ui/lyrics/SpicySpringTest.kt
git commit -m "feat(lyrics): spring integrator for the renderers"
```

---

### Task 4: RTL detection and grapheme clustering

**Files:**
- Create: `base/app/src/main/java/com/music/spotui/ui/lyrics/SpicyText.kt`
- Test: `base/app/src/test/java/com/music/spotui/ui/lyrics/SpicyTextTest.kt`

**Interfaces:**
- Produces: `internal fun isRtlText(text: String): Boolean`; `internal fun graphemeClusters(text: String): List<String>`.

- [ ] **Step 1: Write the failing test**

```kotlin
@Test fun arabicAndHebrewAreRtl() {
    assertTrue(isRtlText("\u0645\u0631\u062d\u0628\u0627"))   // مرحبا
    assertTrue(isRtlText("\u05e9\u05dc\u05d5\u05dd"))           // שלום
    assertTrue(isRtlText("123 \u0645\u0631\u062d\u0628\u0627"))  // digits are weak, not strong
}
@Test fun latinIsNotRtl() {
    assertFalse(isRtlText("hello world"))
    assertFalse(isRtlText(""))
    assertFalse(isRtlText("   \u200b  "))                     // whitespace + zero-width only
}
@Test fun firstStrongCharacterWins() {
    assertFalse(isRtlText("hello \u0645\u0631\u062d\u0628\u0627"))
    assertTrue(isRtlText("\u0645\u0631\u062d\u0628\u0627 hello"))
}
@Test fun graphemesKeepClustersWhole() {
    assertEquals(listOf("e\u0301"), graphemeClusters("e\u0301"))   // combining accent stays whole
    val zwj = "a\uD83D\uDC68\u200D\uD83D\uDC69\u200D\uD83D\uDC67\u200D\uD83D\uDC66b"
    val clusters = graphemeClusters(zwj)
    assertTrue(clusters.isNotEmpty())
    // Whatever granularity the JDK's BreakIterator picks, clustering must never lose text.
    assertEquals(zwj.length, clusters.joinToString("").length)
    assertEquals(emptyList<String>(), graphemeClusters(""))
}
```

- [ ] **Step 2: Run it — expect unresolved**
- [ ] **Step 3: Implement.**
  - `isRtlText`: iterate code points; skip whitespace, digits, ASCII punctuation and zero-width; return `true` for the first char in an RTL block (Hebrew `0x0590–0x05FF`, Arabic `0x0600–0x06FF` + `0x0750–0x077F` + `0x08A0–0x08FF`, Syriac `0x0700–0x074F`, Thaana `0x0780–0x07BF`, NKo `0x07C0–0x07FF`, presentation forms `0xFB50–0xFDFF` / `0xFE70–0xFEFF`, bidi embeddings/overrides `0x202A–0x202E`, `0x2066–0x2069`); return `false` for the first strong LTR char; `false` if none.
  - `graphemeClusters`: `java.text.BreakIterator.getCharacterInstance()` over `text`, collecting `substring(start, end)`.
- [ ] **Step 4: Run it — expect PASS**
- [ ] **Step 5: Commit**

```bash
git add base/app/src/main/java/com/music/spotui/ui/lyrics/SpicyText.kt base/app/src/test/java/com/music/spotui/ui/lyrics/SpicyTextTest.kt
git commit -m "feat(lyrics): per-line RTL detection and grapheme clustering"
```

---

### Task 5: Line ownership and Active→Sung state

**Files:**
- Create: `base/app/src/main/java/com/music/spotui/ui/lyrics/SpicyLineState.kt`
- Test: `base/app/src/test/java/com/music/spotui/ui/lyrics/SpicyLineStateTest.kt`

**Interfaces:**
- Produces: `internal fun isSpicyLine(line: LyricLine): Boolean`; `internal fun lineEndMs(line: LyricLine): Long?`; `internal enum class RenderState { STATIC, SUNG, ACTIVE, UPCOMING }`; `internal fun renderStateFor(lyrics: Lyrics, index: Int, positionMs: Long): RenderState`; `internal fun duetInsetCw(paddingOn: Boolean): Float`; `internal fun bloomLettersActive(state: RenderState): Boolean`.

- [ ] **Step 1: Write the failing test**

```kotlin
private fun line(start: Long, end: Long? = null, syl: Int = 0) = LyricLine(
    timeMs = start, text = "x", endMs = end,
    syllables = if (syl == 0) null else (0 until syl).map { LyricSyllable("a", start + it * 100L, start + (it + 1) * 100L, false) },
)

@Test fun spicyLineOwnership() {
    assertFalse(isSpicyLine(line(0)))
    assertTrue(isSpicyLine(line(0, end = 1000)))
    assertTrue(isSpicyLine(line(0, syl = 2)))
    assertFalse(isSpicyLine(line(0, end = 0)))
}

@Test fun activeEndsAtRealEnd() {
    val l = Lyrics(listOf(line(1000, end = 2000)), synced = true)
    assertEquals(RenderState.UPCOMING, renderStateFor(l, 0, 999))
    assertEquals(RenderState.ACTIVE, renderStateFor(l, 0, 1000))
    assertEquals(RenderState.ACTIVE, renderStateFor(l, 0, 1999))
    assertEquals(RenderState.SUNG, renderStateFor(l, 0, 2000))
    assertEquals(RenderState.SUNG, renderStateFor(l, 0, 30_000))
}

@Test fun endComesFromLastSyllableWhenEndMsMissing() {
    val l = Lyrics(listOf(line(1000, syl = 3)), synced = true)   // 1000,1100,1200 start
    assertEquals(1300L, lineEndMs(l.lines[0]))                    // last syllable end
    assertEquals(RenderState.SUNG, renderStateFor(l, 0, 1300))
}

@Test fun endlessLineStaysActiveUntilNextStarts() {
    val l = Lyrics(listOf(line(1000), line(5000)), synced = true)
    assertEquals(RenderState.ACTIVE, renderStateFor(l, 0, 4999))
    assertEquals(RenderState.UPCOMING, renderStateFor(l, 0, 5000))
    assertEquals(RenderState.ACTIVE, renderStateFor(l, 1, 5000))
}

@Test fun unsyncedIsStaticAndNoLetters() {
    val l = Lyrics(listOf(line(0), line(1000)), synced = false)
    assertEquals(RenderState.STATIC, renderStateFor(l, 0, 5000))
    assertFalse(bloomLettersActive(RenderState.SUNG))
    assertTrue(bloomLettersActive(RenderState.ACTIVE))
}

@Test fun duetInsetFollowsToggle() {
    assertEquals(0.15f, duetInsetCw(true), 0.0001f)
    assertEquals(0.05f, duetInsetCw(false), 0.0001f)
}
```

- [ ] **Step 2: Run it — expect unresolved**
- [ ] **Step 3: Implement.**
  - `lineEndMs`: `maxOf(line.endMs ?: 0L, line.syllables?.maxOfOrNull { it.endMs } ?: 0L).takeIf { it > line.timeMs }`
  - `renderStateFor`: `if (!lyrics.synced) STATIC`; position `< line.timeMs` → `UPCOMING`; end != null → `if (position >= end) SUNG else ACTIVE`; end == null → `SUNG` only when a **later** line starts (`lines.getOrNull(index + 1)?.timeMs <= position`), else `ACTIVE`. Index out of range → `STATIC`.
  - The rest is one-liners as tested.
- [ ] **Step 4: Run it — expect PASS**
- [ ] **Step 5: Commit**

```bash
git add base/app/src/main/java/com/music/spotui/ui/lyrics/SpicyLineState.kt base/app/src/test/java/com/music/spotui/ui/lyrics/SpicyLineStateTest.kt
git commit -m "feat(lyrics): per-line ownership and Active-to-Sung state"
```

---

### Task 6: Sweep edge math

**Files:**
- Create: `base/app/src/main/java/com/music/spotui/ui/lyrics/SweepEdge.kt`
- Test: `base/app/src/test/java/com/music/spotui/ui/lyrics/SweepEdgeTest.kt`

**Interfaces:**
- Produces: `internal fun edgeFraction(ranges: List<ClosedFloatingPointRange<Float>>, current: Int, fraction: Float, rtl: Boolean): Float`; `internal fun syllableEdgeFraction(line: LyricLine, positionMs: Long): Float` (reading-order fraction `0..1`; a line with no usable end returns `0f`).

- [ ] **Step 1: Write the failing test**

```kotlin
@Test fun lerpsInsideTheCurrentSpan() {
    val r = listOf(0f..0.1f, 0.1f..0.4f, 0.4f..1f)
    assertEquals(0.25f, edgeFraction(r, 1, 0.5f, rtl = false), 0.001f)
}
@Test fun boundsAreClamped() {
    val r = listOf(0f..0.5f, 0.5f..1f)
    assertEquals(0f, edgeFraction(r, -1, 0.5f, rtl = false), 0.001f)
    assertEquals(1f, edgeFraction(r, 5, 0.5f, rtl = false), 0.001f)
    assertEquals(0.5f, edgeFraction(r, 0, 2f, rtl = false), 0.001f)   // fraction clamps to 1
}
@Test fun rtlMirrorsTheEdge() {
    val r = listOf(0f..1f)
    assertEquals(0.25f, edgeFraction(r, 0, 0.25f, rtl = false), 0.001f)
    assertEquals(0.75f, edgeFraction(r, 0, 0.25f, rtl = true), 0.001f)
    assertEquals(1f, edgeFraction(r, -1, 0.5f, rtl = true), 0.001f)   // RTL start = right edge
    assertEquals(1f, edgeFraction(r, 5, 0.5f, rtl = true), 0.001f)    // RTL fully sung = right edge
}
@Test fun emptyRangesAreSafe() {
    assertEquals(0f, edgeFraction(emptyList(), 0, 0.5f, rtl = false), 0.001f)
    assertEquals(1f, edgeFraction(emptyList(), 0, 0.5f, rtl = true), 0.001f)
}
@Test fun lineWithoutSyllablesSweepsProportionally() {
    val l = LyricLine(timeMs = 1000, text = "abc", endMs = 3000)
    assertEquals(0.0f, syllableEdgeFraction(l, 1000), 0.001f)
    assertEquals(0.5f, syllableEdgeFraction(l, 2000), 0.001f)
    assertEquals(1.0f, syllableEdgeFraction(l, 3000), 0.001f)
    assertEquals(0.0f, syllableEdgeFraction(LyricLine(1000, "x"), 5000), 0.001f)   // no usable end
}
@Test fun syllablesUseTheirOwnSpan() {
    val l = LyricLine(
        timeMs = 1000, text = "ab", endMs = 3000,
        syllables = listOf(
            LyricSyllable("a", 1000, 2000, true),
            LyricSyllable("b", 2000, 3000, false),
        ),
    )
    // The edge is the boundary in LINE time: (boundary - lineStart) / (lineEnd - lineStart).
    assertEquals(0.0f, syllableEdgeFraction(l, 1000), 0.001f)     // start of "a"
    assertEquals(0.25f, syllableEdgeFraction(l, 1500), 0.001f)    // halfway through "a"
    assertEquals(0.5f, syllableEdgeFraction(l, 2000), 0.001f)     // "a" fully sung
    assertEquals(1.0f, syllableEdgeFraction(l, 3000), 0.001f)     // "b" fully sung
}
```

- [ ] **Step 2: Run it — expect unresolved**
- [ ] **Step 3: Implement.**
  - `edgeFraction`: empty → `if (rtl) 1f else 0f`. `current < 0` → same. `current >= size` → `if (rtl) 0f else 1f`. Else `val t = fraction.coerceIn(0f, 1f); val x = a + (b - a) * t; if (rtl) 1f - x else x`.
  - `syllableEdgeFraction(line, positionMs)`: `val end = lineEndMs(line) ?: return 0f`. With syllables, take `current = line.syllables.lastOrNull { positionMs >= it.startMs } ?: line.syllables.first()`, span `(start-startLine)/dur .. (end-startLine)/dur`, and `t = sweepFraction(positionMs, start, end)`. Without syllables, span `0..1` and `t = ((position - line.timeMs) to (end - line.timeMs))` clamped to `0..1` (divide by 0 impossible: `lineEndMs` only returns an end strictly after `timeMs`). Then call `edgeFraction(listOf(span), 0, t, rtl = false)`.

- [ ] **Step 4: Run it — expect PASS.**
- [ ] **Step 5: Commit**

```bash
git add base/app/src/main/java/com/music/spotui/ui/lyrics/SweepEdge.kt base/app/src/test/java/com/music/spotui/ui/lyrics/SweepEdgeTest.kt
git commit -m "feat(lyrics): sweep edge math with RTL mirroring"
```

---

### Task 7: Settings rows and strings

**Files:**
- Modify: `base/app/src/main/java/com/music/spotui/ui/screens/SettingsScreen.kt:956-998`
- Modify: `base/app/src/main/res/values/myspoti_strings.xml` (after `spicy_offset`)
- Test: `base/app/src/test/java/com/music/spotui/data/preferences/SpicyPrefParseTest.kt` (extend Task 1's file with the duet default)

**Interfaces:**
- Consumes: `SpicyLyricsPref.Renderer`, `renderer`, `setRenderer`, `duetLinePadding`, `setDuetLinePadding` (Task 1).
- Produces: `@Composable private fun SpicyRendererRow()`; strings `spicy_renderer`, `spicy_renderer_detail`, `spicy_renderer_spring`, `spicy_renderer_bloom`, `spicy_duet_padding`, `spicy_duet_padding_detail`.

- [ ] **Step 1: Write the failing test** — the duet-padding pref defaults on:

```kotlin
@Test fun duetPaddingDefaultsOn() {
    assertEquals(true, duetLinePaddingDefault())
}
```

- [ ] **Step 2: Run it — expect unresolved**
- [ ] **Step 3: Implement.**
  - Strings (copy is the extension's): `spicy_renderer` = "Renderer Visual Style"; `spicy_renderer_detail` = "Visual design of rendered lyrics. \"Spring\" is the default Spicy Lyrics renderer."; `spicy_renderer_spring` = "Spring"; `spicy_renderer_bloom` = "Bloom"; `spicy_duet_padding` = "Duet Line Padding"; `spicy_duet_padding_detail` = "Indent each singer's lines toward their side, so duets read as two columns."
  - `SpicyRendererRow()` mirrors `SpicyRomanizationRow()`, with `DevFilterChip` per `Renderer` value; call it right after `SpicyRomanizationRow()`.
  - Add an `OptionRow` for duet padding right after the renderer row, bound to `duetLinePadding`/`setDuetLinePadding`.
- [ ] **Step 4: Run the task test and build**

Run: `./gradlew :app:testDebugUnitTest --tests "com.music.spotui.data.preferences.SpicyPrefParseTest"` then `./gradlew :app:assembleDebug`
Expected: PASS, `BUILD SUCCESSFUL`.

- [ ] **Step 5: Commit**

```bash
git add base/app/src/main/java/com/music/spotui/ui/screens/SettingsScreen.kt base/app/src/main/res/values/myspoti_strings.xml base/app/src/main/java/com/music/spotui/data/preferences/SpicyLyricsPref.kt base/app/src/test/java/com/music/spotui/data/preferences/SpicyPrefParseTest.kt
git commit -m "feat(lyrics): Renderer and Duet Line Padding settings"
```

---

### Task 8: Spring renderer composable

**Files:**
- Modify: `base/app/src/main/java/com/music/spotui/ui/screens/LyricsScreen.kt` (new `SpringSpicyLine` after `SyllableSweepLine`, and the branch in `LyricLineText` before the `syllables` branch)
- Test: `base/app/src/test/java/com/music/spotui/ui/lyrics/SweepEdgeTest.kt` (extend: the per-line edge used by Spring)

**Interfaces:**
- Consumes: `SpicyStyle`, `edgeFraction`, `syllableEdgeFraction`, `isSpicyLine`, `renderStateFor`, `lineState`.
- Produces: `@Composable private fun SpringSpicyLine(line: LyricLine, state: Int, palette: LyricsPalette, fontSize: TextUnit, position: () -> Long, substitute: Boolean)`.

- [ ] **Step 1: Write the failing test** — Spring must produce the same edge as every other consumer:

```kotlin
@Test fun springEdgeMatchesSyllableClock() {
    val l = LyricLine(
        timeMs = 1000, text = "ab", endMs = 2000,
        syllables = listOf(
            LyricSyllable("a", 1000, 1500, false),
            LyricSyllable("b", 1500, 2000, false),
        ),
    )
    assertEquals(0.0f, syllableEdgeFraction(l, 1000), 0.001f)     // start
    assertEquals(0.25f, syllableEdgeFraction(l, 1250), 0.001f)    // half of "a"
    assertEquals(0.5f, syllableEdgeFraction(l, 1500), 0.001f)     // "a" done
    assertEquals(1.0f, syllableEdgeFraction(l, 2000), 0.001f)     // fully sung
    assertEquals(0.0f, syllableEdgeFraction(LyricLine(1000, "x"), 1000), 0.001f)  // no usable end
}
```

- [ ] **Step 2: Run it — expect FAIL/unresolved until `syllableEdgeFraction` lands (Task 6 should already satisfy it; if so this step is a guard)**
- [ ] **Step 3: Implement `SpringSpicyLine`.**
  - One `Text` for the unsung copy at `palette.text.copy(alpha = SpicyStyle.SPRING_UNSUNG_ALPHA)`.
  - A second `Text` with sung colours and `Modifier.drawWithContent { clipRect(right = size.width * edge) { drawContent() } }` where `edge = syllableEdgeFraction(line, position())`, mirrored for RTL via `isRtlText(line.text)`.
  - Keep the existing line scale animation (`state == 0 → 1.05`, `LINE_EASE`, 200 ms) and the romanization substitution (`substitute` chooses `s.transliterated ?: s.text` per syllable via `buildAnnotatedString`).
  - In `LyricLineText`, before the `state == 0 && syllables != null` branch: `if (isSpicyLine(line) && SpicyLyricsPref.renderer == Renderer.SPRING) SpringSpicyLine(...)` returning from the `when`.
- [ ] **Step 4: Run tests + build.** `./gradlew :app:testDebugUnitTest --tests "com.music.spotui.ui.lyrics.*"` then `:app:assembleDebug`.
- [ ] **Step 5: Commit**

```bash
git add base/app/src/main/java/com/music/spotui/ui/screens/LyricsScreen.kt base/app/src/test/java/com/music/spotui/ui/lyrics/SweepEdgeTest.kt
git commit -m "feat(lyrics): Spring renderer"
```

---

### Task 9: Bloom renderer composable

**Files:**
- Modify: `base/app/src/main/java/com/music/spotui/ui/screens/LyricsScreen.kt` (new `BloomSpicyLine`; branch in `LyricLineText`; delete `SyllableSweepLine` and its call sites)
- Test: `base/app/src/test/java/com/music/spotui/ui/lyrics/SpicyLineStateTest.kt` (extend with the letter-mode decision)

**Interfaces:**
- Consumes: `SpicySpring`, `graphemeClusters`, `isRtlText`, `bloomLettersActive`, `SpicyStyle`, `edgeFraction`.
- Produces: `@Composable private fun BloomSpicyLine(line: LyricLine, state: Int, palette: LyricsPalette, fontSize: TextUnit, position: () -> Long)`; `internal fun bloomLetterScale(fraction: Float): Float`.

- [ ] **Step 1: Write the failing test**

```kotlin
@Test fun bloomLetterScalePeaksAtSeventyPercent() {
    assertEquals(0.95f, bloomLetterScale(0f), 0.001f)
    assertEquals(SpicyStyle.LETTER_SCALE_PEAK, bloomLetterScale(0.7f), 0.001f)
    assertEquals(1f, bloomLetterScale(1f), 0.001f)
    assertEquals(0.95f, bloomLetterScale(-1f), 0.001f)   // clamps
}
```

- [ ] **Step 2: Run it — expect unresolved**
- [ ] **Step 3: Implement.**
  - `bloomLetterScale`: piecewise per `SpicyStyle` (0→0.95 rising to 0.7→1.07, then falling to 1 at 1), clamp input.
  - `BloomSpicyLine`: plain `Text` for `!bloomLettersActive(state)` at `OPACITY_BLOOM_SUNG`/`OPACITY_BLOOM_UPCOMING`. For the active line: `Row` of one `Text` per `graphemeClusters(line.text)`, each with a remembered `SpicySpring` driven by `sweepFraction` of the syllable covering that grapheme's fraction, `graphicsLayer(scale + translateY)` from the spring values, and alpha interpolated across the `0.882 em` band around the edge.
  - Reveal order: if `isRtlText(line.text)` use mirrored `edgeFraction(..., rtl = true)`.
  - Fade-out on leaving Active: `remember` the spring list in the line's composition; when `state` becomes `SUNG` the composable stops subscribing to `position()` (pass `position` only inside `if (bloomLettersActive(state))`), so no frame work remains in a gap.
  - Delete `SyllableSweepLine`; keep `RomanizedSweepRow` working by switching it to `syllableEdgeFraction` — it must keep sweeping (Review Focus #5).
- [ ] **Step 4: Run the full suite + build.** `./gradlew :app:testDebugUnitTest` (expect 0 failures) then `:app:assembleDebug`.
- [ ] **Step 5: Commit**

```bash
git add base/app/src/main/java/com/music/spotui/ui/screens/LyricsScreen.kt base/app/src/test/java/com/music/spotui/ui/lyrics/SpicyLineStateTest.kt
git commit -m "feat(lyrics): Bloom renderer, active-line letters only"
```

---

### Task 10: Shared style corrections on Spicy lines

**Files:**
- Modify: `base/app/src/main/java/com/music/spotui/ui/lyrics/SpicyLineState.kt` (add `anySpicyLine`)
- Modify: `base/app/src/main/java/com/music/spotui/ui/screens/LyricsScreen.kt` (line height, list spacing, duet inset, dots, credits weight)
- Test: `base/app/src/test/java/com/music/spotui/ui/lyrics/SpicyLineStateTest.kt` (duet inset already there; add `anySpicyLine`)

**Interfaces:**
- Consumes: `isSpicyLine`, `duetInsetCw`, `SpicyStyle`.
- Produces: `internal fun anySpicyLine(lyrics: Lyrics): Boolean`.

- [ ] **Step 1: Write the failing test**

```kotlin
@Test fun anySpicyLineDrivesListMetrics() {
    val plain = Lyrics(listOf(LyricLine(0, "a"), LyricLine(1000, "b")), synced = true)
    val spicy = Lyrics(listOf(LyricLine(0, "a"), LyricLine(1000, "b", syllables = listOf(LyricSyllable("b", 1000, 1500, false)))), synced = true)
    assertFalse(anySpicyLine(plain))
    assertTrue(anySpicyLine(spicy))
}
```

- [ ] **Step 2: Run it — expect unresolved**
- [ ] **Step 3: Implement.**
  - `LyricLineText`: for spicy lines use `lineHeight = fs * SpicyStyle.LINE_HEIGHT` and weight `FontWeight(SpicyStyle.FONT_WEIGHT_SYNCED)` (unsynced/Static text keeps 500). Plain lines keep `fs * 1.25f` and today's weight.
  - `LazyColumn` (line 784): when `anySpicyLine(l)` the gap becomes `maxWidth * SpicyStyle.LINE_SPACING_CW` (inside the existing `BoxWithConstraints`); otherwise keep `14.dp`.
  - Duet: replace `.fillMaxWidth(if (duet) 0.95f else 1f)` with `fillMaxWidth()` plus a directional padding of `maxWidth * duetInsetCw(SpicyLyricsPref.duetLinePadding)` on the side the singer does not lean toward (left for a right-aligned duet line).
  - Interlude dots (line 799): size `24.sp * DOT_SIZE_RATIO`, colour alpha `DOT_REST_OPACITY`, and `graphicsLayer` scale `DOT_REST_SCALE`; active dot blooms via `bloomLetterScale`.
  - `AttributionBlock` rows: weight `FontWeight(SpicyStyle.CREDITS_WEIGHT)` and top margin `0.3em` of the credit size; keep one row per person.
- [ ] **Step 4: Run the full suite + build.** Expect 0 failures, `BUILD SUCCESSFUL`.
- [ ] **Step 5: Commit**

```bash
git add base/app/src/main/java/com/music/spotui/ui/lyrics/SpicyLineState.kt base/app/src/main/java/com/music/spotui/ui/screens/LyricsScreen.kt base/app/src/test/java/com/music/spotui/ui/lyrics/SpicyLineStateTest.kt
git commit -m "feat(lyrics): extension line metrics, duet inset, dots and credits"
```

---

### Task 11: Device verification and release build

**Files:** none (verification task)

- [ ] **Step 1: Full suite and release build**

```bash
cd /home/blitzedzz/spotifusion/base
./gradlew :app:testDebugUnitTest
./gradlew :app:assembleRelease
```

Expected: 0 failures; `app-release.apk` produced.

- [ ] **Step 2: Install over the existing release package and launch**

```bash
D=$(timeout 10 adb devices | awk 'NR>1 && $2=="device"{print $1; exit}')
adb -s "$D" install -r app/build/outputs/apk/release/app-release.apk
adb -s "$D" shell am start -n com.spotifusion.app/app.myspoti.MainActivity
adb -s "$D" logcat -d | grep -E "FATAL|Spicy" | tail -5
```

Expected: `Success`, activity resumed, no `FATAL`.

- [ ] **Step 3: Screenshot each acceptance item**

Spring on a word-synced track (mid-word sweep), Renderer set to Bloom (same track), a duet track with Duet Line Padding on **and** off, Romanization UNDER_LINE while a line is active, and one 60 s instrumental gap. Save under `/home/blitzedzz/.local/share/opencode/tmp/spotifusion/ui/` and compare against the extension's own screenshots in `previews/`.

- [ ] **Step 4: Commit any fix the screenshots force, then push**

```bash
git push https://github.com/Blitzedzz-3/spotifusion.git feat/spicy-lyrics
```

Expected: PR p1di/spotifusion#61 gains the renderer commits.
