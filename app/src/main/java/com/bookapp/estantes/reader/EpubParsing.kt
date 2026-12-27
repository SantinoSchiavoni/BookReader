package com.bookapp.estantes.reader

/**
 * Lectura mínima de container.xml y del OPF, sin parser XML: no expande entidades ni resuelve
 * referencias externas, y tolera archivos mal formados. Lógica pura, sin clases de Android.
 */
internal object EpubParsing {

    class Item(val path: String, val mediaType: String)

    /** [spine]: rutas de los capítulos dentro del zip, en orden de lectura. */
    class Package(val spine: List<String>, val items: Map<String, Item>, val nav: String? = null, val ncx: String? = null)

    class TocEntry(val title: String, val path: String, val fragment: String?, val depth: Int)

    /** Aparte, para no pagar la compilación al abrir un libro: solo hacen falta para el índice. */
    private object Toc {
        val NCX_TOKEN = Regex(
            "<(?:[\\w.-]+:)?navPoint[\\s>]|</(?:[\\w.-]+:)?navPoint>|<(?:[\\w.-]+:)?text[^>]*>([^<]*)<|" +
                "<(?:[\\w.-]+:)?content(?=[\\s/])((?:[^>\"']|\"[^\"]*\"|'[^']*')*)>",
        )
        val NAV_TOKEN = Regex("<ol[\\s>]|</ol>|<a(?=\\s)((?:[^>\"']|\"[^\"]*\"|'[^']*')*)>(.*?)</a>", RegexOption.DOT_MATCHES_ALL)
        val NAV_START = Regex("<nav[^>]*type=[\"']toc[\"']")
        val MARKUP = Regex("<[^>]*>")
        val SPACES = Regex("\\s+")
    }

    private fun withoutComments(text: String): String {
        var start = text.indexOf("<!--")
        if (start < 0) return text
        val out = StringBuilder(text.length)
        var from = 0
        while (start >= 0) {
            val end = text.indexOf("-->", start + 4)
            if (end < 0) break
            out.append(text, from, start)
            from = end + 3
            start = text.indexOf("<!--", from)
        }
        return out.append(text, from, text.length).toString()
    }

    private fun isSpace(c: Char) = c == ' ' || c == '\n' || c == '\r' || c == '\t'

    /**
     * Recorre las etiquetas de apertura llamadas [name], con o sin prefijo, y pasa sus atributos. A mano y
     * con indexOf: compilar expresiones regulares costaba más que leer el libro.
     */
    private inline fun eachTag(text: String, name: String, visit: (Map<String, String>) -> Unit) {
        var at = text.indexOf('<')
        while (at >= 0) {
            var end = at + 1
            while (end < text.length && !isSpace(text[end]) && text[end] != '/' && text[end] != '>') end++
            val from = end - name.length
            if (from > at && text.startsWith(name, from) && (from == at + 1 || text[from - 1] == ':')) {
                visit(attributes(text, end))
            }
            at = text.indexOf('<', end)
        }
    }

    /** Atributos entre comillas de la etiqueta, desde [start] (después del nombre) hasta su «>». */
    private fun attributes(text: String, start: Int = 0): Map<String, String> {
        val out = HashMap<String, String>()
        var at = start
        while (true) {
            val equals = text.indexOf('=', at)
            if (equals < 0) return out
            val close = text.indexOf('>', at)
            if (close in 0 until equals) return out
            var nameEnd = equals
            while (nameEnd > at && isSpace(text[nameEnd - 1])) nameEnd--
            var nameStart = nameEnd
            while (nameStart > at && !isSpace(text[nameStart - 1])) nameStart--
            var open = equals + 1
            while (open < text.length && isSpace(text[open])) open++
            if (open >= text.length) return out
            val quote = text[open]
            if (quote != '"' && quote != '\'') {
                at = open // valor sin comillas: se ignora
                continue
            }
            val end = text.indexOf(quote, open + 1)
            if (end < 0) return out
            if (nameEnd > nameStart) out[text.substring(nameStart, nameEnd)] = unescape(text.substring(open + 1, end))
            at = end + 1
        }
    }

    private fun unescape(s: String): String =
        if ('&' !in s) s else s.replace("&lt;", "<").replace("&gt;", ">")
            .replace("&quot;", "\"").replace("&apos;", "'").replace("&amp;", "&")

    /** Ruta del OPF declarada en META-INF/container.xml. */
    fun opfPath(container: String): String? {
        eachTag(withoutComments(container), "rootfile") { a ->
            a["full-path"]?.let { return resolve("", it) }
        }
        return null
    }

    fun parsePackage(opf: String, opfPath: String): Package {
        val clean = withoutComments(opf)
        val byId = HashMap<String, Item>()
        var nav: String? = null
        var ncx: String? = null
        eachTag(clean, "item") { a ->
            val id = a["id"]
            val path = a["href"]?.let { resolve(opfPath, it) }
            if (id != null && path != null) {
                val type = a["media-type"].orEmpty()
                byId[id] = Item(path, type)
                if (a["properties"].orEmpty().split(' ').contains("nav")) nav = path
                if (type == "application/x-dtbncx+xml") ncx = path
            }
        }
        val spine = ArrayList<String>()
        eachTag(clean, "itemref") { a -> byId[a["idref"]]?.let { spine.add(it.path) } }
        return Package(spine, byId.values.associateBy { it.path }, nav, ncx)
    }

    /**
     * Resuelve [href] (codificado como URL, quizá con fragmento) contra el archivo [base] y devuelve
     * la ruta de la entrada del zip. Null si es externo o se sale de la raíz.
     */
    fun resolve(base: String, href: String): String? {
        val raw = href.substringBefore('#').substringBefore('?')
        if (raw.isEmpty() || raw.startsWith("//") || hasScheme(raw)) return null
        val decoded = percentDecode(raw)
        val parts = ArrayList<String>()
        if (!decoded.startsWith("/")) parts.addAll(base.split('/').dropLast(1))
        for (segment in decoded.split('/')) {
            when (segment) {
                "", "." -> Unit
                ".." -> if (parts.isEmpty()) return null else parts.removeAt(parts.size - 1)
                else -> parts.add(segment)
            }
        }
        return parts.joinToString("/").ifEmpty { null }
    }

    private fun hasScheme(s: String): Boolean {
        val colon = s.indexOf(':')
        if (colon <= 0 || !(s[0] in 'a'..'z' || s[0] in 'A'..'Z')) return false
        for (i in 1 until colon) {
            val c = s[i]
            if (!(c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c == '+' || c == '.' || c == '-')) return false
        }
        return true
    }

    private fun percentDecode(s: String): String =
        if ('%' !in s) s else try {
            java.net.URLDecoder.decode(s.replace("+", "%2B"), "UTF-8")
        } catch (e: IllegalArgumentException) {
            s
        }

    /** Decodifica un documento del libro según su BOM o su declaración XML (UTF-8 por defecto). */
    fun decode(bytes: ByteArray): String {
        fun at(i: Int) = if (i < bytes.size) bytes[i].toInt() and 0xFF else -1
        val text = when {
            at(0) == 0xEF && at(1) == 0xBB && at(2) == 0xBF -> String(bytes, 3, bytes.size - 3, Charsets.UTF_8)
            at(0) == 0xFE && at(1) == 0xFF || at(0) == 0xFF && at(1) == 0xFE -> String(bytes, Charsets.UTF_16)
            else -> {
                val head = String(bytes, 0, minOf(bytes.size, 200), Charsets.ISO_8859_1)
                val name = declared(head, "encoding") ?: declared(head, "charset")
                val charset = try {
                    if (name == null) Charsets.UTF_8 else charset(name)
                } catch (e: IllegalArgumentException) {
                    Charsets.UTF_8
                }
                String(bytes, charset)
            }
        }
        // La respuesta se vuelve a codificar en UTF-8: la declaración original ya no vale.
        return if (text.startsWith("<?xml")) text.substringAfter("?>") else text
    }

    /** Valor de «[key]=…» en el comienzo de un documento, con o sin comillas. */
    private fun declared(head: String, key: String): String? {
        val at = head.indexOf(key)
        if (at < 0) return null
        var i = at + key.length
        while (i < head.length && isSpace(head[i])) i++
        if (i >= head.length || head[i] != '=') return null
        i++
        while (i < head.length && (isSpace(head[i]) || head[i] == '"' || head[i] == '\'')) i++
        val start = i
        while (i < head.length && (head[i].isLetterOrDigit() || head[i] == '-' || head[i] == '_')) i++
        return if (i > start) head.substring(start, i) else null
    }

    private fun entry(title: String, base: String, href: String, depth: Int): TocEntry? {
        val path = resolve(base, href) ?: return null
        val clean = unescape(title.replace(Toc.MARKUP, "")).replace(Toc.SPACES, " ").trim()
        if (clean.isEmpty()) return null
        return TocEntry(clean, path, href.substringAfter('#', "").ifEmpty { null }, depth.coerceIn(0, 4))
    }

    /** Índice de un EPUB 2 (toc.ncx). */
    fun parseNcx(ncx: String, path: String): List<TocEntry> {
        val out = ArrayList<TocEntry>()
        var depth = -1
        var title = ""
        for (m in Toc.NCX_TOKEN.findAll(withoutComments(ncx))) {
            val token = m.value
            when {
                token.startsWith("</") -> depth--
                token.contains("navPoint") -> {
                    depth++
                    title = ""
                }
                m.groups[2] != null -> {
                    val href = attributes(m.groupValues[2])["src"] ?: continue
                    if (depth >= 0) entry(title, path, href, depth)?.let { out.add(it) }
                }
                else -> if (depth >= 0) title = m.groupValues[1]
            }
        }
        return out
    }

    /** Índice de un EPUB 3 (documento de navegación). */
    fun parseNav(html: String, path: String): List<TocEntry> {
        val clean = withoutComments(html)
        val start = Toc.NAV_START.find(clean)?.range?.first ?: return emptyList()
        val end = clean.indexOf("</nav>", start).let { if (it < 0) clean.length else it }
        val out = ArrayList<TocEntry>()
        var depth = -1
        for (m in Toc.NAV_TOKEN.findAll(clean.substring(start, end))) {
            when {
                m.value.startsWith("</ol") -> depth--
                m.value.startsWith("<ol") -> depth++
                else -> {
                    val href = attributes(m.groupValues[1])["href"] ?: continue
                    entry(m.groupValues[2], path, href, depth)?.let { out.add(it) }
                }
            }
        }
        return out
    }

    /**
     * Agrega una columna vacía al final. Sin ella el WebView no deja desplazar el margen derecho de la
     * última página y esa página queda corrida.
     */
    fun appendPageEnd(html: String): String {
        val spacer = "<div style=\"-webkit-column-break-before:always;break-before:column;height:1px\"></div>"
        var end = html.lastIndexOf("</body>")
        if (end < 0) end = html.lastIndexOf("</body>", ignoreCase = true)
        return if (end < 0) html + spacer else StringBuilder(html).insert(end, spacer).toString()
    }

    /** Mete [css] al final del head para que le gane a las hojas del libro. */
    fun injectStyle(html: String, css: String): String {
        val style = "<style type=\"text/css\">$css</style>"
        var headEnd = html.indexOf("</head>")
        if (headEnd < 0) headEnd = html.indexOf("</head>", ignoreCase = true)
        if (headEnd >= 0) return StringBuilder(html).insert(headEnd, style).toString()
        val body = Regex("<body[^>]*>", RegexOption.IGNORE_CASE).find(html)
        if (body != null) return StringBuilder(html).insert(body.range.last + 1, style).toString()
        return style + html
    }

    /**
     * Cambia el src de cada imagen por un SVG vacío del mismo tamaño y guarda el original en data-est-src.
     * Así el capítulo se reparte en páginas sin esperar megas de imágenes, y queda igual que con ellas.
     * [size] devuelve ancho y alto en píxeles, o null para dejar la imagen como está.
     */
    fun deferImages(html: String, chapter: String, size: (String) -> IntArray?): String {
        var at = html.indexOf("<img")
        if (at < 0) return html
        val out = StringBuilder(html.length + 2048)
        var copied = 0
        while (at >= 0) {
            val end = tagEnd(html, at)
            if (end < 0) break
            val tag = html.substring(at, end)
            // Con srcset o un fondo propio no se puede reemplazar sin cambiar cómo se ve.
            if (isSpace(tag[4]) && "srcset" !in tag && "background" !in tag) {
                val src = srcRange(tag)
                val box = src?.let { resolve(chapter, unescape(tag.substring(it.first + 1, it.last))) }?.let(size)
                if (src != null && box != null) {
                    out.append(html, copied, at + src.first)
                    out.append("\"data:image/svg+xml,%3Csvg xmlns='http://www.w3.org/2000/svg' width='").append(box[0])
                        .append("' height='").append(box[1]).append("' viewBox='0 0 ").append(box[0]).append(' ')
                        .append(box[1]).append("'/%3E\" data-est-src=")
                    copied = at + src.first // el valor original, con sus comillas, queda en data-est-src
                }
            }
            at = html.indexOf("<img", end)
        }
        return if (copied == 0) html else out.append(html, copied, html.length).toString()
    }

    /** Posición siguiente al «>» que cierra la etiqueta que empieza en [start], o -1. */
    private fun tagEnd(html: String, start: Int): Int {
        var quote = '\u0000'
        for (i in start until html.length) {
            val c = html[i]
            when {
                quote != '\u0000' -> if (c == quote) quote = '\u0000'
                c == '"' || c == '\'' -> quote = c
                c == '>' -> return i + 1
            }
        }
        return -1
    }

    /** Dónde está el valor de src dentro de [tag], incluidas las comillas. */
    private fun srcRange(tag: String): IntRange? {
        var at = tag.indexOf("src")
        while (at > 0) {
            var i = at + 3
            while (i < tag.length && isSpace(tag[i])) i++
            if (isSpace(tag[at - 1]) && i < tag.length && tag[i] == '=') {
                i++
                while (i < tag.length && isSpace(tag[i])) i++
                if (i >= tag.length || (tag[i] != '"' && tag[i] != '\'')) return null
                val end = tag.indexOf(tag[i], i + 1)
                return if (end < 0) null else i..end
            }
            at = tag.indexOf("src", at + 3)
        }
        return null
    }

    /**
     * Ancho y alto de un PNG, GIF o JPEG leyendo solo el encabezado. Null si es otro formato o si trae Exif,
     * que puede girar la imagen.
     */
    fun imageSize(input: java.io.InputStream): IntArray? {
        val data = java.io.DataInputStream(input)
        val first = data.readUnsignedShort()
        val box = when (first) {
            0x8950 -> {
                if (data.readUnsignedShort() != 0x4E47 || data.readInt() != 0x0D0A1A0A) return null
                data.readInt()
                if (data.readInt() != 0x49484452) return null
                intArrayOf(data.readInt(), data.readInt())
            }
            0x4749 -> {
                data.readInt()
                val w = data.readUnsignedByte() or (data.readUnsignedByte() shl 8)
                intArrayOf(w, data.readUnsignedByte() or (data.readUnsignedByte() shl 8))
            }
            0xFFD8 -> jpegSize(data) ?: return null
            else -> return null
        }
        return if (box[0] in 1..20_000 && box[1] in 1..20_000) box else null
    }

    private fun jpegSize(data: java.io.DataInputStream): IntArray? {
        repeat(64) {
            if (data.readUnsignedByte() != 0xFF) return null
            var marker = data.readUnsignedByte()
            while (marker == 0xFF) marker = data.readUnsignedByte()
            val length = data.readUnsignedShort() - 2
            if (length < 0) return null
            if (marker in 0xC0..0xCF && marker != 0xC4 && marker != 0xC8 && marker != 0xCC) {
                data.readUnsignedByte()
                val h = data.readUnsignedShort()
                return intArrayOf(data.readUnsignedShort(), h)
            }
            if (marker == 0xE1 || marker == 0xDA || marker == 0xD9) return null
            var left = length
            while (left > 0) {
                val n = data.skipBytes(left)
                if (n <= 0) return null
                left -= n
            }
        }
        return null
    }
}
