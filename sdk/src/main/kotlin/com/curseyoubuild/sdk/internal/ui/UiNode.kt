package com.curseyoubuild.sdk.internal.ui

/** One widget in a captured hierarchy, normalized across View and Compose sources. */
internal class UiNode(
    val source: String,
    var id: String? = null,
    var className: String? = null,
    var text: String? = null,
    var contentDescription: String? = null,
    var tag: String? = null,
    var clickable: Boolean = false,
    var enabled: Boolean = true,
    var selected: Boolean = false,
    var checked: Boolean? = null,
    var scrollable: Boolean = false,
    var visible: Boolean = true,
    var left: Int = 0,
    var top: Int = 0,
    var right: Int = 0,
    var bottom: Int = 0,
    var depth: Int = 0,
    val children: MutableList<UiNode> = ArrayList(),
    /** Screen-space center, filled in when the node is actionable. */
    var centerX: Int = 0,
    var centerY: Int = 0,
) {
    val hasBounds: Boolean
        get() = right > left && bottom > top

    fun shortName(): String = id ?: text ?: contentDescription ?: className ?: source

    /** Same values without children; used when flattening a captured Compose subtree. */
    fun copyShallow(): UiNode = UiNode(
        source = source,
        id = id,
        className = className,
        text = text,
        contentDescription = contentDescription,
        tag = tag,
        clickable = clickable,
        enabled = enabled,
        selected = selected,
        checked = checked,
        scrollable = scrollable,
        visible = visible,
        left = left,
        top = top,
        right = right,
        bottom = bottom,
        depth = depth,
        centerX = centerX,
        centerY = centerY,
    )

    fun toJson(includeBounds: Boolean): Map<String, Any?> {
        val map = LinkedHashMap<String, Any?>(12)
        map["source"] = source
        id?.let { map["id"] = it }
        className?.let { map["class"] = it }
        text?.let { map["text"] = it }
        contentDescription?.let { map["desc"] = it }
        tag?.let { map["tag"] = it }
        if (clickable) map["clickable"] = true
        if (!enabled) map["enabled"] = false
        if (selected) map["selected"] = true
        checked?.let { map["checked"] = it }
        if (scrollable) map["scrollable"] = true
        if (!visible) map["visible"] = false
        if (includeBounds && hasBounds) {
            map["bounds"] = listOf(left, top, right, bottom)
            map["center"] = listOf(centerX, centerY)
        }
        if (children.isNotEmpty()) map["children"] = children.map { it.toJson(includeBounds) }
        return map
    }
}
