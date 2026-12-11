package com.curseyoubuild.sdk.internal

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyAllowListTest {

    private val keyA = byteArrayOf(0x30, 0x59, 0x30, 0x13, 0x06, 0x07)
    private val keyB = byteArrayOf(1, 2, 3, 4, 5)

    private fun encoded(bytes: ByteArray) = encodeBase64Url(bytes)

    @Test
    fun `entries parse with comments, whitespace and separators`() {
        val list = KeyAllowList(
            listOf(
                """
                # provisioned agents
                keyA:${encoded(keyA)},   # alice
                keyB:${encoded(keyB)}

                garbage-without-key
                keyC:!!!not-base64!!!
                :${encoded(keyA)}
                """.trimIndent(),
            ),
        )

        assertEquals(listOf("keyA", "keyB"), list.keyIds())
        assertArrayEquals(keyA, list.lookup("keyA"))
        assertArrayEquals(keyB, list.lookup("keyB"))
        assertNull(list.lookup("keyC"))
        assertEquals(2, list.size())
    }

    @Test
    fun `an empty or blank list means pin mode`() {
        assertTrue(KeyAllowList(emptyList()).isEmpty())
        assertTrue(KeyAllowList(listOf("  ", "# only comments", "")).isEmpty())
        assertTrue(KeyAllowList(KeyAllowList.split(null)).isEmpty())
    }

    @Test
    fun `standard base64 with padding is accepted`() {
        val padded = java.util.Base64.getEncoder().encodeToString(keyA)

        val list = KeyAllowList(listOf("keyA:$padded"))

        assertArrayEquals(keyA, list.lookup("keyA"))
    }

    @Test
    fun `the first declaration of a duplicate key id wins`() {
        val list = KeyAllowList(
            listOf(
                "keyA:${encoded(keyA)}",
                "keyA:${encoded(keyB)}",
            ),
        )

        assertEquals(1, list.size())
        assertArrayEquals(keyA, list.lookup("keyA"))
    }

    @Test
    fun `toString never renders key material`() {
        val text = KeyAllowList(listOf("keyA:${encoded(keyA)}")).toString()

        assertEquals("KeyAllowList(1 keys)", text)
        assertTrue(!text.contains("keyA"))
    }
}
