package com.music.spotui.data.api

import com.music.spotui.data.cache.SpicyLyricsCache
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * SpicyLyricsApi behavior tests — no test opens a real connection: the empty-key test
 * proves the short-circuit (a real request would return some other Outcome), everything
 * else exercises the pure mapping functions.
 */
class SpicyLyricsApiTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val originalKeyProvider = SpicyLyricsApi.keyProvider
    private val originalCacheProvider = SpicyLyricsApi.cacheProvider

    @After
    fun restore() {
        SpicyLyricsApi.keyProvider = originalKeyProvider
        SpicyLyricsApi.cacheProvider = originalCacheProvider
    }

    private val track = LyricsApi.Track(
        trackId = "1QV6tiMFM6fSOKOGLMHYYg",
        title = "Test Song",
        artist = "Test Artist",
        album = "Test Album",
        durationMs = 200_000,
    )

    @Test
    fun emptyKeyShortCircuitsWithoutNetwork() {
        SpicyLyricsApi.keyProvider = { "" }
        SpicyLyricsApi.cacheProvider = { SpicyLyricsCache(tmp.root) }
        val outcome = runBlocking { SpicyLyricsApi.lyrics(track) }
        assertTrue(outcome is SpicyLyricsApi.Outcome.Unavailable)
        assertEquals(
            SpicyLyricsApi.Reason.NO_KEY,
            (outcome as SpicyLyricsApi.Outcome.Unavailable).reason,
        )
    }

    @Test
    fun http401RevokedKeyMapsToKeyInvalid() {
        val body = """{"Body":{"error":"key_revoked","message":"This key was revoked"}}"""
        val outcome = SpicyLyricsApi.mapHttp(401, body, null)
        assertTrue(outcome is SpicyLyricsApi.Outcome.Unavailable)
        assertEquals(
            SpicyLyricsApi.Reason.KEY_INVALID,
            (outcome as SpicyLyricsApi.Outcome.Unavailable).reason,
        )
    }

    @Test
    fun http403OriginNotAllowedMapsToKeyInvalid() {
        val body = """{"Body":{"error":"origin_not_allowed","message":"nope"}}"""
        val outcome = SpicyLyricsApi.mapHttp(403, body, null)
        assertEquals(
            SpicyLyricsApi.Reason.KEY_INVALID,
            (outcome as SpicyLyricsApi.Outcome.Unavailable).reason,
        )
    }

    @Test
    fun http404MapsToNoSync() {
        val body = """{"Body":{"error":"lyrics_not_found","message":"no lyrics"}}"""
        assertEquals(SpicyLyricsApi.Outcome.NoSync, SpicyLyricsApi.mapHttp(404, body, null))
        val trackNotFound = """{"Body":{"error":"track_not_found","message":"unknown id"}}"""
        assertEquals(SpicyLyricsApi.Outcome.NoSync, SpicyLyricsApi.mapHttp(404, trackNotFound, null))
    }

    @Test
    fun http429CarriesRetryAfter() {
        val body = """{"Body":{"error":"rate_limited","message":"slow down"}}"""
        val outcome = SpicyLyricsApi.mapHttp(429, body, "60")
        assertTrue(outcome is SpicyLyricsApi.Outcome.Unavailable)
        outcome as SpicyLyricsApi.Outcome.Unavailable
        assertEquals(SpicyLyricsApi.Reason.RATE_LIMITED, outcome.reason)
        assertEquals(60L, outcome.retryAfterSec)
    }

    @Test
    fun capturedErrorEnvelopesMapByStatus() {
        // Real captures (base/app/src/test/resources/spicy/). The API reports
        // ratelimit-limit 60 with retry-after 3 — the header is what reaches the cache.
        val notFound = fixture("error_404_lyrics_not_found.json")
        val rateLimited = fixture("error_429_rate_limited.json")
        assertTrue(notFound.contains("\"lyrics_not_found\""))
        assertTrue(rateLimited.contains("\"rate_limited\""))
        assertEquals(SpicyLyricsApi.Outcome.NoSync, SpicyLyricsApi.mapHttp(404, notFound, null))
        val limited = SpicyLyricsApi.mapHttp(429, rateLimited, "3") as SpicyLyricsApi.Outcome.Unavailable
        assertEquals(SpicyLyricsApi.Reason.RATE_LIMITED, limited.reason)
        assertEquals(3L, limited.retryAfterSec)
        // The 429 capture documents the window; a header-less 429 still degrades to a floor.
        assertTrue(fixture("error_429_headers.txt").contains("ratelimit-limit: 60"))
    }

    private fun fixture(name: String): String =
        requireNotNull(javaClass.getResourceAsStream("/spicy/$name")) { "missing fixture $name" }
            .bufferedReader().use { it.readText() }

    @Test
    fun http5xxMapsToNetwork() {
        val outcome = SpicyLyricsApi.mapHttp(503, null, null)
        assertEquals(
            SpicyLyricsApi.Reason.NETWORK,
            (outcome as SpicyLyricsApi.Outcome.Unavailable).reason,
        )
    }

    @Test
    fun urlCarriesTheSpotifyId() {
        assertEquals(
            "${SpicyLyricsApi.BASE}/v1/lyrics/1QV6tiMFM6fSOKOGLMHYYg",
            SpicyLyricsApi.lyricsUrl("1QV6tiMFM6fSOKOGLMHYYg"),
        )
    }

    @Test
    fun searchTakesOnlyAnExactTier() {
        val exact = """{"Body":{"results":[{"id":"AAA","tier":"exact"},{"id":"BBB","tier":"version"}]}}"""
        assertEquals("AAA", SpicyLyricsApi.exactSpotifyId(exact))
        val versionOnly = """{"Body":{"results":[{"id":"BBB","tier":"version"}]}}"""
        assertNull(SpicyLyricsApi.exactSpotifyId(versionOnly))
        val empty = """{"Body":{"results":[]}}"""
        assertNull(SpicyLyricsApi.exactSpotifyId(empty))
        assertNull(SpicyLyricsApi.exactSpotifyId("not json"))
    }

    @Test
    fun cacheMissSkipsTheRequest() {
        SpicyLyricsApi.keyProvider = { "sl_pk_test" }
        val cache = SpicyLyricsCache(tmp.root)
        cache.writeFailure(track.trackId, retryAfterSec = 3600)
        SpicyLyricsApi.cacheProvider = { cache }
        val outcome = runBlocking { SpicyLyricsApi.lyrics(track) }
        // Inside the failure window: RATE_LIMITED (no connection attempted).
        assertTrue(outcome is SpicyLyricsApi.Outcome.Unavailable)
        assertEquals(
            SpicyLyricsApi.Reason.RATE_LIMITED,
            (outcome as SpicyLyricsApi.Outcome.Unavailable).reason,
        )
    }

    @Test
    fun noSyncCacheMarkerYieldsNoSyncNotRateLimited() {
        SpicyLyricsApi.keyProvider = { "sl_pk_test" }
        val cache = SpicyLyricsCache(tmp.root)
        cache.writeNoSync(track.trackId)
        SpicyLyricsApi.cacheProvider = { cache }
        val outcome = runBlocking { SpicyLyricsApi.lyrics(track) }
        // A "no sync here" marker must not masquerade as a rate limit.
        assertEquals(SpicyLyricsApi.Outcome.NoSync, outcome)
    }

    @Test
    fun cachedHitIsServedWithoutNetwork() {
        SpicyLyricsApi.keyProvider = { "sl_pk_test" }
        val cache = SpicyLyricsCache(tmp.root)
        val raw = requireNotNull(javaClass.getResourceAsStream("/spicy/rick-astley_rick-astley.json"))
            .bufferedReader().use { it.readText() }
        cache.writeHit(track.trackId, raw)
        SpicyLyricsApi.cacheProvider = { cache }
        val outcome = runBlocking { SpicyLyricsApi.lyrics(track) }
        assertTrue(outcome is SpicyLyricsApi.Outcome.Synced)
        val lyrics = (outcome as SpicyLyricsApi.Outcome.Synced).lyrics
        assertEquals(58, lyrics.lines.size)
    }
}
