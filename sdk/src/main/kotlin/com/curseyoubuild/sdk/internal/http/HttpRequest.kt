package com.curseyoubuild.sdk.internal.http

import java.net.URLDecoder
import java.nio.charset.StandardCharsets

/** A parsed HTTP/1.1 request. Header names are lower-cased. */
internal class HttpRequest(
    val method: String,
    val target: String,
    val headers: Map<String, String>,
    val body: ByteArray,
) {
    /** Path without the query string. */
    val path: String = target.substringBefore('?')

    val query: Map<String, String> = parseQuery(target.substringAfter('?', ""))

    fun header(name: String): String? = headers[name.lowercase()]

    fun bodyText(): String = String(body, StandardCharsets.UTF_8)

    fun bodyJsonOrNull(): Map<String, Any?>? {
        val text = bodyText()
        if (text.isBlank()) return null
        return runCatching { com.curseyoubuild.protocol.Json.parseObject(text) }.getOrNull()
    }

    override fun toString(): String = "$method $target (${body.size} bytes)"

    private companion object {
        fun parseQuery(raw: String): Map<String, String> {
            if (raw.isEmpty()) return emptyMap()
            val result = LinkedHashMap<String, String>()
            for (pair in raw.split('&')) {
                if (pair.isEmpty()) continue
                val key = decode(pair.substringBefore('='))
                val value = if (pair.contains('=')) decode(pair.substringAfter('=')) else ""
                result[key] = value
            }
            return result
        }

        fun decode(value: String): String =
            runCatching { URLDecoder.decode(value, "UTF-8") }.getOrDefault(value)
    }
}

/** Response produced by a route handler. */
internal class HttpResponse(
    val status: Int,
    val contentType: String?,
    val body: ByteArray,
    val headers: Map<String, String> = emptyMap(),
) {
    fun statusText(): String = when (status) {
        200 -> "OK"
        204 -> "No Content"
        400 -> "Bad Request"
        401 -> "Unauthorized"
        403 -> "Forbidden"
        404 -> "Not Found"
        405 -> "Method Not Allowed"
        408 -> "Request Timeout"
        413 -> "Payload Too Large"
        415 -> "Unsupported Media Type"
        429 -> "Too Many Requests"
        500 -> "Internal Server Error"
        501 -> "Not Implemented"
        else -> "Status $status"
    }

    companion object {
        const val JSON = "application/json; charset=utf-8"
        const val TEXT = "text/plain; charset=utf-8"

        fun json(payload: String, status: Int = 200, headers: Map<String, String> = emptyMap()): HttpResponse =
            HttpResponse(status, JSON, payload.toByteArray(StandardCharsets.UTF_8), headers)

        fun text(payload: String, status: Int = 200, headers: Map<String, String> = emptyMap()): HttpResponse =
            HttpResponse(status, TEXT, payload.toByteArray(StandardCharsets.UTF_8), headers)

        fun empty(status: Int, headers: Map<String, String> = emptyMap()): HttpResponse =
            HttpResponse(status, null, ByteArray(0), headers)

        /** `{"ok":false,"error":{"code":…,"message":…}}` with a best-effort HTTP status. */
        fun error(
            status: Int,
            code: String,
            message: String,
            data: Map<String, Any?>? = null,
            headers: Map<String, String> = emptyMap(),
        ): HttpResponse {
            val error = LinkedHashMap<String, Any?>()
            error["code"] = code
            error["message"] = message
            if (data != null) error["data"] = data
            return json(
                com.curseyoubuild.protocol.Json.write(mapOf("ok" to false, "error" to error)),
                status,
                headers,
            )
        }

        /** `{"ok":true,"data":…}` */
        fun ok(data: Any?, headers: Map<String, String> = emptyMap()): HttpResponse =
            json(com.curseyoubuild.protocol.Json.write(mapOf("ok" to true, "data" to data)), 200, headers)
    }
}
