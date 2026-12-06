package com.music.spotui.data.cache

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SpicyLyricsCacheTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private var nowMs = 1_000_000L
    // Getter, not a field: TemporaryFolder's rule creates the dir after construction.
    private val cache get() = SpicyLyricsCache(tmp.root) { nowMs }

    @Test
    fun hitIsReturnedWithinTtlAndExpiresAfter() {
        cache.writeHit("track-a", """{"Body":{}}""")
        val entry = cache.read("track-a")
        assertTrue(entry is SpicyLyricsCache.Entry.Hit)
        assertEquals("""{"Body":{}}""", (entry as SpicyLyricsCache.Entry.Hit).raw)

        nowMs += SpicyLyricsCache.TTL_MS - 1
        assertTrue(cache.read("track-a") is SpicyLyricsCache.Entry.Hit)

        nowMs += 2
        assertNull(cache.read("track-a"))
    }

    @Test
    fun noSyncMarkerSuppressesRefetchForADay() {
        cache.writeNoSync("track-b")
        assertTrue(cache.read("track-b") is SpicyLyricsCache.Entry.Miss)

        nowMs += 23 * 3600_000L
        assertTrue(cache.read("track-b") is SpicyLyricsCache.Entry.Miss)

        nowMs += 2 * 3600_000L
        assertNull(cache.read("track-b"))
    }

    @Test
    fun failureHonorsRetryAfter() {
        cache.writeFailure("track-c", retryAfterSec = 60)
        val at59 = cache.read("track-c")
        assertTrue(at59 is SpicyLyricsCache.Entry.Miss)
        assertEquals(nowMs + 60_000, (at59 as SpicyLyricsCache.Entry.Miss).retryAtMs)

        nowMs += 61_000
        assertNull(cache.read("track-c"))
    }

    @Test
    fun failureWithoutRetryAfterUsesFloor() {
        cache.writeFailure("track-d", retryAfterSec = null)
        val entry = cache.read("track-d")
        assertTrue(entry is SpicyLyricsCache.Entry.Miss)
        assertEquals(
            nowMs + SpicyLyricsCache.MIN_RETRY_SEC * 1000,
            (entry as SpicyLyricsCache.Entry.Miss).retryAtMs,
        )
    }

    @Test
    fun keysAreHashedIntoFilenames() {
        cache.writeHit("some/sneaky track title", "{}")
        val names = requireNotNull(tmp.root.list())
        assertTrue(names.isNotEmpty())
        assertFalse(names.any { it.contains("sneaky") })
        assertEquals(1, names.size)
    }

    @Test
    fun noSyncAndFailureMarkersAreDistinguishable() {
        cache.writeNoSync("track-n")
        cache.writeFailure("track-f", retryAfterSec = 60)
        val noSync = cache.read("track-n") as SpicyLyricsCache.Entry.Miss
        val failure = cache.read("track-f") as SpicyLyricsCache.Entry.Miss
        assertTrue(noSync.noSync)
        assertFalse(failure.noSync)
    }

    @Test
    fun differentTracksDoNotCollide() {
        cache.writeHit("track-x", "raw-x")
        cache.writeHit("track-y", "raw-y")
        val x = cache.read("track-x") as SpicyLyricsCache.Entry.Hit
        val y = cache.read("track-y") as SpicyLyricsCache.Entry.Hit
        assertEquals("raw-x", x.raw)
        assertEquals("raw-y", y.raw)
    }

    @Test
    fun corruptFileReadsAsNothing() {
        cache.writeHit("track-z", "raw")
        val file = requireNotNull(tmp.root.list()).first().let { java.io.File(tmp.root, it) }
        file.writeText("not an envelope {{{")
        // A corrupt entry must read as "nothing" (caller may fetch), never throw.
        assertNull(cache.read("track-z"))
    }

    @Test
    fun zeroOrNegativeRetryAfterStillBacksOff() {
        // A proxy (or a broken clock) can send Retry-After: 0 / -1. Treating that
        // literally disables the cache's rate-limit defense entirely, so a failure
        // always backs off for at least the floor.
        cache.writeFailure("track-zero", retryAfterSec = 0)
        cache.writeFailure("track-neg", retryAfterSec = -5)
        val zero = cache.read("track-zero") as SpicyLyricsCache.Entry.Miss
        val neg = cache.read("track-neg") as SpicyLyricsCache.Entry.Miss
        assertEquals(nowMs + SpicyLyricsCache.MIN_RETRY_SEC * 1000, zero.retryAtMs)
        assertEquals(nowMs + SpicyLyricsCache.MIN_RETRY_SEC * 1000, neg.retryAtMs)
        assertFalse(zero.noSync)
    }
}
