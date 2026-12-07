# Spicy Lyrics renderer parity ("1 to 1" look)

Status: design — awaiting user approval
Date: 2026-12-06
Related: `2026-12-01-spicy-lyrics-design.md` (the feature this restyles), PR p1di/spotifusion#61

## Intent

The Spicy Lyrics port shipped the *data* (word sync, duets, romanization, background vocals) and left the *look* to the builder. The user wants the result to look 1-to-1 with the extension. Comparing the two renderers the extension offers, the user chose **C: both** — **Spring** as the default (the look most people see), **Bloom** behind a Renderer setting, mirroring the extension's Appearance panel.

Scope is the **lyrics area of the player**: line geometry, sweep, line/word motion, opacity, duet placement, interlude dots, credits. Not the fullscreen chrome, not the extension's WebGL "Kawarp" background, not its settings panel.

## Goals

- Spring and Bloom render the same lyrics data as today, pixel-close to the extension's constants (below).
- A **Renderer** setting chooses between them, exactly like Spicy's Appearance → Renderer.
- The change is additive to the shipped feature: any track that renders correctly today renders at least as correctly.
- No AGPL code copied (extension is AGPL-3.0, repo is GPL-3.0). Constants and behavior are reimplemented from observation of the public stylesheet and animator, cited below.
- No SpicyLyrics webfont: its license is unknown. Use the app's existing bundled fonts.

## Non-goals

- Interactive web/CSS parity in exactly every property (hover states, pointer cursors).
- Popup/PiP, compact mode, Cinema View, "Join split words" experiment, responsive cqw-based type scaling.
- Fullscreen header/footer chrome, queue, Next Up row.
- Music-reactive or WebGL backgrounds.
- Text glow as a default: the current extension build ships `--text-shadow-opacity: 0%`; glow is off.

## Anti-goals (failure even if it "works")

- Any change to the Spotify/LRCLIB/NetEase/Genius path or the fallback chain.
- A Bloom that janks scrolling on the mid-range device; it must degrade to plain text for non-active lines.
- A "1 to 1" that breaks romanization REPLACE/UNDER_LINE, duet alignment, or attribution.
- Baking the extension's webfont into the APK.

## Reference facts (verified 2026-12-06, extension `main`)

From `src/css/Lyrics/Mixed.css`, `src/css/Lyrics/main.css`, `src/utils/Lyrics/Animator/Shared.ts`,
`src/utils/Lyrics/Animator/Lyrics/LyricsAnimator.ts`, `src/components/ReactComponents/SettingsPanel/AppearanceSection.tsx`.

| Property | Spring | Bloom |
|---|---|---|
| Line height | 1.1818 (`--lyrics-line-height`) | same |
| Line spacing | `margin: 1cqw 0` | same |
| Font weight | 700 (all lyric text) | 700 (`500` for Static type) |
| Active line opacity | 1 | 1 |
| Sung line opacity | 0.497 | 0.35 |
| Not-sung (future) opacity | 0.51 | 0.45 |
| Active line scale | 1.05, `cubic-bezier(.37,0,.63,1)` 200 ms, origin left (right for duet) | same |
| Gradient (sweep) alpha: sung → unsung | 0.85 → 0.5, degrees 90 | 1 → 0.3 |
| Sweep travel | gradient position −20% → 100% of line width | fade edge 0.882 em, position −50% → 100% mapped over 1.5× |
| Word/letter scale spline | word 0.95 → 1.04 → 1; letter (JoinSplitWords) 0.95 → 1.175 → 1 | letter 0.95 → 1.07 → 1 (Simple range) |
| Y-offset spline | word 1/100 → −1/60 → 0 (em) | letter 1/100 → −1/33 (Simple range) |
| Glow | off by default (shadow opacity 0%) | off by default |
| Duet | right-aligned, `column-gap: 0.32ch`, inset 5cqw (15cqw with DuetLinePadding) | same |
| Interlude dot | 1.3× line size, opacity 0.35, scale 0.75, radius 50% | same |
| Static type | font-weight 500, no timing | same |

Spring word springs: `ScaleFrequency 0.88, ScaleDamping 0.64`; `YOffsetFrequency 1.45, YOffsetDamping 0.4`.
Bloom letter springs: `ScaleFrequency 0.88 / ScaleDamping 0.64`; `YOffsetFrequency 1.45 / SpringLetterYOffsetDamping 0.75`.
Spring is a critically-damped/underdamped spring integrator (Fraktality `spr`, MIT) — reimplement the math, don't import it.

## Approaches considered

- **A. Spring only.** Cheapest; matches the default look; no setting. Rejected: user explicitly chose the two-renderer parity.
- **B. Bloom only.** Showiest. Rejected: not the default look, expensive on scrolling.
- **C. Both, Spring default, Renderer setting.** Chosen by the user. Costs one more composable path and a setting, but matches the extension's actual option set and gives a safe default (Spring is far cheaper).

## Design

### 1. Renderer preference

`SpicyLyricsPref.renderer: Renderer { SPRING, BLOOM }`, default SPRING, persisted like the existing toggles.
Settings → Spicy Lyrics gains a **Renderer** selector (Spring / Bloom) with a one-line description, placed beside the existing appearance controls. Switching applies immediately, no reload. This mirrors the extension exactly: `$rendererVisualStyle` persists `"spring"` by default and its row is labelled **Renderer Visual Style**.

Also added, because it is a real extension pref that controls duet geometry (verified: `$duetLinePadding = persistAtom<boolean>("duetLinePadding", true)`, labelled **Duet Line Padding**, "Indent each singer's lines toward their side, so duets read as two columns"):

`SpicyLyricsPref.duetLinePadding: Boolean`, default **true**. On → duet lines are inset `15cqw` on the side they lean away from; off → `5cqw`. This is a per-line inset, **not** a paired two-column row: the extension keeps one line per `<div class="line">`, so our `LazyColumn` item structure and `AutoFollow`/`lazyItemIndexForLine` stay exactly as they are.

### 2. Sweep geometry (Spicy lines only)

Both renderers need "where is the sung edge now?", so compute it once from the existing syllable clock:

- **Scope rule.** The new geometry applies **only to lines the port owns** — a line with `syllables`, or a Spicy `Line`-type line with `endMs`. Every other line (Spotify/LRCLIB/NetEase/Genius, plain `data class` lines with no `endMs`) keeps **today's exact rendering**: whole-line timed switch, whole-line opacity, no sweep. This is how the anti-goal (never change the Spotify/LRCLIB path) survives a global restyle: the renderer picks the component by data, not by a global flag, and the card's `InlineLyrics` gets the same treatment as the full player (the extension's Lyrics Card also shows the same lyrics; if it cannot have a sweep, it renders the existing plain path).
- Build the line's `AnnotatedString` with a span per syllable (the parser already gives per-syllable timing; the text is the joined syllables).
- `rememberTextMeasurer` → layout the line once (wrap allowed, duet right-aligned).
- Current edge = `lerp` of the current syllable's glyph range horizontal bounds by `sweepFraction(position, start, end)` — from its first-glyph left edge to its last-glyph right edge, mapped through the line's first/last glyph columns so the gradient is continuous across wrapped lines.
- A Spicy line with timing but no syllables sweeps proportionally across the line's reading order.

This replaces the current per-syllable colour interpolation (an approximation of the CSS gradient) with a real edge, which is what makes Spring and Bloom look like the extension.


### 3. Spring renderer (default)

- One `TextLayoutResult` per line; draw it **twice**: dim pass (unsung alpha) then bright pass clipped to `0 .. edge` (sung alpha), giving the CSS 90° gradient with a short fade band between passes (draw a third narrow-band pass or a shader-free 2-rect blend; the fade band is 20% + `--gradient-offset` 0%).
- No per-word Text composables: wrapping and alignment come from the single layout, which is both faster and keeps text selection/wrapping identical.
- Active line: `graphicsLayer` scale 1.05 with `CubicBezierEasing(0.37, 0, 0.63, 1)` over 200 ms, origin left (duet: right).
- Word spring only where a word boundary is visible: the bright/dim boundary itself carries the motion in Spring; the word pop (0.95→1.04→1, damped spring) applies to the whole active line's current word **only if** we can place it without splitting layout — implement as an optional per-word translate/scale on the active line using the line's word bounds from the syllable offsets.
- Opacities per table; line spacing `max(2sp, 1% of width)`; line height 1.18.
- Interlude dots styled per table.

### 3a. When "Active" ends (shared)

The extension drives line opacity from three states — **NotSung** (0.51 / 0.45), **Active** (1.0), **Sung** (0.497 / 0.35, opacity drops only for *past* lines). Today's `activeIndexFor` leaves the last-started line at "current" opacity through an instrumental.

New, shared rule: **Active ends at the line's real end.** A line is Active while `startMs <= position < endMs` (or the last syllable's end when `endMs` is absent; a Spicy `Line`-type line uses its `endMs`). After that it is *Sung* (past opacity, scale 1) and the line **stops subscribing to the frame clock**, which is what lets Bloom free its letter composables during a 60 s gap. If a line has no usable end at all, it stays Active until a later line starts — the current behaviour — and is marked "endless" so the animator keeps it cheap.

`AutoFollow` and interlude dots keep their existing triggers; only the rendering state changes.


### 4. Bloom renderer

- Letters are separate composables **only on the line being sung**; every other line renders plain text (the extension does the same: `.line:not(.Active,.Sung) .letter { scale: 1 }`).
- Letter row: each glyph (keep clusters by grapheme, not code point) is a `Text` with its own `graphicsLayer` scale/Y from the letter springs; the sung edge drives a narrow fade (≈0.88 em) by interpolating per-letter alpha/scale around the edge.
- Past lines 0.35 opacity, future 0.45, active 1; active line scale 1.05 (same curve as Spring).
- **Direction** is inferred per line from its first strong character: strong RTL characters (Arabic, Hebrew, Syriac, Thaana, N'Ko, presentation forms, plus bidi embeddings/overrides) ⇒ the reveal runs right-to-left and the line is right-anchored; otherwise LTR. We do **not** read `Lyrics.language` from Spotify: the extension decides per DOM node, and the parser has no line-level language, so a per-line predicate is the honest equivalent. The predicate is pure and unit-tested.
- No glow at rest by default (shadow opacity 0%), matching the current build.

### 5. Shared styling corrections

- Line height 1.25 → 1.1818 and line spacing `1cqw` on **Spicy-sourced lines only** (see §2's scope rule); plain-source lines keep today's metrics, so `InlineLyrics`' 296 dp window and the existing screenshot behaviour do not move for LRCLIB/Spotify tracks.
- Weight 700 for synced lyric text in both renderers; **500** for Static-type lines (the extension's `Static` rule), applied only when the source is Spicy Static (which currently falls through anyway, so this is defensive).
- Duet: replace `fillMaxWidth(0.95f)` hack with right alignment + `0.32ch` column gap + inset **15cqw when `duetLinePadding` is on, 5cqw when off** (per §1; mirrors `--DuetLineInset`).
- **Credits keep today's row shape.** The extension's SongInfo ramp is `clamp(0.75rem, 3.3cqw, max(0.35em, 0.9375rem))`, weight 600, `gap 0.3em`, a `0.3em` top margin — we adopt weight 600 and the top margin, and keep one `AttributionRow` per person with its existing `url`. "Inline after the name" is **dropped**: our model has one link per person and the extension's own community block is a column, not a merged row. This keeps `attributionRows`/`AttributionBlock` and their tests intact.
- Keep the dynamic blurred-artwork background as shipped; it is not part of the renderer swap.


### 6. Architecture

- New `SpicyRenderer.kt`: `Renderer` enum, `SpicyStyle` constants object (one place for every number in the tables), spring integrator (pure Kotlin, unit-testable), edge computation helper.
- New `SpringLyricsLine` and `BloomLyricsLine` composables in `LyricsScreen.kt` (or a new `lyrics/` file if it grows), selected by the preference in the existing line composable.
- The existing `SyllableSweepLine` remains for... nothing: both renderers replace it. Remove it and its tests, or keep it as the fallback for lines with only `words` (Spotify karaoke) — decided: keep the `words` path untouched, delete the syllable path after Spring/Bloom cover it.
- Romanization: REPLACE and UNDER_LINE must keep working in both renderers (the romanized row uses the same edge).

### 7. Testing

- **No new dependencies.** Every decision the renderers make is a pure function in `src/test` (JVM/JUnit 4, house style): the spring integrator (settling, overshoot bounds, critically damped case), edge interpolation (first/last syllable, zero-length syllable reads fully lit, wrapped-line columns), letter clustering/graphemes, the per-line RTL predicate, the Active→Sung end rule, and renderer selection. The existing `LyricsSweepTest`, `LyricsRowsTest`, `LyricsCreditsTest` stay pinned and gain cases for the new pure helpers; they are not rewritten to Compose.
- No instrumented UI-test module is added for this: `base/app` has only JUnit4 + `org.json` for unit tests, and the composables themselves are not the source of behaviour — the pure helpers are. Device verification stays manual (screenshot against the extension).
- Manual: same device checklist as PR #61 plus a Spring/Bloom A/B on one word-synced track, and a duet in each renderer with Duet Line Padding on and off.

### 8. Performance

- Spring: two draw passes per line, one layout — no worse than today.
- Bloom: per-letter composables only on the active line, and only while playing; a 60 s instrumental gap must not keep them allocated.
- Respect the existing 30 fps/animator behavior; if a mid-range device drops frames, Bloom non-active lines are already plain text and the active line degrades by reducing the letter set to word-level (documented fallback).

## What's left to the builder

- Exact fade-band implementation (two-rect clip vs three-pass alpha) once `TextLayoutResult` line boxes are involved; the spec allows either.
- Whether the Spring word-pop can be done without splitting the line layout; if not, drop word-pop in Spring and rely on the gradient edge (the extension's own default is mostly the gradient).
- Grapheme clustering for Bloom (emoji, combining marks).
- Bundle size check for any additional font weight already present in `res/font`.
- **How much of Bloom to keep when the device is under load:** the spec requires active-line-only letters; whether to also expose a third renderer ("Simple"/plain) like the extension's Simple Lyrics Mode is left open.

## Decisions taken on the user's behalf (check these while reading)

- **Spring stays the default**, exactly as option C said; Bloom is opt-in via the Renderer setting.
- **Duets stay one line per row.** The extension itself emits one line per div; the inset is per-line. Our `LazyColumn`, `AutoFollow` and `lazyItemIndexForLine` do not change.
- **Restyle is scoped to Spicy-sourced lines.** Plain Spotify/LRCLIB/NetEase/Genius lines keep today's geometry and opacity; `InlineLyrics` follows the same data-driven rule.
- **"Active" ends at the line's end**, not at the next line's start — that is what lets Bloom free its letters during instrumentals without an extra flag.
- **RTL is inferred per line from its first strong character**; we do not trust `Lyrics.language` (Spotify-only, absent on Spicy payloads).
- **Credits keep their one-link-per-person rows**; only the weight (600) and top margin change. No inline uploader/maker merge.
- **No new test dependencies or instrumented UI tests**; behaviour lives in pure JVM helpers.

## Deferred

Join-split words experiment in Spring; hover states; Cinema View scaling; popup/PiP geometry; fullscreen chrome; fonts from `fonts.spikerko.org`; "Fade Away Previous Lines" toggle (past-line opacity already covers it); Simple Lyrics Mode; Pinned Credits / Credits Follow the Last Singer.
