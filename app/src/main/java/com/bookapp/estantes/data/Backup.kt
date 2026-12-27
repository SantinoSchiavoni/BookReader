package com.bookapp.estantes.data

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FilterInputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.Deflater
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import java.util.zip.ZipEntry

/**
 * Copia de seguridad: un zip con «estantes.json» (estantes, libros, posición, marcas y notas) como primera
 * entrada y después los archivos de los libros. Al restaurar no se borra nada: se agrega lo que falte.
 */
object Backup {
    private const val MANIFEST = "estantes.json"
    private const val MAX_MANIFEST = 8 * 1024 * 1024

    fun export(library: Library, output: OutputStream) {
        val books = library.books().filter { File(it.filePath).isFile }
        val root = JSONObject()
        root.put("version", 1)
        root.put("shelves", JSONArray(library.shelves().map { JSONObject().put("id", it.id).put("name", it.name) }))
        val list = JSONArray()
        books.forEachIndexed { i, book ->
            val notes = JSONArray()
            for (n in library.notes(book.id)) {
                notes.put(
                    JSONObject().put("highlight", n.highlight).put("page", n.page).put("offset", n.offset.toDouble())
                        .put("color", n.color).put("quote", n.quote).put("note", n.note).put("data", n.data)
                        .put("createdAt", n.createdAt),
                )
            }
            list.put(
                JSONObject().put("entry", entryName(i, book)).put("title", book.title)
                    .put("size", File(book.filePath).length()).put("shelf", book.shelfId)
                    .put("cover", if (coverOf(book) != null) "covers/$i.jpg" else "").put("page", book.lastPage).put("offset", book.lastOffset.toDouble()).put("notes", notes),
            )
        }
        root.put("books", list)
        val zip = ZipOutputStream(output)
        zip.setLevel(Deflater.NO_COMPRESSION) // EPUB y PDF ya vienen comprimidos
        zip.putNextEntry(ZipEntry(MANIFEST))
        zip.write(root.toString().toByteArray(Charsets.UTF_8))
        zip.closeEntry()
        books.forEachIndexed { i, book ->
            zip.putNextEntry(ZipEntry(entryName(i, book)))
            File(book.filePath).inputStream().use { it.copyTo(zip, 64 * 1024) }
            zip.closeEntry()
        }
        // Las tapas van al final: al restaurar, el libro ya existe.
        books.forEachIndexed { i, book ->
            val cover = coverOf(book) ?: return@forEachIndexed
            zip.putNextEntry(ZipEntry("covers/$i.jpg"))
            cover.inputStream().use { it.copyTo(zip) }
            zip.closeEntry()
        }
        zip.finish()
        zip.flush()
    }

    private fun coverOf(book: Book): File? = book.coverPath?.let { File(it) }?.takeIf { it.isFile }

    private fun entryName(index: Int, book: Book) = "books/$index.${book.format.name.lowercase()}"

    class Result(val added: Int, val alreadyThere: Int, val notes: Int)

    /** Los nombres del zip nunca se usan como rutas: cada libro pasa por [Library.import]. */
    fun restore(library: Library, input: InputStream): Result {
        val zip = ZipInputStream(input)
        val first = zip.nextEntry
        if (first == null || first.name != MANIFEST) throw ImportException("Ese archivo no es una copia de Estantes.")
        val root = try {
            JSONObject(String(readLimited(zip), Charsets.UTF_8))
        } catch (e: org.json.JSONException) {
            throw ImportException("La copia está dañada.", e)
        }

        val shelfIds = HashMap<Long, Long>()
        val oldShelves = root.getJSONArray("shelves")
        for (i in 0 until oldShelves.length()) {
            val old = oldShelves.getJSONObject(i)
            val name = old.getString("name")
            val id = old.getLong("id")
            shelfIds[id] = if (id == Library.DEFAULT_SHELF_ID) id
            else library.shelves().firstOrNull { it.name == name }?.id ?: library.addShelf(name).id
        }

        library.reorderShelves((0 until oldShelves.length()).mapNotNull { shelfIds[oldShelves.getJSONObject(it).getLong("id")] })

        val wanted = HashMap<String, JSONObject>()
        val books = root.getJSONArray("books")
        for (i in 0 until books.length()) books.getJSONObject(i).let { wanted[it.getString("entry")] = it }

        // Solo cuentan como repetidos los libros que ya estaban antes de restaurar, y cada uno una vez.
        val present = library.books().toMutableList()
        val covers = HashMap<String, Long>() // entrada del zip -> libro recién agregado
        var added = 0
        var there = 0
        var notes = 0
        while (true) {
            val entry = zip.nextEntry ?: break
            val coverFor = covers.remove(entry.name)
            if (coverFor != null) {
                library.setCover(coverFor, readLimited(zip))
                continue
            }
            val info = wanted.remove(entry.name) ?: continue
            val title = info.getString("title")
            val size = info.getLong("size")
            var book = present.firstOrNull { it.title == title && File(it.filePath).length() == size }
            if (book == null) {
                // El contenido de la entrada actual; [Library.import] no cierra el stream.
                book = library.import(object : FilterInputStream(zip) {
                    override fun close() = Unit
                }, entry.name.substringAfterLast('/'), shelfIds[info.getLong("shelf")])
                library.renameBook(book.id, title)
                library.saveProgress(book.id, info.getInt("page"), info.getDouble("offset").toFloat())
                added++
                // Los libros que ya estaban conservan la tapa que tengan.
                info.optString("cover").takeIf { it.isNotEmpty() }?.let { covers[it] = book.id }
            } else {
                present.remove(book)
                there++
            }
            val known = library.notes(book.id).map { it.createdAt }.toHashSet()
            val saved = info.getJSONArray("notes")
            for (i in 0 until saved.length()) {
                val n = saved.getJSONObject(i)
                if (!known.add(n.getLong("createdAt"))) continue
                library.addNote(
                    Note(
                        0, book.id, n.getBoolean("highlight"), n.getInt("page"), n.getDouble("offset").toFloat(),
                        n.getInt("color"), n.getString("quote"), n.getString("note"), n.getString("data"),
                        n.getLong("createdAt"),
                    ),
                )
                notes++
            }
        }
        if (wanted.isNotEmpty()) throw ImportException("La copia está incompleta: faltan ${wanted.size} libros.")
        return Result(added, there, notes)
    }

    private fun readLimited(input: InputStream): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(32 * 1024)
        while (true) {
            val n = input.read(buffer)
            if (n < 0) return out.toByteArray()
            out.write(buffer, 0, n)
            if (out.size() > MAX_MANIFEST) throw ImportException("La copia está dañada.")
        }
    }
}
