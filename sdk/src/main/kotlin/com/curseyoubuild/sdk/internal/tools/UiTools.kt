package com.curseyoubuild.sdk.internal.tools

import android.app.Activity
import android.util.Base64
import android.view.View
import android.view.ViewGroup
import com.curseyoubuild.protocol.CybError
import com.curseyoubuild.protocol.CybToolException
import com.curseyoubuild.protocol.McpProtocol
import com.curseyoubuild.protocol.ToolArgs
import com.curseyoubuild.protocol.ToolCatalog
import com.curseyoubuild.sdk.internal.CybInstallation
import com.curseyoubuild.sdk.internal.MainThread
import com.curseyoubuild.sdk.internal.ToolResult
import com.curseyoubuild.sdk.internal.ui.ComposeSemantics
import com.curseyoubuild.sdk.internal.ui.NodeItem
import com.curseyoubuild.sdk.internal.ui.ScreenCapture
import com.curseyoubuild.sdk.internal.ui.Selector
import com.curseyoubuild.sdk.internal.ui.ViewTree

/** `ui.*` tools: hierarchy, search and screenshots. */internal class UiTools(private val installation: CybInstallation) {

    fun handle(name: String, args: ToolArgs): ToolResult = when (name) {
        ToolCatalog.Names.UI_TREE -> tree(args)
        ToolCatalog.Names.UI_FIND -> find(args)
        ToolCatalog.Names.UI_SCREENSHOT -> screenshot(args)
        else -> throw CybToolException(CybError.UNKNOWN_TOOL, "unhandled ui tool '$name'")
    }

    private fun tree(args: ToolArgs): ToolResult {
        val source = args.enum("source", "auto", "view", "compose") ?: "auto"
        val maxDepth = args.int("max_depth", ViewTree.DEFAULT_MAX_DEPTH).coerceIn(1, 64)
        val maxNodes = args.int("max_nodes", ViewTree.DEFAULT_MAX_NODES).coerceIn(1, 5000)
        val includeBounds = args.bool("include_bounds", true)
        val includeInvisible = args.bool("include_invisible", false)
        val activity = Tools.requireActivity(installation)

        val items = MainThread.run {
            when (source) {
                "compose" -> collectCompose(activity, maxDepth, maxNodes, includeInvisible)
                "view" -> ViewTree.collect(activity, includeInvisible, maxNodes, maxDepth, expandCompose = false)
                else -> ViewTree.collect(activity, includeInvisible, maxNodes, maxDepth)
            }
        }

        if (source == "compose" && items.isEmpty() && !ComposeSemantics.isAvailable()) {
            throw CybToolException(
                CybError.NOT_SUPPORTED,
                "this app does not expose a Compose semantics tree (androidx.compose.ui was not found in the process)",
            )
        }

        val forest = ViewTree.buildForest(items)
        val data = linkedMapOf<String, Any?>(
            "source" to source,
            "screen" to installation.activities.currentScreen(),
            "node_count" to items.size,
            "truncated" to (items.size >= maxNodes),
            "compressed" to compress(forest),
        )
        return ToolResult(data)
    }

    private fun find(args: ToolArgs): ToolResult {
        val selectorMap = args.objectArg("selector")
        val selector = Selector.from(selectorMap)
            ?: throw CybToolException(
                CybError.INVALID_ARGS,
                "`selector` is required and must have at least one criterion (id, text, text_contains, content_desc, tag, class)",
            )
        val limit = args.int("limit", 10).coerceIn(1, 100)
        val source = args.enum("source", "auto", "view", "compose") ?: "auto"
        val activity = Tools.requireActivity(installation)

        val matches = MainThread.run {
            val items = when (source) {
                "compose" -> collectCompose(activity, ViewTree.DEFAULT_MAX_DEPTH, 5000, includeInvisible = true)
                "view" -> ViewTree.collect(activity, includeInvisible = true, expandCompose = false)
                else -> ViewTree.collect(activity, includeInvisible = true)
            }
            items.filter { selector.matches(it.node) }.take(limit)
        }

        val data = linkedMapOf<String, Any?>(
            "selector" to selector.describe(),
            "count" to matches.size,
            "matches" to matches.map { it.node.toJson(includeBounds = true) },
        )
        if (matches.isEmpty()) {
            data["suggestion"] = closestHint(activity, selector)
        }
        return ToolResult(data)
    }

    private fun screenshot(args: ToolArgs): ToolResult {
        val maxWidth = args.int("max_width", 1280).coerceIn(64, 4096)
        val maxHeight = args.int("max_height", 2560).coerceIn(64, 4096)
        val format = args.enum("format", "png", "jpeg") ?: "png"
        val quality = args.int("quality", 80).coerceIn(30, 100)
        val activity = Tools.requireActivity(installation)

        val capture = ScreenCapture.capture(activity, maxWidth, maxHeight, format, quality)
        val base64 = Base64.encodeToString(capture.bytes, Base64.NO_WRAP)

        val data = linkedMapOf<String, Any?>(
            "width" to capture.width,
            "height" to capture.height,
            "format" to capture.format,
            "bytes" to capture.bytes.size,
            "screen" to installation.activities.currentScreen(),
        )
        return ToolResult(
            data = data,
            images = listOf(McpProtocol.imageContent(base64, capture.mimeType)),
            text = "screenshot ${capture.width}x${capture.height} (${capture.format}, ${capture.bytes.size} bytes)",
        )
    }

    // ---- helpers --------------------------------------------------------

    /** Captures only the Compose semantics tree of the first Compose view on screen. */
    private fun collectCompose(
        activity: Activity,
        maxDepth: Int,
        maxNodes: Int,
        includeInvisible: Boolean,
    ): List<NodeItem> {
        val composeView = findComposeView(activity.window?.decorView) ?: return emptyList()
        val root = ComposeSemantics.capture(composeView, maxDepth, maxNodes, includeInvisible) ?: return emptyList()

        val items = ArrayList<NodeItem>()
        fun flatten(node: com.curseyoubuild.sdk.internal.ui.UiNode, parent: Int) {
            val index = items.size
            items.add(NodeItem(null, node.copyShallow(), parent))
            node.children.forEach { flatten(it, index) }
        }
        flatten(root, -1)
        return items
    }

    private fun findComposeView(view: View?): View? {
        if (view == null) return null
        if (ComposeSemantics.isComposeView(view)) return view
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                findComposeView(view.getChildAt(i))?.let { return it }
            }
        }
        return null
    }

    /**
     * Keeps the payload small: nodes whose only content is their class name are dropped, and repeated
     * framework wrappers are collapsed. Agents read this text, so signal-to-noise matters more than
     * completeness — `ui.find` still sees every node.
     */
    private fun compress(nodes: List<com.curseyoubuild.sdk.internal.ui.UiNode>): List<Map<String, Any?>> =
        nodes.mapNotNull { node ->
            val interesting = node.id != null || node.text != null || node.contentDescription != null ||
                node.tag != null || node.children.isNotEmpty() || node.clickable
            if (!interesting && node.children.isEmpty()) return@mapNotNull null

            val map = node.toJson(includeBounds = true).toMutableMap()
            map.remove("source")
            map.remove("visible")
            if (map["enabled"] == true) map.remove("enabled")
            map
        }

    private fun closestHint(activity: Activity, selector: Selector): String {
        val items = runCatching { ViewTree.collect(activity, includeInvisible = false) }.getOrDefault(emptyList())
        val candidates = items.mapNotNull { it.node.id ?: it.node.text }.distinct().take(12)
        return if (candidates.isEmpty()) {
            "no widgets carry an id or text on this screen"
        } else {
            "visible widgets you could target: ${candidates.joinToString(", ")}"
        }
    }
}
