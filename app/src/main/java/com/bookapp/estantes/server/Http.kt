package com.bookapp.estantes.server

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.URLDecoder

/** [headers] con las claves en minúscula. */
data class HttpRequest(
    val method: String,
    val path: String,
    val query: Map<String, String>,
    val headers: Map<String, String>,
) {
    /** null si no vino; [BadRequest] si es inválido. */
    fun contentLength(): Long? {
        val value = headers["content-length"] ?: return null
        if (value.isEmpty() || value.any { it !in '0'..'9' }) throw BadRequest("Content-Length inválido")
        return value.toLongOrNull() ?: throw BadRequest("Content-Length inválido")
    }
}

class BadRequest(message: String) : IOException(message)

/** Parseo HTTP mínimo. Sin clases de Android. */
object Http {
    const val MAX_HEADER_BYTES = 16 * 1024

    /** Lee solo hasta el fin de los encabezados; el cuerpo queda en [input]. */
    fun parse(input: InputStream, deadline: Long = Long.MAX_VALUE): HttpRequest {
        val head = ByteArrayOutputStream()
        var matched = 0
        while (matched < 4) {
            val b = input.read()
            if (b < 0) throw BadRequest("Pedido incompleto")
            head.write(b)
            if (head.size() > MAX_HEADER_BYTES) throw BadRequest("Encabezados demasiado grandes")
            if (head.size() % 256 == 0 && System.currentTimeMillis() > deadline) throw BadRequest("Pedido muy lento")
            matched = when {
                b == (if (matched % 2 == 0) '\r'.code else '\n'.code) -> matched + 1
                b == '\r'.code -> 1
                else -> 0
            }
        }
        val lines = String(head.toByteArray(), Charsets.ISO_8859_1).dropLast(4).split("\r\n")
        val first = lines[0].split(' ')
        if (first.size != 3 || !first[2].startsWith("HTTP/1.") || !first[1].startsWith("/")) {
            throw BadRequest("Pedido inválido")
        }
        val headers = HashMap<String, String>()
        for (line in lines.drop(1)) {
            val colon = line.indexOf(':')
            if (colon <= 0) throw BadRequest("Encabezado inválido")
            val name = line.substring(0, colon).lowercase()
            val value = line.substring(colon + 1).trim()
            val previous = headers.put(name, value)
            if (previous != null && previous != value && (name == "content-length" || name == "host")) {
                throw BadRequest("Encabezado repetido")
            }
        }
        val target = first[1]
        return HttpRequest(
            method = first[0],
            path = target.substringBefore('?'),
            query = parseQuery(target.substringAfter('?', "")),
            headers = headers,
        )
    }

    fun parseQuery(query: String): Map<String, String> {
        val map = HashMap<String, String>()
        for (pair in query.split('&')) {
            if (pair.isEmpty()) continue
            val key = decode(pair.substringBefore('='))
            if (key !in map) map[key] = decode(pair.substringAfter('=', ""))
        }
        return map
    }

    private fun decode(s: String): String = try {
        URLDecoder.decode(s, "UTF-8")
    } catch (e: IllegalArgumentException) {
        throw BadRequest("Codificación inválida")
    }

    fun jsonString(s: String): String {
        val out = StringBuilder("\"")
        for (c in s) {
            when {
                c == '"' -> out.append("\\\"")
                c == '\\' -> out.append("\\\\")
                c < ' ' || c == '<' || c == '\u2028' || c == '\u2029' ->
                    out.append("\\u").append(c.code.toString(16).padStart(4, '0'))
                else -> out.append(c)
            }
        }
        return out.append('"').toString()
    }
}

/** Cuerpo en «chunks» de HTTP/1.1. Sin [finish], quien lo recibe sabe que quedó incompleto. */
class ChunkedOutput(private val target: OutputStream) : OutputStream() {
    override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)

    override fun write(b: ByteArray, off: Int, len: Int) {
        if (len == 0) return // un trozo vacío significa «fin»
        target.write("${len.toString(16)}\r\n".toByteArray(Charsets.US_ASCII))
        target.write(b, off, len)
        target.write(CRLF)
    }

    override fun flush() = target.flush()

    fun finish() {
        target.write("0\r\n\r\n".toByteArray(Charsets.US_ASCII))
        target.flush()
    }

    private companion object { val CRLF = byteArrayOf(13, 10) }
}

/** Exactamente [length] bytes del cuerpo; falla si la conexión se corta antes. No cierra [source]. */
class BodyStream(private val source: InputStream, length: Long) : InputStream() {
    var remaining = length
        private set

    override fun read(): Int {
        val one = ByteArray(1)
        return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xFF
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (len == 0) return 0
        if (remaining <= 0) return -1
        val n = source.read(b, off, minOf(len.toLong(), remaining).toInt())
        if (n < 0) throw IOException("La subida se cortó")
        remaining -= n
        return n
    }

    /** Descarta lo que falte, para que el navegador llegue a leer la respuesta de error. */
    fun drain() {
        val buffer = ByteArray(32 * 1024)
        while (read(buffer, 0, buffer.size) >= 0) Unit
    }
}
