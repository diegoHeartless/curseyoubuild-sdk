package com.curseyoubuild.protocol

/** Thrown when a JSON document cannot be parsed or serialized. */
class CybJsonException(message: String) : Exception(message)

/**
 * Dependency-free JSON reader/writer.
 *
 * Parsed values map to [Map] (object), [List] (array), [String], [Long] or [Double]
 * (number), [Boolean] and `null`, so the same code runs on the JVM and on Android
 * without shipping an extra JSON library.
 */
object Json {

    const val MAX_DEPTH = 64

    fun parse(text: String): Any? = Parser(text).parseDocument()

    fun parseObject(text: String): Map<String, Any?> {
        val value = parse(text)
        @Suppress("UNCHECKED_CAST")
        return value as? Map<String, Any?> ?: throw CybJsonException("expected a JSON object")
    }

    fun parseObjectOrNull(text: String): Map<String, Any?>? = try {
        parseObject(text)
    } catch (e: CybJsonException) {
        null
    }

    fun write(value: Any?): String {
        val out = StringBuilder(256)
        writeValue(out, value)
        return out.toString()
    }

    fun writeObject(vararg pairs: Pair<String, Any?>): String {
        val map = LinkedHashMap<String, Any?>(pairs.size)
        pairs.forEach { map[it.first] = it.second }
        return write(map)
    }

    private fun writeValue(out: StringBuilder, value: Any?) {
        when (value) {
            null -> out.append("null")
            is String -> writeString(out, value)
            is CharSequence -> writeString(out, value.toString())
            is Boolean -> out.append(if (value) "true" else "false")
            is Float -> writeNumber(out, value.toDouble())
            is Double -> writeNumber(out, value)
            is Number -> out.append(value.toString())
            is Map<*, *> -> writeObjectValue(out, value)
            is Iterable<*> -> writeArray(out, value)
            is Array<*> -> writeArray(out, value.asList())
            is BooleanArray -> writeArray(out, value.toList())
            is IntArray -> writeArray(out, value.toList())
            is LongArray -> writeArray(out, value.toList())
            else -> writeString(out, value.toString())
        }
    }

    private fun writeObjectValue(out: StringBuilder, value: Map<*, *>) {
        out.append('{')
        var first = true
        for ((key, item) in value) {
            if (!first) out.append(',')
            first = false
            writeString(out, key?.toString() ?: "null")
            out.append(':')
            writeValue(out, item)
        }
        out.append('}')
    }

    private fun writeArray(out: StringBuilder, values: Iterable<*>) {
        out.append('[')
        var first = true
        for (item in values) {
            if (!first) out.append(',')
            first = false
            writeValue(out, item)
        }
        out.append(']')
    }

    private fun writeNumber(out: StringBuilder, value: Double) {
        if (value.isNaN() || value.isInfinite()) {
            out.append("null")
            return
        }
        if (value == Math.floor(value) && Math.abs(value) < 1e15) {
            out.append(value.toLong().toString())
        } else {
            out.append(value.toString())
        }
    }

    private fun writeString(out: StringBuilder, value: String) {
        out.append('"')
        for (ch in value) {
            when (ch) {
                '"' -> out.append("\\\"")
                '\\' -> out.append("\\\\")
                '\n' -> out.append("\\n")
                '\r' -> out.append("\\r")
                '\t' -> out.append("\\t")
                '\b' -> out.append("\\b")
                '\u000C' -> out.append("\\f")
                else -> if (ch < ' ' || ch == '\u2028' || ch == '\u2029') {
                    out.append("\\u")
                    val code = ch.code
                    out.append(HEX[code shr 12 and 0xF])
                    out.append(HEX[code shr 8 and 0xF])
                    out.append(HEX[code shr 4 and 0xF])
                    out.append(HEX[code and 0xF])
                } else {
                    out.append(ch)
                }
            }
        }
        out.append('"')
    }

    private val HEX = "0123456789abcdef".toCharArray()

    private class Parser(private val text: String) {

        private var index = 0

        fun parseDocument(): Any? {
            skipWhitespace()
            val value = parseValue(0)
            skipWhitespace()
            if (index < text.length) throw error("unexpected trailing characters")
            return value
        }

        private fun parseValue(depth: Int): Any? {
            if (depth > MAX_DEPTH) throw error("document is nested too deeply")
            if (index >= text.length) throw error("unexpected end of document")
            return when (val ch = text[index]) {
                '{' -> parseObjectValue(depth)
                '[' -> parseArray(depth)
                '"' -> parseString()
                't' -> parseLiteral("true", true)
                'f' -> parseLiteral("false", false)
                'n' -> parseLiteral("null", null)
                else -> if (ch == '-' || ch in '0'..'9') parseNumber() else throw error("unexpected character '$ch'")
            }
        }

        private fun parseObjectValue(depth: Int): Map<String, Any?> {
            index++
            val result = LinkedHashMap<String, Any?>()
            skipWhitespace()
            if (peek() == '}') {
                index++
                return result
            }
            while (true) {
                skipWhitespace()
                if (peek() != '"') throw error("expected a string key")
                val key = parseString()
                skipWhitespace()
                if (peek() != ':') throw error("expected ':' after key")
                index++
                skipWhitespace()
                result[key] = parseValue(depth + 1)
                skipWhitespace()
                when (peek()) {
                    ',' -> index++
                    '}' -> {
                        index++
                        return result
                    }
                    else -> throw error("expected ',' or '}'")
                }
            }
        }

        private fun parseArray(depth: Int): List<Any?> {
            index++
            val result = ArrayList<Any?>()
            skipWhitespace()
            if (peek() == ']') {
                index++
                return result
            }
            while (true) {
                skipWhitespace()
                result.add(parseValue(depth + 1))
                skipWhitespace()
                when (peek()) {
                    ',' -> index++
                    ']' -> {
                        index++
                        return result
                    }
                    else -> throw error("expected ',' or ']'")
                }
            }
        }

        private fun parseString(): String {
            index++
            val out = StringBuilder()
            while (true) {
                if (index >= text.length) throw error("unterminated string")
                val ch = text[index++]
                when {
                    ch == '"' -> return out.toString()
                    ch == '\\' -> out.append(parseEscape())
                    ch < ' ' -> throw error("control character in string")
                    else -> out.append(ch)
                }
            }
        }

        private fun parseEscape(): Char {
            if (index >= text.length) throw error("unterminated escape sequence")
            return when (val ch = text[index++]) {
                '"' -> '"'
                '\\' -> '\\'
                '/' -> '/'
                'b' -> '\b'
                'f' -> '\u000C'
                'n' -> '\n'
                'r' -> '\r'
                't' -> '\t'
                'u' -> parseUnicodeEscape()
                else -> throw error("invalid escape sequence '\\$ch'")
            }
        }

        private fun parseUnicodeEscape(): Char {
            if (index + 4 > text.length) throw error("truncated unicode escape")
            var code = 0
            repeat(4) {
                val ch = text[index++]
                val digit = when (ch) {
                    in '0'..'9' -> ch - '0'
                    in 'a'..'f' -> ch - 'a' + 10
                    in 'A'..'F' -> ch - 'A' + 10
                    else -> throw error("invalid hex digit '$ch'")
                }
                code = code * 16 + digit
            }
            return code.toChar()
        }

        private fun parseNumber(): Any {
            val start = index
            if (peek() == '-') index++
            while (index < text.length && text[index] in '0'..'9') index++
            var floating = false
            if (index < text.length && text[index] == '.') {
                floating = true
                index++
                while (index < text.length && text[index] in '0'..'9') index++
            }
            if (index < text.length && (text[index] == 'e' || text[index] == 'E')) {
                floating = true
                index++
                if (index < text.length && (text[index] == '+' || text[index] == '-')) index++
                while (index < text.length && text[index] in '0'..'9') index++
            }
            val raw = text.substring(start, index)
            if (raw.isEmpty() || raw == "-") throw error("invalid number")
            return if (floating) {
                raw.toDoubleOrNull() ?: throw error("invalid number '$raw'")
            } else {
                raw.toLongOrNull() ?: raw.toDoubleOrNull() ?: throw error("invalid number '$raw'")
            }
        }

        private fun parseLiteral(literal: String, value: Any?): Any? {
            if (!text.startsWith(literal, index)) throw error("invalid literal")
            index += literal.length
            return value
        }

        private fun peek(): Char {
            if (index >= text.length) throw error("unexpected end of document")
            return text[index]
        }

        private fun skipWhitespace() {
            while (index < text.length) {
                when (text[index]) {
                    ' ', '\t', '\n', '\r' -> index++
                    else -> return
                }
            }
        }

        private fun error(message: String): CybJsonException = CybJsonException("$message at offset $index")
    }
}
