package com.curseyoubuild.client

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.security.KeyPairGenerator
import java.security.spec.ECGenParameterSpec

class CybDiscoveryTest {

    private lateinit var fake: FakeDevice

    @Before
    fun setUp() {
        fake = FakeDevice()
    }

    @After
    fun tearDown() {
        fake.close()
    }

    @Test
    fun `probe finds a running instance`() {
        val device = CybDiscovery.probe(fake.port, timeoutMs = 2000)

        assertEquals("com.example.app", device!!.packageName)
        assertEquals(fake.port, device.port)
        assertEquals("Pixel", device.deviceModel)
        assertEquals(fake.device.toolCount, device.toolCount)
        assertTrue(device.describe().contains("com.example.app"))
    }

    @Test
    fun `probe ignores ports that are not an SDK`() {
        assertNull(CybDiscovery.probe(1, timeoutMs = 250))
    }

    @Test
    fun `health returns the raw payload`() {
        val health = CybDiscovery.health(fake.port, timeoutMs = 2000)

        assertEquals("curseyoubuild", health["service"])
        assertEquals("com.example.app", health["package"])
    }

    @Test
    fun `fromHealth maps optional fields`() {
        val device = CybDiscovery.fromHealth(
            mapOf(
                "package" to "com.example",
                "label" to "Example",
                "port" to 8765,
                "paired" to true,
                "pairing_active" to false,
                "tools" to 25,
            ),
            port = 8765,
        )

        assertEquals("com.example", device.packageName)
        assertEquals("Example", device.label)
        assertEquals(25, device.toolCount)
        assertTrue(device.paired)
        assertEquals("http://127.0.0.1:8765", device.endpoint)
        assertFalse(device.signatureMode)
    }

    @Test
    fun `a signature build is discovered without app metadata`() {
        FakeDevice(signingPublicKey = KeyPairGenerator.getInstance("EC").apply {
            initialize(ECGenParameterSpec("secp256r1"))
        }.generateKeyPair().public).use { signatureFake ->
            val device = CybDiscovery.probe(signatureFake.port, timeoutMs = 2000)!!

            assertTrue(device.signatureMode)
            assertNull(device.packageName)
            assertNull(device.label)
            assertEquals(listOf("test-key"), device.keyIds)
            assertEquals(signatureFake.port, device.port)
            assertTrue(device.describe().contains("auth=signature"))
        }
    }

    @Test
    fun `the token store keeps signature devices apart by port`() {
        val device = CybDiscovery.fromHealth(
            mapOf("port" to 8765, "paired" to false, "auth" to "signature"),
            port = 8765,
        )

        assertEquals("unknown:8765", CybTokenStore.key(device))
    }
}
