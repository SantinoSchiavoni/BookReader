package com.bookapp.estantes.data

import java.io.IOException
import java.io.InputStream

enum class BookFormat { EPUB, PDF }

data class Shelf(val id: Long, val name: String, val position: Int)

/**
 * [lastPage]: en PDF, índice de página (desde 0); en EPUB, índice del capítulo en el spine.
 * [lastOffset]: en EPUB, fracción 0..1 del scroll dentro del capítulo; en PDF, sin uso.
 */
data class Book(
    val id: Long,
    val title: String,
    val author: String?,
    val shelfId: Long,
    val format: BookFormat,
    val filePath: String,
    val coverPath: String?,
    val addedAt: Long,
    val lastPage: Int,
    val lastOffset: Float,
)

/**
 * Marca o subrayado de un libro. [page] y [offset] como en [Book]. [data] dice dónde está el subrayado:
 * en EPUB «inicio,fin» (caracteres del capítulo); en PDF «izq,arriba,der,abajo» (fracciones de la página).
 */
data class Note(
    val id: Long,
    val bookId: Long,
    val highlight: Boolean,
    val page: Int,
    val offset: Float,
    val color: Int,
    val quote: String,
    val note: String,
    val data: String,
    val createdAt: Long,
)

class ImportException(message: String, cause: Throwable? = null) : IOException(message, cause)

/** Único punto de acceso a libros y estantes. Se obtiene con `Libraries.get(context)`. Thread-safe. */
interface Library {
    /** Ordenados por position. Siempre existe el estante [DEFAULT_SHELF_ID] («Sin clasificar»). */
    fun shelves(): List<Shelf>
    fun books(): List<Book>
    fun book(id: Long): Book?
    fun addShelf(name: String): Shelf
    fun renameShelf(id: Long, name: String)
    /** Sus libros pasan a «Sin clasificar». El estante por defecto no se puede borrar (no hace nada). */
    fun deleteShelf(id: Long)
    fun moveBook(bookId: Long, shelfId: Long)
    fun renameBook(bookId: Long, title: String)
    fun deleteBook(bookId: Long)
    fun saveProgress(bookId: Long, page: Int, offset: Float)
    /** Los estantes quedan en el orden de [ids]; los que no estén van al final como estaban. */
    fun reorderShelves(ids: List<Long>)
    /** Reemplaza la tapa por una foto elegida por el usuario; false si la imagen no se puede leer. */
    fun setCover(bookId: Long, image: ByteArray): Boolean
    /** Marcas y subrayados de un libro, en orden de lectura. */
    fun notes(bookId: Long): List<Note>
    /** Ignora [Note.id]; devuelve el nuevo. */
    fun addNote(note: Note): Long
    fun setNoteText(noteId: Long, text: String)
    fun deleteNote(noteId: Long)
    /** Bloqueante: copia el archivo, saca título/autor/tapa. No cierra [input]. */
    @Throws(ImportException::class)
    fun import(input: InputStream, fileName: String, shelfId: Long?): Book

    companion object { const val DEFAULT_SHELF_ID = 1L }
}
