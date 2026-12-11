package com.curseyoubuild.sdk.internal

import com.curseyoubuild.protocol.CybError
import com.curseyoubuild.protocol.CybToolException
import com.curseyoubuild.protocol.ToolArgs
import com.curseyoubuild.protocol.ToolCatalog
import com.curseyoubuild.sdk.internal.tools.AppTools
import com.curseyoubuild.sdk.internal.tools.CheckTools
import com.curseyoubuild.sdk.internal.tools.DataTools
import com.curseyoubuild.sdk.internal.tools.DiagnosticTools
import com.curseyoubuild.sdk.internal.tools.InputTools
import com.curseyoubuild.sdk.internal.tools.UiTools

/** Result of one tool call: machine-readable data plus optional image content blocks. */
internal class ToolResult(
    val data: Map<String, Any?>,
    val images: List<Map<String, Any?>> = emptyList(),
    val text: String? = null,
)

/**
 * Transport-independent entry point for tool calls.
 *
 * Both surfaces (MCP's `tools/call` and the REST alias) funnel through [dispatch], so behaviour,
 * validation and error codes cannot drift between them — and a future AIDL transport would only
 * need to call the same method.
 */
internal class CybToolDispatcher(private val installation: CybInstallation) {

    private val appTools = AppTools(installation)
    private val uiTools = UiTools(installation)
    private val inputTools = InputTools(installation)
    private val diagnostics = DiagnosticTools(installation)
    private val dataTools = DataTools(installation)
    private val checkTools = CheckTools(installation)

    fun dispatch(name: String, rawArgs: Map<String, Any?>): ToolResult {
        if (ToolCatalog.find(name) == null) {
            throw CybToolException(
                CybError.UNKNOWN_TOOL,
                "unknown tool '$name'; call tools/list for the catalog",
            )
        }
        val args = ToolArgs.of(rawArgs)

        return when {
            name == ToolCatalog.Names.HEALTH -> health()
            name == ToolCatalog.Names.AUTH_WHOAMI -> whoami()
            name == ToolCatalog.Names.RESET -> reset(args)
            name.startsWith("app.") -> appTools.handle(name, args)
            name.startsWith("ui.") -> uiTools.handle(name, args)
            name.startsWith("input.") || name == ToolCatalog.Names.WAIT_FOR -> inputTools.handle(name, args)
            name.startsWith("log.") || name.startsWith("crash.") ||
                name.startsWith("stall.") || name.startsWith("network.") -> diagnostics.handle(name, args)
            name.startsWith("prefs.") || name.startsWith("db.") || name.startsWith("files.") ->
                dataTools.handle(name, args)
            name.startsWith("checks.") -> checkTools.handle(name, args)
            else -> throw CybToolException(CybError.UNKNOWN_TOOL, "tool '$name' has no handler")
        }
    }

    private fun health(): ToolResult = ToolResult(
        linkedMapOf(
            "ok" to true,
            "service" to "curseyoubuild",
            "protocol" to com.curseyoubuild.protocol.CybProtocol.VERSION,
            "package" to installation.packageName,
            "port" to installation.boundPort,
            "paired" to installation.tokens.isPaired(),
            "tools" to ToolCatalog.ALL.size,
            "uptime_ms" to (System.currentTimeMillis() - installation.startedAtMs),
            "counts" to linkedMapOf(
                "logs" to installation.logs.size(),
                "crashes" to installation.crashes.count(),
                "stalls" to installation.stalls.count(),
                "network" to installation.network.count(),
            ),
        ),
    )

    /** Reports which credential the caller is using — handy for clients that support both modes. */
    private fun whoami(): ToolResult = ToolResult(
        linkedMapOf(
            "keyId" to installation.tokens.pairedKeyId(),
            "authMode" to installation.authMode,
            "paired" to installation.tokens.isPaired(),
        ),
    )

    private fun reset(args: ToolArgs): ToolResult {
        val logs = args.bool("logs", true)
        val crashes = args.bool("crashes", true)
        val stalls = args.bool("stalls", true)
        val network = args.bool("network", true)

        if (logs) installation.logs.clear()
        if (crashes) installation.crashes.clear()
        if (stalls) installation.stalls.clear()
        if (network) installation.network.clear()

        return ToolResult(
            linkedMapOf(
                "cleared" to linkedMapOf(
                    "logs" to logs,
                    "crashes" to crashes,
                    "stalls" to stalls,
                    "network" to network,
                ),
            ),
        )
    }
}
