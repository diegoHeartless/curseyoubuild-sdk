package com.curseyoubuild.protocol

import java.security.MessageDigest
import java.util.Base64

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
    const val PATH_CHALLENGE = "/challenge"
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

    /** `auth` value in `/health` when pairing is a challenge–response over a public-key whitelist. */
    const val AUTH_SIGNATURE = "signature"

    /** `auth` value in `/health` when pairing is the one-time PIN; the default, pre-whitelist mode. */
    const val AUTH_PIN = "pin"

    const val NONCE_BYTES = 32
    const val CHALLENGE_TTL_MS = 60_000L
    const val CHALLENGE_MAX_LIVE = 8

    /** Bytes of the public-key digest that form a `keyId`; 8 bytes render as 11 base64url chars. */
    const val KEY_ID_BYTES = 8

    /** Domain separator signed before a nonce, so a pair signature cannot be replayed elsewhere. */
    const val PAIR_SIGNING_DOMAIN = "curseyoubuild/v1/pair"

    fun toolPath(name: String): String = TOOL_PATH_PREFIX + name

    /** Returns the tool name for a `/tool/<name>` path, or `null` when the path is not a tool path. */
    fun toolName(path: String): String? {
        if (!path.startsWith(TOOL_PATH_PREFIX)) return null
        val name = path.substring(TOOL_PATH_PREFIX.length)
        if (name.isEmpty() || name.contains('/')) return null
        return name
    }

    /**
     * Stable, non-secret identifier of a public key: `Base64URL(SHA-256(key)[0, 8))`.
     *
     * It is short enough to paste into a whitelist and to print in logs, and it says nothing about
     * the private half. Changing it would break every already-provisioned key, so it is part of the
     * wire contract and covered by a test vector.
     */
    fun keyIdOf(publicKey: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(publicKey)
        return Base64.getUrlEncoder()
            .withoutPadding()
            .encodeToString(digest.copyOf(KEY_ID_BYTES))
    }

    /** The exact UTF-8 bytes a client signs to answer a `/challenge` nonce. */
    fun pairSigningMessage(keyId: String, nonce: String): String =
        "$PAIR_SIGNING_DOMAIN\n$keyId\n$nonce"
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
    const val UNKNOWN_KEY = "unknown_key"
    const val CHALLENGE_EXPIRED = "challenge_expired"
    const val BAD_SIGNATURE = "bad_signature"
    const val RATE_LIMITED = "rate_limited"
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
