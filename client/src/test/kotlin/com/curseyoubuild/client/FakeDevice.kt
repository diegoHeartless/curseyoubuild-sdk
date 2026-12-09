package com.curseyoubuild.client

import com.curseyoubuild.protocol.CybError
import com.curseyoubuild.protocol.CybProtocol
import com.curseyoubuild.protocol.Json
import com.curseyoubuild.protocol.McpProtocol
import com.curseyoubuild.protocol.ToolCatalog
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/**
 * In-process stand-in for the on-device server: health, pairing and the MCP endpoint.
 *
 * It implements just enough of the wire contract to exercise [CybClient] and [CybToolSource].
 */
internal class FakeDevice(
    private val token: String = "test-token",
    private val pin: String = "123456",
) : AutoCloseable {

    private val server: HttpServer = HttpServer.create(InetSocketAddress(CybProtocol.LOOPBACK_HOST, 0), 0)

    val port: Int get() = server.address.port

    val device: CybDevice
        get() = CybDevice(
            packageName = "com.example.app",
            label = "Example",
            port = port,
            paired = true,
            pairingActive = false,
            deviceModel = "Pixel",
            appVersionName = "1.0",
            deviceSdk = 34,
            toolCount = ToolCatalog.ALL.size,
        )

    val initializeCount = AtomicInteger()
    val toolsListCount = AtomicInteger()
    val unpairCount = AtomicInteger()
    val calledTools = CopyOnWriteArrayList<Pair<String, Map<String, Any?>>>()

    /** `tools/list` payload; replace to simulate a device with a different tool surface. */
    var tools: Map<String, Any?> = ToolCatalog.listJson()

    /** Tool name to the error code the fake answers with. */
    var failCalls: Map<String, String> = emptyMap()

    /** When set, every `tools/call` answers with this JSON-RPC error instead of a result. */
    var jsonRpcError: Pair<Int, String>? = null

    /** Answers 404 once to the next non-`initialize` request, like a server that restarted. */
    @Volatile
    var expireNext: Boolean = false

    private var currentSession: String? = null
    private var sessionCounter = 0

    init {
        server.createContext("/") { exchange -> handle(exchange) }
        server.start()
    }

    override fun close() {
        server.stop(0)
    }

    private fun handle(exchange: HttpExchange) {
        try {
            val body = exchange.requestBody.readBytes().toString(StandardCharsets.UTF_8)
            val path = exchange.requestURI.path
            when (path) {
                CybProtocol.PATH_HEALTH -> respond(exchange, 200, Json.write(health()))
                CybProtocol.PATH_PAIR -> handlePair(exchange, body)
                CybProtocol.PATH_UNPAIR -> handleUnpair(exchange)
                CybProtocol.PATH_MCP -> handleMcp(exchange, body)
                else -> respond(
                    exchange,
                    404,
                    Json.write(mapOf("ok" to false, "error" to error(CybError.NOT_FOUND, "no route for $path"))),
                )
            }
        } finally {
            exchange.close()
        }
    }

    private fun health(): Map<String, Any?> = mapOf(
        "service" to "curseyoubuild",
        "package" to "com.example.app",
        "label" to "Example",
        "port" to port,
        "paired" to true,
        "pairing_active" to false,
        "tools" to ToolCatalog.ALL.size,
        "device_model" to "Pixel",
        "app_version_name" to "1.0",
        "device_sdk" to 34,
    )

    private fun handlePair(exchange: HttpExchange, body: String) {
        val submitted = runCatching { Json.parseObject(body)["pin"] as? String }.getOrNull()
        if (submitted != pin) {
            respond(
                exchange,
                403,
                Json.write(mapOf("ok" to false, "error" to error(CybError.INVALID_PIN, "wrong pin"))),
            )
            return
        }
        respond(exchange, 200, Json.write(mapOf("ok" to true, "token" to token)))
    }

    private fun handleUnpair(exchange: HttpExchange) {
        if (!authorized(exchange)) return
        unpairCount.incrementAndGet()
        respond(exchange, 200, Json.write(mapOf("ok" to true)))
    }

    private fun handleMcp(exchange: HttpExchange, body: String) {
        if (!authorized(exchange)) return

        val request = runCatching { Json.parseObject(body) }.getOrNull()
        val method = request?.get("method") as? String
        val id = request?.get("id")

        if (method == null) {
            respond(exchange, 202, null)
            return
        }

        if (method != McpProtocol.Method.INITIALIZE &&
            method != McpProtocol.Method.INITIALIZED_NOTIFICATION
        ) {
            if (expireNext) {
                expireNext = false
                currentSession = null
                respond(exchange, 404, Json.write(mapOf("ok" to false, "error" to error(CybError.NOT_FOUND, "session gone"))))
                return
            }
            val session = exchange.requestHeaders.getFirst(McpProtocol.HEADER_SESSION_ID)
            if (currentSession == null || session != currentSession) {
                respond(exchange, 404, Json.write(mapOf("ok" to false, "error" to error(CybError.NOT_FOUND, "unknown session"))))
                return
            }
        }

        val payload = when (method) {
            McpProtocol.Method.INITIALIZE -> {
                initializeCount.incrementAndGet()
                currentSession = "session-${++sessionCounter}"
                McpProtocol.result(id, McpProtocol.initializeResult())
            }
            McpProtocol.Method.INITIALIZED_NOTIFICATION -> null
            McpProtocol.Method.PING -> McpProtocol.result(id, emptyMap<String, Any?>())
            McpProtocol.Method.TOOLS_LIST -> {
                toolsListCount.incrementAndGet()
                McpProtocol.result(id, tools)
            }
            McpProtocol.Method.TOOLS_CALL -> toolCall(id, request)
            else -> McpProtocol.error(id, -32601, "unknown method $method")
        }

        val headers = currentSession?.let { mapOf(McpProtocol.HEADER_SESSION_ID to it) } ?: emptyMap()
        respond(exchange, if (payload == null) 202 else 200, payload, headers)
    }

    private fun toolCall(id: Any?, request: Map<String, Any?>): String {
        @Suppress("UNCHECKED_CAST")
        val params = request["params"] as? Map<String, Any?> ?: emptyMap()
        val name = params["name"] as? String ?: ""
        @Suppress("UNCHECKED_CAST")
        val arguments = (params["arguments"] as? Map<String, Any?>) ?: emptyMap()
        calledTools.add(name to arguments)

        val failure = failCalls[name]
        return when {
            jsonRpcError != null -> McpProtocol.error(id, jsonRpcError!!.first, jsonRpcError!!.second)
            failure != null -> McpProtocol.result(
                id,
                McpProtocol.toolResult(
                    structured = mapOf(
                        "ok" to false,
                        "error" to mapOf("code" to failure, "message" to "failed: $name"),
                    ),
                    text = "failed: $name",
                    isError = true,
                ),
            )
            name !in advertisedNames() -> McpProtocol.result(
                id,
                McpProtocol.toolResult(
                    structured = mapOf(
                        "ok" to false,
                        "error" to mapOf("code" to CybError.UNKNOWN_TOOL, "message" to "unknown tool $name"),
                    ),
                    text = "unknown tool $name",
                    isError = true,
                ),
            )
            else -> McpProtocol.result(
                id,
                McpProtocol.toolResult(
                    structured = mapOf("ok" to true, "tool" to name),
                    text = "ok: $name",
                ),
            )
        }
    }

    private fun authorized(exchange: HttpExchange): Boolean {
        val header = exchange.requestHeaders.getFirst("Authorization")
        if (header == "Bearer $token") return true
        respond(
            exchange,
            401,
            Json.write(mapOf("ok" to false, "error" to error(CybError.UNAUTHORIZED, "bad token"))),
        )
        return false
    }

    private fun error(code: String, message: String): Map<String, Any?> =
        mapOf("code" to code, "message" to message)

    @Suppress("UNCHECKED_CAST")
    private fun advertisedNames(): Set<String> =
        ((tools["tools"] as? List<*>) ?: emptyList<Any?>())
            .mapNotNull { (it as? Map<String, Any?>)?.get("name") as? String }
            .toSet()

    private fun respond(
        exchange: HttpExchange,
        status: Int,
        body: String?,
        headers: Map<String, String> = emptyMap(),
    ) {
        val bytes = body?.toByteArray(StandardCharsets.UTF_8) ?: ByteArray(0)
        if (bytes.isNotEmpty()) exchange.responseHeaders.add("Content-Type", "application/json")
        headers.forEach { (name, value) -> exchange.responseHeaders.add(name, value) }
        exchange.sendResponseHeaders(status, if (bytes.isEmpty()) -1 else bytes.size.toLong())
        if (bytes.isNotEmpty()) exchange.responseBody.use { it.write(bytes) }
    }
}
