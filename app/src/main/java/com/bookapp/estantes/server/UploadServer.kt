package com.bookapp.estantes.server

import android.content.Context
import com.bookapp.estantes.data.Backup
import com.bookapp.estantes.data.Book
import com.bookapp.estantes.data.FileCopy
import com.bookapp.estantes.data.ImportException
import com.bookapp.estantes.data.Library
import com.bookapp.estantes.data.Names
import java.io.BufferedInputStream
import java.io.IOException
import java.io.OutputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.util.Collections
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

data class ServerInfo(val url: String, val pin: String)

/** Servidor HTTP mínimo para cargar libros desde la red local. */
class UploadServer(
    context: Context,
    private val library: Library,
    private val onImported: (Book) -> Unit,
) {
    private val assets = context.applicationContext.assets
    private val usableDir = context.applicationContext.filesDir
    private val clients: MutableSet<Socket> = Collections.synchronizedSet(HashSet<Socket>())
    private val importLock = Any()
    private var session: Session? = null

    private class Session(val server: ServerSocket, val pool: ThreadPoolExecutor, val host: String, val guard: PinGuard) {
        @Volatile
        var stopped = false
    }

    /** Se puede llamar de nuevo después de [stop]; genera un PIN nuevo. */
    @Synchronized
    @Throws(IOException::class)
    fun start(): ServerInfo {
        session?.let { return ServerInfo("http://${it.host}", it.guard.pin) }
        val address = localAddress() ?: throw IOException("Conectate a una red WiFi para cargar libros.")
        val server = bind(address)
        val pool = ThreadPoolExecutor(4, 4, 30, TimeUnit.SECONDS, ArrayBlockingQueue<Runnable>(16))
        pool.allowCoreThreadTimeOut(true)
        val current = Session(server, pool, "${address.hostAddress}:${server.localPort}", PinGuard())
        session = current
        Thread({ acceptLoop(current) }, "upload-accept").start()
        return ServerInfo("http://${current.host}", current.guard.pin)
    }

    @Synchronized
    fun stop() {
        val current = session ?: return
        session = null
        current.stopped = true
        closeQuietly { current.server.close() }
        current.pool.shutdown()
        synchronized(clients) { clients.toList() }.forEach { closeQuietly { it.close() } }
    }

    /** Solo escucha en la dirección privada de la red local, nunca en la de datos móviles. */
    private fun localAddress(): InetAddress? {
        val interfaces = NetworkInterface.getNetworkInterfaces() ?: return null
        return Collections.list(interfaces)
            .filter { it.isUp && !it.isLoopback && (it.name.startsWith("wlan") || it.name.startsWith("eth") || it.name.startsWith("ap")) }
            .sortedBy { if (it.name.startsWith("wlan")) 0 else 1 }
            .flatMap { Collections.list(it.inetAddresses) }
            .firstOrNull { it is Inet4Address && it.isSiteLocalAddress }
    }

    private fun bind(address: InetAddress): ServerSocket {
        for (port in intArrayOf(8080, 8081, 8082, 0)) {
            val socket = ServerSocket()
            try {
                socket.reuseAddress = true
                socket.bind(InetSocketAddress(address, port))
                return socket
            } catch (e: IOException) {
                socket.close()
                if (port == 0) throw e
            }
        }
        throw IOException("No se pudo abrir el servidor.")
    }

    private fun acceptLoop(current: Session) {
        while (!current.stopped) {
            val socket = try {
                current.server.accept()
            } catch (e: IOException) {
                if (current.stopped || current.server.isClosed) return
                continue
            }
            clients.add(socket)
            try {
                current.pool.execute { serve(current, socket) }
            } catch (e: RejectedExecutionException) {
                clients.remove(socket)
                closeQuietly { socket.close() }
            }
        }
    }

    private fun serve(current: Session, socket: Socket) {
        try {
            if (current.stopped) return
            socket.soTimeout = 20_000
            val input = BufferedInputStream(socket.getInputStream(), 32 * 1024)
            val output = socket.getOutputStream()
            try {
                val request = Http.parse(input, System.currentTimeMillis() + 20_000)
                route(current, request, input, output)
            } catch (e: BadRequest) {
                error(output, 400, e.message ?: "Pedido inválido")
            }
            // Cierre ordenado: avisa el fin de la respuesta antes de soltar el socket.
            socket.shutdownOutput()
        } catch (e: Exception) {
            // El cliente se fue o se paró el servidor: no hay a quién avisarle.
        } finally {
            clients.remove(socket)
            closeQuietly { socket.close() }
        }
    }

    private fun route(current: Session, request: HttpRequest, input: BufferedInputStream, output: OutputStream) {
        // Frena el "DNS rebinding" y los pedidos desde otras páginas.
        val origin = request.headers["origin"]
        if (request.headers["host"] != current.host || (origin != null && origin != "http://${current.host}")) {
            return error(output, 403, "Entrá con la dirección que muestra la tablet.")
        }
        when {
            request.method == "GET" && request.path == "/" -> {
                val page = assets.open("upload.html").use { it.readBytes() }
                respond(output, 200, "text/html; charset=utf-8", page)
            }
            request.method == "GET" && request.path == "/api/shelves" -> {
                if (!authorized(current, request, output)) return
                val json = library.shelves().joinToString(",", "[", "]") {
                    "{\"id\":${it.id},\"name\":${Http.jsonString(it.name)}}"
                }
                json(output, 200, json)
            }
            request.method == "POST" && request.path == "/api/upload" -> upload(current, request, input, output)
            request.method == "POST" && request.path == "/api/cover" -> cover(current, request, input, output)
            request.method == "GET" && request.path == "/api/backup" -> {
                if (!authorized(current, request, output)) return
                backup(output)
            }
            request.method == "POST" && request.path == "/api/restore" -> restore(current, request, input, output)
            else -> error(output, 404, "No existe.")
        }
    }

    private fun backup(output: OutputStream) {
        val head = "HTTP/1.1 200 OK\r\n" +
            "Content-Type: application/zip\r\n" +
            "Content-Disposition: attachment; filename=\"estantes-copia.zip\"\r\n" +
            "Cache-Control: no-store\r\n" +
            "Transfer-Encoding: chunked\r\n" +
            "Connection: close\r\n\r\n"
        output.write(head.toByteArray(Charsets.US_ASCII))
        // En trozos: si algo falla a mitad de camino, el navegador ve una descarga cortada y no una copia
        // que parece completa.
        val body = ChunkedOutput(output)
        val buffered = java.io.BufferedOutputStream(body, 64 * 1024)
        synchronized(importLock) { Backup.export(library, buffered) }
        buffered.flush()
        body.finish()
    }

    private fun restore(current: Session, request: HttpRequest, input: BufferedInputStream, output: OutputStream) {
        val length = request.contentLength() ?: return error(output, 411, "Falta Content-Length.")
        if (request.headers.containsKey("transfer-encoding")) return error(output, 400, "Envío no soportado.")
        if (!authorized(current, request, output)) return
        val body = BodyStream(input, length)
        synchronized(importLock) {
            if (current.stopped) return
            // La copia se lee al vuelo: solo hace falta lugar para los libros.
            if (usableDir.usableSpace - length < FileCopy.MIN_FREE_BYTES) return error(output, 507, FileCopy.NO_SPACE)
            val result = try {
                Backup.restore(library, body)
            } catch (e: ImportException) {
                body.drain()
                return error(output, 422, e.message ?: "No se pudo restaurar.")
            } catch (e: Exception) {
                body.drain()
                return error(output, 422, "No se pudo restaurar: la copia está dañada.")
            }
            body.drain()
            json(output, 200, "{\"ok\":true,\"added\":${result.added},\"skipped\":${result.alreadyThere},\"notes\":${result.notes}}")
        }
    }

    private fun cover(current: Session, request: HttpRequest, input: BufferedInputStream, output: OutputStream) {
        val length = request.contentLength() ?: return error(output, 411, "Falta Content-Length.")
        if (request.headers.containsKey("transfer-encoding")) return error(output, 400, "Envío no soportado.")
        if (!authorized(current, request, output)) return
        if (length == 0L || length > MAX_COVER_BYTES) return error(output, 413, "La foto tiene que pesar menos de 8 MB.")
        val body = BodyStream(input, length)
        val image = body.readBytes()
        val id = request.query["book"]?.toLongOrNull() ?: return error(output, 400, "Falta el libro.")
        synchronized(importLock) {
            if (current.stopped) return
            val book = if (library.setCover(id, image)) library.book(id) else null
            if (book == null) return error(output, 422, "No se pudo usar esa imagen. Probá con un JPG o PNG.")
            try {
                onImported(book)
            } catch (e: Exception) {
                // La tapa ya quedó guardada.
            }
            json(output, 200, "{\"ok\":true}")
        }
    }

    private fun authorized(current: Session, request: HttpRequest, output: OutputStream): Boolean =
        when (current.guard.check(request.query["pin"])) {
            PinGuard.Result.OK -> true
            PinGuard.Result.WRONG -> {
                error(output, 401, "PIN incorrecto.")
                false
            }
            PinGuard.Result.LOCKED -> {
                error(output, 403, "Demasiados intentos. Salí de la pantalla de WiFi y volvé a entrar.")
                false
            }
        }

    private fun upload(current: Session, request: HttpRequest, input: BufferedInputStream, output: OutputStream) {
        val length = request.contentLength() ?: return error(output, 411, "Falta Content-Length.")
        if (request.headers.containsKey("transfer-encoding")) return error(output, 400, "Envío no soportado.")
        val body = BodyStream(input, length)
        val expectsContinue = request.headers["expect"].equals("100-continue", ignoreCase = true)

        // Con "Expect" el cliente todavía no mandó nada: no hay que descartar el cuerpo.
        fun reject(status: Int, message: String) {
            if (!expectsContinue && length <= FileCopy.MAX_BOOK_BYTES) body.drain()
            error(output, status, message)
        }

        when (current.guard.check(request.query["pin"])) {
            PinGuard.Result.OK -> Unit
            PinGuard.Result.WRONG -> return reject(401, "PIN incorrecto.")
            PinGuard.Result.LOCKED ->
                return reject(403, "Demasiados intentos. Salí de la pantalla de WiFi y volvé a entrar.")
        }
        if (length > FileCopy.MAX_BOOK_BYTES) return error(output, 413, FileCopy.TOO_BIG)
        if (length == 0L) return error(output, 400, "El archivo está vacío.")
        val name = Names.sanitizeFileName(request.query["name"])
        val shelf = request.query["shelf"]?.toLongOrNull()

        // De a una importación: la tablet tiene poca memoria y poco disco.
        synchronized(importLock) {
            if (current.stopped) return
            if (usableDir.usableSpace - length < FileCopy.MIN_FREE_BYTES) return reject(507, FileCopy.NO_SPACE)
            if (expectsContinue) {
                output.write("HTTP/1.1 100 Continue\r\n\r\n".toByteArray(Charsets.US_ASCII))
                output.flush()
            }
            val book = try {
                library.import(body, name, shelf)
            } catch (e: ImportException) {
                body.drain()
                return error(output, 422, e.message ?: "No se pudo importar.")
            } catch (e: Exception) {
                body.drain()
                return error(output, 500, "No se pudo guardar el libro.")
            }
            try {
                onImported(book)
            } catch (e: Exception) {
                // Un problema de la pantalla no invalida la importación.
            }
            json(output, 200, "{\"ok\":true,\"id\":${book.id},\"title\":${Http.jsonString(book.title)}}")
        }
    }

    private fun error(output: OutputStream, status: Int, message: String) =
        json(output, status, "{\"ok\":false,\"error\":${Http.jsonString(message)}}")

    private fun json(output: OutputStream, status: Int, body: String) =
        respond(output, status, "application/json; charset=utf-8", body.toByteArray(Charsets.UTF_8))

    private fun respond(output: OutputStream, status: Int, type: String, body: ByteArray) {
        val head = "HTTP/1.1 $status ${if (status == 200) "OK" else "Error"}\r\n" +
            "Content-Type: $type\r\n" +
            "Content-Length: ${body.size}\r\n" +
            "Cache-Control: no-store\r\n" +
            "X-Content-Type-Options: nosniff\r\n" +
            "X-Frame-Options: DENY\r\n" +
            "Connection: close\r\n\r\n"
        output.write(head.toByteArray(Charsets.US_ASCII))
        output.write(body)
        output.flush()
    }

    private inline fun closeQuietly(close: () -> Unit) {
        try {
            close()
        } catch (e: IOException) {
            // Ya estaba cerrado.
        }
    }

    private companion object {
        const val MAX_COVER_BYTES = 8L * 1024 * 1024
    }
}
