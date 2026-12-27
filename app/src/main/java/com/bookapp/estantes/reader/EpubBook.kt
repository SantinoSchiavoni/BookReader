package com.bookapp.estantes.reader

import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.util.zip.ZipFile

/** EPUB abierto: se lee directo del zip, sin descomprimir a disco. Thread-safe. */
internal class EpubBook(file: File) : Closeable {
    private val zip = ZipFile(file)
    private var closed = false
    private val contents: EpubParsing.Package

    val spine: List<String> get() = contents.spine

    init {
        try {
            if (zip.getEntry("META-INF/rights.xml") != null) throw IOException("El libro está protegido con DRM.")
            val opfPath = EpubParsing.opfPath(text("META-INF/container.xml"))
                ?: throw IOException("El EPUB no tiene índice de contenido.")
            contents = EpubParsing.parsePackage(text(opfPath), opfPath)
            if (contents.spine.isEmpty()) throw IOException("El EPUB no tiene capítulos.")
        } catch (e: Exception) {
            zip.close()
            throw e
        }
    }

    /** Índice del libro, o vacío si no trae. Lee del zip: llamar fuera del hilo principal. */
    fun toc(): List<EpubParsing.TocEntry> = try {
        val nav = contents.nav?.let { EpubParsing.parseNav(text(it), it) }.orEmpty()
        val list = nav.ifEmpty { contents.ncx?.let { EpubParsing.parseNcx(text(it), it) }.orEmpty() }
        list.filter { it.path in spine }
    } catch (e: IOException) {
        emptyList()
    }

    private fun text(path: String): String =
        EpubParsing.decode(bytes(path) ?: throw IOException("Falta $path en el EPUB."))

    fun mediaType(path: String): String {
        val declared = contents.items[path]?.mediaType
        if (!declared.isNullOrEmpty()) return declared
        return when (path.substringAfterLast('.').lowercase()) {
            "xhtml", "xht", "xml" -> "application/xhtml+xml"
            "html", "htm" -> "text/html"
            "css" -> "text/css"
            "jpg", "jpeg" -> "image/jpeg"
            "png" -> "image/png"
            "gif" -> "image/gif"
            "svg" -> "image/svg+xml"
            "webp" -> "image/webp"
            else -> "application/octet-stream"
        }
    }

    /** Null si la entrada no existe o es demasiado grande. */
    @Synchronized
    fun open(path: String): InputStream? {
        if (closed) return null
        val entry = zip.getEntry(path) ?: return null
        if (entry.size > MAX_ENTRY) return null
        return Bounded(zip.getInputStream(entry))
    }

    /** Tamaño en píxeles de una imagen pesada; null si es liviana (no vale la pena postergarla) o de otro formato. */
    fun heavyImageSize(path: String): IntArray? = try {
        val heavy = synchronized(this) { !closed && (zip.getEntry(path)?.size ?: 0L) >= HEAVY_IMAGE }
        if (heavy) open(path)?.use { EpubParsing.imageSize(it) } else null
    } catch (e: IOException) {
        null
    }

    fun bytes(path: String): ByteArray? = open(path)?.use { input ->
        val out = ByteArrayOutputStream(32 * 1024)
        input.copyTo(out, 32 * 1024)
        out.toByteArray()
    }

    @Synchronized
    override fun close() {
        closed = true
        zip.close()
    }

    /** Corta las entradas que mienten su tamaño (bombas zip). */
    private class Bounded(input: InputStream) : FilterInputStream(input) {
        private var total = 0L

        private fun count(n: Int): Int {
            if (n > 0) total += n
            if (total > MAX_ENTRY) throw IOException("Archivo demasiado grande dentro del EPUB.")
            return n
        }

        override fun read(): Int = super.read().also { if (it >= 0) count(1) }

        override fun read(b: ByteArray, off: Int, len: Int): Int = count(super.read(b, off, len))
    }

    private companion object {
        const val MAX_ENTRY = 12L * 1024 * 1024
        const val HEAVY_IMAGE = 40L * 1024
    }
}
