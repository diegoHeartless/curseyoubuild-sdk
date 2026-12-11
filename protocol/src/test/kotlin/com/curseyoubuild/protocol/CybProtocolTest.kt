package com.curseyoubuild.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CybProtocolTest {

    @Test
    fun `keyId is stable and non-reversible`() {
        // Part of the wire contract: a whitelist entry is written against this id, so a change here
        // invalidates every provisioned key.
        assertEquals("LPJNul-wow4", CybProtocol.keyIdOf("hello".toByteArray(Charsets.UTF_8)))
        assertEquals(11, CybProtocol.keyIdOf(ByteArray(0)).length)
        assertTrue(!CybProtocol.keyIdOf(ByteArray(0)).contains('='))
    }

    @Test
    fun `signing message carries domain, key id and nonce`() {
        assertEquals(
            "curseyoubuild/v1/pair\nLPJNul-wow4\nNONCE",
            CybProtocol.pairSigningMessage("LPJNul-wow4", "NONCE"),
        )
    }
}
