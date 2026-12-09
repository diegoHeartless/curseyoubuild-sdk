package com.curseyoubuild.sdk.internal

import com.curseyoubuild.sdk.CybLog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LogRingBufferTest {

    @Test
    fun `sequence numbers are monotonic and survive eviction`() {
        val buffer = LogRingBuffer(capacity = 3)
        repeat(5) { index -> buffer.append(CybLog.Level.INFO, "tag", "message $index", null) }

        assertEquals(3, buffer.size())
        assertEquals(2L, buffer.droppedCount())
        assertEquals(5L, buffer.lastSeq())

        val entries = buffer.query(limit = 10)
        assertEquals(listOf(3L, 4L, 5L), entries.map { it.seq })
        assertEquals("message 4", entries.last().message)
    }

    @Test
    fun `query filters by severity tag text and sequence`() {
        val buffer = LogRingBuffer()
        buffer.append(CybLog.Level.DEBUG, "net", "request started", null)
        buffer.append(CybLog.Level.WARN, "net", "slow response", null)
        buffer.append(CybLog.Level.ERROR, "db", "SQLiteConstraintException", null)

        val warnings = buffer.query(minSeverity = CybLog.Level.WARN.severity, limit = 50)
        assertEquals(listOf("slow response", "SQLiteConstraintException"), warnings.map { it.message })
        assertEquals(2, buffer.query(tag = "net", limit = 50).size)
        assertEquals(1, buffer.query(contains = "constraint", limit = 50).size)
        assertEquals(1, buffer.query(contains = "DB", limit = 50).size)
        assertEquals(listOf(3L), buffer.query(sinceSeq = 2L, limit = 50).map { it.seq })
    }

    @Test
    fun `limit keeps the newest entries`() {
        val buffer = LogRingBuffer()
        repeat(10) { index -> buffer.append(CybLog.Level.INFO, "t", "m$index", null) }
        assertEquals(listOf("m7", "m8", "m9"), buffer.query(limit = 3).map { it.message })
    }

    @Test
    fun `long messages and stack traces are truncated`() {
        val buffer = LogRingBuffer()
        val entry = buffer.append(CybLog.Level.ERROR, "t", "x".repeat(20_000), IllegalStateException("boom"))

        assertTrue(entry.message.length < 20_000)
        assertTrue(entry.message.endsWith("(truncated)"))
        assertTrue(entry.throwable!!.contains("IllegalStateException"))
    }

    @Test
    fun `json view carries level and optional throwable`() {
        val buffer = LogRingBuffer()
        val plain = buffer.append(CybLog.Level.WARN, "t", "m", null).toJson()
        assertEquals("warn", plain["level"])
        assertFalse(plain.containsKey("throwable"))

        val withTrace = buffer.append(CybLog.Level.ERROR, "t", "m", RuntimeException("x")).toJson()
        assertTrue((withTrace["throwable"] as String).contains("RuntimeException"))
    }

    @Test
    fun `clear resets the window`() {
        val buffer = LogRingBuffer()
        buffer.append(CybLog.Level.INFO, "t", "m", null)
        buffer.clear()
        assertEquals(0, buffer.size())
        assertTrue(buffer.query(limit = 10).isEmpty())
    }
}
