package com.curseyoubuild.sdk.internal.tools

import com.curseyoubuild.protocol.CybError
import com.curseyoubuild.protocol.CybToolException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class SqlGuardTest {

    @Test
    fun `allows single read-only statements`() {
        assertEquals("SELECT * FROM users", SqlGuard.validate("SELECT * FROM users;"))
        assertEquals(
            "WITH t AS (SELECT 1) SELECT * FROM t",
            SqlGuard.validate("  WITH t AS (SELECT 1) SELECT * FROM t  "),
        )
        assertEquals("explain select 1", SqlGuard.validate("explain select 1"))
        assertEquals("PRAGMA table_info(users)", SqlGuard.validate("PRAGMA table_info(users)"))
        assertEquals("pragma user_version", SqlGuard.validate("pragma user_version"))
    }

    @Test
    fun `rejects writes`() {
        for (sql in listOf(
            "DELETE FROM users",
            "UPDATE users SET name = 'x'",
            "INSERT INTO users VALUES (1)",
            "DROP TABLE users",
            "CREATE TABLE t (a)",
            "PRAGMA writable_schema = 1",
        )) {
            assertRejected(sql)
        }
    }

    @Test
    fun `rejects multiple statements and comments`() {
        assertRejected("SELECT 1; DROP TABLE users")
        assertRejected("SELECT 1 -- trailing")
        assertRejected("SELECT /* inline */ 1")
        assertRejected("   ")
    }

    @Test
    fun `rejects pragmas that are not read-only`() {
        assertRejected("PRAGMA journal_mode")
        assertEquals("PRAGMA index_list(users)", SqlGuard.validate("PRAGMA index_list(users)"))
    }

    @Test
    fun `withLimit clamps the bound`() {
        assertEquals("SELECT * FROM (SELECT 1) LIMIT 100", SqlGuard.withLimit("SELECT 1", 100))
        assertEquals("SELECT * FROM (SELECT 1) LIMIT 1", SqlGuard.withLimit("SELECT 1", 0))
        assertEquals("SELECT * FROM (SELECT 1) LIMIT 1000", SqlGuard.withLimit("SELECT 1", 5000))
    }

    private fun assertRejected(sql: String) {
        try {
            SqlGuard.validate(sql)
            fail("expected '$sql' to be rejected")
        } catch (e: CybToolException) {
            assertTrue(e.code == CybError.FORBIDDEN || e.code == CybError.INVALID_ARGS)
        }
    }
}
