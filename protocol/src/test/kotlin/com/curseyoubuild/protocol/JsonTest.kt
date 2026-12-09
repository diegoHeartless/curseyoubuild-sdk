package com.curseyoubuild.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class JsonTest {

    @Test
    fun `writes and parses nested documents`() {
        val original = linkedMapOf<String, Any?>(
            "name" to "curse \"you\" build",
            "count" to 3,
            "ratio" to 0.5,
            "enabled" to true,
            "missing" to null,
            "list" to listOf(1, 2, "three"),
            "nested" to mapOf("deep" to mapOf("ok" to false)),
            "unicode" to "кот\u2028",
        )

        val parsed = Json.parseObject(Json.write(original))

        assertEquals("curse \"you\" build", parsed["name"])
        assertEquals(3L, parsed["count"])
        assertEquals(0.5, parsed["ratio"])
        assertEquals(true, parsed["enabled"])
        assertTrue(parsed.containsKey("missing"))
        assertNull(parsed["missing"])
        assertEquals(listOf(1L, 2L, "three"), parsed["list"])
        @Suppress("UNCHECKED_CAST")
        val nested = parsed["nested"] as Map<String, Any?>
        @Suppress("UNCHECKED_CAST")
        assertEquals(false, (nested["deep"] as Map<String, Any?>)["ok"])
        assertEquals("кот\u2028", parsed["unicode"])
    }

    @Test
    fun `escapes control characters`() {
        val text = Json.write(mapOf("value" to "line1\nline2\ttab\\slash"))
        assertEquals("""{"value":"line1\nline2\ttab\\slash"}""", text)
    }

    @Test
    fun `keeps integers integral and floats fractional`() {
        assertEquals("{\"a\":7}", Json.write(mapOf("a" to 7)))
        assertEquals("{\"a\":7}", Json.write(mapOf("a" to 7.0)))
        assertEquals("{\"a\":0.25}", Json.write(mapOf("a" to 0.25)))
        assertEquals("{\"a\":null}", Json.write(mapOf("a" to Double.NaN)))
    }

    @Test
    fun `rejects malformed documents`() {
        val broken = listOf("{", "{\"a\":}", "[1,]", "{}trailing", "", "{\"a\" 1}")
        for (text in broken) {
            try {
                Json.parse(text)
                throw AssertionError("expected a failure for '$text'")
            } catch (_: CybJsonException) {
                // expected
            }
        }
    }

    @Test
    fun `parseObjectOrNull tolerates the wrong shape`() {
        assertNull(Json.parseObjectOrNull("[1,2]"))
        assertNull(Json.parseObjectOrNull("   "))
        assertEquals(mapOf("a" to 1L), Json.parseObjectOrNull("{\"a\":1}"))
    }

    @Test
    fun `rejects deeply nested documents`() {
        val deep = "[".repeat(Json.MAX_DEPTH + 2) + "]".repeat(Json.MAX_DEPTH + 2)
        try {
            Json.parse(deep)
            throw AssertionError("expected a depth failure")
        } catch (_: CybJsonException) {
            // expected
        }
    }
}
