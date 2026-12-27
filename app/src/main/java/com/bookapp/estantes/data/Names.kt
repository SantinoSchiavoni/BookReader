package com.bookapp.estantes.data

/** Limpieza de nombres y textos que llegan de afuera (archivos, red, metadatos). Sin clases de Android. */
object Names {
    const val MAX_TEXT = 200
    private const val MAX_FILE_NAME = 150
    private val SPACES = Regex("\\s+")
    private val EXTENSION = Regex("\\.(epub|pdf)$", RegexOption.IGNORE_CASE)

    /** Texto de una línea, sin caracteres de control ni de dirección (bidi), acotado. */
    fun cleanText(raw: String?, max: Int = MAX_TEXT): String {
        if (raw == null) return ""
        val out = StringBuilder()
        for (c in raw) {
            when {
                c.isWhitespace() -> out.append(' ')
                Character.isISOControl(c) -> Unit
                c in '\u200E'..'\u200F' || c in '\u202A'..'\u202E' || c in '\u2066'..'\u2069' || c == '\uFEFF' -> Unit
                else -> out.append(c)
            }
        }
        var text = out.toString().replace(SPACES, " ").trim()
        if (text.length > max) {
            var end = max
            if (Character.isHighSurrogate(text[end - 1])) end--
            text = text.substring(0, end).trim()
        }
        return text
    }

    /** Se queda con el último componente de la ruta. Nunca devuelve "", "." ni "..". */
    fun sanitizeFileName(raw: String?): String {
        val last = raw.orEmpty().substringAfterLast('/').substringAfterLast('\\')
        val name = cleanText(last, Int.MAX_VALUE).trim('.', ' ')
        if (name.isEmpty()) return "libro"
        if (name.length <= MAX_FILE_NAME) return name
        val ext = EXTENSION.find(name)?.value.orEmpty()
        return cleanText(name, MAX_FILE_NAME - ext.length) + ext
    }

    fun titleFromFileName(fileName: String?): String {
        val base = sanitizeFileName(fileName).replace(EXTENSION, "").replace('_', ' ')
        return cleanText(base).ifEmpty { "Sin título" }
    }
}
