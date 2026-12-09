package com.curseyoubuild.sdk.internal.tools

import com.curseyoubuild.protocol.CybError
import com.curseyoubuild.protocol.CybToolException
import com.curseyoubuild.protocol.ToolArgs
import com.curseyoubuild.protocol.ToolCatalog
import com.curseyoubuild.sdk.CybCheck
import com.curseyoubuild.sdk.CybLog
import com.curseyoubuild.sdk.internal.CheckRegistry
import com.curseyoubuild.sdk.internal.CybInstallation
import com.curseyoubuild.sdk.internal.MainThread
import com.curseyoubuild.sdk.internal.ToolResult

/**
 * `checks.list` / `checks.run`.
 *
 * This is the intended "did my change break anything?" entry point: one call runs the generic
 * health assertions plus every check registered by the host app, and reports pass/fail per check.
 */
internal class CheckTools(private val installation: CybInstallation) {

    fun handle(name: String, args: ToolArgs): ToolResult = when (name) {
        ToolCatalog.Names.CHECKS_LIST -> list()
        ToolCatalog.Names.CHECKS_RUN -> run(args)
        else -> throw CybToolException(CybError.UNKNOWN_TOOL, "unhandled checks tool '$name'")
    }

    private fun list(): ToolResult {
        val builtIn = builtInChecks().map {
            linkedMapOf<String, Any?>("name" to it.name, "description" to it.description, "source" to "builtin")
        }
        val custom = CheckRegistry.definitions().map {
            linkedMapOf<String, Any?>("name" to it.name, "description" to it.description, "source" to "app")
        }
        val all = builtIn + custom
        return ToolResult(linkedMapOf("count" to all.size, "checks" to all))
    }

    private fun run(args: ToolArgs): ToolResult {
        val requested = args.stringList("checks")
        val failFast = args.bool("fail_fast", false)

        val available = builtInChecks().associateBy { it.name } +
            CheckRegistry.definitions().associate { it.name to Check(it.name, it.description, "app", it.block) }

        val unknown = requested?.filterNot { available.containsKey(it) }.orEmpty()
        if (unknown.isNotEmpty()) {
            throw CybToolException(
                CybError.INVALID_ARGS,
                "unknown checks: ${unknown.joinToString(", ")}; available: ${available.keys.joinToString(", ")}",
            )
        }

        val selected = requested?.mapNotNull { available[it] } ?: available.values.toList()
        val results = ArrayList<Map<String, Any?>>(selected.size)
        val started = System.currentTimeMillis()

        for (check in selected) {
            val outcome = runCatching { check.execute() }.getOrElse { error ->
                CybCheck.Result(
                    passed = false,
                    message = "check threw ${error.javaClass.simpleName}: ${error.message}",
                )
            }
            val entry = linkedMapOf<String, Any?>(
                "name" to check.name,
                "source" to check.source,
                "passed" to outcome.passed,
            )
            outcome.message?.let { entry["message"] = it }
            outcome.details?.let { entry["details"] = it }
            results.add(entry)
            if (!outcome.passed && failFast) break
        }

        val failed = results.count { it["passed"] == false }
        val data = linkedMapOf<String, Any?>(
            "passed" to (failed == 0),
            "run" to results.size,
            "failed" to failed,
            "elapsed_ms" to (System.currentTimeMillis() - started),
            "results" to results,
        )
        if (failed > 0) {
            data["hint"] = "call `app.state` and `log.query` to inspect what broke"
        }
        return ToolResult(data)
    }

    // ---- built-in checks -------------------------------------------------

    private inner class Check(
        val name: String,
        val description: String,
        val source: String,
        val block: (CybCheck.Scope) -> CybCheck.Result,
    ) {
        fun execute(): CybCheck.Result = block(CybCheck.Scope(installation.context))
    }

    private fun builtInChecks(): List<Check> = listOf(
        Check("no_crashes", "No uncaught exception was recorded since the app started", "builtin") {
            val count = installation.crashes.count()
            if (count == 0) {
                CybCheck.pass()
            } else {
                val last = installation.crashes.list(limit = 1, includeStackTrace = false).firstOrNull()
                CybCheck.fail(
                    "$count crash(es) recorded",
                    mapOf(
                        "count" to count,
                        "last_type" to last?.exceptionClass,
                        "last_message" to last?.message,
                    ),
                )
            }
        },
        Check("no_stalls", "The main thread never froze for longer than the watchdog threshold", "builtin") {
            val count = installation.stalls.count()
            if (count == 0) {
                CybCheck.pass()
            } else {
                val last = installation.stalls.list(1).firstOrNull()
                CybCheck.fail("$count stall(s) recorded", mapOf("count" to count, "last_ms" to last?.durationMs))
            }
        },
        Check("main_thread_responsive", "The main thread answers a posted task within 1.5s", "builtin") {
            try {
                MainThread.run(timeoutMs = 1500) { Unit }
                CybCheck.pass()
            } catch (e: CybToolException) {
                CybCheck.fail(e.message ?: "main thread is blocked")
            }
        },
        Check("no_error_logs", "No log entry at ERROR level was written", "builtin") {
            val errors = installation.logs.query(minSeverity = CybLog.Level.ERROR.severity, limit = 20)
            if (errors.isEmpty()) {
                CybCheck.pass()
            } else {
                CybCheck.fail(
                    "${errors.size} error log(s)",
                    mapOf("samples" to errors.take(5).map { "${it.tag}: ${it.message}" }),
                )
            }
        },
        Check("app_foreground", "The app has a resumed activity", "builtin") {
            if (installation.activities.isForeground()) {
                CybCheck.pass(installation.activities.currentScreen())
            } else {
                CybCheck.fail("the app is in the background")
            }
        },
        Check("no_failed_network", "Every recorded HTTP call returned a 2xx/3xx status", "builtin") {
            val failures = installation.network.query(onlyFailures = true, limit = 20)
            if (failures.isEmpty()) {
                CybCheck.pass()
            } else {
                CybCheck.fail(
                    "${failures.size} failing call(s)",
                    mapOf(
                        "samples" to failures.take(5).map {
                            "${it.method} ${it.url} -> ${it.statusCode ?: it.error}"
                        },
                    ),
                )
            }
        },
    )
}
