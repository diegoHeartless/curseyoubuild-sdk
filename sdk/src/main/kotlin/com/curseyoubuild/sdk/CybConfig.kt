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
)
