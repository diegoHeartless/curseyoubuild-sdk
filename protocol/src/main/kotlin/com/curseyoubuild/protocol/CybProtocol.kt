package com.curseyoubuild.protocol

/** Wire-level constants shared by the SDK (server) and the client. */
object CybProtocol {

    const val VERSION = 1

    const val DEFAULT_PORT = 8765
    const val LAST_PORT = 8775
    val PORTS: IntRange = DEFAULT_PORT..LAST_PORT

    const val LOOPBACK_HOST = "127.0.0.1"

    const val HEADER_TOKEN = "X-Cyb-Token"
    const val HEADER_PROTOCOL = "X-Cyb-Protocol"

    const val PATH_HEALTH = "/health"
    const val PATH_PAIR = "/pair"
    const val PATH_UNPAIR = "/unpair"
    const val PATH_MCP = "/mcp"
    const val TOOL_PATH_PREFIX = "/tool/"

    const val MAX_BODY_BYTES = 1 shl 20
    const val MAX_RESPONSE_BYTES = 32 shl 20

    const val ACTION_PAIR = "com.curseyoubuild.action.PAIR"
    const val EXTRA_PACKAGE = "com.curseyoubuild.extra.PACKAGE"
    const val EXTRA_PORT = "com.curseyoubuild.extra.PORT"

    const val PIN_LENGTH = 6
    const val PIN_TTL_MS = 5 * 60 * 1000L
    const val TOKEN_BYTES = 32

    fun toolPath(name: String): String = TOOL_PATH_PREFIX + name

    /** Returns the tool name for a `/tool/<name>` path, or `null` when the path is not a tool path. */
    fun toolName(path: String): String? {
        if (!path.startsWith(TOOL_PATH_PREFIX)) return null
        val name = path.substring(TOOL_PATH_PREFIX.length)
        if (name.isEmpty() || name.contains('/')) return null
        return name
    }
}

/** Error codes used in `structuredContent`, REST envelopes and MCP `isError` payloads. */
object CybError {
    const val BAD_REQUEST = "bad_request"
    const val NOT_FOUND = "not_found"
    const val METHOD_NOT_ALLOWED = "method_not_allowed"
    const val UNAUTHORIZED = "unauthorized"
    const val NOT_PAIRED = "not_paired"
    const val PAIRING_UNAVAILABLE = "pairing_unavailable"
    const val INVALID_PIN = "invalid_pin"
    const val PIN_EXPIRED = "pin_expired"
    const val PROTOCOL_MISMATCH = "protocol_mismatch"
    const val UNKNOWN_TOOL = "unknown_tool"
    const val INVALID_ARGS = "invalid_args"
    const val TOOL_FAILED = "tool_failed"
    const val TIMEOUT = "timeout"
    const val NO_ACTIVITY = "no_activity"
    const val NOT_SUPPORTED = "not_supported"
    const val FORBIDDEN = "forbidden"
    const val TOO_LARGE = "too_large"
    const val INTERNAL = "internal"
    const val DISABLED = "disabled"
}

/**
 * Tool failure carrying a stable [code] for the agent.
 *
 * [data] is attached to `structuredContent` so partially useful results survive an error.
 */
class CybToolException(
    val code: String,
    message: String,
    val data: Map<String, Any?>? = null,
    cause: Throwable? = null,
) : Exception(message, cause)

/** JSON-RPC 2.0 error codes used on the MCP endpoint. */
object JsonRpcError {
    const val PARSE_ERROR = -32700
    const val INVALID_REQUEST = -32600
    const val METHOD_NOT_FOUND = -32601
    const val INVALID_PARAMS = -32602
    const val INTERNAL_ERROR = -32603
}
