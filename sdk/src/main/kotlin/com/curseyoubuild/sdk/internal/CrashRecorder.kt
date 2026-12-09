package com.curseyoubuild.sdk.internal

import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Captures uncaught exceptions without swallowing them.
 *
 * The previous default handler is always invoked afterwards, so the system still kills the process
 * and the developer still sees the crash in logcat / crash reporting.
 */
internal class CrashRecorder(private val capacity: Int = 20) {

    data class Record(
        val seq: Long,
        val timestampMs: Long,
        val threadName: String,
        val exceptionClass: String,
        val message: String?,
        val stackTrace: String,
    ) {
        fun toJson(includeStackTrace: Boolean): Map<String, Any?> {
            val map = LinkedHashMap<String, Any?>(6)
            map["seq"] = seq
            map["time"] = timestampMs
            map["time_iso"] = (ISO.get() ?: fallbackFormat()).format(Date(timestampMs))
            map["thread"] = threadName
            map["type"] = exceptionClass
            map["message"] = message
            if (includeStackTrace) map["stacktrace"] = stackTrace
            return map
        }

        private companion object {
            fun fallbackFormat(): SimpleDateFormat =
                SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSSZ", Locale.US)

            val ISO = object : ThreadLocal<SimpleDateFormat>() {
                override fun initialValue(): SimpleDateFormat =
                    SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSSZ", Locale.US)
            }
        }
    }

    private val lock = Any()
    private val records = ArrayDeque<Record>()
    private var nextSeq = 1L
    private var installed = false

    fun install() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        if (previous is RecordingHandler) return
        synchronized(lock) {
            if (installed) return
            installed = true
        }
        Thread.setDefaultUncaughtExceptionHandler(RecordingHandler(previous))
    }

    fun record(thread: Thread, throwable: Throwable): Record {
        val record = Record(
            seq = 0,
            timestampMs = System.currentTimeMillis(),
            threadName = thread.name,
            exceptionClass = throwable.javaClass.name,
            message = throwable.message,
            stackTrace = format(throwable),
        )
        synchronized(lock) {
            val stored = record.copy(seq = nextSeq)
            nextSeq += 1
            records.addLast(stored)
            while (records.size > capacity) records.removeFirst()
            return stored
        }
    }

    fun list(limit: Int, includeStackTrace: Boolean): List<Record> = synchronized(lock) {
        val snapshot = records.toList().takeLast(limit.coerceAtLeast(0).coerceAtMost(records.size))
        snapshot.reversed()
    }

    fun count(): Int = synchronized(lock) { records.size }

    fun clear() {
        synchronized(lock) { records.clear() }
    }

    private fun format(throwable: Throwable): String {
        val writer = StringWriter()
        throwable.printStackTrace(PrintWriter(writer))
        val text = writer.toString()
        return if (text.length > 20000) text.substring(0, 20000) + "…(truncated)" else text
    }

    private inner class RecordingHandler(
        private val previous: Thread.UncaughtExceptionHandler?,
    ) : Thread.UncaughtExceptionHandler {

        override fun uncaughtException(thread: Thread, throwable: Throwable) {
            runCatching {
                record(thread, throwable)
                CybRuntime.recordLog(
                    com.curseyoubuild.sdk.CybLog.Level.ERROR,
                    "crash",
                    "uncaught exception on ${thread.name}: ${throwable.javaClass.name}: ${throwable.message}",
                )
            }
            previous?.uncaughtException(thread, throwable)
        }
    }
}
