package com.curseyoubuild.sdk

import com.curseyoubuild.protocol.CybProtocol

/**
 * Runtime options for the embedded debug server.
 *
 * Defaults are chosen so that a bare `CurseYouBuild.install(context)` is enough: the server listens
 * on the first free port in [CybProtocol.PORTS], records main-thread stalls and installs a crash
 * handler that never swallows the crash.
 */
data class CybConfig @JvmOverloads constructor(
    /** Preferred port; when taken, the next free port in [CybProtocol.PORTS] is used if allowed. */
    val port: Int = CybProtocol.DEFAULT_PORT,
    /** Fall back to the next free port instead of failing when [port] is busy. */
    val allowPortFallback: Boolean = true,
    /** Detect main-thread freezes with a watchdog thread. */
    val recordStalls: Boolean = true,
    /** Capture uncaught exceptions (the default handler still runs afterwards). */
    val installCrashHandler: Boolean = true,
    /**
     * Public keys allowed to pair, each `keyId:base64url(X.509 public key)`.
     *
     * Non-empty switches the build from PIN pairing to challenge–response signature pairing. The
     * ids and keys are public: only the agent's `AndroidKeyStore` holds the private half. When both
     * this set and the `cyb_public_keys` resource are set, this one wins.
     */
    val publicKeys: Set<String> = emptySet(),
    /** Whether pairing (`/challenge`, `/pair`) is accepted at all; ignored when [publicKeys] is empty. */
    val pairingEnabled: Boolean = true,
) {
    /**
     * Masks the whitelist: a `data class` `toString` is otherwise the first place config values leak
     * into `Log.d("$config")`.
     */
    override fun toString(): String =
        "CybConfig(port=$port, allowPortFallback=$allowPortFallback, recordStalls=$recordStalls, " +
            "installCrashHandler=$installCrashHandler, publicKeys=<${publicKeys.size} keys>, " +
            "pairingEnabled=$pairingEnabled)"
}
