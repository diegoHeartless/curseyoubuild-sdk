package com.curseyoubuild.sdk

import android.content.Context
import com.curseyoubuild.sdk.internal.CheckRegistry
import com.curseyoubuild.sdk.internal.CybRuntime

/**
 * Host-defined verification checks, run through the `checks.run` tool.
 *
 * The SDK ships a few generic checks (no crashes, no stalls, responsive main thread…). Anything
 * domain-specific — "the cart total is non-zero", "the token was refreshed" — belongs to the app,
 * so it can be registered once at startup and then asserted by the agent:
 *
 * ```kotlin
 * CybCheck.register("cart_not_empty", "The cart must contain at least one item") {
 *     if (CartRepository.items.isEmpty()) CybCheck.fail("cart is empty") else CybCheck.pass()
 * }
 * ```
 *
 * Registration is cheap and the checks are only executed on demand, so it is safe to keep this in
 * `debug` source sets next to the SDK dependency.
 */
object CybCheck {

    /** Outcome of one check. */
    class Result(
        val passed: Boolean,
        val message: String? = null,
        val details: Map<String, Any?>? = null,
    )

    /** Read-only view of the app the check runs against. */
    class Scope internal constructor(private val appContext: Context) {

        val context: Context get() = appContext

        /** Activity class name the app is showing, if any. */
        val screen: String? get() = CybRuntime.screen()

        val isForeground: Boolean get() = CybRuntime.isForeground()

        fun crashCount(): Int = CybRuntime.crashCount()

        fun stallCount(): Int = CybRuntime.stallCount()

        fun networkFailureCount(): Int = CybRuntime.networkFailureCount()

        /** Number of buffered log entries at or above [minLevel] (`verbose`…`error`). */
        fun logCount(minLevel: String = "warn"): Int = CybRuntime.logCount(minLevel)

        fun mainThreadResponsive(timeoutMs: Long = 1500): Boolean = CybRuntime.mainThreadResponsive(timeoutMs)

        fun log(tag: String, message: String) = CybLog.i(tag, message)
    }

    fun pass(message: String? = null, details: Map<String, Any?>? = null): Result =
        Result(passed = true, message = message, details = details)

    fun fail(message: String, details: Map<String, Any?>? = null): Result =
        Result(passed = false, message = message, details = details)

    fun assert(condition: Boolean, message: String): Result =
        if (condition) pass() else fail(message)

    /**
     * Registers a check, replacing any check with the same name.
     *
     * @return true when the SDK is installed and the check will actually run.
     */
    @JvmStatic
    fun register(name: String, description: String, block: (Scope) -> Result): Boolean {
        if (name.isBlank()) throw IllegalArgumentException("check name must not be blank")
        return CheckRegistry.register(name, description, block)
    }

    @JvmStatic
    fun unregister(name: String): Boolean = CheckRegistry.unregister(name)

    /** Names of all registered custom checks. */
    @JvmStatic
    fun names(): List<String> = CheckRegistry.names()
}
