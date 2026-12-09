package com.curseyoubuild.sdk.internal

import android.os.Handler
import android.os.Looper
import com.curseyoubuild.protocol.CybError
import com.curseyoubuild.protocol.CybToolException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Runs work on the main thread and waits for it.
 *
 * Every UI query in the SDK goes through here: view hierarchies and Compose semantics may only be
 * touched from the main thread, while tool calls arrive on the HTTP worker threads.
 */
internal object MainThread {

    const val DEFAULT_TIMEOUT_MS = 5000L

    private val handler by lazy { Handler(Looper.getMainLooper()) }

    fun isMainThread(): Boolean = Looper.myLooper() == Looper.getMainLooper()

    /** Executes [block] on the main thread, or inline when already there. */
    fun <T> run(timeoutMs: Long = DEFAULT_TIMEOUT_MS, block: () -> T): T {
        if (isMainThread()) return block()

        val latch = CountDownLatch(1)
        val result = AtomicReference<T?>()
        val failure = AtomicReference<Throwable?>()
        val posted = handler.post {
            try {
                result.set(block())
            } catch (t: Throwable) {
                failure.set(t)
            } finally {
                latch.countDown()
            }
        }
        if (!posted) throw CybToolException(CybError.TOOL_FAILED, "main thread is shutting down")

        if (!latch.await(timeoutMs, TimeUnit.MILLISECONDS)) {
            throw CybToolException(
                CybError.TIMEOUT,
                "main thread did not respond within ${timeoutMs}ms — it is probably blocked",
            )
        }
        failure.get()?.let { throw it }
        @Suppress("UNCHECKED_CAST")
        return result.get() as T
    }

    /** Posts [block] without waiting. */
    fun post(block: () -> Unit) {
        if (isMainThread()) block() else handler.post(block)
    }

    /** Posts [block] after [delayMs]. */
    fun postDelayed(delayMs: Long, block: () -> Unit) {
        handler.postDelayed(block, delayMs)
    }

    fun stackTraceOfCurrentThread(): String = Thread.currentThread().stackTrace.joinToString("\n") { "\tat $it" }
}
