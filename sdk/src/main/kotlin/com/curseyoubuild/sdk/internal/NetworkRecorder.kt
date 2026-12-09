package com.curseyoubuild.sdk.internal

/**
 * Fixed-capacity ring buffer of outbound HTTP calls.
 *
 * Entries come from [com.curseyoubuild.sdk.CybNetwork] — either the bundled OkHttp interceptor or
 * manual reporting — because the SDK cannot hook the host's HTTP stack by itself.
 */
internal class NetworkRecorder(private val capacity: Int = 200) {

    data class Record(
        val seq: Long,
        val timestampMs: Long,
        val method: String,
        val url: String,
        val statusCode: Int?,
        val durationMs: Long,
        val requestBytes: Long?,
        val responseBytes: Long?,
        val error: String?,
    ) {
        fun isFailure(): Boolean = error != null || statusCode == null || statusCode >= 400

        fun toJson(): Map<String, Any?> = linkedMapOf(
            "seq" to seq,
            "time" to timestampMs,
            "method" to method,
            "url" to url,
            "status" to statusCode,
            "duration_ms" to durationMs,
            "request_bytes" to requestBytes,
            "response_bytes" to responseBytes,
            "error" to error,
        )
    }

    private val lock = Any()
    private val records = ArrayDeque<Record>()
    private var nextSeq = 1L

    fun record(
        method: String,
        url: String,
        statusCode: Int?,
        durationMs: Long,
        requestBytes: Long? = null,
        responseBytes: Long? = null,
        error: String? = null,
    ): Record = synchronized(lock) {
        val stored = Record(
            seq = nextSeq,
            timestampMs = System.currentTimeMillis(),
            method = method.uppercase(),
            url = url,
            statusCode = statusCode,
            durationMs = durationMs,
            requestBytes = requestBytes,
            responseBytes = responseBytes,
            error = error,
        )
        nextSeq += 1
        records.addLast(stored)
        while (records.size > capacity) records.removeFirst()
        stored
    }

    fun query(
        sinceSeq: Long? = null,
        urlContains: String? = null,
        onlyFailures: Boolean = false,
        limit: Int = 50,
    ): List<Record> {
        val needle = urlContains?.lowercase()
        synchronized(lock) {
            val matches = ArrayList<Record>()
            for (record in records) {
                if (sinceSeq != null && record.seq <= sinceSeq) continue
                if (needle != null && !record.url.lowercase().contains(needle)) continue
                if (onlyFailures && !record.isFailure()) continue
                matches.add(record)
            }
            return if (matches.size > limit) matches.subList(matches.size - limit, matches.size).toList() else matches
        }
    }

    fun count(): Int = synchronized(lock) { records.size }

    fun clear() {
        synchronized(lock) { records.clear() }
    }
}
