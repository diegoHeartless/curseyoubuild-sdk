package com.curseyoubuild.sdk.internal

import com.curseyoubuild.protocol.CybError
import com.curseyoubuild.protocol.CybToolException
import com.curseyoubuild.protocol.Json
import com.curseyoubuild.protocol.JsonRpcError
import com.curseyoubuild.protocol.McpProtocol
import com.curseyoubuild.protocol.ToolCatalog
import com.curseyoubuild.sdk.internal.http.HttpRequest
import com.curseyoubuild.sdk.internal.http.HttpResponse
import java.security.SecureRandom
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

/**
 * MCP over Streamable HTTP, JSON-RPC 2.0 flavour.
 *
 * Only the POST half of the transport is implemented: requests get a single JSON response, no SSE
 * stream is offered, and `GET /mcp` is answered with 405 so clients fall back to POST immediately
 * instead of waiting on an idle stream. That is enough for a debugging session where the server
 * never needs to push notifications on its own.
 */
internal class McpEndpoint(
    private val installation: CybInstallation,
    private val dispatcher: CybToolDispatcher,
) {

    private companion object {
        const val MAX_TEXT_CONTENT_CHARS = 16000
    }

    private val sessions: MutableSet<String> = Collections.newSetFromMap(ConcurrentHashMap())
    private val random = SecureRandom()

    fun handle(request: HttpRequest): HttpResponse {
        val sessionId = request.header(McpProtocol.HEADER_SESSION_ID)?.trim()
        if (!sessionId.isNullOrEmpty() && sessionId !in sessions) {
            return HttpResponse.error(
                404,
                CybError.NOT_FOUND,
                "unknown MCP session; re-initialize with POST ${com.curseyoubuild.protocol.CybProtocol.PATH_MCP}",
            )
        }

        val raw = request.bodyText()
        if (raw.isBlank()) {
            return HttpResponse.error(400, CybError.BAD_REQUEST, "empty request body")
        }

        val envelope = try {
            Json.parse(raw)
        } catch (e: com.curseyoubuild.protocol.CybJsonException) {
            return jsonRpc(400, McpProtocol.error(null, JsonRpcError.PARSE_ERROR, e.message ?: "invalid JSON"))
        }

        // Batches were removed from MCP; accept a single object only.
        val message = envelope as? Map<*, *>
            ?: return jsonRpc(400, McpProtocol.error(null, JsonRpcError.INVALID_REQUEST, "expected a JSON object"))

        @Suppress("UNCHECKED_CAST")
        val json = message as Map<String, Any?>
        val id = json["id"]
        val method = json["method"] as? String

        if (method == null) {
            // A response or an unknown message from the client: nothing to do.
            return HttpResponse.empty(202)
        }

        @Suppress("UNCHECKED_CAST")
        val params = (json["params"] as? Map<String, Any?>) ?: emptyMap()

        val isNotification = id == null
        return when (method) {
            McpProtocol.Method.INITIALIZE -> {
                val session = newSessionId()
                sessions.add(session)
                jsonRpc(
                    200,
                    McpProtocol.result(id, initializeResult(params)),
                    mapOf(McpProtocol.HEADER_SESSION_ID to session),
                )
            }

            McpProtocol.Method.INITIALIZED_NOTIFICATION,
            "notifications/cancelled",
            -> HttpResponse.empty(202)

            McpProtocol.Method.PING -> jsonRpc(200, McpProtocol.result(id, emptyMap<String, Any?>()))

            McpProtocol.Method.TOOLS_LIST -> jsonRpc(200, McpProtocol.result(id, ToolCatalog.listJson()))

            McpProtocol.Method.TOOLS_CALL -> jsonRpc(200, callTool(id, params))

            McpProtocol.Method.RESOURCES_LIST ->
                jsonRpc(200, McpProtocol.result(id, mapOf("resources" to emptyList<Any?>())))

            McpProtocol.Method.PROMPTS_LIST ->
                jsonRpc(200, McpProtocol.result(id, mapOf("prompts" to emptyList<Any?>())))

            else -> {
                if (isNotification) HttpResponse.empty(202)
                else jsonRpc(
                    200,
                    McpProtocol.error(id, JsonRpcError.METHOD_NOT_FOUND, "method '$method' is not supported"),
                )
            }
        }
    }

    private fun initializeResult(params: Map<String, Any?>): Map<String, Any?> {
        val requested = params["protocolVersion"] as? String
        val negotiated = if (requested != null && requested in McpProtocol.SUPPORTED_VERSIONS.split(',')) {
            requested
        } else {
            McpProtocol.PROTOCOL_VERSION
        }
        return linkedMapOf(
            "protocolVersion" to negotiated,
            "capabilities" to McpProtocol.serverCapabilities(),
            "serverInfo" to McpProtocol.serverInfo(),
            "instructions" to McpProtocol.instructions(),
        )
    }

    private fun callTool(id: Any?, params: Map<String, Any?>): String {
        val name = params["name"] as? String
            ?: return McpProtocol.error(id, JsonRpcError.INVALID_PARAMS, "missing `name`")

        @Suppress("UNCHECKED_CAST")
        val arguments = when (val raw = params["arguments"]) {
            null -> emptyMap<String, Any?>()
            is Map<*, *> -> raw as Map<String, Any?>
            else -> return McpProtocol.error(id, JsonRpcError.INVALID_PARAMS, "`arguments` must be an object")
        }

        val result = try {
            val output = dispatcher.dispatch(name, arguments)
            McpProtocol.toolResult(
                structured = output.data,
                text = output.text ?: encodeText(output.data),
                images = output.images,
            )
        } catch (e: CybToolException) {
            val error = linkedMapOf<String, Any?>("code" to e.code, "message" to e.message)
            if (e.data != null) error["data"] = e.data
            McpProtocol.toolResult(
                structured = mapOf("ok" to false, "error" to error),
                text = "${e.code}: ${e.message}",
                isError = true,
            )
        } catch (e: Exception) {
            McpProtocol.toolResult(
                structured = mapOf(
                    "ok" to false,
                    "error" to mapOf("code" to CybError.INTERNAL, "message" to (e.message ?: e.javaClass.name)),
                ),
                text = "${CybError.INTERNAL}: ${e.message ?: e.javaClass.name}",
                isError = true,
            )
        }
        return McpProtocol.result(id, result)
    }

    private fun encodeText(data: Map<String, Any?>): String {
        val text = Json.write(data)
        return if (text.length <= MAX_TEXT_CONTENT_CHARS) {
            text
        } else {
            text.substring(0, MAX_TEXT_CONTENT_CHARS) + "…(truncated, see structuredContent)"
        }
    }

    private fun jsonRpc(status: Int, payload: String, headers: Map<String, String> = emptyMap()): HttpResponse =
        HttpResponse.json(payload, status, headers + mapOf("Cache-Control" to "no-store"))

    private fun newSessionId(): String {
        val bytes = ByteArray(16)
        random.nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) } + "-${installation.packageName.hashCode().toUInt().toString(16)}"
    }
}
