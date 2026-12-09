package com.curseyoubuild.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class ToolArgsTest {

    private fun args(vararg pairs: Pair<String, Any?>): ToolArgs = ToolArgs.of(linkedMapOf(*pairs))

    @Test
    fun `reads typed values with coercion`() {
        val value = args(
            "text" to "abc",
            "int" to 5L,
            "doubleAsInt" to 2.0,
            "stringInt" to "12",
            "flag" to "1",
            "numberFlag" to 0,
            "list" to listOf("a", 1),
            "single" to "one",
        )

        assertEquals("abc", value.requiredString("text"))
        assertEquals(5, value.int("int"))
        assertEquals(2, value.int("doubleAsInt"))
        assertEquals(12, value.int("stringInt"))
        assertEquals(5L, value.long("int", 0))
        assertTrue(value.bool("flag", false))
        assertEquals(false, value.bool("numberFlag", true))
        assertEquals(true, value.bool("absent", true))
        assertEquals(listOf("a", "1"), value.stringList("list"))
        assertEquals(listOf("one"), value.stringList("single"))
        assertEquals(2, value.rawList("list")!!.size)
    }

    @Test
    fun `reports missing and invalid arguments with a stable code`() {
        val value = args("number" to "abc")

        assertTrue(value.isAbsent("nothing"))
        assertNull(value.string("nothing"))

        val missing = runCatching { value.requiredString("nothing") }.exceptionOrNull() as CybToolException
        assertEquals(CybError.INVALID_ARGS, missing.code)
        assertTrue(missing.message!!.contains("nothing"))

        val invalid = runCatching { value.int("number") }.exceptionOrNull() as CybToolException
        assertEquals(CybError.INVALID_ARGS, invalid.code)

        val wrongType = runCatching { args("o" to 1).objectArg("o") }.exceptionOrNull() as CybToolException
        assertEquals(CybError.INVALID_ARGS, wrongType.code)
    }

    @Test
    fun `enum rejects values outside the allowed set`() {
        val value = args("mode" to "fast")
        assertEquals("fast", value.enum("mode", "fast", "slow"))
        try {
            value.enum("mode", "slow")
            fail("expected a rejection")
        } catch (e: CybToolException) {
            assertEquals(CybError.INVALID_ARGS, e.code)
        }
    }

    @Test
    fun `requireAny needs at least one argument`() {
        args("a" to 1).requireAny("a", "b")
        try {
            args().requireAny("a", "b")
            fail("expected a rejection")
        } catch (e: CybToolException) {
            assertEquals(CybError.INVALID_ARGS, e.code)
        }
    }

    @Test
    fun `object arguments keep their nested shape`() {
        val selector = args("selector" to mapOf("text" to "Save", "index" to 0)).objectArg("selector")!!
        assertEquals("Save", selector.requiredString("text"))
        assertEquals(0, selector.int("index"))
    }

    @Test
    fun `empty args tolerate every scalar accessor`() {
        assertEquals("fallback", ToolArgs.EMPTY.string("x", "fallback"))
        assertEquals(3, ToolArgs.EMPTY.int("x", 3))
        assertNull(ToolArgs.EMPTY.rawList("x"))
    }
}
