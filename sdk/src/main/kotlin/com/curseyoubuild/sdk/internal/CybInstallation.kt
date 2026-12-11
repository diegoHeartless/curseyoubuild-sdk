package com.curseyoubuild.sdk.internal

import android.content.Context
import android.os.SystemClock
import com.curseyoubuild.protocol.CybError
import com.curseyoubuild.protocol.CybProtocol
import com.curseyoubuild.protocol.CybToolException
import com.curseyoubuild.sdk.CybConfig
import java.security.SecureRandom

/**
 * One installed SDK instance: every recorder plus the server and dispatcher wired to the host app.
 *
 * Nothing here is a singleton by design — the object graph is created once in [CybRuntime] and torn
 * down on [stop], which keeps unit tests able to build an instance with fake collaborators.
 */
internal class CybInstallation(
    val context: Context,
    val config: CybConfig,
) {
    val tokens = CybTokenStore(context)
    val logs = LogRingBuffer()
    val crashes = CrashRecorder()
    val stalls = StallWatchdog()
    val network = NetworkRecorder()
    val activities = ActivityTracker()
    val pairing = CybPairing()

    /** Provisioned public keys; empty means the legacy PIN mode. */
    val allowList = KeyAllowList(config.publicKeys)

    val nonces = NonceStore()

    /** `/challenge` + `/pair` share one budget so the unauthenticated surface stays cheap. */
    val authRateLimit = AuthRateLimiter()

    val authMode: String = if (allowList.isEmpty()) CybProtocol.AUTH_PIN else CybProtocol.AUTH_SIGNATURE

    val signatureMode: Boolean get() = authMode == CybProtocol.AUTH_SIGNATURE

    /**
     * Pairing is on unless the host explicitly turned it off; with an empty whitelist the flag is
     * ignored so a missing whitelist can never lock everybody out of a debug build.
     */
    val pairingEnabled: Boolean = config.pairingEnabled || !signatureMode

    val packageName: String = context.packageName
    val startedAtMs: Long = System.currentTimeMillis()

    @Volatile
    var dispatcher: CybToolDispatcher? = null

    @Volatile
    var server: CybHttpServer? = null

    @Volatile
    var boundPort: Int = 0

    fun isRunning(): Boolean = server?.isRunning == true

    fun stop() {
        server?.stop()
        server = null
        stalls.stop()
        boundPort = 0
    }
}

/**
 * Sliding-window limiter for the unauthenticated auth routes.
 *
 * The challenge route allocates a nonce and the pair route runs a signature check, so without a cap
 * either becomes a free CPU/allocation sink for anything on the device that finds the port.
 */
internal class AuthRateLimiter(
    private val maxPerWindow: Int = 10,
    private val windowMs: Long = 60_000L,
    private val nowMs: () -> Long = { System.nanoTime() / 1_000_000 },
) {

    private val lock = Any()
    private val hits = ArrayDeque<Long>()

    /** Records a hit and returns true, or returns false when the budget for the window is spent. */
    fun tryAcquire(): Boolean = synchronized(lock) {
        val now = nowMs()
        while (hits.isNotEmpty() && now - hits.first() >= windowMs) hits.removeFirst()
        if (hits.size >= maxPerWindow) return false
        hits.addLast(now)
        true
    }
}

/**
 * Short-lived PIN that gates token issuance.
 *
 * The PIN is shown on screen and lives only in memory: it cannot be read out of a preference file
 * by another app, and it expires after [CybProtocol.PIN_TTL_MS].
 */
internal class CybPairing {

    private val random = SecureRandom()
    private val lock = Any()
    private var pin: String? = null
    private var expiresAtMs = 0L
    private var attempts = 0

    companion object {
        private const val MAX_ATTEMPTS = 5
    }

    /** Rotates and returns a fresh PIN. */
    fun rotate(): String = synchronized(lock) {
        val digits = StringBuilder(CybProtocol.PIN_LENGTH)
        repeat(CybProtocol.PIN_LENGTH) { digits.append(random.nextInt(10)) }
        pin = digits.toString()
        expiresAtMs = SystemClock.elapsedRealtime() + CybProtocol.PIN_TTL_MS
        attempts = 0
        pin!!
    }

    fun currentOrRotate(): String = synchronized(lock) {
        val active = pin
        if (active != null && SystemClock.elapsedRealtime() < expiresAtMs) active else rotate()
    }

    fun hasActivePin(): Boolean = synchronized(lock) {
        pin != null && SystemClock.elapsedRealtime() < expiresAtMs
    }

    fun expiresInMs(): Long = synchronized(lock) {
        (expiresAtMs - SystemClock.elapsedRealtime()).coerceAtLeast(0)
    }

    /** Validates [candidate] and burns the PIN on success. */
    fun consume(candidate: String): Unit = synchronized(lock) {
        val active = pin
        if (active == null) {
            throw CybToolException(CybError.PAIRING_UNAVAILABLE, "no pairing PIN is active; open the pairing screen")
        }
        if (SystemClock.elapsedRealtime() >= expiresAtMs) {
            pin = null
            throw CybToolException(CybError.PIN_EXPIRED, "the pairing PIN has expired; open the pairing screen again")
        }
        attempts += 1
        if (attempts > MAX_ATTEMPTS) {
            pin = null
            throw CybToolException(CybError.PIN_EXPIRED, "too many wrong PINs; open the pairing screen again")
        }
        if (active != candidate.trim()) {
            throw CybToolException(
                CybError.INVALID_PIN,
                "the PIN does not match",
                mapOf("attempts_left" to (MAX_ATTEMPTS - attempts)),
            )
        }
        pin = null
        expiresAtMs = 0L
        attempts = 0
    }

    fun clear() {
        synchronized(lock) {
            pin = null
            expiresAtMs = 0L
            attempts = 0
        }
    }
}
