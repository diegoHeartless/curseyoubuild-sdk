package com.curseyoubuild.sdk.internal

import com.curseyoubuild.sdk.CybLog

/** One buffered log line. */
internal data class LogEntry(
    val seq: Long,
    val timestampMs: Long,
    val level: CybLog.Level,
    val tag: String,
    val message: String,
    val throwable: String? = null,
) {
    fun toJson(): Map<String, Any?> {
        val map = LinkedHashMap<String, Any?>(7)
        map["seq"] = seq
        map["time"] = timestampMs
        map["level"] = level.wire
        map["tag"] = tag
        map["message"] = message
        if (throwable != null) map["throwable"] = throwable
        return map
    }
}

/**
 * Fixed-capacity ring buffer of log entries written through [CybLog].
 *
 * Old entries are dropped once [capacity] is reached; [seq] stays monotonic so clients can do
 * incremental reads with `since_seq`.
 */
internal class LogRingBuffer(private val capacity: Int = DEFAULT_CAPACITY) {

    companion object {
        const val DEFAULT_CAPACITY = 5000
        private const val MAX_MESSAGE_CHARS = 8000
        private const val MAX_THROWABLE_CHARS = 16000
    }

    private val lock = Any()
    private val entries = ArrayDeque<LogEntry>(capacity.coerceAtMost(512))
    private var nextSeq = 1L
    private var dropped = 0L

    fun append(level: CybLog.Level, tag: String, message: String, throwable: Throwable?): LogEntry {
        val entry = LogEntry(
            seq = 0,
            timestampMs = System.currentTimeMillis(),
            level = level,
            tag = truncate(tag, 256),
            message = truncate(message, MAX_MESSAGE_CHARS),
            throwable = throwable?.let { truncate(stackTraceToString(it), MAX_THROWABLE_CHARS) },
        )
        synchronized(lock) {
            val stored = entry.copy(seq = nextSeq)
            nextSeq += 1
            entries.addLast(stored)
            while (entries.size > capacity) {
                entries.removeFirst()
                dropped += 1
            }
            return stored
        }
    }

    fun query(
        sinceSeq: Long? = null,
        minSeverity: Int? = null,
        tag: String? = null,
        contains: String? = null,
        limit: Int = 200,
    ): List<LogEntry> {
        val needle = contains?.lowercase()
        synchronized(lock) {
            val matches = ArrayList<LogEntry>(minOf(entries.size, limit.coerceAtLeast(1)))
            for (entry in entries) {
                if (sinceSeq != null && entry.seq <= sinceSeq) continue
                if (minSeverity != null && entry.level.severity < minSeverity) continue
                if (tag != null && entry.tag != tag) continue
                if (needle != null && !matchesContains(entry, needle)) continue
                matches.add(entry)
            }
            return if (matches.size > limit) matches.subList(matches.size - limit, matches.size).toList() else matches
        }
    }

    fun size(): Int = synchronized(lock) { entries.size }

    fun droppedCount(): Long = synchronized(lock) { dropped }

    fun lastSeq(): Long = synchronized(lock) { nextSeq - 1 }

    fun clear() {
        synchronized(lock) {
            entries.clear()
            dropped += 1
        }
    }

    private fun matchesContains(entry: LogEntry, needle: String): Boolean =
        entry.message.lowercase().contains(needle) || entry.tag.lowercase().contains(needle)

    private fun truncate(value: String, max: Int): String =
        if (value.length <= max) value else value.substring(0, max) + "…(truncated)"

    private fun stackTraceToString(throwable: Throwable): String {
        val buffer = java.io.StringWriter()
        throwable.printStackTrace(java.io.PrintWriter(buffer))
        return buffer.toString()
    }
}
