package com.curseyoubuild.sdk.internal.http

import com.curseyoubuild.protocol.CybError
import com.curseyoubuild.protocol.CybProtocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.IOException
import java.nio.charset.StandardCharsets

class HttpRequestParserTest {

    @Test
    fun `reads method target headers and body`() {
        val request = read(
            "POST /mcp HTTP/1.1\r\n" +
                "Host: 127.0.0.1\r\n" +
                "Content-Type: application/json\r\n" +
                "X-Cyb-Token: abc123\r\n" +
                "Content-Length: 7\r\n" +
                "\r\n" +
                "{\"a\":1}",
        )!!

        assertEquals("POST", request.method)
        assertEquals("/mcp", request.path)
        assertEquals("/mcp", request.target)
        assertEquals("abc123", request.header("x-cyb-token"))
        assertEquals("""{"a":1}""", request.bodyText())
        assertEquals(1L, request.bodyJsonOrNull()!!["a"])
    }

    @Test
    fun `splits the query string and decodes values`() {
        val request = read("GET /health?verbose=1&name=a%20b HTTP/1.1\r\n\r\n")!!
        assertEquals("/health", request.path)
        assertEquals("1", request.query["verbose"])
        assertEquals("a b", request.query["name"])
        assertEquals("", request.bodyText())
        assertNull(request.bodyJsonOrNull())
    }

    @Test
    fun `normalizes absolute-form targets`() {
        val request = read("POST http://127.0.0.1:8765/mcp?x=1 HTTP/1.1\r\n\r\n")!!
        assertEquals("/mcp", request.path)
        assertEquals("1", request.query["x"])
    }

    @Test
    fun `joins repeated headers`() {
        val request = read("POST /mcp HTTP/1.1\r\nAccept: a\r\nAccept: b\r\n\r\n")!!
        assertEquals("a, b", request.header("accept"))
    }

    @Test
    fun `returns null when the peer closes cleanly`() {
        assertNull(HttpRequestParser.read(ByteArrayInputStream(ByteArray(0))))
        assertNull(HttpRequestParser.read(ByteArrayInputStream("\r\n".toByteArray())))
    }

    @Test
    fun `rejects malformed requests`() {
        assertStatus(400) { read("GET /health\r\n\r\n") }
        assertStatus(400) { read("GET /health HTTP/2.0\r\n\r\n") }
        assertStatus(400) { read("POST /mcp HTTP/1.1\r\nBadHeader\r\n\r\n") }
        assertStatus(400) { read("POST /mcp HTTP/1.1\r\nTransfer-Encoding: chunked\r\n\r\n") }
        assertStatus(400) { read("POST /mcp HTTP/1.1\r\nContent-Length: nope\r\n\r\n") }
        assertStatus(400) { read("POST /mcp HTTP/1.1\r\nContent-Length: 5\r\n\r\nab") }
    }

    @Test
    fun `rejects oversized bodies before reading them`() {
        assertStatus(413) {
            read("POST /mcp HTTP/1.1\r\nContent-Length: ${CybProtocol.MAX_BODY_BYTES + 1}\r\n\r\n")
        }
    }

    @Test
    fun `encodeResponse writes a status line content length and custom headers`() {
        val bytes = HttpRequestParser.encodeResponse(
            HttpResponse.json("{}", 201, mapOf("Mcp-Session-Id" to "s1")),
            keepAlive = true,
        )
        val text = String(bytes, StandardCharsets.ISO_8859_1)

        assertTrue(text.startsWith("HTTP/1.1 201 Status 201\r\n"))
        assertTrue(text.contains("Content-Type: ${HttpResponse.JSON}\r\n"))
        assertTrue(text.contains("Content-Length: 2\r\n"))
        assertTrue(text.contains("Connection: keep-alive\r\n"))
        assertTrue(text.contains("Mcp-Session-Id: s1\r\n"))
        assertTrue(text.endsWith("\r\n\r\n{}"))
    }

    @Test
    fun `error responses are json with a stable code`() {
        val response = HttpResponse.error(401, CybError.UNAUTHORIZED, "missing token")
        val body = String(response.body, StandardCharsets.UTF_8)
        assertEquals(401, response.status)
        assertTrue(body.contains("\"ok\":false"))
        assertTrue(body.contains(CybError.UNAUTHORIZED))
    }

    private fun read(raw: String): HttpRequest? =
        HttpRequestParser.read(ByteArrayInputStream(raw.toByteArray(StandardCharsets.UTF_8)))

    private fun assertStatus(status: Int, block: () -> Unit) {
        try {
            block()
            fail("expected an HttpParseException with status $status")
        } catch (e: HttpParseException) {
            assertEquals(status, e.status)
        } catch (e: IOException) {
            fail("expected HttpParseException, got ${e::class.java.name}")
        }
    }
}
