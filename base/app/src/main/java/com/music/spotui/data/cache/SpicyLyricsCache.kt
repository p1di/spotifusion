package com.music.spotui.data.cache

import java.io.File
import java.security.MessageDigest
import org.json.JSONObject

/**
 * File cache for Spicy Lyrics responses — the primary defense against the API's
 * per-viewer-IP rate limit (observed: 60 requests/window).
 *
 * One file per track under [dir], named by SHA-1 of the track key so track titles never
 * appear as filenames. Each file holds a one-line envelope:
 * `{"at":ms,"retryAt":ms|null,"raw":string|null}`
 *
 * - `raw != null`   → a usable body, fresh for [TTL_MS].
 * - `raw == null` + `retryAt` → a negative marker: `NoSync` (valid [NO_SYNC_TTL_MS]) or a
 *   failure backoff (at least [MIN_RETRY_SEC], or the server's `Retry-After`). Reads inside
 *   the window return [Entry.Miss] so the caller skips the request; after it, `null`.
 *
 * Every read/write swallows IO errors: a corrupt or unreadable entry reads as `null`,
 * never throws — worst case we refetch.
 */
internal class SpicyLyricsCache(
    private val dir: File,
    private val now: () -> Long = System::currentTimeMillis,
) {
    sealed interface Entry {
        /** A fresh raw response body. */
        data class Hit(val raw: String, val atMs: Long) : Entry
        /**
         * A negative marker still in force: do not fetch, do not serve lyrics.
         * [noSync] is true for a "this track has no sync" marker (suppresses for a day),
         * false for a failure backoff (the caller may fall through to other sources).
         */
        data class Miss(val retryAtMs: Long, val noSync: Boolean = false) : Entry
    }

    fun read(trackKey: String): Entry? = runCatching {
        val file = fileFor(trackKey)
        if (!file.isFile) return null
        val envelope = JSONObject(file.readText())
        val at = envelope.optLong("at", -1)
        if (at < 0) return null
        val raw = if (envelope.isNull("raw")) null else envelope.optString("raw", "")

        if (raw != null) {
            return if (now() - at < TTL_MS) Entry.Hit(raw, at) else null
        }
        // Negative marker: in force until retryAt, expired after it.
        val retryAt = if (envelope.isNull("retryAt")) -1L else envelope.optLong("retryAt", -1)
        if (retryAt < 0) return null
        if (now() >= retryAt) return null
        return Entry.Miss(retryAt, noSync = envelope.optBoolean("noSync", false))
    }.getOrNull()

    fun writeHit(trackKey: String, raw: String) = write(trackKey, raw, retryAt = null)

    /** Remember "no sync for this track" for a day. */
    fun writeNoSync(trackKey: String) =
        write(trackKey, raw = null, retryAt = now() + NO_SYNC_TTL_MS, noSync = true)

    /**
     * Back off after a failure. A positive [retryAfterSec] — the server's `Retry-After` (429)
     * — is honored as-is; a `0`, a negative value or no header at all falls back to
     * [MIN_RETRY_SEC], so a broken header can never switch the rate-limit defense off.
     */
    fun writeFailure(trackKey: String, retryAfterSec: Long?) {
        val waitSec = retryAfterSec?.takeIf { it > 0 } ?: MIN_RETRY_SEC
        write(trackKey, raw = null, retryAt = now() + waitSec * 1000, noSync = false)
    }

    private fun write(trackKey: String, raw: String?, retryAt: Long?, noSync: Boolean = false) {
        runCatching {
            dir.mkdirs()
            val envelope = JSONObject()
                .put("at", now())
                .put("retryAt", retryAt ?: JSONObject.NULL)
                .put("raw", raw ?: JSONObject.NULL)
                .put("noSync", noSync)
            fileFor(trackKey).writeText(envelope.toString())
        }
    }

    /** SHA-1 hex of the key: stable, collision-free enough, and leaks no title. */
    private fun fileFor(trackKey: String): File {
        val digest = MessageDigest.getInstance("SHA-1")
            .digest(trackKey.toByteArray(Charsets.UTF_8))
        val name = digest.joinToString("") { "%02x".format(it) }
        return File(dir, "$name.json")
    }

    companion object {
        /** Usable bodies live for 3 days (matches the session-style caches elsewhere). */
        const val TTL_MS = 3L * 24 * 3600_000
        /** "No sync here" markers suppress refetch for a day. */
        const val NO_SYNC_TTL_MS = 24L * 3600_000
        /** Floor for failure backoff when the server sends no Retry-After. */
        const val MIN_RETRY_SEC = 120L
    }
}
