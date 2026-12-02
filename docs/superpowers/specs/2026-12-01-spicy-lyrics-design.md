# Spicy Lyrics integration — design

Date: 2026-12-01
Status: draft, awaiting approval

## Intent

Bring the Spicy Lyrics experience into Spotifusion's Android lyrics view: real word-level
timing, background/duet line handling, romanization, a dynamic blurred background, and the
attribution the Spicy Lyrics API requires — using the official API
(`https://api.spicylyrics.org`) as the lyrics source.

Spotifusion's lyrics today are line-synced text from LRCLIB with a whole-word color swap on
the active line. Spicy Lyrics' value is that timing is per-syllable, so the highlight sweeps
through a line as it is sung instead of snapping, plus the surrounding presentation.

Reimplementing the *behavior* in Kotlin/Compose — rather than porting the extension's
TypeScript — is deliberate: nothing in that repo runs on Android, and reimplementation keeps
Spotifusion's GPL-3.0 licensing untouched (the extension is AGPL-3.0).

## Goals

- Per-syllable highlight driven by the API's real `StartTime`/`EndTime`, including a
  highlight boundary that sits mid-word (`IsPartOfWord`).
- Correct rendering of background-vocal lines and `OppositeAligned` duet lines.
- Optional romanization and translation lines, with the extension's suppression rule.
- Dynamic blurred album-art background behind the lyrics.
- Attribution satisfying the API's binding attribution terms, structured like the extension's.
- Graceful degradation: any API failure (no key, 401, 404, 429, offline, data saver)
  falls back to today's Spotify/LRCLIB behavior with no visible error.

## Non-goals

- No change to LRCLIB or the Spotify color-lyrics path when Spicy Lyrics doesn't answer.
- No new persistence framework (no Room, no DataStore) — the project has neither today.
- No change to `LyricTranslate` — translations come from the API response.
- No baking a key into the APK or the repo.
- No app-template/catalog listing on `developers.spicylyrics.org` (follow-up).
- **The `bloom` renderer skin, the WebGL "Kawarp" dynamic background, music-reactive
  reactivity, letter-level flame/lift effects, pinned credits, load-stats telemetry, and the
  extension's experiment toggles are out of scope.** They are desktop/WebGL/CSS-specific or
  cosmetic depth that doesn't justify the cost on a mobile overlay. See *Deferred* below.

## Anti-goals

- Do not make the lyrics screen depend on the network: existing behavior must survive the
  API being down, keyless, or blocked by data saver.
- Do not fetch the same track twice — the existing in-flight dedupe in `LyricsApi` stays.
- Do not render empty attribution fields (explicitly forbidden by the API docs).
- Do not invent word timings when only a `Line`/`Static` sync exists.

## Constraints

**Spicy Lyrics API**

- `GET /v1/lyrics/{spotifyId|isrc|appleId}` with `Authorization: Bearer <key>`.
- Response `Type` is `Syllable` (word-level), `Line`, or `Static`. `Content[]` holds
  `Lead`/`Background` parts with per-syllable `{Text, StartTime, EndTime, IsPartOfWord,
  TransliteratedText, TransliteratedIsPartOfWord}`, plus `OppositeAligned`, `TranslatedText`,
  `SongWriters`, `UploadAttribution.{Uploader,Maker}` and `source`.
- `GET /v1/tracks/search?title=&artist=&album=&duration=&limit=` (or `q=`); only auto-accept
  results with `tier == "exact"`.
- Errors: `404 lyrics_not_found|track_not_found`, `429 rate_limited` with
  `RateLimit-Limit/Remaining/Reset` + `Retry-After`, key errors (`key_revoked`,
  `origin_not_allowed`, `application_suspended`, …) on `401/403`.
- Rate limits are per-application **and per-viewer IP** for publishable keys, so caching is
  the primary defense.
- Attribution is a binding ToS condition: always show the provider; when
  `source == "spicy_lyrics"` also link uploader and maker; never render empty attribution.
- ToS: do not share a key; each copy of a published app gets its own → user-supplied key.

**Spotifusion (from the code map)**

- Gradle root `base/`; all lyrics code in `:app` under `com.music.spotui`.
- Lyrics UI: `ui/screens/LyricsScreen.kt` — `LyricsScreen` (full-screen), `InlineLyrics`
  (peek card), `ArtworkCurrentLyricLine` (art-adjacent line), opened by local `showLyrics`
  state in `PlayerScreen.kt` L165 (not a nav route). Keep that pattern.
- Lyrics data: `data/api/LyricsApi.kt` — a Kotlin `object`, raw `HttpURLConnection` +
  `org.json`, gated by `DataSaver.check()`, in-memory cache + in-flight dedupe, resolution
  order Spotify color-lyrics → LRCLIB → (opt-in) NetEase/Genius.
- Models: `data/entity/Lyrics.kt` (`Lyrics`, `LyricLine`, `LyricWord`, `LyricsColors`).
- Position: no Flow — a `rememberFrameClock(running, fps = 30)` callback read inside
  `derivedStateOf`; `activeIndexFor()` binary-searches with a +150 ms lead.
- Settings: `SharedPreferences` (`data/preferences/SettingsPref.kt`), Compose-state holder
  `object`s (e.g. `LyricsUnderCoverPref`), rows via `OptionRow`/`Section` in
  `SettingsScreen.kt`. No user-supplied-text precedent — closest is
  `SpotiflacSessionPref` (secrets in SharedPreferences).
- DI: manual singletons (`di/Graph.kt`), no Hilt/Koin.
- No blur primitive anywhere; album art is a Glide URL string; `Palette.kt` has the
  `asBitmap()` recipe, `ShareCard.kt` a downscale-blur trick. Now Playing background is a
  palette gradient.
- Own strings go in `res/values/myspoti_strings.xml`. Unused `settings_lyrics_style_*`
  strings already exist in 20+ locales.

## Approaches considered

**A. Full port, phased (chosen).** New data source + extended models, then a rendering pass
over the existing screens, then the background — all inside the existing `LyricsScreen.kt` /
`LyricsApi.kt` structure rather than a parallel feature area. Trades: largest scope; touches
a well-used screen. Chosen because the picked direction was the full experience and because
the existing structure (ViewModel, cache, position clock, overlay) is already the right
shape — a parallel implementation would duplicate it.

**B. Word-sync upgrade only.** Spicy source + per-syllable fill, keep everything else.
Trades: small and low risk, but loses background/duets/romanization/background image — most
of what was asked for. Rejected.

**C. Visual-only, no API.** Interpolate word timing from line timings. Trades: cheapest, but
invented timings on fast verses look wrong, and attribution/romanization have no data at
all. Rejected.

**Key handling — three ways:**

- *User-supplied key in Settings (chosen).* Compliant with the ToS, no secret in the repo or
  the APK, rotating a key never bricks installed copies. Cost: each user obtains a key.
  Mitigated by a Settings row linking to `developers.spicylyrics.org` and a test action.
- *Baked-in publishable key.* Rejected: sharing one key across copies breaches ToS §3, and
  rotation immediately breaks every installed copy.
- *App template + catalog.* The correct long-term answer for shipped apps (each copy gets its
  own application), but needs dashboard submission, review, and onboarding. Follow-up.

## The design

### 1. Data layer (phase 1)

**New `data/api/SpicyLyricsApi.kt`** — a Kotlin `object` in the house style (raw
`HttpURLConnection`, `org.json`, `DataSaver.check()` before opening a connection, 5 s
timeout, descriptive `User-Agent`):

- `lyrics(track)` → `Synced(syllables|lines)` | `NoSync` | `Unavailable(reason)`, mapping
  404 → `NoSync`, 401/403 → `Unavailable(keyError)` carrying the machine-readable `error`
  code (so Settings can say *key revoked* rather than *error*), 429 → `Unavailable` with the
  `Retry-After` value.
- Key from `SpicyKeyPref`; if empty, short-circuit to `Unavailable(noKey)` with no call.
- `search(track)` only when a Spotify track id isn't available; accept the first result only
  when `tier == "exact"`.

**Resolution chain in `LyricsApi.resolve()`:** Spicy Lyrics first, but only when it returns a
`Syllable` or `Line` sync. `Static`, 404, 429, 401/403, offline, or a missing key all fall
through to the **unchanged** existing chain (Spotify color-lyrics → LRCLIB → extras). A
Spicy-sourced result takes its palette from the existing cover-color path, since the API
returns no colors.

**Rate-limit defense — file cache.** `cacheDir/spicy_lyrics/<trackId>.json` holds the raw
response, plus a negative marker for `NoSync`. TTL ~3 days (the extension's own cache TTL is
3–6 days), misses retried no faster than the existing 120 s in-memory miss retry, negative
markers held longer. One file per track, read on load, cleared with the app cache. This is
what keeps an IP-windowed key alive during a listening session.

**Models — `data/entity/Lyrics.kt` extended, backward-compatible defaults:**

```kotlin
data class LyricSyllable(text, startMs, endMs, isPartOfWord,
                         transliterated: String? = null, transliteratedIsPartOfWord: Boolean = false)

data class LyricLine(timeMs, endMs: Long? = null, text: String,
                     words: List<LyricWord>? = null,            // unchanged, existing renderers
                     syllables: List<LyricSyllable>? = null,    // new, word-level
                     transliterated: String? = null,           // new, romanization
                     translated: String? = null,               // new, from the API
                     background: List<LyricLine> = emptyList(),// new, bg vocals under this line
                     oppositeAligned: Boolean = false)          // new, duet side

data class AttributionLink(name: String, url: String?)
data class LyricsAttribution(provider: String,
                             songWriters: List<String> = emptyList(),
                             uploader: AttributionLink? = null,
                             maker: AttributionLink? = null)
```

`Lyrics` gains `attribution: LyricsAttribution? = null` and `syncType`. Existing fields keep
their meaning, so LRCLIB/Spotify paths are untouched.

**Payload validation is the first task, not an assumption.** The exact grouping of `Content[]`
(part = line, with lead + background lines) is inferred from the documented example. The
first implementation step curls several real tracks — a duet, a track with background
vocals, a non-Latin-script track with romanization, one returning `Line`/`Static`, one with
`SongWriters` — dumps the JSON, and confirms the model. If a real response groups differently,
the model adjusts before any UI work starts.

### 2. Rendering (phase 1b)

All inside `ui/screens/LyricsScreen.kt`, reusing `rememberPosition`, `activeIndexFor`,
`AutoFollow`, `LyricsPalette` and the `showLyrics` overlay.

**Syllable sweep (the core effect).** The extension paints the active line with a
`linear-gradient` clipped to the text, its stop moving −20% → 100% across the current
syllable's duration, plus per-word spring scale/glow. In Compose:

- Build the active line as an `AnnotatedString` where the gradient stop position comes from
  `(p - s.startMs) / (s.endMs - s.startMs)`, clamped, and paint with a
  `Brush.linearGradient` whose stops are shifted per frame — this reproduces
  `background-clip: text` (per-span color lerping is the fallback if the brush proves awkward
  with wrapped text; `TextLayoutResult` gives the line boxes to build the brush across).
- Per-word spring on scale (0.95 → 1.05 at 70% of the syllable → 1.0), spring constants
  freq 0.88 / damp 0.64, applied as a `graphicsLayer` scale on the active word only.
- Glow: a soft `textShadow`-equivalent on the active word only (the extension's
  `0 0 14px rgba(255,255,255,.4)` active token); skip if the platform cost shows up on
  low-end devices.
- Driven by the existing 30 fps frame clock — no new animation machinery. When only `Line`
  timing exists, keep today's whole-line behavior; `Static` keeps the current unsynced
  treatment. Never fabricate word timings.

**Line states** (matched to the extension): not-sung opacity 0.51, sung 0.497, active 1.0;
active line scale 1.05 over 200 ms `cubic-bezier(.37,0,.63,1)`; past/future lines dim rather
than disappear (Spotifusion already does this via `lineState` — tune to these values).

**Background vocals.** Rendered under their lead line at 0.75× size, weight 600, at ~60%/30%
of the lead's gradient alpha — dimmer and smaller, same timing model as lead lines.

**Duet lines.** `oppositeAligned` right-aligns the line with a side inset (extension uses
5cqw → roughly 5% of screen width) instead of a fixed indent.

**Romanization.** Two modes as the extension has them — *under each line* (default) and
*replace the line* — as a secondary row at 0.6× size, 0.65 opacity, that scrolls/scales with
its line. Suppression rule ported exactly: if the romanized text, stripped of spaces,
case and zero-width chars, equals the original, render no row. Per-syllable romanized pieces
share the sweep position of their source syllables.

**Translation.** A separate secondary line (the API's `TranslatedText`), toggleable,
independent of romanization.

**Interlude dots.** Where the data implies a gap (extension: three bullets placed at thirds
of the gap, dim, breathing), render a `•••` row instead of leaving a blank — cheap, and it
carries the feel of the product.

**Seek-on-tap with fade compensation.** Spotifusion already seeks when a synced line is
tapped; adopt the extension's `SEEK_FADE_COMPENSATION_MS = 300` so Spotify's fade-in doesn't
clip the first syllable.

**Attribution block.** Appended under the lyrics, in the extension's fixed row order:
`Written by <songwriters>` → `Provided by <provider label>` → community row (when
`source == spicy_lyrics`: "Community lyrics" plus the uploader and maker, each a tappable
link to their profile URL, opening via the same external-link mechanism the app already
uses). The community row implies refined styling: drop the "Provided by" line when the
community row is present, exactly as the extension does. Omit rows with no data — never an
empty label. Load-stats and pinned-credits rows are out of scope.

**Settings.** A `Spicy Lyrics` section in `SettingsScreen.kt` following the
`PlaybackCachingSection()` pattern, backed by `SpicyKeyPref`/`SpicyLyricsPref` Compose-state
holders per the `LyricsUnderCoverPref` pattern. Tier 1 (ship in this work):

| Row | Type | Default |
|---|---|---|
| API key | masked text field + *Test* action → status line with the API's error code | empty |
| Get an API key | link row → `developers.spicylyrics.org` | — |
| Use word-level timing | toggle | on |
| Romanization | select: Off / Under each line / Replace the line | Under each line |
| Translation | toggle | off |
| Dynamic background | toggle | on |
| Background blur | slider 0–48 px | 24 |
| Lyrics size | slider 60–200% | 100 |
| Playback offset | slider ±5000 ms, step 10 | 0 |

*Deferred (documented, not built):* renderer style Spring/Bloom, join-split-words, duet
padding, credits-follow-last-singer, pinned credits, smooth/early scroll options, frame-rate
cap, background style menu (artist image / cover colors / none), music-reactive background,
per-song offsets.

### 3. Dynamic background (phase 1c)

The extension's `dynamic` style is a WebGL warp of the artwork — not portable. The portable
subset is its `cover` style:

- Load the cover bitmap (Glide `asBitmap()` recipe from `Palette.kt`/`ShareCard.kt`), draw it
  scaled to fill, blurred — `Modifier.blur` on API 31+, falling back to the existing
  downscale-and-stretch trick from `ShareCard.kt` (no `RenderEffect` exists in the codebase).
- Apply the extension's global treatment: `saturate(2.5) brightness(0.65)`, then a vertical
  gradient mask/scrim to black at the bottom so text contrast holds.
- Text stays on `LyricsPalette` colors so the active line reads over the artwork.
- Cross-fade artwork on track change at the 450 ms the palette animation already uses.
- Toggleable; slider controls blur 0–48 px. When off, exactly today's background.

## Phasing

1. **Phase 1 — data.** Payload validation against real responses → `SpicyLyricsApi` → model
   extension → resolution chain → file cache → `SpicyKeyPref` + Settings key rows. Gate: a
   track with a community sync shows real syllable timings in the existing renderer.
2. **Phase 2 — rendering.** Syllable sweep, line states, background/duet lines,
   romanization/translation, interlude dots, seek compensation, attribution block, feature
   toggles. Gate: the spot-check tracks (word-synced, duet, romanized, `Line`-only) render
   correctly and every fallback path still shows today's lyrics.
3. **Phase 3 — background.** Blurred artwork + saturation/scrim + cross-fade, gated by API
   level and the toggle.

## Deferred

Renderer `bloom` skin; WebGL/music-reactive background and its motion speeds; letter-level
flame/lift effects; pinned credits and credits-follow-last-singer; load-stats row; playback
per-song offsets and seek-preview; frame-rate cap UI; background style menu; join-split-words;
the extension's experiments surface. None of these are prerequisites for the experience above.

## What's left to the builder

- Exact Compose styling (sizes, weights, opacity, glow) to match the extension's look —
  the reference constants are in the extension's CSS; tune against a real device.
- Choosing `HttpURLConnection` (house style) vs the already-on-the-classpath-but-unused
  Ktor for the new client. Default: house style, for consistency with `LyricsApi`.
- Whether the gradient-sweep brush or per-span color interpolation is cleaner once
  `TextLayoutResult` line boxes are involved — both are specified above.
- Performance check on low-end devices at the 30 fps cap; drop the active-line glow first.
