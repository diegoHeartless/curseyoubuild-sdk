package com.curseyoubuild.sdk

import com.curseyoubuild.sdk.internal.CybRuntime

/**
 * Logging facade the host app writes through so `log.query` can see its logs.
 *
 * Android gives no way to read another app's logcat without `READ_LOGS`, which is not grantable to
 * third-party apps. Instead the host app calls [CybLog] (or its own logger, which then forwards to
 * [record]) and the SDK keeps the entries in an in-process ring buffer.
 *
 * Calls are no-ops when the SDK is not installed, so they are safe to leave in place permanently —
 * they cost a null check outside debug builds where nothing installs the SDK.
 */
object CybLog {

    enum class Level(val wire: String, val severity: Int) {
        VERBOSE("verbose", 0),
        DEBUG("debug", 1),
        INFO("info", 2),
        WARN("warn", 3),
        ERROR("error", 4),
    }

    @JvmStatic
    fun v(tag: String, message: String, throwable: Throwable? = null) {
        record(Level.VERBOSE, tag, message, throwable)
    }

    @JvmStatic
    fun d(tag: String, message: String, throwable: Throwable? = null) {
        record(Level.DEBUG, tag, message, throwable)
    }

    @JvmStatic
    fun i(tag: String, message: String, throwable: Throwable? = null) {
        record(Level.INFO, tag, message, throwable)
    }

    @JvmStatic
    fun w(tag: String, message: String, throwable: Throwable? = null) {
        record(Level.WARN, tag, message, throwable)
    }

    @JvmStatic
    fun e(tag: String, message: String, throwable: Throwable? = null) {
        record(Level.ERROR, tag, message, throwable)
    }

    /** Records an entry. Always also writes to `android.util.Log` so logcat stays the source of truth. */
    @JvmStatic
    fun record(level: Level, tag: String, message: String, throwable: Throwable? = null) {
        CybRuntime.recordLog(level, tag, message, throwable)
    }
}
