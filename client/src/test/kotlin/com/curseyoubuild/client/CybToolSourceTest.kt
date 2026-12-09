package com.curseyoubuild.client

import com.curseyoubuild.protocol.CybError
import com.curseyoubuild.protocol.Json
import com.curseyoubuild.protocol.ToolCatalog
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class CybToolSourceTest {

    private lateinit var fake: FakeDevice

    @Before
    fun setUp() {
        fake = FakeDevice()
    }

    @After
    fun tearDown() {
        fake.close()
    }

    private fun client() = CybClient.connect(fake.device, "test-token")

    @Test
    fun `offline descriptors need no device`() {
        val tools = CybTools.offline("android_")

        assertEquals(ToolCatalog.ALL.size, tools.size)
        assertTrue(tools.all { it.name.startsWith("android_") })
        assertTrue(tools.any { it.name == "android_" + ToolCatalog.Names.UI_TREE })
    }

    @Test
    fun `openai tool json has the expected shape`() {
        val json = Json.parse(CybTools.toOpenAiToolsJson(CybTools.offline())) as List<*>
        @Suppress("UNCHECKED_CAST")
        val first = json.first() as Map<String, Any?>

        assertEquals("function", first["type"])
        @Suppress("UNCHECKED_CAST")
        val function = first["function"] as Map<String, Any?>
        assertEquals(ToolCatalog.ALL.first().name, function["name"])
        assertTrue((function["description"] as String).isNotEmpty())
        @Suppress("UNCHECKED_CAST")
        val parameters = function["parameters"] as Map<String, Any?>
        assertEquals("object", parameters["type"])
    }

    @Test
    fun `the source applies the prefix and strips it again`() {
        val source = CybToolSource(client(), prefix = "android_")

        val tools = source.tools()
        assertTrue(tools.all { it.name.startsWith("android_") })

        val result = source.call("android_" + ToolCatalog.Names.APP_STATE)
        assertFalse(result.isError)
        assertEquals(ToolCatalog.Names.APP_STATE, fake.calledTools.single().first)
    }

    @Test
    fun `names from another source are rejected`() {
        val source = CybToolSource(client(), prefix = "android_")

        val error = runCatching { source.call("ui.tree") }.exceptionOrNull() as CybException

        assertEquals(CybError.UNKNOWN_TOOL, error.code)
        assertTrue(fake.calledTools.isEmpty())
    }

    @Test
    fun `the filter narrows the surface`() {
        val source = CybToolSource(client(), filter = { it.name.startsWith("ui.") })

        val tools = source.tools()

        assertTrue(tools.isNotEmpty())
        assertTrue(tools.all { it.name.startsWith("ui.") })
    }

    @Test
    fun `callJson parses arguments and renders text`() {
        val source = CybToolSource(client())

        val text = source.callJson(ToolCatalog.Names.UI_FIND, """{"selector":{"text":"Save"}}""")

        assertEquals("ok: " + ToolCatalog.Names.UI_FIND, text)
        @Suppress("UNCHECKED_CAST")
        val arguments = fake.calledTools.single().second
        @Suppress("UNCHECKED_CAST")
        assertEquals("Save", (arguments["selector"] as Map<String, Any?>)["text"])
    }

    @Test
    fun `parseArguments rejects non-objects`() {
        assertTrue(CybTools.parseArguments(null).isEmpty())
        assertTrue(CybTools.parseArguments("  ").isEmpty())

        val error = runCatching { CybTools.parseArguments("[1,2]") }.exceptionOrNull() as CybException
        assertEquals(CybError.INVALID_ARGS, error.code)
    }

    @Test
    fun `a tool the device does not know is not retried`() {
        fake.tools = mapOf("tools" to emptyList<Map<String, Any?>>())
        val source = CybToolSource(client())

        val result = source.call(ToolCatalog.Names.APP_STATE)

        assertTrue(result.failedWith(CybError.UNKNOWN_TOOL))
        assertEquals(1, fake.calledTools.size)
        assertEquals(1, fake.toolsListCount.get())
    }

    @Test
    fun `a known tool that fails as unknown is retried once`() {
        fake.failCalls = mapOf(ToolCatalog.Names.APP_STATE to CybError.UNKNOWN_TOOL)
        val source = CybToolSource(client())

        val result = source.call(ToolCatalog.Names.APP_STATE)

        assertTrue(result.failedWith(CybError.UNKNOWN_TOOL))
        assertEquals(2, fake.calledTools.size)
    }

    @Test
    fun `render keeps image information visible to the model`() {
        val result = CybToolResult(
            toolName = "ui.screenshot",
            structured = mapOf("ok" to true),
            text = "screenshot",
            images = listOf(CybImage("image/png", "QUJD")),
            isError = false,
        )

        assertEquals("ABC", CybTools.decode("QUJD").toString(Charsets.UTF_8))
        assertTrue(CybTools.render(result).startsWith("screenshot"))
        assertTrue(CybTools.render(result).contains("image/png 3B"))
        assertEquals("ABC", CybTools.firstImage(result)!!.toString(Charsets.UTF_8))
    }
}
