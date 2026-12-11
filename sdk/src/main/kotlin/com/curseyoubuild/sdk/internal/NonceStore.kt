package com.curseyoubuild.sdk.internal

import com.curseyoubuild.protocol.CybProtocol
import java.security.SecureRandom

/**
 * One-time challenges handed out by `POST /challenge`.
 *
 * Bounded on purpose: the route is unauthenticated, so an unbounded map would be a memory sink.
 * Expired entries are dropped on every issue, and the oldest is evicted past [maxLive]. Each nonce
 * is bound to the key id that requested it and dies on first use, so a captured signature cannot be
 * replayed even while the nonce is still fresh.
 */
internal class NonceStore(
    private val random: SecureRandom = SecureRandom(),
    private val ttlMs: Long = CybProtocol.CHALLENGE_TTL_MS,
    private val maxLive: Int = CybProtocol.CHALLENGE_MAX_LIVE,
    private val nowMs: () -> Long = { System.nanoTime() / 1_000_000 },
) {

    private class Challenge(val keyId: String, val expiresAtMs: Long)

    private val lock = Any()
    private val live = LinkedHashMap<String, Challenge>()

    /** Creates a nonce for [keyId]. The returned value is the only copy; it is never logged. */
    fun issue(keyId: String): String = synchronized(lock) {
        val now = nowMs()
        dropExpired(now)
        while (live.size >= maxLive) {
            val oldest = live.keys.firstOrNull() ?: break
            live.remove(oldest)
        }
        val nonce = encodeBase64Url(ByteArray(CybProtocol.NONCE_BYTES).also(random::nextBytes))
        live[nonce] = Challenge(keyId, now + ttlMs)
        nonce
    }

    /** Consumes [nonce]; true only for a fresh, unexpired challenge issued to [keyId]. */
    fun consume(nonce: String, keyId: String): Boolean = synchronized(lock) {
        val challenge = live.remove(nonce) ?: return false
        challenge.keyId == keyId && nowMs() < challenge.expiresAtMs
    }

    fun size(): Int = synchronized(lock) { live.size }

    private fun dropExpired(now: Long) {
        val iterator = live.entries.iterator()
        while (iterator.hasNext()) {
            if (iterator.next().value.expiresAtMs <= now) iterator.remove()
        }
    }
}
