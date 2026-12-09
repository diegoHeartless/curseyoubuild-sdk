package com.curseyoubuild.client

import com.curseyoubuild.protocol.CybError
import com.curseyoubuild.protocol.Json
import java.util.Base64

/**
 * Stateless helpers for turning the SDK tool surface into model-facing descriptors.
 *
 * Used by [CybToolSource] and by callers that build their own tool list (the schema is identical to
 * what the device reports, so a prompt can be prepared without a connection).
 */
object CybTools {

    /** Every tool, straight from the shared catalog — no device round trip. */
    @JvmStatic
    @JvmOverloads
    fun offline(prefix: String = ""): List<CybTool> =
        CybTool.offline().map { it.renamed(prefix + it.name) }

    /** OpenAI-compatible `tools` array; pass [CybClient.listTools] or [offline]. */
    @JvmStatic
    fun toOpenAiToolsJson(tools: List<CybTool>): String = Json.write(tools.map { it.toFunctionTool() })

    /** Parses model-produced arguments; `null`/blank mean "no arguments". */
    @JvmStatic
    fun parseArguments(argumentsJson: String?): Map<String, Any?> {
        if (argumentsJson.isNullOrBlank()) return emptyMap()
        return try {
            Json.parseObject(argumentsJson)
        } catch (e: Exception) {
            throw CybException(
                "tool arguments are not a JSON object: ${e.message}",
                code = CybError.INVALID_ARGS,
                cause = e,
            )
        }
    }

    /** Renders a result as text for a model turn, describing inline images instead of dropping them. */
    @JvmStatic
    fun render(result: CybToolResult): String {
        val body = result.content()
        if (result.images.isEmpty()) return body
        val images = result.images.joinToString(", ") { "${it.mimeType} ${it.bytes().size}B (base64)" }
        return "$body\n[images: $images]"
    }

    /** First image as raw bytes, if the call returned any. */
    @JvmStatic
    fun firstImage(result: CybToolResult): ByteArray? = result.images.firstOrNull()?.bytes()

    /** Decodes a base64 image block. */
    @JvmStatic
    fun decode(base64: String): ByteArray = Base64.getDecoder().decode(base64)
}

/**
 * Bridges the device tool surface into an agent's tool registry.
 *
 * The source owns the naming rule (an optional [prefix] so Android tools never collide with the
 * agent's own tools), the argument parsing and the JSON-RPC session behind them:
 *
 * ```kotlin
 * val source = CybToolSource(client, prefix = "android_")
 * val tools  = CybTools.toOpenAiToolsJson(source.tools())   // send to the model
 * val output = source.callJson("android_ui.tree", call.arguments)
 * ```
 *
 * The list is fetched once and cached; call [refresh] after a device update.
 */
class CybToolSource @JvmOverloads constructor(
    private val client: CybClient,
    private val prefix: String = "",
    private val filter: (CybTool) -> Boolean = { true },
) {

    @Volatile
    private var cache: List<CybTool>? = null

    /** Tool descriptors with [prefix] applied; fetched from the device on first use. */
    fun tools(): List<CybTool> = cache ?: synchronized(this) {
        cache ?: load().also { cache = it }
    }

    /** Re-reads `tools/list` from the device. */
    fun refresh(): List<CybTool> = synchronized(this) {
        load().also { cache = it }
    }

    /** Executes a prefixed tool with raw JSON arguments, returning the text for the model. */
    fun callJson(name: String, argumentsJson: String?): String =
        CybTools.render(call(name, CybTools.parseArguments(argumentsJson)))

    /** Executes a prefixed tool with parsed arguments. */
    fun call(name: String, arguments: Map<String, Any?> = emptyMap()): CybToolResult {
        val bare = bareName(name)
        val result = client.call(bare, arguments)
        if (result.isError) {
            // An unknown tool usually means the device runs an older SDK: refresh once, then rethrow.
            if (result.failedWith(CybError.UNKNOWN_TOOL) && refresh().none { it.name == name }) return result
            if (result.failedWith(CybError.UNKNOWN_TOOL)) return client.call(bare, arguments)
        }
        return result
    }

    /** Strips [prefix], rejecting names that do not belong to this source. */
    private fun bareName(name: String): String {
        val bare = if (prefix.isEmpty()) name else name.removePrefix(prefix)
        if (bare == name && prefix.isNotEmpty()) {
            throw CybException("'$name' is not a Curse You Build tool (expected prefix '$prefix')", code = CybError.UNKNOWN_TOOL)
        }
        return bare
    }

    private fun load(): List<CybTool> = client.listTools()
        .filter(filter)
        .map { it.renamed(prefix + it.name) }
}
