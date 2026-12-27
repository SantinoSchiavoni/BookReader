package com.bookapp.estantes.data

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.StringReader
import java.util.zip.ZipFile
import javax.xml.parsers.SAXParserFactory
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.helpers.DefaultHandler

/** [coverPath] y [spine] son nombres de entradas dentro del ZIP. */
data class EpubInfo(
    val title: String?,
    val author: String?,
    val coverPath: String?,
    val spine: List<String>,
)

/**
 * Lee los metadatos de un EPUB sin descomprimirlo a disco. Sin clases de Android (usa SAX, que está
 * tanto en Android como en la JVM de las pruebas).
 */
object EpubParser {
    private const val MAX_XML_BYTES = 2 * 1024 * 1024
    private const val MAX_ENTRIES = 20_000
    private const val MAX_ITEMS = 10_000

    private class Item(val id: String, val path: String, val type: String, val properties: String)

    @Throws(IOException::class)
    fun parse(zip: ZipFile): EpubInfo {
        if (zip.size() > MAX_ENTRIES) throw IOException("Demasiadas entradas en el ZIP")
        val container = readEntry(zip, "META-INF/container.xml", MAX_XML_BYTES)
            ?: throw IOException("Falta META-INF/container.xml")
        var opfPath: String? = null
        sax(container, object : SafeHandler() {
            override fun startElement(uri: String?, localName: String, qName: String?, attributes: Attributes) {
                if (localName == "rootfile" && opfPath == null) opfPath = attributes.getValue("full-path")
            }
        })
        val opfName = opfPath ?: throw IOException("container.xml sin rootfile")
        val opf = readEntry(zip, opfName, MAX_XML_BYTES) ?: throw IOException("Falta el archivo OPF")
        return parseOpf(opf, opfName.substringBeforeLast('/', ""))
    }

    private fun parseOpf(opf: ByteArray, baseDir: String): EpubInfo {
        val items = ArrayList<Item>()
        val refs = ArrayList<String>()
        var title: String? = null
        var author: String? = null
        var coverId: String? = null
        sax(opf, object : SafeHandler() {
            private var capturing: String? = null
            private val text = StringBuilder()

            override fun startElement(uri: String?, localName: String, qName: String?, attributes: Attributes) {
                when (localName) {
                    "title", "creator" -> if (uri == DC) {
                        capturing = localName
                        text.setLength(0)
                    }
                    "meta" -> if (attributes.getValue("name") == "cover") coverId = attributes.getValue("content")
                    "item" -> {
                        val path = attributes.getValue("href")?.let { resolvePath(baseDir, it) }
                        if (path != null && items.size < MAX_ITEMS) {
                            items.add(
                                Item(
                                    attributes.getValue("id").orEmpty(),
                                    path,
                                    attributes.getValue("media-type").orEmpty(),
                                    attributes.getValue("properties").orEmpty(),
                                )
                            )
                        }
                    }
                    "itemref" -> attributes.getValue("idref")?.let { if (refs.size < MAX_ITEMS) refs.add(it) }
                }
            }

            override fun characters(ch: CharArray, start: Int, length: Int) {
                if (capturing != null && text.length < 1000) text.append(ch, start, minOf(length, 1000))
            }

            override fun endElement(uri: String?, localName: String, qName: String?) {
                if (localName != capturing) return
                val value = Names.cleanText(text.toString()).ifEmpty { null }
                if (localName == "title") title = title ?: value else author = author ?: value
                capturing = null
            }
        })

        val byId = items.associateBy { it.id }
        val images = items.filter { it.type.startsWith("image/") }
        val cover = images.firstOrNull { "cover-image" in it.properties.split(' ') }
            ?: images.firstOrNull { it.id == coverId }
            ?: images.firstOrNull { coverId != null && it.path == resolvePath(baseDir, coverId!!) }
            ?: images.firstOrNull {
                it.id.contains("cover", true) || it.path.substringAfterLast('/').contains("cover", true)
            }
        return EpubInfo(title, author, cover?.path, refs.mapNotNull { byId[it]?.path })
    }

    /** Resuelve un href del OPF a un nombre de entrada del ZIP; null si es externo o se sale de la raíz. */
    fun resolvePath(baseDir: String, href: String): String? {
        val path = percentDecode(href.substringBefore('#').substringBefore('?'))
        if (path.isEmpty() || path.contains("://")) return null
        val full = if (path.startsWith("/") || baseDir.isEmpty()) path else "$baseDir/$path"
        val parts = ArrayList<String>()
        for (part in full.split('/')) {
            when (part) {
                "", "." -> Unit
                ".." -> if (parts.isEmpty()) return null else parts.removeAt(parts.size - 1)
                else -> parts.add(part)
            }
        }
        return if (parts.isEmpty()) null else parts.joinToString("/")
    }

    private fun percentDecode(s: String): String {
        if ('%' !in s) return s
        val bytes = s.toByteArray(Charsets.UTF_8)
        val out = ByteArrayOutputStream(bytes.size)
        var i = 0
        while (i < bytes.size) {
            if (bytes[i] == '%'.code.toByte() && i + 2 < bytes.size) {
                val hi = Character.digit(bytes[i + 1].toInt().toChar(), 16)
                val lo = Character.digit(bytes[i + 2].toInt().toChar(), 16)
                if (hi >= 0 && lo >= 0) {
                    out.write(hi * 16 + lo)
                    i += 3
                    continue
                }
            }
            out.write(bytes[i].toInt())
            i++
        }
        return String(out.toByteArray(), Charsets.UTF_8)
    }

    /** Lee una entrada a memoria contando los bytes reales: no confía en el tamaño declarado. */
    fun readEntry(zip: ZipFile, name: String, maxBytes: Int): ByteArray? {
        val entry = zip.getEntry(name) ?: return null
        zip.getInputStream(entry).use { input ->
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(16 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) return out.toByteArray()
                if (out.size() + n > maxBytes) throw IOException("Entrada demasiado grande: $name")
                out.write(buffer, 0, n)
            }
        }
    }

    private const val DC = "http://purl.org/dc/elements/1.1/"

    /** Nunca resuelve entidades externas. */
    private open class SafeHandler : DefaultHandler() {
        override fun resolveEntity(publicId: String?, systemId: String?): InputSource =
            InputSource(StringReader(""))
    }

    private fun sax(xml: ByteArray, handler: DefaultHandler) {
        // Las declaraciones de entidades permiten expansiones explosivas; un OPF legítimo no las usa.
        // Al sacar los ceros también se detectan en UTF-16.
        if (String(xml, Charsets.ISO_8859_1).replace("\u0000", "").contains("<!ENTITY")) {
            throw IOException("XML con entidades no permitidas")
        }
        try {
            val factory = SAXParserFactory.newInstance()
            factory.isNamespaceAware = true
            factory.newSAXParser().parse(ByteArrayInputStream(xml), handler)
        } catch (e: IOException) {
            throw e
        } catch (e: Exception) {
            throw IOException("XML inválido", e)
        }
    }
}
