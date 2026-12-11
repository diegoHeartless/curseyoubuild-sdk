package com.curseyoubuild.sdk.internal

import android.content.Context
import android.content.pm.ApplicationInfo
import android.util.Log
import com.curseyoubuild.sdk.CybConfig
import com.curseyoubuild.sdk.CybLog
import com.curseyoubuild.sdk.R

/**
 * Process-wide entry point used by the public facades ([com.curseyoubuild.sdk.CybLog],
 * [com.curseyoubuild.sdk.CybNetwork], [com.curseyoubuild.sdk.CybCheck]).
 *
 * Every accessor tolerates "not installed" so host code can call the facades unconditionally.
 */
internal object CybRuntime {

    private const val TAG = "CurseYouBuild"

    @Volatile
    private var current: CybInstallation? = null

    fun installation(): CybInstallation? = current

    fun isInstalled(): Boolean = current != null

    /**
     * Installs the SDK unless it is already running or the app is not debuggable.
     *
     * Returns `null` when the host build is not debuggable: shipping a debug backdoor into a release
     * APK is exactly what this factory refuses to do.
     */
    fun install(context: Context, config: CybConfig = CybConfig()): CybInstallation? {
        current?.let { return it }

        val app = context.applicationContext ?: context
        val debuggable = (app.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
        if (!debuggable) {
            Log.w(TAG, "SDK is debug-only: the host application is not debuggable, nothing was started")
            return null
        }

        synchronized(this) {
            current?.let { return it }

            val installation = CybInstallation(app, withResourceKeys(app, config))
            if (!config.pairingEnabled && !installation.signatureMode) {
                // Q5 in docs/signature-auth.md: never lock everybody out by a flag alone.
                Log.w(TAG, "pairingEnabled=false is ignored without a public-key whitelist: PIN pairing stays on")
            }
            if (config.installCrashHandler) installation.crashes.install()
            installation.activities.register(app as? android.app.Application ?: return null)
            if (config.recordStalls) installation.stalls.start()

            val dispatcher = CybToolDispatcher(installation)
            installation.dispatcher = dispatcher

            val server = CybHttpServer(installation, dispatcher)
            installation.server = server
            val port = runCatching { server.start() }.getOrElse { error ->
                Log.e(TAG, "failed to start the debug server", error)
                installation.stop()
                return null
            }
            installation.boundPort = port

            current = installation
            recordLog(
                CybLog.Level.INFO,
                TAG,
                "debug server listening on 127.0.0.1:$port (auth=${installation.authMode}, " +
                    "keys=${installation.allowList.size()}, paired=${installation.tokens.isPaired()})",
            )
            return installation
        }
    }

    /**
     * Resolves the whitelist: explicit [CybConfig.publicKeys] wins, otherwise the host's
     * `cyb_public_keys` string resource is used, which is what makes the auto-install path
     * provisionable without code changes.
     */
    private fun withResourceKeys(context: Context, config: CybConfig): CybConfig {
        if (config.publicKeys.isNotEmpty()) return config
        val raw = runCatching { context.getString(R.string.cyb_public_keys) }.getOrNull()
        if (raw.isNullOrBlank()) return config
        return config.copy(publicKeys = setOf(raw))
    }

    fun uninstall() {
        val installation = synchronized(this) {
            val existing = current
            current = null
            existing
        } ?: return
        installation.stop()
        recordLogSafe(installation, CybLog.Level.INFO, TAG, "debug server stopped")
    }

    // ---- facade helpers -------------------------------------------------

    fun recordLog(level: CybLog.Level, tag: String, message: String, throwable: Throwable? = null) {
        Log.println(levelToLogcat(level), tag, if (throwable == null) message else "$message\n${throwable.stackTraceToString()}")
        val installation = current ?: return
        recordLogSafe(installation, level, tag, message, throwable)
    }

    fun recordNetwork(
        method: String,
        url: String,
        statusCode: Int?,
        durationMs: Long,
        requestBytes: Long?,
        responseBytes: Long?,
        error: String?,
    ) {
        current?.network?.record(method, url, statusCode, durationMs, requestBytes, responseBytes, error)
    }

    private fun recordLogSafe(
        installation: CybInstallation,
        level: CybLog.Level,
        tag: String,
        message: String,
        throwable: Throwable? = null,
    ) {
        runCatching { installation.logs.append(level, tag, message, throwable) }
            .onFailure { Log.w(TAG, "log buffer rejected an entry", it) }
    }

    // ---- state accessors for facade consumers ---------------------------

    fun screen(): String? = current?.activities?.currentScreen()

    fun isForeground(): Boolean = current?.activities?.isForeground() == true

    fun crashCount(): Int = current?.crashes?.count() ?: 0

    fun stallCount(): Int = current?.stalls?.count() ?: 0

    fun networkFailureCount(): Int = current?.network?.query(onlyFailures = true, limit = 500)?.size ?: 0

    fun logCount(minLevel: String): Int {
        val installation = current ?: return 0
        val severity = CybLog.Level.entries.firstOrNull { it.wire.equals(minLevel, ignoreCase = true) }?.severity ?: 0
        return installation.logs.query(minSeverity = severity, limit = 2000).size
    }

    /** True when the main thread answers within [timeoutMs]. */
    fun mainThreadResponsive(timeoutMs: Long): Boolean = runCatching {
        MainThread.run(timeoutMs) { Unit }
    }.isSuccess

    private fun levelToLogcat(level: CybLog.Level): Int = when (level) {
        CybLog.Level.VERBOSE -> Log.VERBOSE
        CybLog.Level.DEBUG -> Log.DEBUG
        CybLog.Level.INFO -> Log.INFO
        CybLog.Level.WARN -> Log.WARN
        CybLog.Level.ERROR -> Log.ERROR
    }
}
