package com.curseyoubuild.sdk.internal.ui

import com.curseyoubuild.protocol.ToolArgs

/**
 * Widget matcher shared by `ui.find`, `input.tap`, `input.type` and `wait.for`.
 *
 * All supplied criteria must match (AND). `id` accepts either the bare resource name (`submit`) or
 * the fully qualified `com.example:id/submit` form, because agents see both.
 */
internal data class Selector(
    val id: String? = null,
    val text: String? = null,
    val textContains: String? = null,
    val contentDescription: String? = null,
    val tag: String? = null,
    val className: String? = null,
    val clickable: Boolean? = null,
    val enabled: Boolean? = null,
    val index: Int = 0,
) {
    val isEmpty: Boolean
        get() = id == null && text == null && textContains == null && contentDescription == null &&
            tag == null && className == null && clickable == null && enabled == null

    fun matches(node: UiNode): Boolean {
        if (id != null) {
            val actual = node.id ?: return false
            if (!idMatches(id, actual)) return false
        }
        if (text != null && node.text != text) return false
        if (textContains != null) {
            val actual = node.text ?: return false
            if (!actual.contains(textContains, ignoreCase = true)) return false
        }
        if (contentDescription != null) {
            val actual = node.contentDescription ?: return false
            if (!actual.contains(contentDescription, ignoreCase = true)) return false
        }
        if (tag != null && node.tag != tag) return false
        if (className != null) {
            val actual = node.className ?: return false
            if (!classMatches(className, actual)) return false
        }
        if (clickable != null && node.clickable != clickable) return false
        if (enabled != null && node.enabled != enabled) return false
        return true
    }

    fun describe(): String {
        val parts = ArrayList<String>(6)
        id?.let { parts.add("id=$it") }
        text?.let { parts.add("text='$it'") }
        textContains?.let { parts.add("text~'$it'") }
        contentDescription?.let { parts.add("desc~'$it'") }
        tag?.let { parts.add("tag=$it") }
        className?.let { parts.add("class=$it") }
        clickable?.let { parts.add("clickable=$it") }
        enabled?.let { parts.add("enabled=$it") }
        if (index != 0) parts.add("index=$index")
        return if (parts.isEmpty()) "<empty selector>" else parts.joinToString(", ")
    }

    companion object {
        fun from(args: ToolArgs?): Selector? {
            if (args == null) return null
            val selector = Selector(
                id = args.string("id")?.takeIf { it.isNotBlank() },
                text = args.string("text")?.takeIf { it.isNotEmpty() },
                textContains = args.string("text_contains")?.takeIf { it.isNotBlank() },
                contentDescription = args.string("content_desc")?.takeIf { it.isNotBlank() },
                tag = args.string("tag")?.takeIf { it.isNotBlank() },
                className = args.string("class")?.takeIf { it.isNotBlank() },
                clickable = if (args.has("clickable")) args.bool("clickable", false) else null,
                enabled = if (args.has("enabled")) args.bool("enabled", false) else null,
                index = args.int("index", 0),
            )
            return selector.takeIf { !it.isEmpty }
        }

        private fun idMatches(expected: String, actual: String): Boolean {
            if (expected == actual) return true
            val expectedName = expected.substringAfter("id/", expected)
            val actualName = actual.substringAfter("id/", actual)
            return expectedName == actualName
        }

        private fun classMatches(expected: String, actual: String): Boolean =
            actual == expected || actual.endsWith(".$expected") || actual.endsWith(expected)
    }
}
