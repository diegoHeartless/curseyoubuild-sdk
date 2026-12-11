package com.curseyoubuild.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolCatalogTest {

    @Test
    fun `every tool has a unique name and an object schema`() {
        val names = ToolCatalog.names()
        assertEquals(names.size, names.toSet().size)
        assertTrue("expected a non-trivial tool surface", names.size >= 20)

        for (spec in ToolCatalog.ALL) {
            assertTrue("empty description for ${spec.name}", spec.description.isNotBlank())
            val schema = spec.inputSchema
            assertEquals("${spec.name} schema type", "object", schema["type"])
            @Suppress("UNCHECKED_CAST")
            val properties = schema["properties"] as? Map<String, Any?>
            assertNotNull("${spec.name} has no properties block", properties)
            @Suppress("UNCHECKED_CAST")
            val required = schema["required"] as? List<String> ?: emptyList()
            for (name in required) {
                assertTrue("${spec.name} requires unknown property '$name'", properties!!.containsKey(name))
            }
        }
    }

    @Test
    fun `catalog is addressable by name`() {
        for (spec in ToolCatalog.ALL) {
            assertEquals(spec, ToolCatalog.find(spec.name))
            assertEquals(spec, ToolCatalog.BY_NAME[spec.name])
        }
        assertNull(ToolCatalog.find("does.not.exist"))
    }

    @Test
    fun `names constants match the catalog`() {
        val declared = ToolCatalog.Names::class.java.declaredFields
            .filter { java.lang.reflect.Modifier.isStatic(it.modifiers) && it.type == String::class.java }
            .map { it.get(null) as String }
        assertEquals(ToolCatalog.names().toSet(), declared.toSet())
    }

    @Test
    fun `listJson is a tools list with schemas`() {
        val json = ToolCatalog.listJson()
        @Suppress("UNCHECKED_CAST")
        val tools = json["tools"] as List<Map<String, Any?>>
        assertEquals(ToolCatalog.ALL.size, tools.size)
        val first = tools.first()
        assertNotNull(first["name"])
        assertNotNull(first["description"])
        assertNotNull(first["inputSchema"])
        @Suppress("UNCHECKED_CAST")
        val annotations = first["annotations"] as Map<String, Any?>
        assertTrue(annotations.containsKey("readOnlyHint"))
    }

    @Test
    fun `mutating tools are flagged not read-only`() {
        val mutating = ToolCatalog.ALL.filter { !it.readOnly }.map { it.name }.toSet()
        assertTrue(mutating.contains(ToolCatalog.Names.INPUT_TAP))
        assertTrue(mutating.contains(ToolCatalog.Names.INPUT_TYPE))
        assertTrue(ToolCatalog.find(ToolCatalog.Names.UI_TREE)!!.readOnly)
    }

    @Test
    fun `auth whoami is read-only and addressable`() {
        val spec = ToolCatalog.find(ToolCatalog.Names.AUTH_WHOAMI)
        assertNotNull(spec)
        assertTrue(spec!!.readOnly)
        assertEquals("auth.whoami", CybProtocol.toolName(CybProtocol.toolPath(spec.name)))
    }

    @Test
    fun `tool paths parse only single-segment names`() {
        assertEquals("/tool/ui.tree", CybProtocol.toolPath("ui.tree"))
        assertEquals("ui.tree", CybProtocol.toolName("/tool/ui.tree"))
        assertNull(CybProtocol.toolName("/tool/"))
        assertNull(CybProtocol.toolName("/tool/a/b"))
        assertNull(CybProtocol.toolName("/mcp"))
        for (name in ToolCatalog.names()) {
            assertEquals(name, CybProtocol.toolName(CybProtocol.toolPath(name)))
        }
    }
}
