# Spicy Lyrics Integration Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Give Spotifusion's lyrics view real word-level timing, background/duet lines, romanization, attribution and a dynamic blurred background, sourced from the Spicy Lyrics API with LRCLIB/Spotify as an unchanged fallback.

**Architecture:** A new `SpicyLyricsApi` object (house `HttpURLConnection` style) is tried first in `LyricsApi.resolve()`; only a real `Syllable`/`Line` sync is accepted, everything else falls through to the existing chain untouched. Responses persist in a file cache (the rate-limit defense). The UI keeps its existing screen/ViewModel/position-clock structure and grows syllable-sweep rendering, line variants, an attribution block and an artwork background.

**Tech Stack:** Kotlin, Jetpack Compose, `HttpURLConnection` + `org.json`, SharedPreferences, JUnit 4 (no new dependencies; Ktor stays unused).

**Spec:** `docs/superpowers/specs/2026-12-01-spicy-lyrics-design.md` — the plan argues from the spec; executors read both.

## Global Constraints

- Gradle root is `base/` (run all commands from `/home/blitzedzz/spotifusion/base`).
- API times are **seconds** (floats); every model field is **ms**: convert with `(seconds * 1000.0).toLong()`.
- The API key is never committed, never baked into the APK, never logged — it lives only in `SpicyLyricsPref` (SharedPreferences) and is read through `SpicyLyricsApi.keyProvider`.
- Attribution is a ToS condition: provider name always rendered; uploader/maker links only when `source == "spicy_lyrics"`; **never render an empty row**.
- No network call when the key is empty or `DataSaver.check()` is active; any Spicy failure → existing resolution chain, unchanged.
- Never fabricate word timings: `Line`/`Static` syncs render exactly as today.
- No Room, no DataStore, no new dependencies. Storage = SharedPreferences + files under `cacheDir`.
- New strings go in `base/app/src/main/res/values/myspoti_strings.xml`. Never edit `spotify_strings.xml`, `tools/spotify_strings.txt`, or other locales' files.
- Unit tests: JUnit 4, run with `./gradlew :app:testDebugUnitTest --tests "<pattern>"`.

## Review Focus

Five failure modes the spec implies that no happy-path test exercises. Each is pinned to the task that owns the code.

1. **User has no key (or a revoked one):** zero network calls, lyrics behave exactly as today. → Task 4 tests `keyProvider = { "" }` returns `NO_KEY` (proving the short-circuit: a real request in a JVM test would surface as `NETWORK`), and `mapHttp(401, key_revoked_body)` returns `KEY_INVALID`.
2. **Rate limited (429):** the app must not hammer; the retry window must be honored. → Task 3 tests `writeFailure(retryAfterSec = 60)` then `read()` inside the window returns a `Miss`, and outside returns `null`.
3. **Empty attribution rows:** provider without community fields must not render empty credits; community links must not appear for non-community sources. → Task 1 tests a non-`spicy_lyrics` source yields `uploader == null && maker == null`, and Task 9 tests `attributionRows()` never emits a row with blank text.
4. **Zero-length syllable** (`endMs <= startMs`, seen in real TTML-derived data): sweep must clamp to fully-lit, never NaN. → Task 7 tests `sweepFraction(p, s, s) == 1f` for several `p`.
5. **Fallback identity:** when Spicy answers `NoSync`/`Unavailable`, the returned lyrics must be the fallback's own object (its provider/colors preserved), and when `Synced` the fallback must not run at all. → Task 5 tests both directions of `selectSpicy`.

---

### Task 1: Models + Spicy payload parser

**Files:**
- Modify: `base/app/src/main/java/com/music/spotui/data/entity/Lyrics.kt`
- Create: `base/app/src/main/java/com/music/spotui/data/api/SpicyLyricsParser.kt`
- Test: `base/app/src/test/java/com/music/spotui/data/api/SpicyLyricsParserTest.kt`
- Test resources (already captured 2026-12-02, real API responses): `base/app/src/test/resources/spicy/` — `rick-astley_rick-astley.json` (source `spicy_lyrics`, 58 lines, 2 with background vocals, `UploadAttribution` present), `theweeknd_blindinglights.json` (source `spicy_lyrics`, 35 lines, 6 with background vocals), `ladygaga-bradleycooper_shallow.json` (source `apple_music`, 34 lines, 18 `OppositeAligned`, no attribution), `yoasobi_idol.json` (source `apple_music`, 87 lines).

**Interfaces:**
- Consumes: nothing (first task).
- Produces: `LyricSyllable(text, startMs, endMs, isPartOfWord, transliterated, transliteratedIsPartOfWord)`; `LyricLine` gains `endMs: Long? = null`, `syllables: List<LyricSyllable>? = null`, `transliterated: String? = null`, `translated: String? = null`, `background: List<LyricLine> = emptyList()`, `oppositeAligned: Boolean = false`; `AttributionLink(name, url)`; `LyricsAttribution(provider, songWriters, uploader, maker)`; `Lyrics` gains `attribution: LyricsAttribution? = null` and `syncType: SyncType? = null` with enum `SyncType { SYLLABLE, LINE, STATIC }` plus derived property `val sync: SyncType` (null → `STATIC` when `!synced`, `SYLLABLE` when any line has syllables, else `LINE`); `SpicyLyricsParser.parse(body: String): Lyrics?`.

**Payload facts verified against the captured files (not assumptions):** parts are lines — `Content[i] = {Type, OppositeAligned, Lead, Background[]}`; `Lead = {StartTime, EndTime, Syllables[]}` with line start on `Lead.StartTime` (first syllable can start later); times are float **seconds**; join rule is *append text, then a space unless `isPartOfWord`* (`true` = syllable continues the word); `UploadAttribution` and `SongWriters` are top-level on `Body`; `Maker` may be empty; no `TransliteratedText` exists in any captured file (romanization tests use a synthetic fixture); top-level keys are `Content, EndTime, SongWriters, StartTime, Type, id, ids, source[, UploadAttribution]`.

- [ ] **Step 1: Write the failing parser tests**

Create `SpicyLyricsParserTest.kt` (package `com.music.spotui.data.api`, JUnit 4, `org.json` available). Load the real fixtures from the classpath (`javaClass.getResourceAsStream("/spicy/rick-astley_rick-astley.json")`), plus two small synthetic JSON strings for the shapes no real capture returned yet (`Type:"Line"` without syllables, `Type:"Static"`, and one line carrying `TransliteratedText`).

Assertions to write:
- `capturedSyllableSyncParsesLineTimingAndWords` (rick-astley `Content[0]`): `sync == SyncType.SYLLABLE`, 58 lines, first line `timeMs == 19573` (`Lead.StartTime` 19.573 → ms), `endMs == 22908`, `text == "We're no strangers to love"` (join rule, trailing space trimmed), `syllables.size == 5`, `syllables[0].startMs == 19573`, `syllables[4].endMs == 22908`.
- `backgroundVocalsAttachToTheirLeadLine` (theweeknd): exactly 6 lines have `background.isNotEmpty()`; the first such line's `background[0].text == "Oh"`, its `syllables.size == 1`, and its `timeMs` equals that line's `Lead.StartTime`.
- `oppositeAlignedDuetLinesAreMarked` (shallow): exactly 18 of 34 lines have `oppositeAligned == true`, the rest false.
- `communitySourceCarriesAttribution`: rick-astley → `attribution.provider == "Spicy Lyrics"`, `songWriters.size == 3`, `uploader.name` non-blank and `uploader.url` starts with `https://`, and `maker == null` (its Maker is absent/blank — blank fields must not become links); theweeknd → same provider, `songWriters.size == 5`, `maker == null`.
- `commercialSourceHasNoCommunityLinks` (shallow): `attribution.provider == "Apple Music"`, `uploader == null && maker == null`, `songWriters.size == 4`.
- `romanizationIsSuppressedWhenIdentical`: synthetic line with `TransliteratedText: "HELLO "` (same text ignoring case/spaces) → `line.transliterated == null`.
- `romanizationIsKeptWhenDifferent`: `TransliteratedText: "ハロー"` → `line.transliterated == "ハロー"`.
- `staticTypeReturnsNull`: synthetic `{"Body":{"Type":"Static","Lines":[…]}}` → `parse` returns `null` (Static falls through to the existing chain per the spec).
- `lineSyncTypeMapsToLineTiming`: synthetic `"Type":"Line"` with `Lead` lacking `Syllables` but carrying `StartTime`/`TransliteratedText` → lines have `timeMs`, `transliterated`, `syllables == null`, and `lyrics.sync == SyncType.LINE`.
- `malformedJsonReturnsNull`: `parse("not json")` → `null`.

- [ ] **Step 2: Run tests to verify they fail**

Run: `./gradlew :app:testDebugUnitTest --tests "com.music.spotui.data.api.SpicyLyricsParserTest"`
Expected: compilation failure — `SpicyLyricsParser` unresolved.

- [ ] **Step 3: Extend `Lyrics.kt` with the model fields**

Add the fields, enum and derived `sync` property exactly as listed in the Interfaces block, all with default values so every existing constructor call (LRCLIB, Spotify, NetEase, Genius) compiles untouched.

- [ ] **Step 4: Implement `SpicyLyricsParser.parse(body: String): Lyrics?`**

`internal object SpicyLyricsParser` in `data/api/`. Read `Body.Type`; return `null` for `Static` or when `Content` is empty/absent. For each `Content` item map `Lead` → `LyricLine` (seconds→ms; join syllables with the `isPartOfWord` rule; `Background[]` items mapped the same way into `background`; `OppositeAligned` → `oppositeAligned`; `TranslatedText` → `translated` only when non-blank). Build `LyricsAttribution` only from present non-blank fields; `source == "spicy_lyrics"` → provider `"Spicy Lyrics"`, otherwise map `apple_music` → `"Apple Music"`, `spotify` → `"Spotify"`, else the raw `source` string.

- [ ] **Step 5: Run tests to verify they pass**

Run: `./gradlew :app:testDebugUnitTest --tests "com.music.spotui.data.api.SpicyLyricsParserTest"`
Expected: PASS (10 tests).

- [ ] **Step 6: Commit**

```bash
git add base/app/src/main/java/com/music/spotui/data/entity/Lyrics.kt \
        base/app/src/main/java/com/music/spotui/data/api/SpicyLyricsParser.kt \
        base/app/src/test/java/com/music/spotui/data/api/SpicyLyricsParserTest.kt \
        base/app/src/test/resources/spicy/
git commit -m "feat(lyrics): Spicy Lyrics payload model and parser (real fixtures)"
```

---

### Task 2: Preferences (key + feature toggles)

**Files:**
- Create: `base/app/src/main/java/com/music/spotui/data/preferences/SpicyLyricsPref.kt`

**Interfaces:**
- Consumes: `SpicyLyricsPref` read by Task 4 (`keyProvider`), Task 6 (settings rows), Tasks 7–10 (feature gates).
- Produces:
  - `object SpicyKeyPref` — `var key: String` (Compose state, default `""`), `fun set(c: Context, value: String)`, `fun clear(c: Context)`. Stored in SharedPreferences file `"spicy_lyrics_prefs"`, key `"api_key"`.
  - `object SpicyLyricsPref` — `enum class Romanization { OFF, UNDER_LINE, REPLACE }`; `var wordTiming: Boolean` (default `true`), `var romanization: Romanization` (default `UNDER_LINE`), `var translation: Boolean` (default `false`), `var dynamicBackground: Boolean` (default `true`), `var blurPx: Int` (default `24`, coerced 0..48), `var lyricsSizePercent: Int` (default `100`, coerced 60..200), `var playbackOffsetMs: Int` (default `0`, coerced −5000..5000); each with a `fun set*(c: Context, value)` writing SharedPreferences alongside its state.

- [ ] **Step 1: Write the failing tests**

Create `base/app/src/test/java/com/music/spotui/data/preferences/SpicyLyricsPrefTest.kt`. These prefs read `Graph.app` at class-init, which a JVM test cannot do — so structure the file so the *coercion logic* is a plain function under test:

```kotlin
@Test fun coercionClampsEveryRange() {
    assertEquals(24, SpicyLyricsPref.clampBlurPx(999))
    assertEquals(0, SpicyLyricsPref.clampBlurPx(-5))
    assertEquals(200, SpicyLyricsPref.clampLyricsSizePercent(400))
    assertEquals(60, SpicyLyricsPref.clampLyricsSizePercent(10))
    assertEquals(5000, SpicyLyricsPref.clampPlaybackOffsetMs(99_999))
    assertEquals(-5000, SpicyLyricsPref.clampPlaybackOffsetMs(-99_999))
}
```

- [ ] **Step 2: Run tests to verify they fail**

Run: `./gradlew :app:testDebugUnitTest --tests "com.music.spotui.data.preferences.SpicyLyricsPrefTest"`
Expected: compilation failure (methods unresolved).

- [ ] **Step 3: Implement `SpicyLyricsPref.kt`**

Follow the `LyricsUnderCoverPref` pattern from `SettingsPref.kt`: `mutableStateOf` initialized from `prefs(com.music.spotui.di.Graph.app)`, private setter, `set*` writes state then SharedPreferences. Add the three `clamp*` internal functions used by the setters. Key handling follows `SpotiflacSessionPref`: a plain string in its own prefs file, never logged.

- [ ] **Step 4: Run tests to verify they pass**

Run: `./gradlew :app:testDebugUnitTest --tests "com.music.spotui.data.preferences.SpicyLyricsPrefTest"`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add base/app/src/main/java/com/music/spotui/data/preferences/SpicyLyricsPref.kt \
        base/app/src/test/java/com/music/spotui/data/preferences/SpicyLyricsPrefTest.kt
git commit -m "feat(lyrics): Spicy Lyrics preferences and API key storage"
```

---

### Task 3: File cache (rate-limit defense)

**Files:**
- Create: `base/app/src/main/java/com/music/spotui/data/cache/SpicyLyricsCache.kt`
- Test: `base/app/src/test/java/com/music/spotui/data/cache/SpicyLyricsCacheTest.kt`

**Interfaces:**
- Consumes: nothing.
- Produces:

```kotlin
internal class SpicyLyricsCache(
    private val dir: File,
    private val now: () -> Long = System::currentTimeMillis,
) {
    sealed interface Entry {
        data class Hit(val raw: String, val atMs: Long) : Entry
        data class Miss(val retryAtMs: Long) : Entry
    }
    fun read(trackKey: String): Entry?          // null = nothing / expired → caller may fetch
    fun writeHit(trackKey: String, raw: String)      // valid TTL_MS
    fun writeNoSync(trackKey: String)                // valid NO_SYNC_TTL_MS
    fun writeFailure(trackKey: String, retryAfterSec: Long?)  // retryAt = now + max(retryAfterSec, MIN_RETRY_SEC)
    companion object { const val TTL_MS = 3L * 24 * 3600_000; const val NO_SYNC_TTL_MS = 24L * 3600_000; const val MIN_RETRY_SEC = 120L }
}
```

File layout: `dir/<sha1(trackKey)>.json` with a one-line envelope `{"at":ms,"retryAt":ms|null,"raw":string|null}` — filename is hashed so track titles never appear as file names.

- [ ] **Step 1: Write the failing tests**

`SpicyLyricsCacheTest.kt` using `org.junit.rules.TemporaryFolder`. Tests:
- `hitIsReturnedWithinTtlAndExpiresAfter`: write, read inside `TTL_MS` → `Hit` with the same `raw`; fake clock advanced past `TTL_MS` → `null`.
- `noSyncMarkerSuppressesRefetchForADay`: `writeNoSync` → read → `Miss`; clock +23h → still `Miss`; clock +25h → `null`.
- `failureHonorsRetryAfter`: `writeFailure(key, retryAfterSec = 60)` → read at +59s → `Miss`, read at +61s → `null`.
- `failureWithoutRetryAfterUsesFloor`: `writeFailure(key, null)` → `Miss` valid for `MIN_RETRY_SEC`.
- `keysAreHashedIntoFilenames`: after `writeHit`, `dir.list()` contains no entry containing the literal track key.
- `differentTracksDoNotCollide`: two keys both `writeHit` with different raws; each `read` returns its own.

- [ ] **Step 2: Run tests to verify they fail**

Run: `./gradlew :app:testDebugUnitTest --tests "com.music.spotui.data.cache.SpicyLyricsCacheTest"`
Expected: compilation failure.

- [ ] **Step 3: Implement `SpicyLyricsCache.kt`**

As in the Interfaces block. Wrap file IO in `runCatching` — a corrupt or unreadable entry reads as `null`, never throws.

- [ ] **Step 4: Run tests to verify they pass**

Run: `./gradlew :app:testDebugUnitTest --tests "com.music.spotui.data.cache.SpicyLyricsCacheTest"`
Expected: PASS (6 tests).

- [ ] **Step 5: Commit**

```bash
git add base/app/src/main/java/com/music/spotui/data/cache/SpicyLyricsCache.kt \
        base/app/src/test/java/com/music/spotui/data/cache/SpicyLyricsCacheTest.kt
git commit -m "feat(lyrics): Spicy Lyrics file cache with TTL and retry windows"
```

---

### Task 4: `SpicyLyricsApi` HTTP client

**Files:**
- Create: `base/app/src/main/java/com/music/spotui/data/api/SpicyLyricsApi.kt`
- Test: `base/app/src/test/java/com/music/spotui/data/api/SpicyLyricsApiTest.kt`

**Interfaces:**
- Consumes: `SpicyLyricsParser.parse` (Task 1), `SpicyKeyPref.key` (Task 2), `SpicyLyricsCache` (Task 3).
- Produces:

```kotlin
object SpicyLyricsApi {
    const val BASE = "https://api.spicylyrics.org"
    enum class Reason { NO_KEY, KEY_INVALID, RATE_LIMITED, BAD_PAYLOAD, NETWORK }
    sealed interface Outcome {
        data class Synced(val lyrics: Lyrics) : Outcome
        data object NoSync : Outcome
        data class Unavailable(val reason: Reason, val retryAfterSec: Long? = null) : Outcome
    }
    @VisibleForTesting var keyProvider: () -> String = { SpicyKeyPref.key }   // settable in tests
    @VisibleForTesting var cacheProvider: () -> SpicyLyricsCache? = { null }  // set in Graph.init
    fun lyricsUrl(spotifyTrackId: String): String
    suspend fun lyrics(track: LyricsApi.Track): Outcome
    suspend fun search(title: String, artist: String, durationSec: Int): String?  // Spotify id, only when tier == "exact"
    fun testKey(key: String): Outcome                       // Settings "Test" action
    internal fun mapHttp(code: Int, body: String?, retryAfterSec: Long?): Outcome  // tested
    internal fun exactSpotifyId(searchBody: String): String?  // tested
}
```

- [ ] **Step 1: Write the failing tests**

`SpicyLyricsApiTest.kt` (no network in any test — a real request in a JVM test surfaces as `NETWORK`, which is what makes the short-circuit assertions meaningful):
- `emptyKeyShortCircuitsWithoutNetwork`: `keyProvider = { "" }` → `lyrics(track)` is `Unavailable(NO_KEY)`.
- `http401RevokedKeyMapsToKeyInvalid`: `mapHttp(401, """{"Body":{"error":"key_revoked","message":"…"}}""", null)` → `Unavailable(KEY_INVALID)`.
- `http403OriginNotAllowedMapsToKeyInvalid`: same with `origin_not_allowed` → `KEY_INVALID`.
- `http404MapsToNoSync`: `mapHttp(404, """{"Body":{"error":"lyrics_not_found"}}""", null)` → `NoSync`.
- `http429CarriesRetryAfter`: `mapHttp(429, `body`, "60")` → `Unavailable(RATE_LIMITED, 60)`.
- `http5xxMapsToNetwork`: `mapHttp(503, null, null)` → `Unavailable(NETWORK)`.
- `urlCarriesTheSpotifyId`: `lyricsUrl("1QV6tiMFM6fSOKOGLMHYYg") == "$BASE/v1/lyrics/1QV6tiMFM6fSOKOGLMHYYg"`.
- `searchTakesOnlyAnExactTier`: `exactSpotifyId(searchBody)` returns the first result's `id` when its `tier == "exact"`, and `null` when the best tier is `"version"` (a different cut of the song has different timings — the spec's rule).

- [ ] **Step 2: Run tests to verify they fail**

Run: `./gradlew :app:testDebugUnitTest --tests "com.music.spotui.data.api.SpicyLyricsApiTest"`
Expected: compilation failure.

- [ ] **Step 3: Implement `SpicyLyricsApi.kt`**

House style: `HttpURLConnection`, `DataSaver.check()` before opening, 5 s timeout, `Authorization: Bearer <keyProvider()>`, `User-Agent = "Myspoti (https://github.com/)"`. `lyrics()`: key empty → `NO_KEY` with no connection; cache `read()` hit → parse the raw and return `Synced`/`NoSync`; miss → request, then `writeHit`/`writeNoSync`/`writeFailure` per outcome. Parser returning `null` from a 200 body → `NoSync`. A track without a 22-char Spotify id (blank `trackId`) → `NoSync` without a request. `search()` calls `GET /v1/tracks/search?title=…&artist=…&duration=…` and returns `exactSpotifyId(body)` — the first result's id, only when its `tier` is `"exact"`, otherwise `null`; it is called only from `lyrics()` when `track.trackId` is blank.

- [ ] **Step 4: Run tests to verify they pass**

Run: `./gradlew :app:testDebugUnitTest --tests "com.music.spotui.data.api.SpicyLyricsApiTest"`
Expected: PASS (8 tests).

- [ ] **Step 5: Commit**

```bash
git add base/app/src/main/java/com/music/spotui/data/api/SpicyLyricsApi.kt \
        base/app/src/test/java/com/music/spotui/data/api/SpicyLyricsApiTest.kt
git commit -m "feat(lyrics): Spicy Lyrics API client with error mapping"
```

---

### Task 5: Resolution-chain integration

**Files:**
- Modify: `base/app/src/main/java/com/music/spotui/data/api/LyricsApi.kt` (doc comment L17–29, `resolve()` L93–115)
- Modify: `base/app/src/main/java/com/music/spotui/di/Graph.kt` (`init` — wire `SpicyLyricsApi.cacheProvider` to `SpicyLyricsCache(File(app.cacheDir, "spicy_lyrics"))`)
- Test: `base/app/src/test/java/com/music/spotui/data/api/SpicyLyricsChainTest.kt`

**Interfaces:**
- Consumes: `SpicyLyricsApi.lyrics/Outcome` (Task 4), `SpicyLyricsPref.wordTiming` (Task 2).
- Produces: `internal fun selectSpicy(outcome: SpicyLyricsApi.Outcome, fallback: () -> Lyrics?): Lyrics?` in `LyricsApi.kt`; `SpicyLyricsApi.cacheProvider` assigned in `Graph.init`.

- [ ] **Step 1: Write the failing tests**

`SpicyLyricsChainTest.kt`:
- `syncedOutcomeWinsAndFallbackNeverRuns`: `selectSpicy(Synced(lyrics)) { fail("fallback must not run") }` returns that exact `lyrics`.
- `noSyncReturnsTheFallbackObjectItself`: fallback returns `Lyrics(..., provider = "LRCLIB", colors = …)`; `selectSpicy(NoSync) { that }` returns the same instance (provider/colors preserved).
- `unavailableFallsBackToo`: `selectSpicy(Unavailable(RATE_LIMITED, 60)) { that }` returns the same instance.
- `staticParserOutputIsAlreadyNosync`: (covered by Task 1's `staticTypeReturnsNull` — here just assert `selectSpicy(NoSync)` path is the one Static takes, i.e. no third branch exists).

- [ ] **Step 2: Run tests to verify they fail**

Run: `./gradlew :app:testDebugUnitTest --tests "com.music.spotui.data.api.SpicyLyricsChainTest"`
Expected: compilation failure (`selectSpicy` unresolved).

- [ ] **Step 3: Implement the chain**

In `LyricsApi.kt`: add `internal fun selectSpicy(...)` as above. In `resolve()`, wrap the existing body:

```kotlin
private suspend fun resolve(track: Track): Lyrics? {
    val spicy = if (SpicyLyricsPref.wordTiming) SpicyLyricsApi.lyrics(track) else null
    val result = selectSpicy(spicy ?: SpicyLyricsApi.Outcome.NoSync) { existingResolve(track) }
    …
}
```

Rename the current `resolve` body to `existingResolve` verbatim — no other change to it. Update the file's resolution-order doc comment (add Spicy Lyrics as step 1). In `Graph.init`, assign `SpicyLyricsApi.cacheProvider = { SpicyLyricsCache(File(app.cacheDir, "spicy_lyrics")) }`.

- [ ] **Step 4: Run tests to verify they pass, then the whole existing suite**

Run: `./gradlew :app:testDebugUnitTest`
Expected: PASS — all pre-existing `LyricsApiAuditTest` tests still green (fallback untouched).

- [ ] **Step 5: Commit**

```bash
git add base/app/src/main/java/com/music/spotui/data/api/LyricsApi.kt \
        base/app/src/main/java/com/music/spotui/di/Graph.kt \
        base/app/src/test/java/com/music/spotui/data/api/SpicyLyricsChainTest.kt
git commit -m "feat(lyrics): try Spicy Lyrics first, fall back to the existing chain"
```

---

### Task 6: Settings section

**Files:**
- Modify: `base/app/src/main/java/com/music/spotui/ui/screens/SettingsScreen.kt` (add `SpicyLyricsSection()`, call it after the existing lyrics rows ~L139–144)
- Modify: `base/app/src/main/res/values/myspoti_strings.xml`

**Interfaces:**
- Consumes: `SpicyKeyPref` / `SpicyLyricsPref` (Task 2), `SpicyLyricsApi.testKey` (Task 4).
- Produces: the settings rows the spec's table lists (API key + Test, Get-a-key link, word timing, romanization 3-way, translation, dynamic background, blur slider, lyrics size, playback offset).

- [ ] **Step 1: Add the strings**

Add to `myspoti_strings.xml`: `spicy_lyrics_title` ("Spicy Lyrics"), `spicy_key_label` ("API key"), `spicy_key_detail` ("Stored on this device only. Get one at developers.spicylyrics.org"), `spicy_key_test` ("Test"), `spicy_key_ok` ("Key works"), `spicy_word_timing` ("Word-level timing"), `spicy_romanization` ("Romanization"), `spicy_translation` ("Translation"), `spicy_background` ("Dynamic background"), `spicy_background_blur` ("Background blur"), `spicy_lyrics_size` ("Lyrics size"), `spicy_offset` ("Playback offset"), plus status strings for `KEY_INVALID` / `RATE_LIMITED` / `NETWORK`.

- [ ] **Step 2: Implement `SpicyLyricsSection()`**

Follow the `PlaybackCachingSection()` pattern (L440–455): `Section(R.string.spicy_lyrics_title)` … `Divider()`. Key row: a `BasicTextField` with `VisualTransformation` masking the value, a *Test* text-button that launches `SpicyLyricsApi.testKey(value)` in `rememberCoroutineScope()` and shows the resulting status string, and a *Get a key* row with `Intent(ACTION_VIEW, Uri.parse("https://developers.spicylyrics.org"))`. Toggle rows use `OptionRow`. Blur/size/offset use the chip-row pattern from `PreloadDepthRow` (L457–490) with the values from `SpicyLyricsPref`. Romanization is a 3-chip row (Off / Under line / Replace line).

- [ ] **Step 3: Verify it builds**

Run: `./gradlew :app:assembleDebug`
Expected: BUILD SUCCESSFUL. Manually confirm in Settings that changing a row persists across a screen re-entry (state comes from the pref object).

- [ ] **Step 4: Commit**

```bash
git add base/app/src/main/java/com/music/spotui/ui/screens/SettingsScreen.kt \
        base/app/src/main/res/values/myspoti_strings.xml
git commit -m "feat(lyrics): Spicy Lyrics settings section"
```

---

### Task 7: Syllable sweep rendering

**Files:**
- Modify: `base/app/src/main/java/com/music/spotui/ui/screens/LyricsScreen.kt` (`LyricLineText` L193–256, `lineState` L258–263)
- Test: `base/app/src/test/java/com/music/spotui/ui/screens/LyricsSweepTest.kt`

**Interfaces:**
- Consumes: `LyricLine.syllables` (Task 1), `SpicyLyricsPref.lyricsSizePercent` (Task 2), existing `rememberPosition` / `activeIndexFor`.
- Produces:

```kotlin
internal fun sweepFraction(positionMs: Long, startMs: Long, endMs: Long): Float  // 0..1f, guards end<=start → 1f
internal fun sweepBoundary(fraction: Float): Float                                // -0.2f + 1.2f * fraction (the -20%→100% sweep)
internal fun wordScale(fraction: Float): Float                                    // 0.95 → 1.05 at 0.7 → 1.0
```

- [ ] **Step 1: Write the failing tests**

`LyricsSweepTest.kt`:
- `fractionClampsToBounds`: `sweepFraction(0, 1000, 2000) == 0f`, `sweepFraction(1500, 1000, 2000) == 0.5f`, `sweepFraction(9999, 1000, 2000) == 1f`, `sweepFraction(-500, 1000, 2000) == 0f`.
- `zeroLengthSyllableIsFullyLitNotNaN`: `sweepFraction(1500, 1000, 1000) == 1f` (Review Focus #4), `sweepFraction(1000, 1000, 999) == 1f`.
- `boundarySpansMinusTwentyToHundred`: `sweepBoundary(0f) == -0.2f`, `sweepBoundary(1f) == 1f`, `sweepBoundary(0.5f)` within 0.001 of `0.4f`.
- `wordScaleHitsPeakAtSeventyPercent`: `wordScale(0f) == 0.95f`, `wordScale(0.7f) == 1.05f`, `wordScale(1f) == 1.0f`, monotonic on both sides.

- [ ] **Step 2: Run tests to verify they fail**

Run: `./gradlew :app:testDebugUnitTest --tests "com.music.spotui.ui.screens.LyricsSweepTest"`
Expected: compilation failure.

- [ ] **Step 3: Implement the three functions and the render path**

Add the pure functions to `LyricsScreen.kt`. In `LyricLineText`, when `state == 0 && line.syllables != null`, build the line from syllables: syllables whose `endMs <= p` render `palette.highlight`; the current syllable renders a color interpolated `lerp(palette.text, palette.highlight, sweepFraction(...))` (the spec allows either this span-lerp or a gradient brush — pick whichever is cleaner against `TextLayoutResult` line boxes, keeping `sweepFraction` as the tested core); future syllables render `palette.text`. Apply `graphicsLayer { scaleX = scaleY = wordScale(f) }` to the current word only, and set `fontSize = fontSize * (SpicyLyricsPref.lyricsSizePercent / 100f)`. Line-state opacities: upcoming `0.51f`, sung `0.497f`, active `1.0f`, applied as color alpha; active line scale `1.05f` animated over `tween(200, EaseInOut)` (`cubic-bezier(.37,0,.63,1)`).

- [ ] **Step 4: Run tests to verify they pass**

Run: `./gradlew :app:testDebugUnitTest --tests "com.music.spotui.ui.screens.LyricsSweepTest"`
Expected: PASS (4 tests). Then `./gradlew :app:assembleDebug` → BUILD SUCCESSFUL.

- [ ] **Step 5: Commit**

```bash
git add base/app/src/main/java/com/music/spotui/ui/screens/LyricsScreen.kt \
        base/app/src/test/java/com/music/spotui/ui/screens/LyricsSweepTest.kt
git commit -m "feat(lyrics): syllable sweep highlight on word-synced lines"
```

---

### Task 8: Line variants — background vocals, duets, romanization, translation

**Files:**
- Modify: `base/app/src/main/java/com/music/spotui/ui/screens/LyricsScreen.kt` (`LyricLineText`, the `LazyColumn` items in `LyricsScreen` L266–398)
- Test: `base/app/src/test/java/com/music/spotui/ui/screens/LyricsRowsTest.kt`

**Interfaces:**
- Consumes: `LyricLine.background/oppositeAligned/transliterated/translated` (Task 1), `SpicyLyricsPref.romanization/translation` (Task 2).
- Produces:

```kotlin
internal fun romanizedLineText(original: String, transliterated: String?): String?  // null when suppressed
internal fun shouldShowTranslation(translated: String?, enabled: Boolean): Boolean
```

- [ ] **Step 1: Write the failing tests**

`LyricsRowsTest.kt`:
- `romanizationSuppressedWhenEquivalent`: `romanizedLineText("Hello World", "hello world  ") == null` (case- and space-insensitive, zero-width chars stripped).
- `romanizationKeptWhenDifferent`: `romanizedLineText("Hello", "ハロー") == "ハロー"`.
- `emptyAndNullNeverRender`: `romanizedLineText("Hello", null) == null`, `romanizedLineText("Hello", "  ") == null`.
- `translationNeedsBothDataAndToggle`: `shouldShowTranslation("Bonjour", true)`, `!shouldShowTranslation("Bonjour", false)`, `!shouldShowTranslation(null, true)`, `!shouldShowTranslation(" ", true)`.

- [ ] **Step 2: Run tests to verify they fail**

Run: `./gradlew :app:testDebugUnitTest --tests "com.music.spotui.ui.screens.LyricsRowsTest"`
Expected: compilation failure.

- [ ] **Step 3: Implement the rows**

In `LyricLineText`: after the lead `Text`, render each `line.background` line as a `Text` at `fontSize * 0.75f`, `FontWeight.W600`, alpha `0.6f` of the lead's color. `oppositeAligned` → `Modifier.fillMaxWidth()` with `horizontalAlignment = Alignment.End` and a side inset of `5%` of the row width (`BoxWithConstraints` or `Modifier.padding(start = 5.percent)` via `fillMaxWidth` + `Arrangement.End`). Romanization row when `romanizedLineText(...) != null`, at `fontSize * 0.6f`, alpha `0.65f`; mode `REPLACE` substitutes the lead text instead (falling back to the original when suppressed), `UNDER_LINE` appends the row, `OFF` renders nothing. Translation row behind `shouldShowTranslation`.

- [ ] **Step 4: Run tests to verify they pass**

Run: `./gradlew :app:testDebugUnitTest --tests "com.music.spotui.ui.screens.LyricsRowsTest"`
Expected: PASS (6 tests). Then `./gradlew :app:assembleDebug` → BUILD SUCCESSFUL.

- [ ] **Step 5: Commit**

```bash
git add base/app/src/main/java/com/music/spotui/ui/screens/LyricsScreen.kt \
        base/app/src/test/java/com/music/spotui/ui/screens/LyricsRowsTest.kt
git commit -m "feat(lyrics): background vocals, duet alignment, romanization and translation rows"
```

---

### Task 9: Interlude dots, seek compensation, attribution block

**Files:**
- Modify: `base/app/src/main/java/com/music/spotui/ui/screens/LyricsScreen.kt` (`jumpTo` L144–148, list items in `LyricsScreen`, `InlineLyrics`)
- Test: `base/app/src/test/java/com/music/spotui/ui/screens/LyricsCreditsTest.kt`

**Interfaces:**
- Consumes: `Lyrics.attribution`, `LyricsAttribution` (Task 1).
- Produces:

```kotlin
internal fun seekTargetFor(lineStartMs: Long, syllableSynced: Boolean): Long   // -300ms, floor 0, only when syllableSynced
internal fun interludeDotsBefore(next: LyricLine, previous: LyricLine): Boolean // gap >= 4000ms and both synced
internal fun attributionRows(a: LyricsAttribution): List<AttributionRow>        // data class AttributionRow(kind, text, url?)
```

- [ ] **Step 1: Write the failing tests**

`LyricsCreditsTest.kt`:
- `seekCompensationOnlyForSyllableSynced`: `seekTargetFor(7400, true) == 7100`, `seekTargetFor(200, true) == 0`, `seekTargetFor(7400, false) == 7400` (LRCLIB lines must not seek into the previous line).
- `dotsAppearOnlyAcrossRealGaps`: `interludeDotsBefore(next(timeMs=20000), previous(endMs=15000))` true; gap of 3999 ms false; unsynced line false.
- `rowOrderIsWritersProviderCommunity`: `attributionRows` returns `Written by` first, then `Provided by`, then community rows.
- `noEmptyRows`: attribution with only a provider → exactly one row, `text` non-blank; attribution with provider + uploader but no maker → community rows contain the uploader only (Review Focus #3).
- `nonCommunityAttributionHasNoCommunityRows`: provider-only attribution from `apple_music` → no `url`-bearing rows.

- [ ] **Step 2: Run tests to verify they fail**

Run: `./gradlew :app:testDebugUnitTest --tests "com.music.spotui.ui.screens.LyricsCreditsTest"`
Expected: compilation failure.

- [ ] **Step 3: Implement**

`jumpTo` calls `seekTargetFor`. In the `LazyColumn`, insert a `Text("•••")` item (dim, centered) between consecutive lines when `interludeDotsBefore` is true. Append the credits block as the last item when `lyrics.attribution != null`, rendering `attributionRows` — each row a `Text`, url-bearing rows `Modifier.clickable { Intent(ACTION_VIEW, Uri.parse(url)) }`, following the spec's sizes (writers `1.0×` weight 600 alpha 0.6, provider `0.85×` alpha 0.5, community `0.9×` weight 600).

- [ ] **Step 4: Run tests to verify they pass**

Run: `./gradlew :app:testDebugUnitTest --tests "com.music.spotui.ui.screens.LyricsCreditsTest"`
Expected: PASS (5 tests). Then `./gradlew :app:assembleDebug` → BUILD SUCCESSFUL.

- [ ] **Step 5: Commit**

```bash
git add base/app/src/main/java/com/music/spotui/ui/screens/LyricsScreen.kt \
        base/app/src/test/java/com/music/spotui/ui/screens/LyricsCreditsTest.kt
git commit -m "feat(lyrics): interlude dots, seek fade compensation, attribution block"
```

---

### Task 10: Dynamic blurred background

**Files:**
- Create: `base/app/src/main/java/com/music/spotui/ui/components/LyricsArtBackground.kt`
- Modify: `base/app/src/main/java/com/music/spotui/ui/screens/LyricsScreen.kt` (wrap the screen body)
- Test: `base/app/src/test/java/com/music/spotui/ui/components/LyricsArtBackgroundTest.kt`

**Interfaces:**
- Consumes: cover URL already passed into `LyricsScreen` (via `SongPlayer.currentSongState.coverUri` / `PlayerScreen`), `SpicyLyricsPref.dynamicBackground/blurPx` (Task 2).
- Produces:

```kotlin
@Composable fun LyricsArtBackground(coverUrl: String, blurPx: Int, modifier: Modifier = Modifier)
internal fun scrimStops(): FloatArray   // [0f, 0.2f, 1f] — top transparent → black by 100%
internal fun colorMatrixValues(saturation: Float = 2.5f, brightness: Float = 0.65f): FloatArray  // 20-value matrix
```

- [ ] **Step 1: Write the failing tests**

`LyricsArtBackgroundTest.kt`:
- `colorMatrixMatchesTheSpecTreatment`: `colorMatrixValues()` has length 20, first four diagonal scale elements sum-check saturation 2.5 (the S coefficient row), and brightness row scaled by 0.65.
- `scrimKeepsTextLegibleAtBottom`: `scrimStops().last() == 1f`, first `0f`, and `scrimStops()[1] == 0.2f` (the spec's mask starts at 20 %).

- [ ] **Step 2: Run tests to verify they fail**

Run: `./gradlew :app:testDebugUnitTest --tests "com.music.spotui.ui.components.LyricsArtBackgroundTest"`
Expected: compilation failure.

- [ ] **Step 3: Implement `LyricsArtBackground`**

A `Box` behind the lyrics content (`zIndex(-1f)` / drawn first in the existing container): Glide loads the cover; on **API 31+** apply `Modifier.blur(blurPx.dp)` to the image; below that, draw the 16×16 downscale-and-stretch (the `ShareCard.kt` trick) with `Paint().isFilterBitmap = true`. Apply `colorMatrixValues()` via `ColorMatrixColorFilter`, then the `scrimStops()` vertical gradient over the top. Cross-fade on `coverUrl` change with `tween(450)`. Gate on `SpicyLyricsPref.dynamicBackground`; when off or `coverUrl` blank, render nothing (today's background shows through unchanged).

- [ ] **Step 4: Run tests to verify they pass**

Run: `./gradlew :app:testDebugUnitTest --tests "com.music.spotui.ui.components.LyricsArtBackgroundTest"`
Expected: PASS (2 tests). Then `./gradlew :app:assembleDebug` → BUILD SUCCESSFUL.

- [ ] **Step 5: Commit**

```bash
git add base/app/src/main/java/com/music/spotui/ui/components/LyricsArtBackground.kt \
        base/app/src/main/java/com/music/spotui/ui/screens/LyricsScreen.kt \
        base/app/src/test/java/com/music/spotui/ui/components/LyricsArtBackgroundTest.kt
git commit -m "feat(lyrics): dynamic blurred artwork background"
```

---

### Task 11: Remaining captures + device smoke test (manual gate)

**Files:**
- Modify: `base/app/src/test/resources/spicy/` (add any newly captured shapes)
- Modify: `base/app/src/test/java/com/music/spotui/data/api/SpicyLyricsParserTest.kt` / `SpicyLyricsParser.kt` (only if reality differs)

**Interfaces:**
- Consumes: everything above; requires the user's API key (found at `~/.config/canary/spicy.key`, mode 600 — read it into a shell variable, never echo it, never commit it). The four structural fixtures were already captured in Task 1; rate limit observed at 60 requests/window.

- [ ] **Step 1: Capture the remaining response shapes**

With the key, fetch: (a) a track known to carry romanization (`TransliteratedText`) — try a community TTML with romaji/kana — and (b) one returning `Type: "Line"` or `"Static"`, plus (c) confirm a 404 (`lyrics_not_found`) and a 429 (`rate_limited` with `Retry-After`) by fetching an invalid id and, if needed, exhausting the window. Save each body as a fixture.

- [ ] **Step 2: Confirm or correct the parser's assumptions**

Verify the romanization presence rule, the `Line` shape, and the error envelopes against the fixtures. Fix `SpicyLyricsParser`/`SpicyLyricsApi` (and their tests) if any assumption is wrong.

- [ ] **Step 3: Run the full suite**

Run: `./gradlew :app:testDebugUnitTest`
Expected: PASS — every task's tests green with real fixtures in place.

- [ ] **Step 4: Device smoke test**

Build and install: `./gradlew :app:installDebug`. On-device checks: a word-synced track sweeps mid-word; Shallow shows right-aligned duet lines; Blinding Lights shows background vocals; a fallback track (no Spicy sync) shows exactly today's lyrics; with the key removed, lyrics still load; airplane mode still loads cached lyrics; attribution renders only when present; Settings toggles each change behavior immediately.

- [ ] **Step 5: Commit**

```bash
git add -A base/app/src/test
git commit -m "test(lyrics): validate parser against real Spicy Lyrics responses"
```
