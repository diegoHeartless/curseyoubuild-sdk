package com.curseyoubuild.sdk.internal

import android.os.Build
import com.curseyoubuild.protocol.CybError
import com.curseyoubuild.protocol.CybProtocol
import com.curseyoubuild.protocol.CybToolException
import com.curseyoubuild.protocol.Json
import com.curseyoubuild.protocol.McpProtocol
import com.curseyoubuild.sdk.internal.http.HttpRequest
import com.curseyoubuild.sdk.internal.http.HttpResponse

/**
 * Maps a request to a route.
 *
 * Two surfaces share one dispatcher:
 *  - `/mcp` — MCP over Streamable HTTP (JSON-RPC), the primary integration for PromptCode;
 *  - `/tool/<name>` — a thin REST alias so a human can drive the SDK with `curl`.
 *
 * `/health` and `/pair` are reachable without a token, everything else requires one.
 */
internal class CybRouter(
    private val installation: CybInstallation,
    private val dispatcher: CybToolDispatcher,
) {

    private val mcp = McpEndpoint(installation, dispatcher)

    fun handle(request: HttpRequest): HttpResponse = try {
        when {
            request.path == CybProtocol.PATH_HEALTH -> handleHealth(request)
            request.path == CybProtocol.PATH_CHALLENGE -> handleChallenge(request)
            request.path == CybProtocol.PATH_PAIR -> handlePair(request)
            request.path == CybProtocol.PATH_UNPAIR -> handleUnpair(request)
            request.path == CybProtocol.PATH_MCP -> handleMcp(request)
            CybProtocol.toolName(request.path) != null -> handleTool(request)
            else -> HttpResponse.error(404, CybError.NOT_FOUND, "no route for ${request.path}")
        }
    } catch (e: CybToolException) {
        HttpResponse.error(statusFor(e.code), e.code, e.message ?: e.code, e.data)
    } catch (e: Exception) {
        HttpResponse.error(500, CybError.INTERNAL, e.message ?: e.javaClass.name)
    }

    // ---- health ---------------------------------------------------------

    /**
     * Unauthenticated by design, so the payload depends on the mode: signature builds disclose the
     * whitelist ids (a client needs to know whether its key belongs here) and nothing about the app.
     */
    private fun handleHealth(request: HttpRequest): HttpResponse {
        requireMethod(request, "GET")
        val payload = if (installation.signatureMode) signatureHealth() else pinHealth()
        return HttpResponse.json(Json.write(payload))
    }

    private fun signatureHealth(): Map<String, Any?> = linkedMapOf(
        "ok" to true,
        "service" to "curseyoubuild",
        "protocol" to CybProtocol.VERSION,
        "auth" to CybProtocol.AUTH_SIGNATURE,
        "keyIds" to installation.allowList.keyIds(),
        "paired" to installation.tokens.isPaired(),
        "port" to installation.boundPort,
        "tools" to com.curseyoubuild.protocol.ToolCatalog.ALL.size,
    )

    private fun pinHealth(): Map<String, Any?> {
        val context = installation.context
        val packageInfo = runCatching {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageInfo(context.packageName, 0)
        }.getOrNull()

        val label = runCatching {
            context.packageManager.getApplicationLabel(context.applicationInfo).toString()
        }.getOrDefault(context.packageName)

        return linkedMapOf(
            "ok" to true,
            "service" to "curseyoubuild",
            "protocol" to CybProtocol.VERSION,
            "auth" to CybProtocol.AUTH_PIN,
            "package" to installation.packageName,
            "label" to label,
            "debuggable" to true,
            "paired" to installation.tokens.isPaired(),
            "pairing_active" to (installation.pairingEnabled && installation.pairing.hasActivePin()),
            "port" to installation.boundPort,
            "device_sdk" to Build.VERSION.SDK_INT,
            "device_model" to "${Build.MANUFACTURER} ${Build.MODEL}".trim(),
            "app_version_name" to packageInfo?.versionName,
            "app_version_code" to packageInfo?.let {
                @Suppress("DEPRECATION")
                it.versionCode
            },
            "mcp" to mapOf(
                "version" to McpProtocol.PROTOCOL_VERSION,
                "path" to CybProtocol.PATH_MCP,
            ),
            "tools" to com.curseyoubuild.protocol.ToolCatalog.ALL.size,
        )
    }

    // ---- pairing --------------------------------------------------------

    private fun handleChallenge(request: HttpRequest): HttpResponse {
        requireMethod(request, "POST")
        requirePairingAllowed()
        authRateLimit()
        if (!installation.signatureMode) {
            throw CybToolException(
                CybError.DISABLED,
                "this build pairs with a PIN; signature auth is not configured",
            )
        }
        val body = request.bodyJsonOrNull()
            ?: return HttpResponse.error(400, CybError.INVALID_ARGS, "expected a JSON body with a `keyId`")
        val keyId = (body["keyId"] as? String)?.trim()
        if (keyId.isNullOrEmpty()) {
            return HttpResponse.error(400, CybError.INVALID_ARGS, "missing `keyId`")
        }
        if (installation.allowList.lookup(keyId) == null) {
            throw CybToolException(CybError.UNKNOWN_KEY, "this build does not accept that key id")
        }
        if (!SignatureVerifier.supported()) {
            throw CybToolException(CybError.NOT_SUPPORTED, "this device cannot verify ECDSA signatures")
        }

        val nonce = installation.nonces.issue(keyId)
        return HttpResponse.json(
            Json.write(
                mapOf(
                    "ok" to true,
                    "nonce" to nonce,
                    "expires_in" to CybProtocol.CHALLENGE_TTL_MS / 1000,
                ),
            ),
        )
    }

    private fun handlePair(request: HttpRequest): HttpResponse {
        requireMethod(request, "POST")
        requirePairingAllowed()
        authRateLimit()
        val body = request.bodyJsonOrNull()
            ?: return HttpResponse.error(400, CybError.BAD_REQUEST, "expected a JSON body")
        return if (installation.signatureMode) pairWithSignature(body) else pairWithPin(body)
    }

    private fun pairWithPin(body: Map<String, Any?>): HttpResponse {
        val pin = (body["pin"] ?: body["code"])?.toString()
            ?: return HttpResponse.error(400, CybError.INVALID_ARGS, "missing `pin`")

        installation.pairing.consume(pin)
        return issueToken(keyId = null, message = "device paired successfully")
    }

    private fun pairWithSignature(body: Map<String, Any?>): HttpResponse {
        if (body.containsKey("pin") || body.containsKey("code")) {
            throw CybToolException(
                CybError.DISABLED,
                "PIN pairing is disabled on this build; answer a /challenge instead",
            )
        }
        val keyId = (body["keyId"] as? String)?.trim()
        val nonce = (body["nonce"] as? String)?.trim()
        val signature = (body["signature"] as? String)?.trim()
        if (keyId.isNullOrEmpty() || nonce.isNullOrEmpty() || signature.isNullOrEmpty()) {
            return HttpResponse.error(
                400,
                CybError.INVALID_ARGS,
                "expected `keyId`, `nonce` and `signature`",
            )
        }
        val publicKey = installation.allowList.lookup(keyId)
            ?: throw CybToolException(CybError.UNKNOWN_KEY, "this build does not accept that key id")
        // Burn the nonce before the expensive part, so a bad signature cannot be retried forever.
        if (!installation.nonces.consume(nonce, keyId)) {
            throw CybToolException(
                CybError.CHALLENGE_EXPIRED,
                "the challenge is unknown, already used or expired; request a new one",
            )
        }
        if (!SignatureVerifier.supported()) {
            throw CybToolException(CybError.NOT_SUPPORTED, "this device cannot verify ECDSA signatures")
        }

        val message = CybProtocol.pairSigningMessage(keyId, nonce).toByteArray(Charsets.UTF_8)
        val verified = SignatureVerifier.verify(publicKey, message, decodeBase64Flexible(signature))
        if (!verified) {
            throw CybToolException(CybError.BAD_SIGNATURE, "the signature does not match the provisioned key")
        }
        return issueToken(keyId = keyId, message = "device paired with key $keyId")
    }

    private fun issueToken(keyId: String?, message: String): HttpResponse {
        val token = installation.tokens.issue(keyId)
        installation.logs.append(com.curseyoubuild.sdk.CybLog.Level.INFO, "pairing", message, null)
        return HttpResponse.json(
            Json.write(
                mapOf(
                    "ok" to true,
                    "token" to token,
                    "protocol" to CybProtocol.VERSION,
                    "package" to installation.packageName,
                    "port" to installation.boundPort,
                ),
            ),
        )
    }

    private fun requirePairingAllowed() {
        if (!installation.pairingEnabled) {
            throw CybToolException(
                CybError.DISABLED,
                "pairing is disabled on this build; use an already issued token",
            )
        }
    }

    private fun authRateLimit() {
        if (!installation.authRateLimit.tryAcquire()) {
            throw CybToolException(
                CybError.RATE_LIMITED,
                "too many pairing attempts; retry in a minute",
            )
        }
    }

    private fun handleUnpair(request: HttpRequest): HttpResponse {
        requireMethod(request, "POST")
        authenticate(request)
        installation.tokens.revoke()
        installation.pairing.clear()
        return HttpResponse.ok(mapOf("unpaired" to true))
    }

    // ---- MCP ------------------------------------------------------------

    private fun handleMcp(request: HttpRequest): HttpResponse {
        if (request.method != "POST") {
            return HttpResponse.error(
                405,
                CybError.METHOD_NOT_ALLOWED,
                "MCP here is POST-only (no SSE stream); use POST ${CybProtocol.PATH_MCP}",
                headers = mapOf("Allow" to "POST, DELETE"),
            )
        }
        authenticate(request)
        return mcp.handle(request)
    }

    // ---- REST alias -----------------------------------------------------

    private fun handleTool(request: HttpRequest): HttpResponse {
        requireMethod(request, "POST")
        authenticate(request)
        val name = CybProtocol.toolName(request.path)!!
        val body = request.bodyJsonOrNull()
        val args = when (val raw = body?.get("args") ?: body) {
            null -> emptyMap()
            is Map<*, *> -> {
                @Suppress("UNCHECKED_CAST")
                raw as Map<String, Any?>
            }
            else -> return HttpResponse.error(400, CybError.INVALID_ARGS, "`args` must be an object")
        }

        return try {
            val result = dispatcher.dispatch(name, args)
            HttpResponse.ok(result.data)
        } catch (e: CybToolException) {
            HttpResponse.error(statusFor(e.code), e.code, e.message ?: e.code, e.data)
        }
    }

    // ---- helpers --------------------------------------------------------

    private fun requireMethod(request: HttpRequest, expected: String) {
        if (request.method != expected) {
            throw CybToolException(
                CybError.METHOD_NOT_ALLOWED,
                "${request.method} is not allowed on ${request.path}; use $expected",
            )
        }
    }

    /**
     * Accepts `Authorization: Bearer <token>` (the standard header) or `X-Cyb-Token` for clients that
     * cannot set an `Authorization` header.
     */
    private fun authenticate(request: HttpRequest) {
        val authorization = request.header("authorization")
        val bearer = authorization
            ?.takeIf { it.startsWith("Bearer ", ignoreCase = true) }
            ?.substring(7)
            ?.trim()
        val explicit = request.header(CybProtocol.HEADER_TOKEN)?.trim()

        if (bearer == null && explicit == null) {
            throw CybToolException(
                CybError.NOT_PAIRED,
                "missing credentials: send `Authorization: Bearer <token>` (pair first via ${CybProtocol.PATH_PAIR})",
            )
        }
        if (!installation.tokens.isPaired()) {
            throw CybToolException(
                CybError.NOT_PAIRED,
                "this device is not paired yet; open the Curse You Build pairing screen and post the PIN to ${CybProtocol.PATH_PAIR}",
            )
        }
        val candidate = explicit ?: bearer
        if (!installation.tokens.matches(candidate)) {
            throw CybToolException(CybError.UNAUTHORIZED, "the token is not valid for this device")
        }

        val protocolHeader = request.header(CybProtocol.HEADER_PROTOCOL)
        if (protocolHeader != null && protocolHeader.trim().toIntOrNull() != CybProtocol.VERSION) {
            throw CybToolException(
                CybError.PROTOCOL_MISMATCH,
                "protocol mismatch: server speaks version ${CybProtocol.VERSION}, client sent '$protocolHeader'",
            )
        }
    }

    private fun statusFor(code: String): Int = when (code) {
        CybError.BAD_REQUEST, CybError.INVALID_ARGS, CybError.INVALID_PIN -> 400
        CybError.UNAUTHORIZED, CybError.NOT_PAIRED, CybError.PIN_EXPIRED -> 401
        CybError.FORBIDDEN, CybError.DISABLED,
        CybError.UNKNOWN_KEY, CybError.CHALLENGE_EXPIRED, CybError.BAD_SIGNATURE,
        -> 403
        CybError.NOT_FOUND, CybError.UNKNOWN_TOOL -> 404
        CybError.METHOD_NOT_ALLOWED -> 405
        CybError.TIMEOUT -> 408
        CybError.TOO_LARGE -> 413
        CybError.RATE_LIMITED -> 429
        CybError.PROTOCOL_MISMATCH -> 400
        CybError.PAIRING_UNAVAILABLE -> 409
        CybError.NOT_SUPPORTED -> 501
        else -> 500
    }
}
