package com.bookapp.estantes.data

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.UUID
import java.util.zip.ZipFile

object Libraries {
    @Volatile
    private var instance: Library? = null

    fun get(context: Context): Library =
        instance ?: synchronized(this) {
            instance ?: SqliteLibrary(context.applicationContext).also { instance = it }
        }
}

/** La base guarda solo nombres de archivo (generados acá); las rutas se arman al leer. */
private class SqliteLibrary(context: Context) : SQLiteOpenHelper(context, "library.db", null, 2), Library {
    private val booksDir = File(context.filesDir, "books")
    private val coversDir = File(context.filesDir, "covers")

    init {
        // Restos de importaciones cortadas por el sistema. Al crear el singleton no hay ninguna en curso.
        // Es un listado de un directorio chico.
        booksDir.listFiles()?.forEach { if (it.name.endsWith(".tmp")) it.delete() }
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE shelves (id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT NOT NULL, position INTEGER NOT NULL)")
        db.execSQL(
            "CREATE TABLE books (id INTEGER PRIMARY KEY AUTOINCREMENT, title TEXT NOT NULL, author TEXT, " +
                "shelf_id INTEGER NOT NULL, format TEXT NOT NULL, file TEXT NOT NULL, cover TEXT, " +
                "added_at INTEGER NOT NULL, last_page INTEGER NOT NULL DEFAULT 0, last_offset REAL NOT NULL DEFAULT 0)"
        )
        listOf("Sin clasificar", "Finanzas", "Geopolítica", "Historia", "Religión").forEachIndexed { i, name ->
            db.execSQL(
                "INSERT INTO shelves (id, name, position) VALUES (?, ?, ?)",
                arrayOf<Any>(i + 1L, name, i),
            )
        }
        createNotes(db)
    }

    /** Solo agrega tablas: actualizar la app nunca toca los libros ya cargados. */
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) createNotes(db)
    }

    private fun createNotes(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE notes (id INTEGER PRIMARY KEY AUTOINCREMENT, book_id INTEGER NOT NULL, " +
                "highlight INTEGER NOT NULL, page INTEGER NOT NULL, off REAL NOT NULL, color INTEGER NOT NULL, " +
                "quote TEXT NOT NULL, note TEXT NOT NULL, data TEXT NOT NULL, created_at INTEGER NOT NULL)"
        )
    }

    override fun setCover(bookId: Long, image: ByteArray): Boolean {
        val book = book(bookId) ?: return false
        coversDir.mkdirs()
        // Archivo nuevo cada vez: así ninguna memoria de imágenes muestra la tapa vieja.
        val cover = File(coversDir, "${UUID.randomUUID()}.jpg")
        if (!Covers.fromImage(image, cover)) return false
        update("books", bookId, ContentValues().apply { put("cover", cover.name) })
        book.coverPath?.let { File(it).delete() }
        return true
    }

    override fun reorderShelves(ids: List<Long>) {
        val all = shelves().map { it.id }
        val order = ids.filter { it in all } + all.filter { it !in ids }
        val db = writableDatabase
        db.beginTransaction()
        try {
            order.forEachIndexed { i, id -> update("shelves", id, ContentValues().apply { put("position", i) }) }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    override fun notes(bookId: Long): List<Note> =
        readableDatabase.rawQuery(
            "SELECT id, book_id, highlight, page, off, color, quote, note, data, created_at FROM notes " +
                "WHERE book_id = ? ORDER BY page, off, id",
            arrayOf(bookId.toString()),
        ).use { c ->
            val list = ArrayList<Note>(c.count)
            while (c.moveToNext()) {
                list.add(
                    Note(
                        c.getLong(0), c.getLong(1), c.getInt(2) != 0, c.getInt(3), c.getFloat(4), c.getInt(5),
                        c.getString(6), c.getString(7), c.getString(8), c.getLong(9),
                    ),
                )
            }
            list
        }

    override fun addNote(note: Note): Long = writableDatabase.insertOrThrow("notes", null, ContentValues().apply {
        put("book_id", note.bookId)
        put("highlight", if (note.highlight) 1 else 0)
        put("page", note.page)
        put("off", note.offset)
        put("color", note.color)
        put("quote", note.quote)
        put("note", note.note)
        put("data", note.data)
        put("created_at", note.createdAt)
    })

    override fun setNoteText(noteId: Long, text: String) =
        update("notes", noteId, ContentValues().apply { put("note", text) })

    override fun deleteNote(noteId: Long) {
        writableDatabase.delete("notes", "id = ?", arrayOf(noteId.toString()))
    }

    override fun shelves(): List<Shelf> =
        readableDatabase.rawQuery("SELECT id, name, position FROM shelves ORDER BY position, id", null).use { c ->
            val list = ArrayList<Shelf>(c.count)
            while (c.moveToNext()) list.add(Shelf(c.getLong(0), c.getString(1), c.getInt(2)))
            list
        }

    override fun books(): List<Book> = query("", null)

    override fun book(id: Long): Book? = query("WHERE id = ?", arrayOf(id.toString())).firstOrNull()

    private fun query(where: String, args: Array<String>?): List<Book> =
        readableDatabase.rawQuery(
            "SELECT id, title, author, shelf_id, format, file, cover, added_at, last_page, last_offset " +
                "FROM books $where ORDER BY added_at, id",
            args,
        ).use { c ->
            val list = ArrayList<Book>(c.count)
            while (c.moveToNext()) list.add(toBook(c))
            list
        }

    private fun toBook(c: Cursor) = Book(
        id = c.getLong(0),
        title = c.getString(1),
        author = c.getString(2),
        shelfId = c.getLong(3),
        format = BookFormat.valueOf(c.getString(4)),
        filePath = File(booksDir, c.getString(5)).absolutePath,
        coverPath = c.getString(6)?.let { File(coversDir, it).absolutePath },
        addedAt = c.getLong(7),
        lastPage = c.getInt(8),
        lastOffset = c.getFloat(9),
    )

    override fun addShelf(name: String): Shelf {
        val clean = Names.cleanText(name).ifEmpty { "Estante nuevo" }
        val db = writableDatabase
        db.beginTransaction()
        try {
            val position = db.rawQuery("SELECT COALESCE(MAX(position), -1) + 1 FROM shelves", null).use {
                it.moveToFirst()
                it.getInt(0)
            }
            val id = db.insertOrThrow("shelves", null, ContentValues().apply {
                put("name", clean)
                put("position", position)
            })
            db.setTransactionSuccessful()
            return Shelf(id, clean, position)
        } finally {
            db.endTransaction()
        }
    }

    override fun renameShelf(id: Long, name: String) {
        val clean = Names.cleanText(name)
        if (clean.isEmpty()) return
        update("shelves", id, ContentValues().apply { put("name", clean) })
    }

    override fun deleteShelf(id: Long) {
        if (id == Library.DEFAULT_SHELF_ID) return
        val db = writableDatabase
        db.beginTransaction()
        try {
            val values = ContentValues().apply { put("shelf_id", Library.DEFAULT_SHELF_ID) }
            db.update("books", values, "shelf_id = ?", arrayOf(id.toString()))
            db.delete("shelves", "id = ?", arrayOf(id.toString()))
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    override fun moveBook(bookId: Long, shelfId: Long) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            update("books", bookId, ContentValues().apply { put("shelf_id", existingShelf(shelfId)) })
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    override fun renameBook(bookId: Long, title: String) {
        val clean = Names.cleanText(title)
        if (clean.isEmpty()) return
        update("books", bookId, ContentValues().apply { put("title", clean) })
    }

    override fun deleteBook(bookId: Long) {
        val book = book(bookId) ?: return
        writableDatabase.delete("notes", "book_id = ?", arrayOf(bookId.toString()))
        writableDatabase.delete("books", "id = ?", arrayOf(bookId.toString()))
        File(book.filePath).delete()
        book.coverPath?.let { File(it).delete() }
    }

    override fun saveProgress(bookId: Long, page: Int, offset: Float) {
        update("books", bookId, ContentValues().apply {
            put("last_page", maxOf(0, page))
            put("last_offset", if (offset.isNaN()) 0f else offset.coerceIn(0f, 1f))
        })
    }

    private fun update(table: String, id: Long, values: ContentValues) {
        writableDatabase.update(table, values, "id = ?", arrayOf(id.toString()))
    }

    private fun existingShelf(id: Long?): Long {
        if (id == null) return Library.DEFAULT_SHELF_ID
        return readableDatabase.rawQuery("SELECT 1 FROM shelves WHERE id = ?", arrayOf(id.toString())).use {
            if (it.moveToFirst()) id else Library.DEFAULT_SHELF_ID
        }
    }

    override fun import(input: InputStream, fileName: String, shelfId: Long?): Book {
        booksDir.mkdirs()
        coversDir.mkdirs()
        // El nombre en disco nunca sale de datos externos.
        val key = UUID.randomUUID().toString()
        val temp = File(booksDir, "$key.tmp")
        val cover = File(coversDir, "$key.jpg")
        var target: File? = null
        var done = false
        try {
            temp.outputStream().use { FileCopy.copy(input, it, { booksDir.usableSpace }) }
            val format = FileCopy.sniff(temp) ?: throw ImportException("Solo se pueden agregar libros EPUB o PDF.")
            var title = Names.titleFromFileName(fileName)
            var author: String? = null
            val hasCover = when (format) {
                BookFormat.PDF -> Covers.fromPdf(temp, cover)
                BookFormat.EPUB -> ZipFile(temp).use { zip ->
                    val info = EpubParser.parse(zip)
                    if (info.spine.isEmpty()) throw ImportException("El EPUB no tiene capítulos.")
                    info.title?.let { title = it }
                    author = info.author
                    val image = info.coverPath?.let {
                        try {
                            EpubParser.readEntry(zip, it, MAX_COVER_BYTES)
                        } catch (e: IOException) {
                            null
                        }
                    }
                    image != null && Covers.fromImage(image, cover)
                }
            }
            val file = File(booksDir, "$key.${format.name.lowercase()}")
            if (!temp.renameTo(file)) throw ImportException("No se pudo guardar el libro.")
            target = file
            val id = writableDatabase.insertOrThrow("books", null, ContentValues().apply {
                put("title", title)
                put("author", author)
                put("shelf_id", existingShelf(shelfId))
                put("format", format.name)
                put("file", file.name)
                put("cover", if (hasCover) cover.name else null)
                put("added_at", System.currentTimeMillis())
            })
            done = true
            return book(id) ?: throw ImportException("No se pudo guardar el libro.")
        } catch (e: ImportException) {
            throw e
        } catch (e: Exception) {
            val message = if (booksDir.usableSpace < FileCopy.MIN_FREE_BYTES) FileCopy.NO_SPACE
            else "No se pudo importar: el archivo está dañado o incompleto."
            throw ImportException(message, e)
        } catch (e: OutOfMemoryError) {
            throw ImportException("El libro es demasiado pesado para esta tablet.", e)
        } finally {
            temp.delete()
            if (!done) {
                target?.delete()
                cover.delete()
            }
        }
    }

    private companion object {
        const val MAX_COVER_BYTES = 8 * 1024 * 1024
    }
}
