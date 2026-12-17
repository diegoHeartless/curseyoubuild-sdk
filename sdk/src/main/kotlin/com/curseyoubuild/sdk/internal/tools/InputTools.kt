package com.curseyoubuild.sdk.internal.tools

import android.app.Activity
import android.view.View
import com.curseyoubuild.protocol.CybError
import com.curseyoubuild.protocol.CybToolException
import com.curseyoubuild.protocol.ToolArgs
import com.curseyoubuild.protocol.ToolCatalog
import com.curseyoubuild.sdk.internal.CybInstallation
import com.curseyoubuild.sdk.internal.LogEntry
import com.curseyoubuild.sdk.internal.MainThread
import com.curseyoubuild.sdk.internal.ToolResult
import com.curseyoubuild.sdk.internal.ui.InputDriver
import com.curseyoubuild.sdk.internal.ui.NodeItem
import com.curseyoubuild.sdk.internal.ui.Selector
import com.curseyoubuild.sdk.internal.ui.ViewTree

/** `input.*` and `wait.for`: everything that changes app state. */
internal class InputTools(private val installation: CybInstallation) {

    fun handle(name: String, args: ToolArgs): ToolResult = when (name) {
        ToolCatalog.Names.INPUT_TAP -> tap(args)
        ToolCatalog.Names.INPUT_TYPE -> type(args)
        ToolCatalog.Names.INPUT_KEY -> key(args)
        ToolCatalog.Names.WAIT_FOR -> waitFor(args)
        else -> throw CybToolException(CybError.UNKNOWN_TOOL, "unhandled input tool '$name'")
    }

    private fun tap(args: ToolArgs): ToolResult {
        val selector = Selector.from(args.objectArg("selector"))
        val longPress = args.bool("long_press", false)
        val durationMs = args.long("duration_ms", 600L)

        if (selector == null) {
            val x = args.double("x") ?: throw args.invalid("x", "provide `selector` or `x` and `y`")
            val y = args.double("y") ?: throw args.invalid("y", "provide `selector` or `x` and `y`")
            val activity = Tools.requireActivity(installation)
            MainThread.run { InputDriver.tap(activity, x.toFloat(), y.toFloat(), longPress, durationMs) }
            settle(args)
            return ToolResult(
                linkedMapOf("tapped" to "screen", "x" to x, "y" to y, "screen" to installation.activities.currentScreen()),
            )
        }

        val activity = Tools.requireActivity(installation)
        val target = MainThread.run { resolve(activity, selector) }
        MainThread.run {
            val view = target.view
            if (view != null) {
                InputDriver.tapView(activity, view, longPress, durationMs)
            } else {
                // Compose nodes have no View: tap their semantics bounds center.
                InputDriver.tap(
                    activity,
                    target.node.centerX.toFloat(),
                    target.node.centerY.toFloat(),
                    longPress,
                    durationMs,
                )
            }
        }
        settle(args)
        return ToolResult(
            linkedMapOf(
                "tapped" to (target.node.id ?: target.node.text ?: target.node.contentDescription
                    ?: target.node.className ?: target.node.source),
                "selector" to selector.describe(),
                "screen" to installation.activities.currentScreen(),
            ),
        )
    }

    private fun type(args: ToolArgs): ToolResult {
        val text = args.requiredString("text")
        val selector = Selector.from(args.objectArg("selector"))
        val clear = args.bool("clear", false)
        val submit = args.bool("submit", false)
        val activity = Tools.requireActivity(installation)

        val target: NodeItem? = if (selector != null) {
            MainThread.run { resolve(activity, selector) }
        } else {
            null
        }

        val how = MainThread.run {
            if (target != null) {
                val view = target.view
                if (view != null) {
                    InputDriver.tapView(activity, view, longPress = false, durationMs = 0)
                } else {
                    InputDriver.tap(
                        activity,
                        target.node.centerX.toFloat(),
                        target.node.centerY.toFloat(),
                        longPress = false,
                        durationMs = 0,
                    )
                }
            }
            InputDriver.typeText(activity, target?.view, text, clear, submit)
        }
        settle(args)
        return ToolResult(
            linkedMapOf(
                "typed" to text.length,
                "via" to how,
                "cleared" to clear,
                "submitted" to submit,
            ),
        )
    }

    private fun key(args: ToolArgs): ToolResult {
        val key = args.requiredString("key")
        val activity = Tools.requireActivity(installation)
        MainThread.run { InputDriver.pressKey(activity, key) }
        settle(args)
        return ToolResult(
            linkedMapOf("pressed" to key, "screen" to installation.activities.currentScreen()),
        )
    }

    private fun waitFor(args: ToolArgs): ToolResult {
        val kind = args.enum("kind", "activity", "text", "selector", "log", "idle")
            ?: throw args.missing("kind")
        val timeoutMs = args.int("timeout_ms", 30_000).coerceIn(100, 60_000).toLong()
        val pollMs = args.int("poll_ms", 200).coerceIn(50, 5_000).toLong()
        val value = args.string("value")
        val selector = Selector.from(args.objectArg("selector"))

        if (kind == "selector" && selector == null) throw args.missing("selector")
        if ((kind == "activity" || kind == "text" || kind == "log") && value.isNullOrBlank()) {
            throw args.missing("value")
        }

        val deadline = System.currentTimeMillis() + timeoutMs
        val logStartSeq = installation.logs.lastSeq()
        val startedAt = System.currentTimeMillis()
        var attempts = 0
        var lastObserved: String? = null

        while (true) {
            attempts += 1
            val satisfied = when (kind) {
                "activity" -> {
                    val screen = installation.activities.currentScreen()
                    lastObserved = screen
                    screen != null && (screen == value || screen.substringAfterLast('.').equals(value, ignoreCase = true))
                }

                "text" -> {
                    val activity = installation.activities.currentActivity()
                    val treeText = activity?.let { a ->
                        runCatching { MainThread.run { ViewTree.collect(a).any { it.node.text?.contains(value!!, true) == true } } }
                            .getOrDefault(false)
                    } ?: false
                    lastObserved = if (treeText) value else "text not found"
                    treeText
                }

                "selector" -> {
                    val activity = installation.activities.currentActivity()
                    val found = activity?.let { a ->
                        runCatching { MainThread.run { ViewTree.findAll(a, selector!!, 1).isNotEmpty() } }.getOrDefault(false)
                    } ?: false
                    lastObserved = if (found) selector!!.describe() else "no match"
                    found
                }

                "log" -> {
                    val hit: List<LogEntry> = installation.logs.query(sinceSeq = logStartSeq, contains = value!!, limit = 1)
                    lastObserved = if (hit.isEmpty()) "no log line yet" else hit.first().message
                    hit.isNotEmpty()
                }

                "idle" -> {
                    val idle = runCatching {
                        MainThread.run(timeoutMs = 1000) { Unit }
                    }
                    val ok = idle.isSuccess
                    lastObserved = if (ok) "idle" else "main thread busy"
                    ok
                }

                else -> false
            }

            if (satisfied) {
                return ToolResult(
                    linkedMapOf(
                        "waited_for" to kind,
                        "value" to value,
                        "elapsed_ms" to (System.currentTimeMillis() - startedAt),
                        "attempts" to attempts,
                    ),
                )
            }
            if (System.currentTimeMillis() >= deadline) {
                throw CybToolException(
                    CybError.TIMEOUT,
                    "waited ${timeoutMs}ms for $kind" + (value?.let { " '$it'" } ?: "") +
                        "; last observation: ${lastObserved ?: "nothing"}",
                )
            }
            Thread.sleep(pollMs)
        }
    }

    /**
     * Resolves a selector to one live node; the caller runs this on the main thread.
     *
     * View nodes carry the [View] itself; Compose nodes have none and are driven through their
     * semantics bounds center instead.
     */
    private fun resolve(activity: Activity, selector: Selector): NodeItem {
        val matches = ViewTree.findAll(activity, selector, MAX_MATCHES)
        if (matches.isEmpty()) {
            val hint = runCatching {
                ViewTree.collect(activity).mapNotNull {
                    it.node.id ?: it.node.text
                }.distinct().take(10)
            }.getOrDefault(emptyList())
            throw CybToolException(
                CybError.NOT_FOUND,
                "no widget matches ${selector.describe()}" +
                    if (hint.isEmpty()) "" else "; visible targets: ${hint.joinToString(", ")}",
            )
        }
        val item = matches.getOrNull(selector.index) ?: matches.first()
        if (item.view == null && !item.node.hasBounds) {
            throw CybToolException(
                CybError.NOT_SUPPORTED,
                "${selector.describe()} matched a hidden or zero-size Compose node; nothing to tap",
            )
        }
        return item
    }

    /** Gives the UI a chance to react so the next tool call sees a settled screen. */
    private fun settle(args: ToolArgs) {
        val waitMs = args.int("settle_ms", 250).coerceIn(0, 5_000).toLong()
        if (waitMs > 0) Thread.sleep(waitMs)
    }

    private companion object {
        const val MAX_MATCHES = 50
    }
}
