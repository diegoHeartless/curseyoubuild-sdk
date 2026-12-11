package com.curseyoubuild.client

import com.curseyoubuild.protocol.CybError
import com.curseyoubuild.protocol.CybProtocol
import com.curseyoubuild.protocol.Json
import com.curseyoubuild.protocol.JsonRpcError
import com.curseyoubuild.protocol.McpProtocol
import com.curseyoubuild.protocol.ToolCatalog
import java.io.File
import java.security.PrivateKey
import java.security.PublicKey
import java.security.Signature
import java.util.Base64
import java.util.concurrent.atomic.AtomicLong

/** A tool as advertised by the device over `tools/list`. */
data class CybTool(
    val name: String,
    val title: String?,
    val description: String,
    val inputSchema: Map<String, Any?>,
    val readOnly: Boolean,
) {
    /** OpenAI-compatible `tools[]` entry. */
    fun toFunctionTool(): Map<String, Any?> = mapOf(
        "type" to "function",
        "function" to linkedMapOf<String, Any?>(
            "name" to name,
            "description" to description,
            "parameters" to inputSchema,
        ),
    )

    fun renamed(newName: String): CybTool = copy(name = newName)

    companion object {
        @Suppress("UNCHECKED_CAST")
        fun fromJson(json: Map<String, Any?>): CybTool {
            val annotations = json["annotations"] as? Map<String, Any?>
            return CybTool(
                name = json["name"] as? String ?: error("tool without a name"),
                title = json["title"] as? String,
                description = json["description"] as? String ?: "",
                inputSchema = json["inputSchema"] as? Map<String, Any?>
                    ?: mapOf("type" to "object", "properties" to emptyMap<String, Any?>()),
                readOnly = annotations?.get("readOnlyHint") != false,
            )
        }

        /** Descriptors without a server round trip, for stable prompts. */
        fun offline(): List<CybTool> = ToolCatalog.ALL.map { spec ->
            CybTool(spec.name, spec.title, spec.description, spec.inputSchema, spec.readOnly)
        }
    }
}

/** One image block returned by a tool (screenshot). */
class CybImage(val mimeType: String, val base64Data: String) {

    fun bytes(): ByteArray = Base64.getDecoder().decode(base64Data)

    fun saveTo(file: File): File {
        file.parentFile?.mkdirs()
        file.writeBytes(bytes())
        return file
    }
}

/** Result of a `tools/call`. */
class CybToolResult(
    val toolName: String,
    val structured: Map<String, Any?>,
    val text: String?,
    val images: List<CybImage>,
    val isError: Boolean,
) {
    /** Server-side error code when [isError] is set. */
    @Suppress("UNCHECKED_CAST")
    val errorCode: String?
        get() = ((structured["error"] as? Map<String, Any?>)?.get("code") as? String)
            ?: (structured["code"] as? String)

    /** True when the tool failed with [code]. */
    fun failedWith(code: String): Boolean = isError && errorCode == code

    /** Text for a model to read: the tool text, else the compact JSON of the payload. */
    fun content(): String = text ?: Json.write(structured)

    override fun toString(): String =
        "CybToolResult($toolName, error=$isError${errorCode?.let { ", code=$it" } ?: ""})"
}

/**
 * Client for one SDK instance, speaking MCP over Streamable HTTP (JSON-RPC 2.0).
 *
 * The client is thread-safe and initializes lazily: construct it, optionally [pair], then call
 * [call] or [listTools]. Every call re-uses one MCP session, and a session the server forgot
 * (app restart → 404) is transparently re-created once.
 *
 * ```kotlin
 * val device = CybDiscovery.scanParallel().first()
 * val client = if (device.paired) {
 *     CybClient.connectStored(device) ?: CybClient.pair(device, pinFromUser)
 * } else {
 *     CybClient.pair(device, pinFromUser)
 * }
 * val state = client.call(ToolCatalog.Names.APP_STATE)
 * ```
 */
class CybClient private constructor(
    val device: CybDevice,
    private val tokenStore: CybTokenStore?,
    private val timeoutMs: Int,
) : AutoCloseable {

    @Volatile
    private var token: String? = null

    @Volatile
    private var sessionId: String? = null

    @Volatile
    private var serverInfo: Map<String, Any?>? = null

    private val nextId = AtomicLong(1)
    private val http = CybHttp(device.endpoint, { token }, timeoutMs)

    init {
        token = tokenStore?.get(device)
    }

    val endpoint: String get() = device.endpoint

    /** Negotiated MCP protocol version, available after [initialize]. */
    val protocolVersion: String?
        get() = serverInfo?.get("protocolVersion") as? String

    /** `serverInfo` from `initialize`. */
    fun serverInfo(): Map<String, Any?>? = serverInfo

    fun isPaired(): Boolean = token != null

    // ---- pairing --------------------------------------------------------

    /**
     * Exchanges a PIN for a token and stores it.
     *
     * The PIN is read from the pairing screen of the app under test; it is single-use and expires
     * after a few minutes, so there is no path to pair without a human looking at the device.
     * Signature builds answer [CybError.DISABLED] here — use [pairWithKey] on those.
     */
    fun pair(pin: String, persist: Boolean = true): CybClient {
        val response = http.post(CybProtocol.PATH_PAIR, Json.write(mapOf("pin" to pin))).requireSuccess().json()
        val issued = response["token"] as? String
            ?: throw CybException("the server did not return a token", code = CybError.INTERNAL)
        token = issued
        sessionId = null
        if (persist) tokenStore?.put(device, issued)
        return this
    }

    /**
     * Exchanges a signed challenge for a token and stores it (signature builds).
     *
     * The private key never leaves its holder: it signs `curseyoubuild/v1/pair\n<keyId>\n<nonce>`
     * with `SHA256withECDSA`, and the server answers with a token only if the signature verifies
     * against the public key provisioned for [keyId]. Pass a `PrivateKey` backed by
     * `AndroidKeyStore` so the key material cannot be exported at all.
     */
    @JvmOverloads
    fun pairWithKey(privateKey: PrivateKey, keyId: String, persist: Boolean = true): CybClient {
        val challenge = http.post(CybProtocol.PATH_CHALLENGE, Json.write(mapOf("keyId" to keyId)))
            .requireSuccess()
            .json()
        val nonce = challenge["nonce"] as? String
            ?: throw CybException("the server did not return a challenge nonce", code = CybError.INTERNAL)

        val signature = signPairingMessage(privateKey, CybProtocol.pairSigningMessage(keyId, nonce))
        val body = Json.write(
            linkedMapOf(
                "keyId" to keyId,
                "nonce" to nonce,
                "signature" to base64Url(signature),
            ),
        )
        val response = http.post(CybProtocol.PATH_PAIR, body).requireSuccess().json()
        val issued = response["token"] as? String
            ?: throw CybException("the server did not return a token", code = CybError.INTERNAL)
        token = issued
        sessionId = null
        if (persist) tokenStore?.put(device, issued)
        return this
    }

    /** [pairWithKey] with the key id derived from [publicKey]. */
    @JvmOverloads
    fun pairWithKey(privateKey: PrivateKey, publicKey: PublicKey, persist: Boolean = true): CybClient =
        pairWithKey(privateKey, CybProtocol.keyIdOf(publicKey.encoded), persist)

    /** Revokes the token on the device and forgets it locally. */
    fun unpair() {
        runCatching { http.post(CybProtocol.PATH_UNPAIR, "{}").requireSuccess() }
        token = null
        sessionId = null
        tokenStore?.remove(device)
    }

    /** `/health` payload; needs no token. */
    fun health(): Map<String, Any?> =
        http.get(CybProtocol.PATH_HEALTH).requireSuccess().json()

    // ---- MCP ------------------------------------------------------------

    /** Performs `initialize` once and returns the server info. */
    @Synchronized
    fun initialize(): Map<String, Any?> {
        serverInfo?.let { return it }

        val params = linkedMapOf<String, Any?>(
            "protocolVersion" to McpProtocol.PROTOCOL_VERSION,
            "capabilities" to emptyMap<String, Any?>(),
            "clientInfo" to mapOf(
                "name" to "curseyoubuild-client",
                "version" to McpProtocol.SERVER_VERSION,
            ),
        )
        val response = send(McpProtocol.Method.INITIALIZE, params, includeSession = false)
        val header = response.header(McpProtocol.HEADER_SESSION_ID)
        sessionId = header
        @Suppress("UNCHECKED_CAST")
        val result = response.requireSuccess().json()["result"] as? Map<String, Any?>
            ?: throw CybException("initialize produced no result", code = CybError.PROTOCOL_MISMATCH)

        serverInfo = result
        // Best effort: the server answers 202 and does not require the notification.
        runCatching {
            http.post(
                CybProtocol.PATH_MCP,
                Json.writeObject(
                    "jsonrpc" to "2.0",
                    "method" to McpProtocol.Method.INITIALIZED_NOTIFICATION,
                ),
                mcpHeaders(),
            )
        }
        return result
    }

    /** `tools/list`. */
    fun listTools(): List<CybTool> {
        val result = rpc(McpProtocol.Method.TOOLS_LIST, null) as? Map<*, *>
            ?: throw CybException("tools/list returned an unexpected payload", code = CybError.PROTOCOL_MISMATCH)
        val tools = result["tools"] as? List<*>
            ?: throw CybException("tools/list has no `tools` array", code = CybError.PROTOCOL_MISMATCH)
        return tools.filterIsInstance<Map<*, *>>().mapNotNull { entry ->
            @Suppress("UNCHECKED_CAST")
            runCatching { CybTool.fromJson(entry as Map<String, Any?>) }.getOrNull()
        }
    }

    /** `tools/call` with a map of arguments. */
    fun call(name: String, arguments: Map<String, Any?> = emptyMap()): CybToolResult {
        val params = linkedMapOf<String, Any?>("name" to name, "arguments" to arguments)
        val result = rpc(McpProtocol.Method.TOOLS_CALL, params) as? Map<*, *>
            ?: throw CybException("tools/call returned an unexpected payload", code = CybError.PROTOCOL_MISMATCH)
        return parseToolResult(name, result)
    }

    /** `tools/call` with arguments already serialized as a JSON object (as a model produced them). */
    fun callJson(name: String, argumentsJson: String?): CybToolResult {
        val arguments: Map<String, Any?> = if (argumentsJson.isNullOrBlank()) {
            emptyMap()
        } else {
            try {
                Json.parseObject(argumentsJson)
            } catch (e: Exception) {
                throw CybException("arguments for '$name' are not a JSON object: ${e.message}", code = CybError.INVALID_ARGS, cause = e)
            }
        }
        return call(name, arguments)
    }

    /** `ping` — cheap liveness check that also re-initializes a dropped session. */
    fun ping() {
        rpc(McpProtocol.Method.PING, null)
    }

    override fun close() {
        sessionId = null
        serverInfo = null
    }

    // ---- plumbing -------------------------------------------------------

    private fun rpc(method: String, params: Map<String, Any?>?): Any? {
        initialize()
        val response = send(method, params ?: emptyMap(), includeSession = true)
        if (response.status == 404 && method != McpProtocol.Method.INITIALIZE) {
            // The app restarted and forgot the session: start a new one and retry once.
            sessionId = null
            serverInfo = null
            initialize()
            return unwrap(send(method, params ?: emptyMap(), includeSession = true))
        }
        return unwrap(response)
    }

    private fun unwrap(response: CybHttp.Response): Any? {
        val json = response.requireSuccess().json()
        val error = json["error"] as? Map<*, *>
        if (error != null) {
            val code = (error["code"] as? Number)?.toInt() ?: JsonRpcError.INTERNAL_ERROR
            @Suppress("UNCHECKED_CAST")
            val data = error["data"] as? Map<String, Any?>
            throw CybException(
                error["message"] as? String ?: "JSON-RPC error $code",
                code = rpcErrorName(code),
                status = response.status,
                data = data,
            )
        }
        return json["result"]
    }

    private fun send(
        method: String,
        params: Map<String, Any?>,
        includeSession: Boolean,
    ): CybHttp.Response {
        val id = nextId.getAndIncrement()
        val body = Json.write(
            linkedMapOf(
                "jsonrpc" to "2.0",
                "id" to id,
                "method" to method,
                "params" to params,
            ),
        )
        val headers = mcpHeaders().toMutableMap()
        if (includeSession) sessionId?.let { headers[McpProtocol.HEADER_SESSION_ID] = it }
        return http.post(CybProtocol.PATH_MCP, body, headers)
    }

    private fun mcpHeaders(): Map<String, String> = mapOf(
        "Content-Type" to McpProtocol.CONTENT_TYPE_JSON,
        "Accept" to "application/json, text/event-stream",
        McpProtocol.HEADER_PROTOCOL_VERSION to McpProtocol.PROTOCOL_VERSION,
    )

    private fun parseToolResult(name: String, result: Map<*, *>): CybToolResult {
        @Suppress("UNCHECKED_CAST")
        val structured = result["structuredContent"] as? Map<String, Any?>
            ?: emptyMap()

        val images = ArrayList<CybImage>()
        var text: String? = null
        (result["content"] as? List<*>)?.forEach { block ->
            val map = block as? Map<*, *> ?: return@forEach
            when (map["type"]) {
                McpProtocol.ContentType.TEXT -> text = map["text"] as? String
                McpProtocol.ContentType.IMAGE -> {
                    val data = map["data"] as? String
                    if (data != null) {
                        images.add(CybImage(map["mimeType"] as? String ?: "image/png", data))
                    }
                }
            }
        }

        val isError = result["isError"] == true || structured["ok"] == false
        return CybToolResult(name, structured, text, images, isError)
    }

    /** ECDSA P-256 only, matching what the server verifies. */
    private fun signPairingMessage(privateKey: PrivateKey, message: String): ByteArray {
        if (!privateKey.algorithm.equals("EC", ignoreCase = true)) {
            throw CybException(
                "pairing needs an EC P-256 key, got ${privateKey.algorithm}",
                code = CybError.INVALID_ARGS,
            )
        }
        return try {
            Signature.getInstance("SHA256withECDSA").run {
                initSign(privateKey)
                update(message.toByteArray(Charsets.UTF_8))
                sign()
            }
        } catch (e: Exception) {
            throw CybException("failed to sign the challenge: ${e.message}", code = CybError.INTERNAL, cause = e)
        }
    }

    private fun base64Url(bytes: ByteArray): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

    private fun rpcErrorName(code: Int): String = when (code) {
        JsonRpcError.PARSE_ERROR -> "json_parse_error"
        JsonRpcError.INVALID_REQUEST -> CybError.BAD_REQUEST
        JsonRpcError.METHOD_NOT_FOUND -> CybError.NOT_SUPPORTED
        JsonRpcError.INVALID_PARAMS -> CybError.INVALID_ARGS
        else -> CybError.INTERNAL
    }

    companion object {

        /** Connects with an explicit token. */
        @JvmStatic
        @JvmOverloads
        fun connect(device: CybDevice, token: String, timeoutMs: Int = DEFAULT_TIMEOUT_MS): CybClient =
            CybClient(device, null, timeoutMs).also { it.token = token }

        /** Connects with a token remembered by [store]; null when this device was never paired. */
        @JvmStatic
        @JvmOverloads
        fun connectStored(
            device: CybDevice,
            store: CybTokenStore = CybTokenStore(),
            timeoutMs: Int = DEFAULT_TIMEOUT_MS,
        ): CybClient? {
            val client = CybClient(device, store, timeoutMs)
            return if (client.isPaired()) client else null
        }

        /** Pairs with a PIN from the on-device pairing screen and returns a ready client. */
        @JvmStatic
        @JvmOverloads
        fun pair(
            device: CybDevice,
            pin: String,
            store: CybTokenStore? = CybTokenStore(),
            timeoutMs: Int = DEFAULT_TIMEOUT_MS,
        ): CybClient = CybClient(device, store, timeoutMs).pair(pin, persist = store != null)

        /** Pairs with a provisioned key and returns a ready client (signature builds). */
        @JvmStatic
        @JvmOverloads
        fun pairWithKey(
            device: CybDevice,
            privateKey: PrivateKey,
            keyId: String,
            store: CybTokenStore? = CybTokenStore(),
            timeoutMs: Int = DEFAULT_TIMEOUT_MS,
        ): CybClient =
            CybClient(device, store, timeoutMs).pairWithKey(privateKey, keyId, persist = store != null)

        /** Convenience: stored token, otherwise pair with [pin]. */
        @JvmStatic
        @JvmOverloads
        fun connectOrPair(
            device: CybDevice,
            pin: String?,
            store: CybTokenStore? = CybTokenStore(),
            timeoutMs: Int = DEFAULT_TIMEOUT_MS,
        ): CybClient {
            if (store != null) {
                val stored = CybClient(device, store, timeoutMs)
                if (stored.isPaired()) return stored
            }
            val code = pin ?: throw CybException(
                if (device.signatureMode) {
                    "device on port ${device.port} is not paired: pass its key with pairWithKey(...)"
                } else {
                    "device ${device.packageName ?: device.port} is not paired: show the pairing screen and pass its PIN"
                },
                code = CybError.NOT_PAIRED,
            )
            return pair(device, code, store, timeoutMs)
        }

        const val DEFAULT_TIMEOUT_MS = 30_000
    }
}
