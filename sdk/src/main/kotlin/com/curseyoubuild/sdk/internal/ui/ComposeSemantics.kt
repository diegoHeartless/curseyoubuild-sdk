package com.curseyoubuild.sdk.internal.ui

import android.view.View
import java.lang.reflect.Method

/**
 * Reads the Compose semantics tree through reflection.
 *
 * `sdk` deliberately does not depend on `androidx.compose.ui`: the host app may not use Compose at
 * all, and a hard dependency would force a Compose compiler version on consumers. Reflection keeps
 * the module dependency-free; every failure degrades to the View hierarchy instead of crashing.
 */
internal object ComposeSemantics {

    private const val COMPOSE_VIEW = "androidx.compose.ui.platform.AndroidComposeView"
    private const val SEMANTICS_PROPERTIES = "androidx.compose.ui.semantics.SemanticsProperties"
    private const val SEMANTICS_ACTIONS = "androidx.compose.ui.semantics.SemanticsActions"
    private const val SEMANTICS_CONFIGURATION = "androidx.compose.ui.semantics.SemanticsConfiguration"
    private const val SEMANTICS_CONFIGURATION_KT = "androidx.compose.ui.semantics.SemanticsConfigurationKt"
    private const val SEMANTICS_NODE = "androidx.compose.ui.semantics.SemanticsNode"
    private const val SEMANTICS_OWNER = "androidx.compose.ui.semantics.SemanticsOwner"
    private const val ANNOTATED_STRING = "androidx.compose.ui.text.AnnotatedString"

    private class Accessors(
        val getSemanticsOwner: Method,
        val getRootSemanticsNode: Method,
        val getChildren: Method,
        val getConfig: Method,
        val getBoundsInRoot: Method,
        /** `SemanticsConfiguration.getOrNull` as a member, if a Compose version ever declares it so. */
        val getOrNullMember: Method?,
        /**
         * `SemanticsConfiguration.getOrNull` is a Kotlin extension in Compose: the bytecode method
         * lives on `SemanticsConfigurationKt` as a static `(SemanticsConfiguration, key) -> value`.
         */
        val getOrNullExtension: Method?,
        val properties: Any,
        val actions: Any,
        val annotatedStringText: Method,
    ) {
        fun propertyKey(getter: String): Any =
            properties.javaClass.getMethod(getter).invoke(properties)
                ?: throw IllegalStateException("semantics key $getter is null")

        fun actionKey(getter: String): Any =
            actions.javaClass.getMethod(getter).invoke(actions)
                ?: throw IllegalStateException("semantics action $getter is null")

        fun read(config: Any, key: Any): Any? = runCatching {
            val member = getOrNullMember
            if (member != null) member.invoke(config, key) else getOrNullExtension!!.invoke(null, config, key)
        }.getOrNull()
    }

    @Volatile
    private var accessors: Accessors? = null

    @Volatile
    private var unavailable = false

    fun isComposeView(view: View): Boolean {
        var type: Class<*>? = view.javaClass
        while (type != null) {
            if (type.name == COMPOSE_VIEW) return true
            type = type.superclass
        }
        return false
    }

    fun isAvailable(): Boolean = if (accessors != null) true else !unavailable && load() != null

    /** Captures the semantics tree of [composeView], or `null` when Compose is not reachable. */
    fun capture(
        composeView: View,
        maxDepth: Int,
        maxNodes: Int,
        includeInvisible: Boolean,
    ): UiNode? {
        val accessors = load() ?: return null
        return try {
            val owner = accessors.getSemanticsOwner.invoke(composeView) ?: return null
            val root = accessors.getRootSemanticsNode.invoke(owner) ?: return null

            val location = IntArray(2)
            composeView.getLocationOnScreen(location)

            val budget = intArrayOf(maxNodes)
            convert(accessors, root, 0, maxDepth, budget, includeInvisible, location[0], location[1])
        } catch (_: Throwable) {
            null
        }
    }

    private fun convert(
        accessors: Accessors,
        node: Any,
        depth: Int,
        maxDepth: Int,
        budget: IntArray,
        includeInvisible: Boolean,
        offsetX: Int,
        offsetY: Int,
    ): UiNode? {
        if (budget[0] <= 0) return null
        budget[0] -= 1

        val ui = UiNode(source = "compose", depth = depth)
        readBounds(accessors, node)?.let { rect ->
            ui.left = offsetX + rect[0]
            ui.top = offsetY + rect[1]
            ui.right = offsetX + rect[2]
            ui.bottom = offsetY + rect[3]
            ui.centerX = (ui.left + ui.right) / 2
            ui.centerY = (ui.top + ui.bottom) / 2
        }
        if (!includeInvisible && !ui.hasBounds) return null

        val config = runCatching { accessors.getConfig.invoke(node) }.getOrNull()
        if (config != null) {
            readText(accessors, config)?.let { ui.text = it }
            readStringList(accessors, config, "getContentDescription")?.let { ui.contentDescription = it }
            readString(accessors, config, "getTestTag")?.let { ui.tag = it }
            ui.clickable = accessors.read(config, accessors.actionKey("getOnClick")) != null
            ui.enabled = accessors.read(config, accessors.propertyKey("getDisabled")) == null
            ui.selected = accessors.read(config, accessors.propertyKey("getSelected")) != null
            ui.checked = readToggleState(accessors, config)
        }

        if (depth < maxDepth) {
            val children = runCatching { accessors.getChildren.invoke(node) as? List<*> }.getOrNull().orEmpty()
            for (child in children) {
                if (child == null || budget[0] <= 0) continue
                val converted = convert(accessors, child, depth + 1, maxDepth, budget, includeInvisible, offsetX, offsetY)
                if (converted != null) ui.children.add(converted)
            }
        }

        val interesting = ui.hasBounds || ui.text != null || ui.contentDescription != null ||
            ui.tag != null || ui.clickable || ui.children.isNotEmpty()
        return if (interesting) ui else null
    }

    private fun readBounds(accessors: Accessors, node: Any): IntArray? = runCatching {
        val rect = accessors.getBoundsInRoot.invoke(node) ?: return null
        val rectClass = rect.javaClass
        fun floatOf(name: String): Float = (rectClass.getMethod(name).invoke(rect) as Number).toFloat()
        intArrayOf(
            floatOf("getLeft").toInt(),
            floatOf("getTop").toInt(),
            floatOf("getRight").toInt(),
            floatOf("getBottom").toInt(),
        )
    }.getOrNull()

    private fun readText(accessors: Accessors, config: Any): String? {
        val value = accessors.read(config, accessors.propertyKey("getText")) ?: return null
        val list = value as? List<*> ?: return null
        return list.mapNotNull { item ->
            val text = runCatching { accessors.annotatedStringText.invoke(item) as? String }.getOrNull()
            text ?: item?.toString()
        }.joinToString(" ").takeIf { it.isNotBlank() }
    }

    private fun readStringList(accessors: Accessors, config: Any, keyGetter: String): String? {
        val value = accessors.read(config, accessors.propertyKey(keyGetter)) ?: return null
        val list = value as? List<*> ?: return null
        return list.joinToString(" ") { it?.toString() ?: "" }.takeIf { it.isNotBlank() }
    }

    private fun readString(accessors: Accessors, config: Any, keyGetter: String): String? {
        val value = accessors.read(config, accessors.propertyKey(keyGetter)) ?: return null
        return (value as? String)?.takeIf { it.isNotBlank() }
    }

    private fun readToggleState(accessors: Accessors, config: Any): Boolean? {
        val value = accessors.read(config, accessors.propertyKey("getToggleableState")) ?: return null
        return value.toString().contains("On", ignoreCase = true)
    }

    private fun load(): Accessors? {
        accessors?.let { return it }
        if (unavailable) return null
        return try {
            val composeViewClass = Class.forName(COMPOSE_VIEW)
            val semanticsNodeClass = Class.forName(SEMANTICS_NODE)
            val configClass = Class.forName(SEMANTICS_CONFIGURATION)
            val propertyKeyClass = Class.forName("androidx.compose.ui.semantics.SemanticsPropertyKey")
            val getOrNullMember = runCatching { configClass.getMethod("getOrNull", propertyKeyClass) }.getOrNull()
            val getOrNullExtension = runCatching {
                Class.forName(SEMANTICS_CONFIGURATION_KT).getMethod("getOrNull", configClass, propertyKeyClass)
            }.getOrNull()
            if (getOrNullMember == null && getOrNullExtension == null) {
                throw NoSuchMethodException("SemanticsConfiguration.getOrNull")
            }

            val built = Accessors(
                getSemanticsOwner = composeViewClass.getMethod("getSemanticsOwner"),
                getRootSemanticsNode = Class.forName(SEMANTICS_OWNER).getMethod("getRootSemanticsNode"),
                getChildren = semanticsNodeClass.getMethod("getChildren"),
                getConfig = semanticsNodeClass.getMethod("getConfig"),
                getBoundsInRoot = semanticsNodeClass.getMethod("getBoundsInRoot"),
                getOrNullMember = getOrNullMember,
                getOrNullExtension = getOrNullExtension,
                properties = Class.forName(SEMANTICS_PROPERTIES).getField("INSTANCE").get(null)!!,
                actions = Class.forName(SEMANTICS_ACTIONS).getField("INSTANCE").get(null)!!,
                annotatedStringText = Class.forName(ANNOTATED_STRING).getMethod("getText"),
            )
            accessors = built
            built
        } catch (_: Throwable) {
            unavailable = true
            null
        }
    }
}
