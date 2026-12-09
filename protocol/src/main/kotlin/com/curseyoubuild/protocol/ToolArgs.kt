package com.curseyoubuild.protocol

/**
 * Typed, validating view over a tool-call argument object.
 *
 * Every accessor raises [CybToolException] with [CybError.INVALID_ARGS] so agents get a message
 * they can act on instead of a `ClassCastException`.
 */
class ToolArgs private constructor(private val raw: Map<String, Any?>) {

    companion object {
        val EMPTY = ToolArgs(emptyMap())

        fun of(raw: Map<String, Any?>?): ToolArgs = if (raw == null) EMPTY else ToolArgs(raw)
    }

    fun asMap(): Map<String, Any?> = raw

    fun has(name: String): Boolean = raw[name] != null

    fun isAbsent(name: String): Boolean = raw[name] == null

    fun string(name: String): String? {
        val value = raw[name] ?: return null
        return value as? String ?: throw invalid(name, "expected a string")
    }

    fun string(name: String, default: String): String = string(name) ?: default

    fun requiredString(name: String): String = string(name) ?: throw missing(name)

    fun int(name: String): Int? = when (val value = raw[name]) {
        null -> null
        is Int -> value
        is Long -> value.toInt()
        is Double -> value.toInt()
        is String -> value.toIntOrNull() ?: throw invalid(name, "expected an integer")
        else -> throw invalid(name, "expected an integer")
    }

    fun int(name: String, default: Int): Int = int(name) ?: default

    fun long(name: String, default: Long): Long = when (val value = raw[name]) {
        null -> default
        is Long -> value
        is Int -> value.toLong()
        is Double -> value.toLong()
        is String -> value.toLongOrNull() ?: throw invalid(name, "expected an integer")
        else -> throw invalid(name, "expected an integer")
    }

    fun double(name: String): Double? = when (val value = raw[name]) {
        null -> null
        is Double -> value
        is Long -> value.toDouble()
        is Int -> value.toDouble()
        is String -> value.toDoubleOrNull() ?: throw invalid(name, "expected a number")
        else -> throw invalid(name, "expected a number")
    }

    fun double(name: String, default: Double): Double = double(name) ?: default

    fun bool(name: String, default: Boolean): Boolean = when (val value = raw[name]) {
        null -> default
        is Boolean -> value
        is String -> value.equals("true", ignoreCase = true) || value == "1"
        is Number -> value.toInt() != 0
        else -> throw invalid(name, "expected a boolean")
    }

    fun objectArg(name: String): ToolArgs? = when (val value = raw[name]) {
        null -> null
        is Map<*, *> -> {
            @Suppress("UNCHECKED_CAST")
            ToolArgs(value as Map<String, Any?>)
        }
        else -> throw invalid(name, "expected an object")
    }

    fun objectArg(name: String, default: ToolArgs): ToolArgs = objectArg(name) ?: default

    fun stringList(name: String): List<String>? = when (val value = raw[name]) {
        null -> null
        is List<*> -> value.mapNotNull { it?.toString() }
        is String -> listOf(value)
        else -> throw invalid(name, "expected an array of strings")
    }

    fun rawList(name: String): List<Any?>? = when (val value = raw[name]) {
        null -> null
        is List<*> -> value
        else -> throw invalid(name, "expected an array")
    }

    fun enum(name: String, vararg allowed: String): String? {
        val value = string(name) ?: return null
        if (value !in allowed) {
            throw invalid(name, "'$value' is not one of ${allowed.joinToString(", ")}")
        }
        return value
    }

    fun requireAny(vararg names: String) {
        if (names.none { has(it) }) {
            throw CybToolException(
                CybError.INVALID_ARGS,
                "missing required argument: one of ${names.joinToString(", ")}",
            )
        }
    }

    fun missing(name: String): CybToolException =
        CybToolException(CybError.INVALID_ARGS, "missing required argument '$name'")

    fun invalid(name: String, detail: String): CybToolException =
        CybToolException(CybError.INVALID_ARGS, "argument '$name': $detail")
}
