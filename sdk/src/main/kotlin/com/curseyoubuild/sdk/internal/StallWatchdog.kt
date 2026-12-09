package com.curseyoubuild.sdk.internal

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Detects main-thread stalls (the predecessors of an ANR).
 *
 * A monitor thread posts a no-op to the main looper every [intervalMs]. If the main thread does not
 * run it within [thresholdMs], the main thread is blocked, and we record its stack trace once per
 * stall. Recording resumes after the main thread becomes responsive again.
 */
internal class StallWatchdog(
    private val thresholdMs: Long = 2500,
    private val intervalMs: Long = 500,
    private val capacity: Int = 20,
) {

    data class Record(
        val seq: Long,
        val timestampMs: Long,
        val durationMs: Long,
        val stackTrace: String,
    ) {
        fun toJson(): Map<String, Any?> = linkedMapOf(
            "seq" to seq,
            "time" to timestampMs,
            "duration_ms" to durationMs,
            "stacktrace" to stackTrace,
        )
    }

    private val handler by lazy { Handler(Looper.getMainLooper()) }
    private val running = AtomicBoolean(false)
    private val lock = Any()
    private val records = ArrayDeque<Record>()
    private var nextSeq = 1L
    private var responseAtMs = 0L
    private var stallOpen = false
    private var monitor: Thread? = null

    fun start() {
        if (!running.compareAndSet(false, true)) return
        responseAtMs = SystemClock.uptimeMillis()
        val thread = Thread({ loop() }, "cyb-stall-watchdog")
        thread.isDaemon = true
        monitor = thread
        thread.start()
    }

    fun stop() {
        if (!running.compareAndSet(true, false)) return
        monitor?.interrupt()
        monitor = null
    }

    fun list(limit: Int): List<Record> = synchronized(lock) {
        records.toList().takeLast(limit.coerceIn(0, records.size)).reversed()
    }

    fun count(): Int = synchronized(lock) { records.size }

    fun clear() {
        synchronized(lock) { records.clear() }
    }

    private fun loop() {
        while (running.get()) {
            val posted = handler.post {
                synchronized(lock) {
                    responseAtMs = SystemClock.uptimeMillis()
                    stallOpen = false
                }
            }
            if (!posted) return

            try {
                Thread.sleep(intervalMs)
            } catch (_: InterruptedException) {
                return
            }

            val now = SystemClock.uptimeMillis()
            val blockedFor = synchronized(lock) {
                if (stallOpen) 0L else now - responseAtMs
            }
            if (blockedFor >= thresholdMs) {
                recordStall(blockedFor)
            }
        }
    }

    private fun recordStall(durationMs: Long) {
        val stack = mainThreadStack()
        synchronized(lock) {
            if (stallOpen) return
            stallOpen = true
            val record = Record(
                seq = nextSeq,
                timestampMs = System.currentTimeMillis(),
                durationMs = durationMs,
                stackTrace = stack,
            )
            nextSeq += 1
            records.addLast(record)
            while (records.size > capacity) records.removeFirst()
        }
    }

    private fun mainThreadStack(): String {
        val main = Looper.getMainLooper().thread
        return main.stackTrace.joinToString("\n") { "\tat $it" }
    }
}
