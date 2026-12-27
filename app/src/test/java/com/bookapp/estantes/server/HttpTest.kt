package com.bookapp.estantes.server

import java.io.ByteArrayInputStream
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class HttpTest {
    private fun stream(s: String) = ByteArrayInputStream(s.toByteArray(Charsets.ISO_8859_1))

    @Test fun parseaPedidoYDejaElCuerpo() {
        val input = stream(
            "POST /api/upload?pin=0042&shelf=2&name=Religi%C3%B3n%20%2B%201.pdf HTTP/1.1\r\n" +
                "Host: 192.168.0.15:8080\r\nContent-Length: 4\r\n\r\nhola"
        )
        val request = Http.parse(input)
        assertEquals("POST", request.method)
        assertEquals("/api/upload", request.path)
        assertEquals("0042", request.query["pin"])
        assertEquals("Religión + 1.pdf", request.query["name"])
        assertEquals("192.168.0.15:8080", request.headers["host"])
        assertEquals(4L, request.contentLength())
        assertEquals("hola", String(input.readBytes()))
    }

    @Test fun rechazaPedidosMalos() {
        for (bad in listOf(
            "GET /\r\n\r\n",
            "GET / HTTP/1.1\r\nsin dos puntos\r\n\r\n",
            "GET /?a=%zz HTTP/1.1\r\n\r\n",
            "GET / HTTP/1.1\r\nContent-Length: 1\r\nContent-Length: 2\r\n\r\n",
            "GET / HTTP/1.1\r\n",
            "GET / HTTP/1.1\r\nX: " + "a".repeat(Http.MAX_HEADER_BYTES) + "\r\n\r\n",
        )) {
            assertThrows(BadRequest::class.java) { Http.parse(stream(bad)) }
        }
        val negative = Http.parse(stream("POST / HTTP/1.1\r\nContent-Length: -1\r\n\r\n"))
        assertThrows(BadRequest::class.java) { negative.contentLength() }
    }

    @Test fun cuerpoCortadoFalla() {
        assertEquals(3, BodyStream(stream("abcdef"), 3).readBytes().size)
        assertThrows(IOException::class.java) { BodyStream(stream("ab"), 3).readBytes() }
    }

    @Test fun escapaJson() {
        assertEquals("\"a\\\"b\\\\\\u000a\\u003c\"", Http.jsonString("a\"b\\\n<"))
    }

    @Test fun bloqueaElPinTrasDiezErrores() {
        val guard = PinGuard("1234")
        assertEquals(PinGuard.Result.OK, guard.check("1234"))
        repeat(10) { assertEquals(PinGuard.Result.WRONG, guard.check("0000")) }
        assertEquals(PinGuard.Result.LOCKED, guard.check("1234"))
    }

    @Test
    fun writesChunks() {
        val out = java.io.ByteArrayOutputStream()
        ChunkedOutput(out).apply {
            write(ByteArray(17) { 'a'.code.toByte() })
            write(ByteArray(0))
            finish()
        }
        assertEquals("11\r\n" + "a".repeat(17) + "\r\n0\r\n\r\n", out.toString("US-ASCII"))
    }
}
