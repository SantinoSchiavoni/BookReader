package com.bookapp.estantes.reader

import android.view.View
import com.bookapp.estantes.data.Note

/** Lo que ReaderActivity necesita de un lector (PDF o EPUB). Se usa solo desde el hilo principal. */
internal interface ReaderPane {
    val view: View
    /** Cantidad de páginas (PDF) o capítulos (EPUB). */
    val count: Int
    val index: Int
    /** Fracción 0..1 dentro del capítulo; en PDF siempre 0. */
    val offset: Float
    fun jumpTo(index: Int)
    fun forward()
    fun back()
    fun setTheme(theme: ReaderTheme)
    /** «3/12» dentro del capítulo; vacío si no aplica. */
    val subPosition: String get() = ""
    /** Todas las marcas y subrayados del libro; el lector dibuja los subrayados. */
    fun setNotes(notes: List<Note>)
    /** ¿La marca cae en la página que se está viendo? */
    fun isHere(note: Note): Boolean
    fun goTo(note: Note)
    /** Primeras palabras de la página, para reconocer una marca en la lista. */
    fun snippet(result: (String) -> Unit) = result("")
    fun close()

    interface Host {
        fun onPositionChanged()
        /** La primera página ya está en pantalla. */
        fun onPageShown()
        fun onToggleMenu()
        fun onError(message: String)
        fun onHighlight(quote: String, data: String, color: Int, askNote: Boolean)
        fun onNoteTapped(noteId: Long)
    }
}

/** Colores de resaltador, translúcidos para que se lea en los tres modos. */
internal object Highlights {
    val names = arrayOf("Amarillo", "Verde", "Rosa")
    private val rgb = arrayOf(intArrayOf(255, 196, 0), intArrayOf(70, 190, 90), intArrayOf(240, 90, 140))
    fun argb(color: Int): Int = rgb[color.coerceIn(0, 2)].let { (0x60 shl 24) or (it[0] shl 16) or (it[1] shl 8) or it[2] }
    fun css(color: Int): String = rgb[color.coerceIn(0, 2)].let { "rgba(${it[0]},${it[1]},${it[2]},0.38)" }
}
