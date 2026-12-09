package com.curseyoubuild.client

import com.curseyoubuild.protocol.CybError
import com.curseyoubuild.protocol.JsonRpcError
import com.curseyoubuild.protocol.McpProtocol
import com.curseyoubuild.protocol.ToolCatalog
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

class CybClientTest {

    private lateinit var fake: FakeDevice
    private lateinit var storeDirectory: File

    @Before
    fun setUp() {
        fake = FakeDevice()
        storeDirectory = Files.createTempDirectory("cyb-client").toFile()
    }

    @After
    fun tearDown() {
        fake.close()
        storeDirectory.deleteRecursively()
    }

    private fun store() = CybTokenStore(File(storeDirectory, "tokens.properties"))

    @Test
    fun `initialize negotiates a session`() {
        val client = CybClient.connect(fake.device, "test-token")

        val info = client.initialize()

        assertEquals(McpProtocol.PROTOCOL_VERSION, info["protocolVersion"])
        assertEquals(McpProtocol.PROTOCOL_VERSION, client.protocolVersion)
        assertEquals(1, fake.initializeCount.get())
        @Suppress("UNCHECKED_CAST")
        val serverInfo = info["serverInfo"] as Map<String, Any?>
        assertEquals(McpProtocol.SERVER_NAME, serverInfo["name"])
    }

    @Test
    fun `tools list mirrors the catalog`() {
        val client = CybClient.connect(fake.device, "test-token")

        val tools = client.listTools()

        assertEquals(ToolCatalog.ALL.size, tools.size)
        assertTrue(tools.any { it.name == ToolCatalog.Names.UI_TREE })
        assertTrue(tools.all { it.inputSchema["type"] == "object" })
    }

    @Test
    fun `call returns structured content and text`() {
        val client = CybClient.connect(fake.device, "test-token")

        val result = client.call("app.state", mapOf("include" to listOf("activities")))

        assertFalse(result.isError)
        assertEquals("app.state", result.toolName)
        assertEquals("ok: app.state", result.text)
        assertEquals(true, result.structured["ok"])
        assertEquals("ok: app.state", result.content())
        assertEquals("app.state", fake.calledTools.single().first)
    }

    @Test
    fun `tool failures keep their code`() {
        fake.failCalls = mapOf("db.query" to CybError.FORBIDDEN)
        val client = CybClient.connect(fake.device, "test-token")

        val result = client.call("db.query", mapOf("sql" to "SELECT 1"))

        assertTrue(result.isError)
        assertEquals(CybError.FORBIDDEN, result.errorCode)
        assertTrue(result.failedWith(CybError.FORBIDDEN))
        assertEquals("failed: db.query", result.content())
    }

    @Test
    fun `json-rpc errors become CybExceptions`() {
        fake.jsonRpcError = JsonRpcError.INVALID_PARAMS to "bad arguments"
        val client = CybClient.connect(fake.device, "test-token")

        val error = runCatching { client.call("app.state") }.exceptionOrNull() as CybException

        assertEquals(CybError.INVALID_ARGS, error.code)
        assertEquals("bad arguments", error.message)
        assertEquals(200, error.status)
    }

    @Test
    fun `a forgotten session is re-created once`() {
        val client = CybClient.connect(fake.device, "test-token")
        client.ping()
        fake.expireNext = true

        client.ping()

        assertEquals(2, fake.initializeCount.get())
    }

    @Test
    fun `pairing stores the token and unlocks the session`() {
        val store = store()

        val client = CybClient.connectOrPair(fake.device, "123456", store)

        assertTrue(client.isPaired())
        assertEquals("test-token", store.get(fake.device))
        assertEquals(true, client.call("app.state").structured["ok"])
    }

    @Test
    fun `an unpaired device without a pin is rejected`() {
        val error = runCatching { CybClient.connectOrPair(fake.device, null, null) }
            .exceptionOrNull() as CybException

        assertEquals(CybError.NOT_PAIRED, error.code)
    }

    @Test
    fun `a wrong pin fails with invalid_pin`() {
        val error = runCatching { CybClient.pair(fake.device, "000000", store = null) }
            .exceptionOrNull() as CybException

        assertEquals(CybError.INVALID_PIN, error.code)
        assertEquals(403, error.status)
    }

    @Test
    fun `an unknown token fails with 401`() {
        val client = CybClient.connect(fake.device, "wrong-token")

        val error = runCatching { client.call("app.state") }.exceptionOrNull() as CybException

        assertEquals(CybError.UNAUTHORIZED, error.code)
        assertEquals(401, error.status)
    }

    @Test
    fun `unpair forgets the token locally and on the device`() {
        val store = store()
        val client = CybClient.connectOrPair(fake.device, "123456", store)

        client.unpair()

        assertFalse(client.isPaired())
        assertNull(store.get(fake.device))
        assertEquals(1, fake.unpairCount.get())
    }

    @Test
    fun `a stored token is reused without a pin`() {
        val store = store()
        store.put(fake.device, "test-token")

        val client = CybClient.connectStored(fake.device, store)

        assertTrue(client != null)
        assertEquals(true, client!!.call("app.state").structured["ok"])
    }

    @Test
    fun `connectStored returns null for an unpaired device`() {
        assertNull(CybClient.connectStored(fake.device, store()))
    }
}
