package com.curseyoubuild.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class McpProtocolTest {

    @Test
    fun `result envelope is valid json-rpc`() {
        val json = Json.parseObject(McpProtocol.result(7, mapOf("ok" to true)))
        assertEquals("2.0", json["jsonrpc"])
        assertEquals(7L, json["id"])
        @Suppress("UNCHECKED_CAST")
        assertEquals(true, (json["result"] as Map<String, Any?>)["ok"])
    }

    @Test
    fun `error envelope omits absent data`() {
        val plain = Json.parseObject(McpProtocol.error(null, JsonRpcError.INVALID_PARAMS, "bad"))
        @Suppress("UNCHECKED_CAST")
        val error = plain["error"] as Map<String, Any?>
        assertEquals(JsonRpcError.INVALID_PARAMS.toLong(), error["code"])
        assertEquals("bad", error["message"])
        assertFalse(error.containsKey("data"))

        val withData = Json.parseObject(McpProtocol.error(1, JsonRpcError.INTERNAL_ERROR, "boom", mapOf("detail" to "x")))
        @Suppress("UNCHECKED_CAST")
        val data = (withData["error"] as Map<String, Any?>)["data"] as Map<String, Any?>
        assertEquals("x", data["detail"])
    }

    @Test
    fun `tool result puts text first and appends images`() {
        val result = McpProtocol.toolResult(
            structured = mapOf("ok" to true, "count" to 2),
            text = "hello",
            images = listOf(McpProtocol.imageContent("AAAA")),
        )
        @Suppress("UNCHECKED_CAST")
        val content = result["content"] as List<Map<String, Any?>>
        assertEquals(2, content.size)
        assertEquals("text", content[0]["type"])
        assertEquals("hello", content[0]["text"])
        assertEquals("image", content[1]["type"])
        assertEquals("image/png", content[1]["mimeType"])
        assertEquals("AAAA", content[1]["data"])
        assertFalse(result.containsKey("isError"))
    }

    @Test
    fun `errors carry isError and structured payload`() {
        val result = McpProtocol.toolResult(
            structured = mapOf("ok" to false, "error" to mapOf("code" to CybError.TIMEOUT, "message" to "slow")),
            text = "timeout: slow",
            isError = true,
        )
        assertEquals(true, result["isError"])
        @Suppress("UNCHECKED_CAST")
        val structured = result["structuredContent"] as Map<String, Any?>
        assertEquals(false, structured["ok"])
    }

    @Test
    fun `initialize result advertises tools and a version`() {
        val result = McpProtocol.initializeResult()
        assertEquals(McpProtocol.PROTOCOL_VERSION, result["protocolVersion"])
        @Suppress("UNCHECKED_CAST")
        val capabilities = result["capabilities"] as Map<String, Any?>
        assertTrue(capabilities.containsKey("tools"))
        @Suppress("UNCHECKED_CAST")
        val info = result["serverInfo"] as Map<String, Any?>
        assertEquals(McpProtocol.SERVER_NAME, info["name"])
    }
}
