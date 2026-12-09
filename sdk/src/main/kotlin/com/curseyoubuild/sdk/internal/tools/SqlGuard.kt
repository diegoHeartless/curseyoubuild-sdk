package com.curseyoubuild.sdk.internal.tools

import com.curseyoubuild.protocol.CybError
import com.curseyoubuild.protocol.CybToolException

/**
 * Rejects anything but a single read-only statement.
 *
 * The SDK is a verification tool, not a query console: an agent that can `DELETE FROM users` on a
 * debug build will eventually do it on someone's device. Only `SELECT`, `PRAGMA` (read-only names)
 * and `WITH … SELECT` are allowed, and only one statement per call.
 */
internal object SqlGuard {

    private val WRITE_KEYWORDS = listOf(
        "insert", "update", "delete", "replace", "drop", "alter", "create", "truncate",
        "attach", "detach", "vacuum", "reindex", "pragma writable_schema", "begin", "commit",
        "rollback", "savepoint", "release",
    )

    private val ALLOWED_PRAGMAS = setOf(
        "table_info", "table_xinfo", "index_list", "index_info", "index_xinfo",
        "foreign_key_list", "foreign_key_check", "database_list", "compile_options",
        "integrity_check", "quick_check", "user_version", "schema_version", "page_count",
        "page_size", "encoding", "collation_list", "function_list", "module_list",
    )

    fun validate(sql: String): String {
        val trimmed = sql.trim().trimEnd(';').trim()
        if (trimmed.isEmpty()) {
            throw CybToolException(CybError.INVALID_ARGS, "`sql` is empty")
        }
        if (trimmed.contains(';')) {
            throw CybToolException(CybError.FORBIDDEN, "only a single statement is allowed")
        }
        if (trimmed.contains("--") || trimmed.contains("/*")) {
            throw CybToolException(CybError.FORBIDDEN, "SQL comments are not allowed")
        }

        val lower = trimmed.lowercase()
        val keyword = lower.substringBefore(' ').substringBefore('(').trim()

        if (keyword == "pragma") {
            val pragma = lower.removePrefix("pragma").trim().substringBefore('(').substringBefore('=').trim()
            if (pragma.isEmpty() || pragma !in ALLOWED_PRAGMAS) {
                throw CybToolException(
                    CybError.FORBIDDEN,
                    "PRAGMA '$pragma' is not allowed in read-only mode",
                )
            }
        } else if (keyword !in setOf("select", "with", "explain")) {
            throw CybToolException(
                CybError.FORBIDDEN,
                "only SELECT, WITH and read-only PRAGMA statements are allowed, got '${keyword.uppercase()}'",
            )
        }

        for (banned in WRITE_KEYWORDS) {
            if (banned.contains(' ')) {
                if (lower.contains(banned)) {
                    throw CybToolException(CybError.FORBIDDEN, "statement contains a write operation ($banned)")
                }
            } else if (Regex("\\b$banned\\b").containsMatchIn(lower)) {
                throw CybToolException(CybError.FORBIDDEN, "statement contains a write operation ($banned)")
            }
        }

        return trimmed
    }

    /** Wraps the statement so an unbounded SELECT cannot exhaust memory. */
    fun withLimit(sql: String, limit: Int): String = "SELECT * FROM ($sql) LIMIT ${limit.coerceIn(1, 1000)}"
}
