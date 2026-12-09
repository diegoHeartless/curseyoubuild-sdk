package com.curseyoubuild.sdk.internal.ui

import android.app.Activity
import android.content.res.Resources
import android.view.View
import android.view.ViewGroup
import android.widget.CompoundButton
import android.widget.TextView

/** A captured widget together with the live [View] behind it (absent for Compose nodes). */
internal class NodeItem(val view: View?, val node: UiNode, val parent: Int)

/**
 * Flattens the visible window into ordered [NodeItem]s.
 *
 * One traversal feeds every UI tool: `ui.tree` rebuilds the hierarchy from the parent indexes,
 * `ui.find` filters the same list, and `input.*` taps the `view` of a match so the hit point is
 * computed by the framework rather than guessed from a screenshot.
 */
internal object ViewTree {

    const val DEFAULT_MAX_NODES = 500
    const val DEFAULT_MAX_DEPTH = 12

    fun collect(
        activity: Activity,
        includeInvisible: Boolean = false,
        nodeBudget: Int = DEFAULT_MAX_NODES,
        maxDepth: Int = DEFAULT_MAX_DEPTH,
        expandCompose: Boolean = true,
    ): List<NodeItem> {
        val items = ArrayList<NodeItem>(minOf(nodeBudget, 256))
        val decor = activity.window?.decorView ?: return items
        visit(decor, -1, 0, includeInvisible, maxDepth, nodeBudget, expandCompose, items)
        return items
    }

    /** Rebuilds a forest from the flat list. */
    fun buildForest(items: List<NodeItem>): List<UiNode> {
        val roots = ArrayList<UiNode>()
        val nodes = ArrayList<UiNode>(items.size)
        for (item in items) {
            nodes.add(item.node)
            if (item.parent < 0) {
                roots.add(item.node)
            } else if (item.parent < nodes.size) {
                nodes[item.parent].children.add(item.node)
            } else {
                roots.add(item.node)
            }
        }
        return roots
    }

    fun findAll(activity: Activity, selector: Selector, limit: Int): List<NodeItem> {
        val items = collect(activity, includeInvisible = true)
        return items.filter { selector.matches(it.node) }.take(limit.coerceAtLeast(1))
    }

    private fun visit(
        view: View,
        parentIndex: Int,
        depth: Int,
        includeInvisible: Boolean,
        maxDepth: Int,
        budget: Int,
        expandCompose: Boolean,
        out: MutableList<NodeItem>,
    ) {
        if (out.size >= budget) return

        val node = describe(view, depth)
        if (!includeInvisible && !node.visible) return

        val index = out.size
        out.add(NodeItem(view, node, parentIndex))

        if (expandCompose && ComposeSemantics.isComposeView(view) && depth < maxDepth) {
            val composeRoot = ComposeSemantics.capture(
                view,
                maxDepth = maxDepth - depth,
                maxNodes = (budget - out.size).coerceAtLeast(0),
                includeInvisible = includeInvisible,
            )
            if (composeRoot != null) {
                flattenCompose(composeRoot, index, out, budget)
                return
            }
        }

        if (depth >= maxDepth) return
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                if (out.size >= budget) return
                visit(view.getChildAt(i), index, depth + 1, includeInvisible, maxDepth, budget, expandCompose, out)
            }
        }
    }

    private fun flattenCompose(node: UiNode, parentIndex: Int, out: MutableList<NodeItem>, budget: Int) {
        if (out.size >= budget) return
        val index = out.size
        val copy = node.copyShallow()
        out.add(NodeItem(null, copy, parentIndex))
        for (child in node.children) {
            if (out.size >= budget) return
            flattenCompose(child, index, out, budget)
        }
    }

    fun describe(view: View, depth: Int): UiNode {
        val location = IntArray(2)
        runCatching { view.getLocationOnScreen(location) }

        val node = UiNode(source = "view", depth = depth)
        node.id = idName(view)
        node.className = view.javaClass.name
        node.contentDescription = view.contentDescription?.toString()?.takeIf { it.isNotBlank() }
        node.tag = view.tag?.toString()?.takeIf { it.isNotBlank() }
        node.visible = view.visibility == View.VISIBLE && view.alpha > 0f && view.width > 0 && view.height > 0
        node.clickable = view.isClickable
        node.enabled = view.isEnabled
        node.selected = view.isSelected

        if (view is TextView) {
            node.text = view.text?.toString()?.takeIf { it.isNotBlank() }
            if (node.text == null) {
                node.text = view.hint?.toString()?.takeIf { it.isNotBlank() }?.let { "[hint] $it" }
            }
        }
        if (view is CompoundButton) {
            node.checked = view.isChecked
        }
        node.scrollable = runCatching {
            view.canScrollVertically(1) || view.canScrollVertically(-1) ||
                view.canScrollHorizontally(1) || view.canScrollHorizontally(-1)
        }.getOrDefault(false)

        node.left = location[0]
        node.top = location[1]
        node.right = location[0] + view.width
        node.bottom = location[1] + view.height
        node.centerX = (node.left + node.right) / 2
        node.centerY = (node.top + node.bottom) / 2
        return node
    }

    private fun idName(view: View): String? {
        if (view.id == View.NO_ID) return null
        return runCatching {
            view.resources.getResourceEntryName(view.id)
        }.getOrElse {
            runCatching { view.resources.getResourceName(view.id) }.getOrNull()
        }?.takeIf { !it.startsWith("android:") }
    }

    /** Exposed for tests: resolves a resource name without an Activity. */
    fun resolveIdName(resources: Resources, id: Int): String? =
        runCatching { resources.getResourceEntryName(id) }.getOrNull()
}
