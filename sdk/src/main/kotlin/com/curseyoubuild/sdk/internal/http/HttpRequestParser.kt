package com.curseyoubuild.sdk.internal.http

import com.curseyoubuild.protocol.CybError
import com.curseyoubuild.protocol.CybProtocol
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.nio.charset.StandardCharsets

/** Raised when a request cannot be parsed; carries the HTTP status to answer with. */
internal class HttpParseException(val status: Int, val code: String, message: String) : IOException(message)

/**
 * Minimal HTTP/1.1 request reader.
 *
 * Deliberately narrow: one request per connection, `Content-Length` bodies only, no chunked
 * transfer encoding, no pipelining. That is everything an MCP or REST client on loopback needs, and
 * it removes a whole class of request-smuggling bugs.
 */
internal object HttpRequestParser {

    private const val MAX_LINE_BYTES = 8 * 1024
    private const val MAX_HEADERS = 64

    /** Reads one request, or returns `null` when the peer closed the connection cleanly. */
    fun read(input: InputStream): HttpRequest? {
        val requestLine = readLine(input) ?: return null
        if (requestLine.isBlank()) return null

        val parts = requestLine.split(' ')
        if (parts.size != 3) throw HttpParseException(400, CybError.BAD_REQUEST, "malformed request line")
        val method = parts[0].uppercase()
        val target = normalizeTarget(parts[1])
        val version = parts[2]
        if (!version.startsWith("HTTP/1.")) {
            throw HttpParseException(400, CybError.BAD_REQUEST, "unsupported protocol '$version'")
        }

        val headers = LinkedHashMap<String, String>()
        while (true) {
            val line = readLine(input) ?: throw HttpParseException(400, CybError.BAD_REQUEST, "truncated headers")
            if (line.isEmpty()) break
            if (headers.size >= MAX_HEADERS) throw HttpParseException(400, CybError.BAD_REQUEST, "too many headers")
            val colon = line.indexOf(':')
            if (colon <= 0) throw HttpParseException(400, CybError.BAD_REQUEST, "malformed header '$line'")
            val name = line.substring(0, colon).trim().lowercase()
            val value = line.substring(colon + 1).trim()
            val existing = headers[name]
            headers[name] = if (existing == null) value else "$existing, $value"
        }

        if (headers.containsKey("transfer-encoding")) {
            throw HttpParseException(400, CybError.BAD_REQUEST, "chunked bodies are not supported")
        }

        val body = readBody(input, headers)
        return HttpRequest(method, target, headers, body)
    }

    private fun readBody(input: InputStream, headers: Map<String, String>): ByteArray {
        val rawLength = headers["content-length"] ?: return ByteArray(0)
        val length = rawLength.toLongOrNull()
            ?: throw HttpParseException(400, CybError.BAD_REQUEST, "invalid Content-Length")
        if (length < 0) throw HttpParseException(400, CybError.BAD_REQUEST, "invalid Content-Length")
        if (length > CybProtocol.MAX_BODY_BYTES) {
            throw HttpParseException(413, CybError.TOO_LARGE, "body exceeds ${CybProtocol.MAX_BODY_BYTES} bytes")
        }
        if (length == 0L) return ByteArray(0)

        val body = ByteArray(length.toInt())
        var offset = 0
        while (offset < body.size) {
            val read = input.read(body, offset, body.size - offset)
            if (read < 0) throw HttpParseException(400, CybError.BAD_REQUEST, "truncated body")
            offset += read
        }
        return body
    }

    /** Strips an absolute-form URI down to its path, as used by some clients behind a proxy. */
    private fun normalizeTarget(target: String): String {
        if (!target.startsWith("http://") && !target.startsWith("https://")) return target
        val afterScheme = target.indexOf("://") + 3
        val slash = target.indexOf('/', afterScheme)
        return if (slash < 0) "/" else target.substring(slash)
    }

    private fun readLine(input: InputStream): String? {
        val buffer = StringBuilder(64)
        var bytes = 0
        while (true) {
            val value = input.read()
            if (value < 0) {
                if (buffer.isEmpty()) return null
                throw EOFException("connection closed mid-line")
            }
            bytes += 1
            if (bytes > MAX_LINE_BYTES) {
                throw HttpParseException(400, CybError.BAD_REQUEST, "header line is too long")
            }
            val ch = value.toChar()
            when {
                ch == '\n' -> return buffer.toString().trimEnd('\r')
                ch == '\r' -> Unit
                else -> buffer.append(ch)
            }
        }
    }

    fun encodeResponse(response: HttpResponse, keepAlive: Boolean = false): ByteArray {
        val head = StringBuilder(256)
        head.append("HTTP/1.1 ").append(response.status).append(' ').append(response.statusText()).append("\r\n")
        response.contentType?.let { head.append("Content-Type: ").append(it).append("\r\n") }
        head.append("Content-Length: ").append(response.body.size).append("\r\n")
        head.append("Cache-Control: no-store\r\n")
        head.append("Connection: ").append(if (keepAlive) "keep-alive" else "close").append("\r\n")
        for ((name, value) in response.headers) {
            head.append(name).append(": ").append(value).append("\r\n")
        }
        head.append("\r\n")
        val headBytes = head.toString().toByteArray(StandardCharsets.ISO_8859_1)
        return headBytes + response.body
    }
}
