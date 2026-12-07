package com.music.spotui.data.api

import com.music.spotui.data.DataSaver
import com.music.spotui.data.cache.SpicyLyricsCache
import com.music.spotui.data.entity.Lyrics
import com.music.spotui.data.preferences.SpicyKeyPref
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * Client for the Spicy Lyrics API (design: docs/superpowers/specs/2026-12-01-spicy-lyrics-design.md).
 *
 * Tried first by [LyricsApi.resolve]; anything but a real sync falls through to the
 * existing chain. The API rate-limits per viewer IP (60 requests/window observed), so
 * every outcome is written to [SpicyLyricsCache] and reads are served from it first —
 * the cache, not the key, is what keeps this inside the quota.
 *
 * The key comes from [keyProvider] (Settings → Spicy Lyrics); it is never logged and
 * never leaves the device.
 */
object SpicyLyricsApi {
    const val BASE = "https://api.spicylyrics.org"
    private const val UA = "Myspoti (https://github.com/)"

    /** Why a fetch could not produce lyrics. */
    enum class Reason { NO_KEY, KEY_INVALID, RATE_LIMITED, BAD_PAYLOAD, NETWORK }

    sealed interface Outcome {
        /** A real sync: render it instead of the fallback's lyrics. */
        data class Synced(val lyrics: Lyrics) : Outcome
        /** No sync exists for this track (Static / not found): fall through. */
        data object NoSync : Outcome
        /** Temporarily cannot ask (no key, rate limit, outage): fall through. */
        data class Unavailable(val reason: Reason, val retryAfterSec: Long? = null) : Outcome
    }

    /** Read through so tests can inject a key without touching SharedPreferences. */
    @Volatile var keyProvider: () -> String = { SpicyKeyPref.key }

    /** Wired in Graph.init; null disables the cache (tests). */
    @Volatile internal var cacheProvider: () -> SpicyLyricsCache? = { null }

    fun lyricsUrl(spotifyTrackId: String): String = "$BASE/v1/lyrics/$spotifyTrackId"

    /** Fetch (or serve from cache) word-synced lyrics for [track]. */
    suspend fun lyrics(track: LyricsApi.Track): Outcome = withContext(Dispatchers.IO) {
        val key = keyProvider().trim()
        if (key.isEmpty()) return@withContext Outcome.Unavailable(Reason.NO_KEY)

        val cache = cacheProvider()
        when (val entry = cache?.read(track.key)) {
            is SpicyLyricsCache.Entry.Hit ->
                return@withContext SpicyLyricsParser.parse(entry.raw)
                    ?.let { Outcome.Synced(it) } ?: Outcome.NoSync
            is SpicyLyricsCache.Entry.Miss ->
                return@withContext if (entry.noSync) Outcome.NoSync
                else Outcome.Unavailable(
                    Reason.RATE_LIMITED,
                    ((entry.retryAtMs - System.currentTimeMillis()) / 1000).coerceAtLeast(0L),
                )
            null -> Unit
        }

        // No Spotify id (local files, radio): find one by metadata, exact tier only.
        val spotifyId = track.trackId.ifBlank {
            when (val found = searchOutcome(key, track.title, track.artist, track.durationMs)) {
                is SearchOutcome.Found -> found.id
                SearchOutcome.NoExact -> {
                    cache?.writeNoSync(track.key)
                    return@withContext Outcome.NoSync
                }
                is SearchOutcome.Failed -> {
                    cache?.writeFailure(track.key, found.retryAfterSec)
                    return@withContext Outcome.Unavailable(found.reason, found.retryAfterSec)
                }
            }
        }

        val response = get(lyricsUrl(spotifyId), key)
            ?: return@withContext unavailable(cache, track, Reason.NETWORK, null)

        if (response.code == 200) {
            val body = response.body
                ?: return@withContext unavailable(cache, track, Reason.BAD_PAYLOAD, null)
            SpicyLyricsParser.parse(body)?.let {
                cache?.writeHit(track.key, body)
                return@withContext Outcome.Synced(it)
            }
            // Parser null: either a real payload without sync (Static) or a non-payload
            // body (proxy page). Only the former earns the long no-sync marker.
            return@withContext if (runCatching { JSONObject(body) }.isSuccess) {
                cache?.writeNoSync(track.key)
                Outcome.NoSync
            } else {
                unavailable(cache, track, Reason.BAD_PAYLOAD, null)
            }
        }

        when (val mapped = mapHttp(response.code, response.body, response.retryAfterHeader)) {
            Outcome.NoSync -> {
                cache?.writeNoSync(track.key)
                mapped
            }
            is Outcome.Unavailable -> {
                // A bad key is global, not per-track: don't poison every track's entry.
                if (mapped.reason != Reason.KEY_INVALID) {
                    cache?.writeFailure(track.key, mapped.retryAfterSec)
                }
                mapped
            }
            is Outcome.Synced -> mapped // mapHttp never produces this
        }
    }

    /**
     * Search for a Spotify id by metadata. Only an `exact` tier match is accepted —
     * a `version` is a different cut of the song with different timings.
     */
    suspend fun search(title: String, artist: String, durationMs: Long): String? =
        withContext(Dispatchers.IO) {
            val key = keyProvider().trim()
            if (key.isEmpty()) return@withContext null
            when (val found = searchOutcome(key, title, artist, durationMs)) {
                is SearchOutcome.Found -> found.id
                else -> null
            }
        }

    /**
     * Settings "Test": blocking, call off the main thread.
     * Returns null when the key works, otherwise why it doesn't.
     */
    fun testKey(key: String): Reason? {
        val k = key.trim()
        if (k.isEmpty()) return Reason.NO_KEY
        val response = get("$BASE/v1/tracks/search?title=test&limit=1", k)
            ?: return Reason.NETWORK
        return when (response.code) {
            200 -> null
            401, 403 -> Reason.KEY_INVALID
            429 -> Reason.RATE_LIMITED
            else -> Reason.NETWORK
        }
    }

    // --- internals ---------------------------------------------------------

    private sealed interface SearchOutcome {
        data class Found(val id: String) : SearchOutcome
        data object NoExact : SearchOutcome
        data class Failed(val reason: Reason, val retryAfterSec: Long?) : SearchOutcome
    }

    private fun searchOutcome(
        bearer: String,
        title: String,
        artist: String,
        durationMs: Long,
    ): SearchOutcome {
        val spec = buildString {
            append(BASE).append("/v1/tracks/search?title=").append(enc(title))
            append("&artist=").append(enc(artist.substringBefore(",").trim()))
            append("&duration=").append(durationMs / 1000.0)
            append("&limit=5")
        }
        val response = get(spec, bearer)
            ?: return SearchOutcome.Failed(Reason.NETWORK, null)
        if (response.code == 200) {
            val body = response.body ?: return SearchOutcome.Failed(Reason.NETWORK, null)
            return exactSpotifyId(body)?.let { SearchOutcome.Found(it) }
                ?: SearchOutcome.NoExact
        }
        return when (val mapped = mapHttp(response.code, response.body, response.retryAfterHeader)) {
            Outcome.NoSync -> SearchOutcome.NoExact // 404: unknown track
            is Outcome.Unavailable -> SearchOutcome.Failed(mapped.reason, mapped.retryAfterSec)
            is Outcome.Synced -> SearchOutcome.Failed(Reason.NETWORK, null) // unreachable
        }
    }

    /**
     * Map a non-200 response to an outcome.
     * [retryAfterHeader] is the raw `Retry-After` header (seconds), parsed here so the
     * parsing stays under test.
     *
     * [body] is accepted for parity with the error envelope; the status code alone
     * decides (401/403 are always key problems, 404 is always "no lyrics here").
     */
    @Suppress("UNUSED_PARAMETER")
    internal fun mapHttp(code: Int, body: String?, retryAfterHeader: String?): Outcome =
        when (code) {
            404 -> Outcome.NoSync
            401, 403 -> Outcome.Unavailable(Reason.KEY_INVALID)
            429 -> Outcome.Unavailable(
                Reason.RATE_LIMITED,
                retryAfterHeader?.trim()?.toLongOrNull(),
            )
            else -> Outcome.Unavailable(Reason.NETWORK)
        }

    /**
     * The first `exact` tier result's Spotify id, else null — never auto-accept a
     * `version` (different album cut = different timings).
     */
    internal fun exactSpotifyId(searchBody: String): String? {
        val results = runCatching {
            JSONObject(searchBody).optJSONObject("Body")?.optJSONArray("results")
        }.getOrNull() ?: return null
        for (i in 0 until results.length()) {
            val item = results.optJSONObject(i) ?: continue
            if (item.optString("tier") == "exact") return item.optString("id").ifEmpty { null }
        }
        return null
    }

    private fun unavailable(
        cache: SpicyLyricsCache?,
        track: LyricsApi.Track,
        reason: Reason,
        retryAfterSec: Long?,
    ): Outcome.Unavailable {
        cache?.writeFailure(track.key, retryAfterSec)
        return Outcome.Unavailable(reason, retryAfterSec)
    }

    private class HttpResponse(
        val code: Int,
        val body: String?,
        val retryAfterHeader: String?,
    )

    private fun get(spec: String, bearer: String): HttpResponse? = runCatching {
        DataSaver.check()
        val conn = (URL(spec).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 5000
            readTimeout = 5000
            setRequestProperty("User-Agent", UA)
            setRequestProperty("Accept", "application/json")
            setRequestProperty("Authorization", "Bearer $bearer")
        }
        try {
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            HttpResponse(
                code = code,
                body = stream?.bufferedReader()?.use { it.readText() },
                retryAfterHeader = conn.getHeaderField("Retry-After"),
            )
        } finally {
            conn.disconnect()
        }
    }.getOrNull()

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
}
