package com.curseyoubuild.protocol

/** MCP (Model Context Protocol) constants for the Streamable HTTP transport. */
object McpProtocol {

    const val PROTOCOL_VERSION = "2025-06-18"
    const val SUPPORTED_VERSIONS = "2025-06-18,2025-03-26,2024-11-05"

    const val HEADER_SESSION_ID = "Mcp-Session-Id"
    const val HEADER_PROTOCOL_VERSION = "MCP-Protocol-Version"

    const val CONTENT_TYPE_JSON = "application/json"

    object Method {
        const val INITIALIZE = "initialize"
        const val INITIALIZED_NOTIFICATION = "notifications/initialized"
        const val PING = "ping"
        const val TOOLS_LIST = "tools/list"
        const val TOOLS_CALL = "tools/call"
        const val RESOURCES_LIST = "resources/list"
        const val PROMPTS_LIST = "prompts/list"
    }

    object ContentType {
        const val TEXT = "text"
        const val IMAGE = "image"
    }

    const val SERVER_NAME = "curseyoubuild"
    const val SERVER_TITLE = "Curse You Build"
    const val SERVER_VERSION = "0.1.0"

    /** Capability block advertised by `initialize`. */
    fun serverCapabilities(): Map<String, Any?> = mapOf(
        "tools" to mapOf("listChanged" to false),
    )

    fun serverInfo(): Map<String, Any?> = mapOf(
        "name" to SERVER_NAME,
        "title" to SERVER_TITLE,
        "version" to SERVER_VERSION,
    )

    fun instructions(): String = """
        Debug tools for the host Android application. Call `app.state` and `ui.tree` to see
        what is on screen, `ui.screenshot` for pixels, `checks.run` for a quick health pass, and the
        `input.*` / `app.*` tools to drive the app. Results carry `structuredContent`; failures set
        `isError` with a stable `error.code`.
    """.trimIndent()

    fun initializeResult(): Map<String, Any?> = mapOf(
        "protocolVersion" to PROTOCOL_VERSION,
        "capabilities" to serverCapabilities(),
        "serverInfo" to serverInfo(),
        "instructions" to instructions(),
    )

    /** Builds a successful JSON-RPC response envelope. */
    fun result(id: Any?, result: Any?): String = Json.write(
        mapOf("jsonrpc" to "2.0", "id" to id, "result" to result),
    )

    fun error(id: Any?, code: Int, message: String, data: Any? = null): String {
        val error = LinkedHashMap<String, Any?>()
        error["code"] = code
        error["message"] = message
        if (data != null) error["data"] = data
        return Json.write(mapOf("jsonrpc" to "2.0", "id" to id, "error" to error))
    }

    /** Wraps tool output into an MCP `tools/call` result. */
    fun toolResult(
        structured: Map<String, Any?>,
        text: String? = null,
        images: List<Map<String, Any?>> = emptyList(),
        isError: Boolean = false,
    ): Map<String, Any?> {
        val content = ArrayList<Map<String, Any?>>(images.size + 1)
        if (text != null) {
            content.add(mapOf("type" to ContentType.TEXT, "text" to text))
        }
        content.addAll(images)
        val result = LinkedHashMap<String, Any?>()
        result["content"] = content
        result["structuredContent"] = structured
        if (isError) result["isError"] = true
        return result
    }

    /** Builds an MCP image content block from base64 PNG data. */
    fun imageContent(base64Data: String, mimeType: String = "image/png"): Map<String, Any?> =
        mapOf("type" to ContentType.IMAGE, "data" to base64Data, "mimeType" to mimeType)
}
