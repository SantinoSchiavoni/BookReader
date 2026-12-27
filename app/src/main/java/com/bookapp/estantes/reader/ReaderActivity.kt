package com.bookapp.estantes.reader

import android.app.Activity
import android.app.AlertDialog
import com.bookapp.estantes.R
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.widget.EditText
import com.bookapp.estantes.data.Note
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Color
import android.os.Bundle
import android.text.TextUtils
import android.util.Log
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.Window
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import com.bookapp.estantes.data.Book
import com.bookapp.estantes.data.BookFormat
import com.bookapp.estantes.data.Libraries
import com.bookapp.estantes.data.Library
import java.io.Closeable
import java.io.File
import java.util.concurrent.Executors

class ReaderActivity : Activity(), ReaderPane.Host {

    companion object {
        const val EXTRA_BOOK_ID = "bookId"

        private const val PREFS = "reader"
        private const val KEY_DARK = "dark" // versión 0.1
        private const val KEY_THEME = "theme"
        private const val KEY_CROP = "cropMargins"
        private const val KEY_TEXT_ZOOM = "textZoom"
        private const val KEY_FIT_WIDTH = "fitWidth"
        private const val KEY_HINT = "hintShown"
        private const val KEY_LAST_BOOK = "lastBook"
        private const val KEY_BRIGHTNESS = "brightness"

        // Compartido y nunca cerrado: el último guardado sobrevive a la pantalla.
        private val io = Executors.newSingleThreadExecutor()
    }

    private lateinit var root: FrameLayout
    private var library: Library? = null
    private var prefs: SharedPreferences? = null
    private var pane: ReaderPane? = null
    private var bookId = -1L
    private var theme = ReaderTheme.DAY
    private var openedAt = 0L
    private var loadingLabel: TextView? = null

    /** Arma las barras; se usa una sola vez, después de mostrar la página o al pedir el menú. */
    private var menu: (() -> Unit)? = null
    private var topBar: LinearLayout? = null
    private var bottomBar: LinearLayout? = null
    private var positionLabel: TextView? = null
    private var seekBar: SeekBar? = null
    private var seeking = false
    private var shownIndex = -1
    private var notes: List<Note> = emptyList()
    private var epub: EpubBook? = null
    private var ribbon: View? = null
    private var markButton: TextView? = null
    private var notesButton: TextView? = null
    private var pageNumber: TextView? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        setTheme(android.R.style.Theme_Material_NoActionBar)
        super.onCreate(savedInstanceState)
        requestWindowFeature(Window.FEATURE_NO_TITLE)
        window.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        root = FrameLayout(this)
        root.setBackgroundColor(Color.BLACK)
        setContentView(root)
        window.setBackgroundDrawable(null) // lo tapa root: no se pinta dos veces cada cuadro
        // Antes de la primera medida: si no, el libro se acomoda dos veces (con y sin barras del sistema).
        hideSystemBars()

        bookId = intent.getLongExtra(EXTRA_BOOK_ID, -1L)
        openedAt = System.nanoTime()
        val loading = label("Abriendo…", 18f)
        root.addView(loading, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.CENTER))
        loadingLabel = loading
        open()
    }

    /** Todo el disco (preferencias, base, archivo del libro) va en el hilo de E/S. */
    private fun open() {
        val context: Context = applicationContext
        io.execute {
            var document: Closeable? = null
            try {
                val lib = Libraries.get(context)
                val settings = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                settings.all // espera a que las preferencias estén cargadas
                val book = lib.book(bookId)
                if (book == null || !File(book.filePath).isFile) {
                    runOnUiThread { fail("No encontré el archivo de este libro.") }
                    return@execute
                }
                settings.edit().putLong(KEY_LAST_BOOK, bookId).apply() // para «Seguir leyendo»
                val saved = lib.notes(bookId)
                val opened: Closeable = when (book.format) {
                    BookFormat.EPUB -> EpubBook(File(book.filePath))
                    BookFormat.PDF -> PdfDocument(File(book.filePath))
                }
                document = opened
                runOnUiThread {
                    if (isFinishing || isDestroyed) {
                        opened.close()
                    } else {
                        library = lib
                        prefs = settings
                        notes = saved
                        start(book, opened, settings)
                    }
                }
            } catch (e: Exception) {
                Log.w("Estantes", "No se pudo abrir el libro $bookId", e)
                document?.close()
                val message = when {
                    e is SecurityException -> "El PDF está protegido con contraseña."
                    e is java.io.IOException && e.message != null -> "No se pudo abrir el libro. ${e.message}"
                    else -> "No se pudo abrir el libro."
                }
                runOnUiThread { fail(message) }
            }
        }
    }

    private fun start(book: Book, document: Closeable, settings: SharedPreferences) {
        val stored = settings.getString(KEY_THEME, null)
        theme = ReaderTheme.values().firstOrNull { it.name == stored }
            ?: if (settings.getBoolean(KEY_DARK, false)) ReaderTheme.NIGHT else ReaderTheme.DAY
        val reader = try {
            when (document) {
                is EpubBook -> EpubPane(
                    this, document, book.lastPage, book.lastOffset, theme,
                    settings.getInt(KEY_TEXT_ZOOM, 120), this,
                )
                else -> PdfPane(
                    this, document as PdfDocument, book.lastPage, theme,
                    settings.getBoolean(KEY_FIT_WIDTH, false), settings.getBoolean(KEY_CROP, true), this,
                )
            }
        } catch (e: RuntimeException) {
            // Por ejemplo, el WebView del sistema deshabilitado o actualizándose.
            Log.w("Estantes", "No se pudo crear el lector", e)
            document.close()
            fail("No se pudo abrir el lector.")
            return
        }
        pane = reader
        epub = document as? EpubBook
        applyBrightness(settings.getFloat(KEY_BRIGHTNESS, -1f))
        root.addView(reader.view, 0, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        menu = { buildMenu(book, reader) }
        val mark = Ribbon(this)
        mark.visibility = View.GONE
        root.addView(mark, 1, FrameLayout.LayoutParams(dp(20), dp(34), Gravity.TOP or Gravity.END).apply { marginEnd = dp(14) })
        ribbon = mark
        val number = TextView(this)
        number.textSize = 11f
        number.setTextColor(Color.argb(0xC0, 0x80, 0x76, 0x6A))
        number.setPadding(dp(10), 0, dp(10), dp(4))
        root.addView(number, 2, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL))
        pageNumber = number
        reader.setNotes(notes)
        refreshNotes()
        onPositionChanged()
        if (!settings.getBoolean(KEY_HINT, false)) {
            Toast.makeText(this, "Tocá el centro para ver el menú y los bordes para pasar de página", Toast.LENGTH_LONG)
                .show()
            settings.edit().putBoolean(KEY_HINT, true).apply()
        }
    }

    private fun buildMenu(book: Book, reader: ReaderPane) {
        val top = bar()
        top.addView(button("← Estantes") { finish() })
        val title = label(book.title, 18f)
        title.maxLines = 1
        title.ellipsize = TextUtils.TruncateAt.END
        top.addView(title, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        val position = label("", 14f)
        top.addView(position)
        positionLabel = position

        val bottom = bar()
        val options = bar().apply {
            gravity = Gravity.CENTER
            visibility = View.VISIBLE
        }
        val seek = SeekBar(this)
        seek.max = (reader.count - 1).coerceAtLeast(0)
        val ochre = android.content.res.ColorStateList.valueOf(Color.rgb(0xC9, 0x9A, 0x54))
        seek.progressTintList = ochre
        seek.thumbTintList = ochre
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) {
                if (fromUser) position.text = describe(progress, reader.count)
            }

            override fun onStartTrackingTouch(bar: SeekBar) {
                seeking = true
            }

            // Se salta al soltar, para no dibujar cada página del recorrido.
            override fun onStopTrackingTouch(bar: SeekBar) {
                seeking = false
                reader.jumpTo(bar.progress)
                onPositionChanged()
            }
        })
        bottom.addView(button("◀") { reader.jumpTo(reader.index - 1) })
        bottom.addView(seek, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        bottom.addView(button("▶") { reader.jumpTo(reader.index + 1) })
        seekBar = seek

        if (reader is EpubPane) {
            options.addView(tool("Letra −", R.drawable.ic_smaller) { changeTextZoom(reader, -10) })
            options.addView(tool("Letra +", R.drawable.ic_bigger) { changeTextZoom(reader, 10) })
        }
        if (reader is PdfPane) {
            val fit = tool(fitText(reader.fitWidth), R.drawable.ic_fit) {}
            fit.setOnClickListener {
                reader.fitWidth = !reader.fitWidth
                fit.text = fitText(reader.fitWidth)
                prefs?.edit()?.putBoolean(KEY_FIT_WIDTH, reader.fitWidth)?.apply()
            }
            options.addView(fit)
            val crop = tool(cropText(reader.cropMargins), R.drawable.ic_crop) {}
            crop.setOnClickListener {
                reader.cropMargins = !reader.cropMargins
                crop.text = cropText(reader.cropMargins)
                prefs?.edit()?.putBoolean(KEY_CROP, reader.cropMargins)?.apply()
            }
            options.addView(crop)
        }
        val mode = tool(theme.label, R.drawable.ic_theme) {}
        mode.setOnClickListener {
            theme = theme.next()
            mode.text = theme.label
            reader.setTheme(theme)
            prefs?.edit()?.putString(KEY_THEME, theme.name)?.apply()
        }
        // En su propia fila: en vertical no entra todo en una.
        options.addView(mode)
        options.addView(tool("Brillo", R.drawable.ic_brightness) { brightnessDialog() })

        val tools = bar().apply {
            gravity = Gravity.CENTER
            visibility = View.VISIBLE
        }
        val markPage = tool("Marcar", R.drawable.ic_bookmark) { toggleBookmark() }
        markButton = markPage
        tools.addView(markPage)
        val list = tool("Mis notas", R.drawable.ic_notes) { notesDialog() }
        notesButton = list
        tools.addView(list)
        if (reader is EpubPane) {
            tools.addView(tool("Índice", R.drawable.ic_toc) { indexDialog(reader) })
            tools.addView(tool("Resaltar", R.drawable.ic_marker) {
                onToggleMenu()
                Toast.makeText(this, "Mantené apretada una palabra, estirá la selección y elegí un color", Toast.LENGTH_LONG).show()
            })
        }
        if (reader is PdfPane) {
            val marker = tool("Resaltar", R.drawable.ic_marker) {}
            marker.setOnClickListener {
                reader.highlightMode = !reader.highlightMode
                marker.text = if (reader.highlightMode) "Terminar" else "Resaltar"
                if (reader.highlightMode) {
                    onToggleMenu()
                    Toast.makeText(this, "Pasá el dedo sobre el renglón. Tocá en blanco para volver al menú", Toast.LENGTH_LONG).show()
                }
            }
            tools.addView(marker)
        }

        root.addView(top, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.TOP))
        val footer = LinearLayout(this)
        footer.orientation = LinearLayout.VERTICAL
        footer.visibility = View.GONE
        bottom.visibility = View.VISIBLE
        footer.addView(bottom)
        footer.addView(options)
        footer.addView(tools)
        // Las tres filas comparten un solo panel redondeado.
        for (row in arrayOf(bottom, options, tools)) row.background = null
        footer.setBackgroundResource(R.drawable.bg_reader_panel)
        footer.setPadding(dp(6), dp(6), dp(6), dp(6))
        footer.isClickable = true
        root.addView(footer, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.BOTTOM).apply {
            setMargins(dp(14), 0, dp(14), dp(14))
        })
        topBar = top
        bottomBar = footer
    }

    private fun fitText(fitWidth: Boolean) = if (fitWidth) "Entera" else "Al ancho"

    // ---------- marcas y notas ----------

    /** Ejecuta [change] en el hilo de E/S y vuelve a cargar las notas en pantalla. */
    private fun editNotes(change: (Library) -> Unit) {
        val lib = library ?: return
        val id = bookId
        io.execute {
            try {
                change(lib)
                val fresh = lib.notes(id)
                runOnUiThread {
                    if (isDestroyed) return@runOnUiThread
                    notes = fresh
                    pane?.setNotes(fresh)
                    refreshNotes()
                }
            } catch (e: Exception) {
                Log.w("Estantes", "No se pudo guardar la nota", e)
                runOnUiThread { onError("No se pudo guardar.") }
            }
        }
    }

    private fun bookmarkHere(): Note? {
        val reader = pane ?: return null
        return notes.firstOrNull { !it.highlight && reader.isHere(it) }
    }

    private fun refreshNotes() {
        val marked = bookmarkHere() != null
        val visibility = if (marked) View.VISIBLE else View.GONE
        ribbon?.let { if (it.visibility != visibility) it.visibility = visibility }
        setText(markButton, if (marked) "Quitar marca" else "Marcar")
        setText(notesButton, if (notes.isEmpty()) "Mis notas" else "Mis notas (${notes.size})")
    }

    /** Cambiar un texto vuelve a medir toda la pantalla, y esto se llama en cada cuadro al arrastrar. */
    private fun setText(view: TextView?, value: String) {
        if (view != null && !TextUtils.equals(view.text, value)) view.text = value
    }

    private fun toggleBookmark() {
        val reader = pane ?: return
        val existing = bookmarkHere()
        if (existing != null) return editNotes { it.deleteNote(existing.id) }
        val page = reader.index
        val offset = reader.offset
        reader.snippet { words ->
            editNotes {
                it.addNote(Note(0, bookId, false, page, offset, 0, words, "", "", System.currentTimeMillis()))
            }
        }
    }

    override fun onHighlight(quote: String, data: String, color: Int, askNote: Boolean) {
        val reader = pane ?: return
        val draft = Note(0, bookId, true, reader.index, reader.offset, color, quote, "", data, System.currentTimeMillis())
        if (!askNote) return editNotes { it.addNote(draft) }
        textDialog("Nota (opcional)", "", "Guardar") { text -> editNotes { it.addNote(draft.copy(note = text)) } }
    }

    override fun onNoteTapped(noteId: Long) {
        val note = notes.firstOrNull { it.id == noteId } ?: return
        noteDialog(note, false)
    }

    private fun textDialog(title: String, value: String, ok: String, done: (String) -> Unit) {
        val input = EditText(dialog().context)
        input.setText(value)
        input.setSelection(value.length)
        input.minLines = 2
        dialog().setTitle(title).setView(input)
            .setPositiveButton(ok) { _, _ -> done(input.text.toString().trim()) }
            .setNegativeButton("Cancelar", null)
            .show()
            // Un toque afuera no tiene que perder lo escrito.
            .setCanceledOnTouchOutside(false)
    }

    private fun dialog() = AlertDialog.Builder(this, R.style.EstantesDialogTheme)

    private fun where(note: Note) = (if (pane is EpubPane) "Capítulo " else "Página ") + (note.page + 1)

    private fun summary(note: Note): String {
        val head = (if (note.highlight) "▍" else "★ ") + where(note)
        val quote = if (note.quote.isEmpty()) "" else "\n«" + note.quote.take(90) + (if (note.quote.length > 90) "…" else "") + "»"
        val text = if (note.note.isEmpty()) "" else "\n✎ " + note.note.take(120)
        return head + quote + text
    }

    private fun notesDialog() {
        if (notes.isEmpty()) {
            Toast.makeText(this, "Este libro todavía no tiene marcas ni notas", Toast.LENGTH_LONG).show()
            return
        }
        val shown = notes
        dialog().setTitle("Mis notas")
            .setItems(shown.map { summary(it) }.toTypedArray<CharSequence>()) { _, i -> noteDialog(shown[i], true) }
            .setNegativeButton("Cerrar", null)
            .show()
    }

    private fun noteDialog(note: Note, offerGo: Boolean) {
        val body = listOf(if (note.quote.isEmpty()) "" else "«${note.quote}»", note.note).filter { it.isNotEmpty() }
        val builder = dialog().setTitle(where(note))
            .setMessage(body.joinToString("\n\n").ifEmpty { "Sin texto" })
            .setNegativeButton("Borrar") { _, _ -> editNotes { it.deleteNote(note.id) } }
            .setNeutralButton("Escribir nota") { _, _ ->
                textDialog("Nota", note.note, "Guardar") { text -> editNotes { it.setNoteText(note.id, text) } }
            }
        if (offerGo) {
            builder.setPositiveButton("Ir ahí") { _, _ ->
                pane?.goTo(note)
                if (topBar?.visibility == View.VISIBLE) onToggleMenu()
            }
        } else builder.setPositiveButton("Cerrar", null)
        builder.show()
    }

    // ---------- índice y brillo ----------

    private fun indexDialog(reader: EpubPane) {
        val book = epub ?: return
        io.execute {
            val toc = book.toc()
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                if (toc.isEmpty()) return@runOnUiThread onError("Este libro no trae índice.")
                val names = toc.map { "    ".repeat(it.depth) + it.title }.toTypedArray<CharSequence>()
                dialog().setTitle("Índice")
                    .setItems(names) { _, i ->
                        reader.open(book.spine.indexOf(toc[i].path), toc[i].fragment)
                        onToggleMenu()
                    }
                    .setNegativeButton("Cerrar", null)
                    .show()
            }
        }
    }

    /** [value] de 0 a 1; negativo = el brillo del sistema. */
    private fun applyBrightness(value: Float) {
        val attributes = window.attributes
        attributes.screenBrightness = if (value < 0) -1f else value.coerceIn(0.01f, 1f)
        window.attributes = attributes
    }

    private fun brightnessDialog() {
        val seek = SeekBar(dialog().context)
        seek.max = 100
        val current = prefs?.getFloat(KEY_BRIGHTNESS, -1f) ?: -1f
        seek.progress = if (current < 0) 50 else (current * 100).toInt()
        seek.setPadding(dp(24), dp(20), dp(24), dp(20))
        var chosen = current
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                chosen = progress.coerceAtLeast(1) / 100f
                applyBrightness(chosen)
            }

            override fun onStartTrackingTouch(bar: SeekBar) = Unit
            override fun onStopTrackingTouch(bar: SeekBar) = Unit
        })
        fun keep(value: Float) {
            applyBrightness(value)
            prefs?.edit()?.putFloat(KEY_BRIGHTNESS, value)?.apply()
        }
        dialog().setTitle("Brillo").setView(seek)
            .setPositiveButton("Listo") { _, _ -> keep(chosen) }
            .setNeutralButton("El de la tablet") { _, _ -> keep(-1f) }
            .setOnCancelListener { keep(chosen) }
            .show()
    }

    /** Señalador rojo arriba a la derecha en las páginas marcadas. */
    private class Ribbon(context: Context) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(0xA8, 0x32, 0x2A) }
        private val path = Path()

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            path.reset()
            path.moveTo(0f, 0f)
            path.lineTo(w.toFloat(), 0f)
            path.lineTo(w.toFloat(), h.toFloat())
            path.lineTo(w / 2f, h * 0.72f)
            path.lineTo(0f, h.toFloat())
            path.close()
        }

        override fun onDraw(canvas: Canvas) = canvas.drawPath(path, paint)
    }

    private fun cropText(crop: Boolean) = if (crop) "Márgenes" else "Recortar"

    private fun changeTextZoom(reader: EpubPane, delta: Int) {
        val zoom = (reader.textZoom + delta).coerceIn(70, 250)
        if (zoom == reader.textZoom) return
        reader.textZoom = zoom
        prefs?.edit()?.putInt(KEY_TEXT_ZOOM, zoom)?.apply()
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    private fun bar() = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setBackgroundColor(Color.argb(0xF2, 0x2B, 0x25, 0x20))
        setPadding(dp(8), dp(4), dp(8), dp(4))
        isClickable = true // los toques en la barra no pasan a la página
        visibility = View.GONE
    }

    private fun label(value: String, size: Float) = TextView(this).apply {
        text = value
        textSize = size
        setTextColor(Color.rgb(0xF3, 0xEC, 0xE0))
        setPadding(dp(12), 0, dp(12), 0)
    }

    private fun button(value: String, action: () -> Unit) = label(value, 17f).apply {
        gravity = Gravity.CENTER
        minWidth = dp(52)
        minHeight = dp(52)
        val ripple = obtainStyledAttributes(intArrayOf(android.R.attr.selectableItemBackground))
        background = ripple.getDrawable(0)
        ripple.recycle()
        setOnClickListener { action() }
    }

    /** Botón con ícono arriba y nombre abajo. */
    private fun tool(value: String, icon: Int, action: () -> Unit) = button(value, action).apply {
        textSize = 12f
        setCompoundDrawablesWithIntrinsicBounds(0, icon, 0, 0)
        compoundDrawablePadding = dp(4)
        minWidth = dp(84)
        setPadding(dp(8), dp(8), dp(8), dp(6))
    }

    private fun describe(index: Int, count: Int) =
        (if (pane is EpubPane) "Capítulo " else "Página ") + "${index + 1} de $count"

    override fun onPageShown() {
        val label = loadingLabel ?: return
        loadingLabel = null
        root.removeView(label)
        Log.i("Estantes", "Libro visible en ${(System.nanoTime() - openedAt) / 1_000_000} ms")
        root.postDelayed(prepareMenu, 400)
    }

    private val autosave = Runnable { save() }
    private val prepareMenu = Runnable { ensureMenu() }

    private fun ensureMenu() {
        val build = menu ?: return
        menu = null
        build()
        refreshNotes()
    }

    override fun onPositionChanged() {
        val reader = pane ?: return
        // Guardar también mientras se lee, por si el sistema mata la app o se acaba la batería.
        root.removeCallbacks(autosave)
        root.postDelayed(autosave, 1500)
        // Se llama en cada scroll del EPUB: no rearmar textos si no cambió el capítulo.
        refreshNotes()
        updatePageNumber(reader)
        if (topBar?.visibility != View.VISIBLE || seeking) {
            shownIndex = -1
            return
        }
        val sub = reader.subPosition
        setText(positionLabel, describe(reader.index, reader.count) + if (sub.isEmpty()) "" else " · pág. $sub")
        if (reader.index == shownIndex) return
        shownIndex = reader.index
        seekBar?.progress = reader.index
    }

    /** Fracción del libro leída; en EPUB, aproximada por capítulos. */
    private fun progressOf(reader: ReaderPane): Float {
        val step = if (reader is PdfPane) 1f else reader.offset
        return ((reader.index + step) / reader.count.coerceAtLeast(1)).coerceIn(0f, 1f)
    }

    private fun updatePageNumber(reader: ReaderPane) {
        val view = pageNumber ?: return
        val visibility = if (topBar?.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        if (view.visibility != visibility) view.visibility = visibility
        val page = if (reader is PdfPane) "${reader.index + 1} / ${reader.count}" else reader.subPosition
        val percent = "${(progressOf(reader) * 100).toInt()} %"
        setText(view, if (page.isEmpty()) percent else "$page  ·  $percent")
    }

    override fun onToggleMenu() {
        ensureMenu()
        val visibility = if (topBar?.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        topBar?.visibility = visibility
        bottomBar?.visibility = visibility
        shownIndex = -1
        onPositionChanged()
    }

    override fun onError(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }

    private fun fail(message: String) {
        if (isFinishing || isDestroyed) return
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
        finish()
    }

    private fun save() {
        val reader = pane ?: return
        val lib = library ?: return
        val id = bookId
        val page = reader.index
        val offset = reader.offset
        val progress = progressOf(reader)
        prefs?.edit()?.putFloat("progress_$id", progress)?.apply() // lo muestran los estantes
        io.execute {
            try {
                lib.saveProgress(id, page, offset)
            } catch (e: Exception) {
                Log.w("Estantes", "No se pudo guardar la posición", e)
            }
        }
    }

    override fun onPause() {
        save()
        super.onPause()
    }

    override fun onDestroy() {
        root.removeCallbacks(autosave)
        root.removeCallbacks(prepareMenu)
        pane?.close()
        pane = null
        super.onDestroy()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        val reader = pane ?: return super.onKeyDown(keyCode, event)
        when (keyCode) {
            KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.KEYCODE_PAGE_DOWN -> reader.forward()
            KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_PAGE_UP -> reader.back()
            else -> return super.onKeyDown(keyCode, event)
        }
        return true
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemBars()
    }

    @Suppress("DEPRECATION")
    private fun hideSystemBars() {
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
            View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
            View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
            View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
    }
}
