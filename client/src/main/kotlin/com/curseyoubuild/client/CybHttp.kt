package com.curseyoubuild.client

import com.curseyoubuild.protocol.CybJsonException
import com.curseyoubuild.protocol.CybProtocol
import com.curseyoubuild.protocol.Json
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * Minimal HTTP transport for the loopback server.
 *
 * Built on [HttpURLConnection] rather than `java.net.http` because this module also runs inside an
 * Android app, where `java.net.http` is unavailable below API 34.
 */
internal class CybHttp(
    private val baseUrl: String,
    private val token: () -> String?,
    private val timeoutMs: Int,
) {

    class Response(
        val status: Int,
        val body: String,
        private val headers: Map<String, List<String>>,
    ) {
        fun header(name: String): String? = headers[name.lowercase()]?.firstOrNull()

        fun json(): Map<String, Any?> = try {
            Json.parseObject(body)
        } catch (e: CybJsonException) {
            throw CybException("server returned invalid JSON (status $status)", status = status, cause = e)
        }

        fun jsonOrNull(): Map<String, Any?>? = try {
            Json.parseObject(body)
        } catch (_: CybJsonException) {
            null
        }

        /** Turns a non-2xx answer into a [CybException] carrying the server's error code. */
        fun requireSuccess(): Response {
            if (status in 200..299) return this
            val error = jsonOrNull()?.get("error")
            @Suppress("UNCHECKED_CAST")
            val map = error as? Map<String, Any?>
            val code = map?.get("code") as? String
            val message = map?.get("message") as? String
                ?: body.take(300).ifBlank { "HTTP $status" }
            @Suppress("UNCHECKED_CAST")
            val data = map?.get("data") as? Map<String, Any?>
            throw CybException(message, code = code, status = status, data = data)
        }
    }

    fun get(path: String): Response = send("GET", path, null)

    fun post(path: String, body: String, extraHeaders: Map<String, String> = emptyMap()): Response =
        send("POST", path, body, extraHeaders)

    fun delete(path: String): Response = send("DELETE", path, null)

    private fun send(
        method: String,
        path: String,
        body: String?,
        extraHeaders: Map<String, String> = emptyMap(),
    ): Response {
        val url = URL(baseUrl + path)
        val connection = try {
            url.openConnection() as HttpURLConnection
        } catch (e: IOException) {
            throw CybException("cannot reach $baseUrl: ${e.message}", cause = e)
        }

        try {
            connection.requestMethod = method
            connection.connectTimeout = timeoutMs
            connection.readTimeout = timeoutMs
            connection.instanceFollowRedirects = false
            connection.setRequestProperty("Accept", "application/json")
            connection.setRequestProperty(CybProtocol.HEADER_PROTOCOL, CybProtocol.VERSION.toString())
            token()?.let { connection.setRequestProperty("Authorization", "Bearer $it") }
            extraHeaders.forEach { (name, value) -> connection.setRequestProperty(name, value) }

            if (body != null) {
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            }

            val status = connection.responseCode
            val stream = if (status >= 400) connection.errorStream else connection.inputStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            val headers = LinkedHashMap<String, List<String>>()
            connection.headerFields.forEach { (name, values) ->
                if (name != null) headers[name.lowercase()] = values ?: emptyList()
            }
            return Response(status, text, headers)
        } catch (e: CybException) {
            throw e
        } catch (e: IOException) {
            throw CybException("request to $url failed: ${e.message}", cause = e)
        } finally {
            connection.disconnect()
        }
    }
}
