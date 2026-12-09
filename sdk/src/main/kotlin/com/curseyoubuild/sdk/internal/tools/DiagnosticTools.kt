package com.curseyoubuild.sdk.internal.tools

import com.curseyoubuild.protocol.CybError
import com.curseyoubuild.protocol.CybToolException
import com.curseyoubuild.protocol.ToolArgs
import com.curseyoubuild.protocol.ToolCatalog
import com.curseyoubuild.sdk.CybLog
import com.curseyoubuild.sdk.internal.CybInstallation
import com.curseyoubuild.sdk.internal.ToolResult

/** `log.*`, `crash.*`, `stall.*` and `network.*` — the read-only diagnostic recorders. */
internal class DiagnosticTools(private val installation: CybInstallation) {

    fun handle(name: String, args: ToolArgs): ToolResult = when (name) {
        ToolCatalog.Names.LOG_QUERY -> queryLogs(args)
        ToolCatalog.Names.LOG_CLEAR -> clearLogs()
        ToolCatalog.Names.CRASH_LIST -> listCrashes(args)
        ToolCatalog.Names.STALL_LIST -> listStalls(args)
        ToolCatalog.Names.NETWORK_LIST -> listNetwork(args)
        else -> throw CybToolException(CybError.UNKNOWN_TOOL, "unhandled diagnostic tool '$name'")
    }

    private fun queryLogs(args: ToolArgs): ToolResult {
        val minLevel = args.string("min_level")?.let { severityOf(it) }
        val entries = installation.logs.query(
            sinceSeq = args.long("since_seq", 0L).takeIf { it > 0 },
            minSeverity = minLevel,
            tag = args.string("tag"),
            contains = args.string("contains"),
            limit = args.int("limit", 200).coerceIn(1, 2000),
        )
        return ToolResult(
            linkedMapOf(
                "count" to entries.size,
                "entries" to entries.map { it.toJson() },
                "last_seq" to installation.logs.lastSeq(),
                "buffered" to installation.logs.size(),
                "dropped" to installation.logs.droppedCount(),
            ),
        )
    }

    private fun clearLogs(): ToolResult {
        val dropped = installation.logs.size()
        installation.logs.clear()
        return ToolResult(linkedMapOf("cleared" to dropped, "last_seq" to installation.logs.lastSeq()))
    }

    private fun listCrashes(args: ToolArgs): ToolResult {
        val includeStackTrace = args.bool("include_stacktrace", true)
        val records = installation.crashes.list(
            limit = args.int("limit", 20).coerceIn(1, 100),
            includeStackTrace = includeStackTrace,
        )
        return ToolResult(
            linkedMapOf(
                "count" to installation.crashes.count(),
                "crashes" to records.map { it.toJson(includeStackTrace) },
            ),
        )
    }

    private fun listStalls(args: ToolArgs): ToolResult {
        val records = installation.stalls.list(args.int("limit", 20).coerceIn(1, 100))
        return ToolResult(
            linkedMapOf(
                "count" to installation.stalls.count(),
                "stalls" to records.map { it.toJson() },
                "watchdog_enabled" to installation.config.recordStalls,
            ),
        )
    }

    private fun listNetwork(args: ToolArgs): ToolResult {
        val records = installation.network.query(
            sinceSeq = args.long("since_seq", 0L).takeIf { it > 0 },
            urlContains = args.string("url_contains"),
            onlyFailures = args.bool("only_failures", false),
            limit = args.int("limit", 50).coerceIn(1, 500),
        )
        return ToolResult(
            linkedMapOf(
                "count" to installation.network.count(),
                "calls" to records.map { it.toJson() },
                "note" to "only calls reported through CybNetwork are recorded",
            ),
        )
    }

    private fun severityOf(name: String): Int =
        CybLog.Level.entries.firstOrNull { it.wire.equals(name, ignoreCase = true) }?.severity
            ?: throw CybToolException(
                CybError.INVALID_ARGS,
                "argument 'min_level': '$name' is not one of " +
                    CybLog.Level.entries.joinToString(", ") { it.wire },
            )
}
