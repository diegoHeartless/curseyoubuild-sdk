package com.curseyoubuild.client

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

class CybTokenStoreTest {

    private lateinit var directory: File

    @Before
    fun setUp() {
        directory = Files.createTempDirectory("cyb-token-store").toFile()
    }

    @After
    fun tearDown() {
        directory.deleteRecursively()
    }

    private fun file(name: String = "tokens.properties") = File(directory, name)

    @Test
    fun `tokens round-trip per package and port`() {
        val store = CybTokenStore(file())
        store.put("com.example.app:8765", "alpha")
        store.put("com.example.app:8766", "beta")
        store.put("com.other:8765", "gamma")

        val reloaded = CybTokenStore(file())
        assertEquals("alpha", reloaded.get("com.example.app:8765"))
        assertEquals("beta", reloaded.get("com.example.app:8766"))
        assertEquals("gamma", reloaded.get("com.other:8765"))
        assertNull(reloaded.get("com.other:8766"))
    }

    @Test
    fun `remove drops only the matching entry`() {
        val store = CybTokenStore(file())
        store.put("a:1", "x")
        store.put("b:1", "y")
        store.remove("a:1")

        val reloaded = CybTokenStore(file())
        assertNull(reloaded.get("a:1"))
        assertEquals("y", reloaded.get("b:1"))
        assertEquals(listOf("b:1"), reloaded.keys())
    }

    @Test
    fun `missing files yield no tokens`() {
        val store = CybTokenStore(file("missing.properties"))
        assertNull(store.get("a:1"))
        assertTrue(store.keys().isEmpty())
    }

    @Test
    fun `writing creates parent directories`() {
        val target = File(File(directory, "nested/deeper"), "tokens.properties")
        CybTokenStore(target).put("a:1", "x")

        assertTrue(target.isFile)
        assertEquals("x", CybTokenStore(target).get("a:1"))
    }

    @Test
    fun `clear deletes the backing file`() {
        val store = CybTokenStore(file())
        store.put("a:1", "x")
        store.clear()

        assertTrue(!file().exists())
        assertNull(CybTokenStore(file()).get("a:1"))
    }

    @Test
    fun `key combines package and port`() {
        val device = CybDevice(
            packageName = "com.example",
            label = null,
            port = 8765,
            paired = true,
            pairingActive = false,
        )
        assertEquals("com.example:8765", CybTokenStore.key(device))
    }
}
