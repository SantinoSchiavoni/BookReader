package com.bookapp.estantes.ui

import android.app.Activity
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.StatFs
import android.provider.OpenableColumns
import android.text.Editable
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import com.bookapp.estantes.R
import com.bookapp.estantes.data.Book
import com.bookapp.estantes.data.BookFormat
import com.bookapp.estantes.data.ImportException
import com.bookapp.estantes.data.Libraries
import com.bookapp.estantes.data.Library
import com.bookapp.estantes.data.Shelf
import com.bookapp.estantes.reader.ReaderActivity
import com.bookapp.estantes.reader.ReaderWarmup
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Pantalla principal de Estantes: coordina la escena de bibliotecas pre-renderizada,
 * la vista alternativa en lista, búsqueda, orden, modo de luz e importación de libros.
 * Todas las operaciones de disco/SQLite corren fuera del hilo principal.
 */
class MainActivity : Activity() {

    private lateinit var library: Library
    private lateinit var prefs: UiPreferences
    private lateinit var coverCache: CoverCache

    private val mainHandler = Handler(Looper.getMainLooper())
    private val ioExecutor: ExecutorService = Executors.newSingleThreadExecutor { r ->
        Thread(r, "estantes-io").apply { isDaemon = true }
    }

    private lateinit var rootLayout: FrameLayout
    private lateinit var bookshelfView: BookshelfView
    private lateinit var listContainer: FrameLayout
    private lateinit var listView: ListView
    private lateinit var listEmptyView: TextView
    private lateinit var listAdapter: BookListAdapter

    private lateinit var topBar: LinearLayout
    private lateinit var viewModeButton: ImageButton
    private lateinit var searchButton: ImageButton
    private lateinit var sortButton: ImageButton
    private lateinit var lampButton: ImageButton
    private lateinit var continueButton: ImageButton
    private lateinit var addButton: ImageButton
    private lateinit var settingsButton: ImageButton

    private lateinit var searchBarBox: LinearLayout
    private lateinit var searchEditText: EditText
    private lateinit var busyOverlay: FrameLayout
    private lateinit var busyText: TextView

    private var shelves: List<Shelf> = emptyList()
    private var books: List<Book> = emptyList()
    private var searchQuery: String = ""
    private var pendingImportShelfId: Long? = null

    private val density: Float get() = resources.displayMetrics.density

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = UiPreferences(this)
        if (prefs.viewMode == ViewMode.SHELVES) {
            val size = prefs.sceneSize
            ShelfSceneRenderer.prepare(
                (size / 100_000).toInt(), (size % 100_000).toInt(), density, ShelfThemePalette.forMode(prefs.lightingMode),
            )
        }
        library = Libraries.get(applicationContext)
        coverCache = CoverCache()

        buildContentView()
        applyThemeChrome()
        applyViewMode()
    }

    override fun onResume() {
        super.onResume()
        reloadLibrary()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // BookshelfView recompone sus bitmaps automáticamente en onSizeChanged.
    }

    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        if (searchBarBox.visibility == View.VISIBLE) {
            closeSearch()
            return
        }
        if (prefs.viewMode == ViewMode.LIST) {
            toggleViewMode()
            return
        }
        super.onBackPressed()
    }

    override fun onDestroy() {
        super.onDestroy()
        ioExecutor.shutdownNow()
        coverCache.shutdown()
        bookshelfView.releaseBitmaps()
    }

    private fun buildContentView() {
        rootLayout = FrameLayout(this)

        // 1. Escena principal de bibliotecas
        bookshelfView = BookshelfView(this).apply {
            setLightingMode(prefs.lightingMode)
            onSceneSize = { w, h -> prefs.sceneSize = w * 100_000L + h }
            listener = object : BookshelfView.Listener {
                override fun onBookTap(book: Book) = openReader(book)
                override fun onBookLongPress(book: Book) = showBookActions(book)
                override fun onShelfTap(shelf: Shelf) = showShelfActions(shelf)
                override fun onShelfLongPress(shelf: Shelf) = showShelfActions(shelf)
            }
        }
        rootLayout.addView(
            bookshelfView,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            ),
        )

        // 2. Vista alternativa en lista (toggle desde el ícono superior izquierdo)
        listAdapter = BookListAdapter(this, coverCache)
        listContainer = FrameLayout(this).apply {
            visibility = View.GONE
            setPadding(0, dp(58), 0, 0)
        }
        listView = ListView(this).apply {
            divider = null
            dividerHeight = 0
            clipToPadding = false
            setPadding(0, dp(6), 0, dp(20))
            adapter = listAdapter
            setOnItemClickListener { _, _, position, _ ->
                if (position in 0 until listAdapter.count) {
                    openReader(listAdapter.getItem(position))
                }
            }
            setOnItemLongClickListener { _, _, position, _ ->
                if (position in 0 until listAdapter.count) {
                    showBookActions(listAdapter.getItem(position))
                    true
                } else {
                    false
                }
            }
        }
        listEmptyView = TextView(this).apply {
            typeface = Typeface.SERIF
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            setPadding(dp(24), dp(24), dp(24), dp(24))
            visibility = View.GONE
        }
        listContainer.addView(
            listView,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            ),
        )
        listContainer.addView(
            listEmptyView,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            ),
        )
        rootLayout.addView(
            listContainer,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            ),
        )

        // 3. Barra superior flotante con íconos blancos finos:
        //    Izquierda: lista, lupa, ordenar. Derecha: lámpara, más, engranaje.
        topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(8), dp(12), dp(8))
        }

        viewModeButton = createBarIcon(R.drawable.ic_list, "Cambiar entre estantes y lista") {
            toggleViewMode()
        }
        searchButton = createBarIcon(R.drawable.ic_search, "Buscar libros") {
            openSearch()
        }
        sortButton = createBarIcon(R.drawable.ic_sort, "Ordenar libros") {
            EstantesDialogs.showSortPicker(this, prefs.sortOrder) { chosen ->
                prefs.sortOrder = chosen
                renderData()
            }
        }

        // Caja de búsqueda inline expandible en el centro de la barra superior
        val searchBg = GradientDrawable().apply {
            setColor(0xA6241E19.toInt())
            cornerRadius = dp(20).toFloat()
            setStroke(dp(1), 0x44F6F0E5)
        }
        searchBarBox = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = searchBg
            setPadding(dp(14), dp(2), dp(6), dp(2))
            visibility = View.GONE
        }
        searchEditText = EditText(this).apply {
            hint = "Buscar título o autor…"
            setHintTextColor(0xAAC8BFB2.toInt())
            setTextColor(0xFFF6F0E5.toInt())
            background = null
            setSingleLine(true)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            addTextChangedListener(
                object : TextWatcher {
                    override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                    override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                        searchQuery = s?.toString() ?: ""
                        renderData()
                    }
                    override fun afterTextChanged(s: Editable?) = Unit
                },
            )
        }
        val closeSearchBtn = createBarIcon(R.drawable.ic_close, "Cerrar búsqueda", sizeDp = 36) {
            closeSearch()
        }
        searchBarBox.addView(
            searchEditText,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )
        searchBarBox.addView(closeSearchBtn)

        val spacer = View(this)

        lampButton = createBarIcon(R.drawable.ic_lamp, "Cambiar luz (claro / cálido)") {
            toggleLighting()
        }
        addButton = createBarIcon(R.drawable.ic_add, "Agregar libros o estante") {
            showAddMenu()
        }
        settingsButton = createBarIcon(R.drawable.ic_settings, "Ajustes") {
            openSettings()
        }

        topBar.addView(viewModeButton)
        topBar.addView(searchButton)
        topBar.addView(sortButton)
        topBar.addView(
            searchBarBox,
            LinearLayout.LayoutParams(0, dp(38), 1f).apply {
                marginStart = dp(8)
                marginEnd = dp(8)
            },
        )
        topBar.addView(spacer, LinearLayout.LayoutParams(0, 1, 1f))
        continueButton = createBarIcon(R.drawable.ic_continue, "Seguir leyendo el último libro") {
            lastBook()?.let { openReader(it) }
        }
        topBar.addView(continueButton)
        topBar.addView(lampButton)
        topBar.addView(addButton)
        topBar.addView(settingsButton)

        // Guardar referencia al spacer mediante tag para alternarlo con el buscador
        searchBarBox.tag = spacer

        rootLayout.addView(
            topBar,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP,
            ),
        )

        // 4. Overlay liviano de progreso durante importación de archivos
        busyOverlay = FrameLayout(this).apply {
            setBackgroundColor(0x991A1410.toInt())
            visibility = View.GONE
            isClickable = true
            isFocusable = true
        }
        val busyCardBg = GradientDrawable().apply {
            setColor(0xF0322B25.toInt())
            cornerRadius = dp(14).toFloat()
            setStroke(dp(1), 0x66C99A54)
        }
        val busyCard = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = busyCardBg
            setPadding(dp(22), dp(16), dp(24), dp(16))
        }
        val spinner = ProgressBar(this).apply {
            isIndeterminate = true
            layoutParams = LinearLayout.LayoutParams(dp(28), dp(28)).apply {
                marginEnd = dp(14)
            }
        }
        busyText = TextView(this).apply {
            text = "Importando libro…"
            setTextColor(0xFFF5EFE4.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        }
        busyCard.addView(spinner)
        busyCard.addView(busyText)
        busyOverlay.addView(
            busyCard,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER,
            ),
        )
        rootLayout.addView(
            busyOverlay,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            ),
        )

        setContentView(rootLayout)
    }

    private fun createBarIcon(
        drawableRes: Int,
        desc: String,
        sizeDp: Int = 44,
        onClick: () -> Unit,
    ): ImageButton {
        val px = dp(sizeDp)
        val pad = dp(10)
        return ImageButton(this).apply {
            setImageResource(drawableRes)
            contentDescription = desc
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(pad, pad, pad, pad)
            setBackgroundResource(R.drawable.bg_icon_ripple)
            layoutParams = LinearLayout.LayoutParams(px, px).apply {
                marginStart = dp(2)
                marginEnd = dp(2)
            }
            setOnClickListener { onClick() }
        }
    }

    private fun applyThemeChrome() {
        val pal = ShelfThemePalette.forMode(prefs.lightingMode)
        bookshelfView.setLightingMode(pal.mode)
        listContainer.setBackgroundColor(pal.listBackground)
        listEmptyView.setTextColor(pal.listTextSecondary)
        topBar.setBackgroundColor(
            if (prefs.viewMode == ViewMode.LIST) pal.listCardBackground else Color.TRANSPARENT,
        )
        lampButton.drawable?.mutate()?.setTint(pal.lampActiveTint)
        window.statusBarColor = pal.topBarScrim
        window.navigationBarColor = pal.floorBottom
    }

    private fun applyViewMode() {
        val isList = prefs.viewMode == ViewMode.LIST
        bookshelfView.visibility = if (isList) View.GONE else View.VISIBLE
        listContainer.visibility = if (isList) View.VISIBLE else View.GONE
        viewModeButton.setImageResource(if (isList) R.drawable.ic_shelves else R.drawable.ic_list)
        applyThemeChrome()
        renderData()
    }

    private fun toggleViewMode() {
        prefs.viewMode = prefs.viewMode.toggled()
        applyViewMode()
    }

    private fun toggleLighting() {
        prefs.lightingMode = prefs.lightingMode.toggled()
        applyThemeChrome()
        renderData()
        val label = if (prefs.lightingMode == LightingMode.WARM) "Luz cálida" else "Luz natural"
        Toast.makeText(this, label, Toast.LENGTH_SHORT).show()
    }

    private fun openSearch() {
        val spacer = searchBarBox.tag as View
        spacer.visibility = View.GONE
        searchBarBox.visibility = View.VISIBLE
        searchEditText.requestFocus()
        val imm = getSystemService(INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.showSoftInput(searchEditText, InputMethodManager.SHOW_IMPLICIT)
    }

    private fun closeSearch() {
        searchQuery = ""
        searchEditText.setText("")
        searchBarBox.visibility = View.GONE
        val spacer = searchBarBox.tag as View
        spacer.visibility = View.VISIBLE
        val imm = getSystemService(INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.hideSoftInputFromWindow(searchEditText.windowToken, 0)
        renderData()
    }

    private fun reloadLibrary(scrollToShelfId: Long? = null) {
        ioExecutor.execute {
            val loadedShelves = library.shelves()
            val loadedBooks = library.books()
            val loadedExtras = ShelfExtras.load(applicationContext, loadedBooks)
            mainHandler.post {
                if (isFinishing || isDestroyed) return@post
                shelves = loadedShelves
                books = loadedBooks
                extras = loadedExtras
                renderData()
                if (scrollToShelfId != null) {
                    bookshelfView.scrollToShelf(scrollToShelfId)
                }
                warmReaders()
            }
        }
    }

    /** Con los estantes ya dibujados, deja listos los motores que hagan falta; primero el del último libro. */
    private fun warmReaders() {
        val formats = (listOfNotNull(lastBook()) + books).map { it.format }.distinct()
        mainHandler.postDelayed({ if (!isDestroyed) formats.forEach { ReaderWarmup.start(this, it) } }, 500)
    }

    private fun lastBook(): Book? {
        val id = getSharedPreferences("reader", MODE_PRIVATE).getLong("lastBook", -1L)
        return books.firstOrNull { it.id == id }
    }

    private var extras = ShelfExtras()

    private fun renderData() {
        continueButton.visibility = if (lastBook() != null) View.VISIBLE else View.GONE
        val pal = ShelfThemePalette.forMode(prefs.lightingMode)
        // «Sin clasificar» solo se muestra si tiene libros.
        val visibleShelves = shelves.filter { s -> s.id != Library.DEFAULT_SHELF_ID || books.any { it.shelfId == s.id } }
        val filtered = BookshelfLayoutBuilder.filterAndSort(books, searchQuery, prefs.sortOrder)
        bookshelfView.setData(visibleShelves, filtered, searchQuery, extras)

        listAdapter.update(filtered, shelves, pal)
        if (filtered.isEmpty()) {
            listEmptyView.text = if (searchQuery.isNotBlank()) {
                "No se encontraron libros para «$searchQuery»."
            } else {
                "Todavía no tenés libros.\nTocá + para subir por WiFi o elegir un archivo."
            }
            listEmptyView.visibility = View.VISIBLE
        } else {
            listEmptyView.visibility = View.GONE
        }
    }

    private fun openReader(book: Book) {
        if (book.format == BookFormat.EPUB) ReaderWarmup.start(this, BookFormat.EPUB)
        val intent = Intent(this, ReaderActivity::class.java).apply {
            putExtra(ReaderActivity.EXTRA_BOOK_ID, book.id)
        }
        startActivity(intent)
    }

    private fun openWifiUpload() {
        startActivity(Intent(this, WifiActivity::class.java))
    }

    private fun showAddMenu() {
        EstantesDialogs.showAddMenu(
            context = this,
            onUploadWifi = { openWifiUpload() },
            onPickFile = { launchDocumentPicker(targetShelfId = null) },
            onNewShelf = { promptCreateShelf() },
        )
    }

    private fun showBookActions(book: Book) {
        val pal = ShelfThemePalette.forMode(prefs.lightingMode)
        val shelfName = shelves.firstOrNull { it.id == book.shelfId }?.name ?: "Sin clasificar"
        EstantesDialogs.showBookMenu(
            context = this,
            book = book,
            onOpen = { openReader(book) },
            onViewCover = {
                EstantesDialogs.showCoverPreview(this, book, shelfName, coverCache, pal) {
                    openReader(book)
                }
            },
            onChangeCover = { pickCover(book.id) },
            onMove = {
                EstantesDialogs.showShelfPicker(
                    context = this,
                    title = "Mover «${book.title}» a…",
                    shelves = shelves,
                    selectedShelfId = book.shelfId,
                ) { target ->
                    runLibraryAction("Libro movido a «${target.name}»") {
                        library.moveBook(book.id, target.id)
                    }
                }
            },
            onRename = {
                EstantesDialogs.showTextPrompt(
                    context = this,
                    title = "Renombrar libro",
                    hint = "Título del libro",
                    initialValue = book.title,
                    positiveLabel = "Guardar",
                ) { newTitle ->
                    runLibraryAction("Libro renombrado") {
                        library.renameBook(book.id, newTitle)
                    }
                }
            },
            onDelete = {
                EstantesDialogs.showConfirmDeleteBook(this, book) {
                    runLibraryAction("Libro borrado") {
                        library.deleteBook(book.id)
                    }
                }
            },
        )
    }

    private fun showShelfActions(shelf: Shelf) {
        val count = books.count { it.shelfId == shelf.id }
        EstantesDialogs.showShelfMenu(
            context = this,
            shelf = shelf,
            bookCount = count,
            onAddBookHere = { launchDocumentPicker(targetShelfId = shelf.id) },
            onRename = {
                EstantesDialogs.showTextPrompt(
                    context = this,
                    title = "Renombrar estante",
                    hint = "Nombre del estante",
                    initialValue = shelf.name,
                    positiveLabel = "Guardar",
                ) { newName ->
                    runLibraryAction("Estante renombrado") {
                        library.renameShelf(shelf.id, newName)
                    }
                }
            },
            onNewShelf = { promptCreateShelf() },
            onReorder = {
                // «Sin clasificar» vacío no se ve en pantalla: tampoco se ordena.
                val visible = shelves.filter { s -> s.id != Library.DEFAULT_SHELF_ID || books.any { it.shelfId == s.id } }
                EstantesDialogs.showReorder(this, visible) { ids ->
                    runLibraryAction("Estantes reordenados") { library.reorderShelves(ids) }
                }
            },
            onDelete = {
                EstantesDialogs.showConfirmDeleteShelf(this, shelf) {
                    runLibraryAction("Estante borrado") {
                        library.deleteShelf(shelf.id)
                    }
                }
            },
        )
    }

    private fun promptCreateShelf() {
        EstantesDialogs.showTextPrompt(
            context = this,
            title = "Nuevo estante",
            hint = "Ej.: Filosofía, Novelas…",
            initialValue = "",
            positiveLabel = "Crear",
        ) { name ->
            ioExecutor.execute {
                val created = library.addShelf(name)
                mainHandler.post {
                    if (isFinishing || isDestroyed) return@post
                    Toast.makeText(this, "Estante «${created.name}» creado", Toast.LENGTH_SHORT).show()
                    reloadLibrary(scrollToShelfId = created.id)
                }
            }
        }
    }

    private fun openSettings() {
        ioExecutor.execute {
            val freeMb = try {
                StatFs(filesDir.absolutePath).availableBytes / (1024L * 1024L)
            } catch (_: Throwable) {
                0L
            }
            mainHandler.post {
                if (isFinishing || isDestroyed) return@post
                EstantesDialogs.showSettingsDialog(
                    context = this,
                    lightingMode = prefs.lightingMode,
                    shelvesCount = shelves.size,
                    booksCount = books.size,
                    freeSpaceMb = freeMb,
                    onToggleLighting = { toggleLighting() },
                    onManageShelves = {
                        EstantesDialogs.showShelfPicker(
                            context = this,
                            title = "Elegí un estante para editar",
                            shelves = shelves,
                            selectedShelfId = null,
                        ) { picked ->
                            showShelfActions(picked)
                        }
                    },
                    onNewShelf = { promptCreateShelf() },
                    onOpenWifi = { openWifiUpload() },
                )
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun pickCover(bookId: Long) {
        getPreferences(MODE_PRIVATE).edit().putLong(KEY_COVER_BOOK, bookId).apply()
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "image/*"
        }
        try {
            startActivityForResult(intent, REQ_PICK_COVER)
        } catch (_: Throwable) {
            Toast.makeText(this, "No hay selector de fotos disponible.", Toast.LENGTH_LONG).show()
        }
    }

    private fun saveCover(uri: Uri) {
        val bookId = getPreferences(MODE_PRIVATE).getLong(KEY_COVER_BOOK, -1L)
        ioExecutor.execute {
            val ok = try {
                val bytes = contentResolver.openInputStream(uri)?.use { input ->
                    val out = java.io.ByteArrayOutputStream()
                    val buffer = ByteArray(32 * 1024)
                    while (out.size() <= 8 * 1024 * 1024) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        out.write(buffer, 0, n)
                    }
                    if (out.size() <= 8 * 1024 * 1024) out.toByteArray() else null
                }
                bytes != null && library.setCover(bookId, bytes)
            } catch (_: Throwable) {
                false
            }
            mainHandler.post {
                if (isFinishing || isDestroyed) return@post
                val text = if (ok) "Portada puesta" else "No se pudo usar esa foto (tiene que pesar menos de 8 MB)."
                Toast.makeText(this, text, Toast.LENGTH_LONG).show()
                reloadLibrary()
            }
        }
    }

    private fun launchDocumentPicker(targetShelfId: Long?) {
        pendingImportShelfId = targetShelfId
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(
                Intent.EXTRA_MIME_TYPES,
                arrayOf("application/epub+zip", "application/pdf", "application/octet-stream"),
            )
        }
        try {
            startActivityForResult(intent, REQ_OPEN_DOCUMENT)
        } catch (_: Throwable) {
            Toast.makeText(this, "No hay selector de archivos disponible.", Toast.LENGTH_LONG).show()
        }
    }

    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_PICK_COVER && resultCode == RESULT_OK) {
            data?.data?.let { saveCover(it) }
            return
        }
        if (requestCode != REQ_OPEN_DOCUMENT || resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        val targetShelfId = pendingImportShelfId
        pendingImportShelfId = null

        if (targetShelfId != null) {
            importDocumentUri(uri, targetShelfId)
        } else if (shelves.size <= 1) {
            importDocumentUri(uri, Library.DEFAULT_SHELF_ID)
        } else {
            EstantesDialogs.showShelfPicker(
                context = this,
                title = "¿En qué estante querés guardarlo?",
                shelves = shelves,
                selectedShelfId = null,
            ) { chosen ->
                importDocumentUri(uri, chosen.id)
            }
        }
    }

    private fun importDocumentUri(uri: Uri, shelfId: Long) {
        setBusy(true, "Importando libro…")
        ioExecutor.execute {
            val fileName = resolveDisplayName(uri)
            try {
                val input = contentResolver.openInputStream(uri)
                    ?: throw ImportException("No se pudo abrir el archivo elegido.")
                val imported = input.use { stream ->
                    library.import(stream, fileName, shelfId)
                }
                mainHandler.post {
                    if (isFinishing || isDestroyed) return@post
                    setBusy(false)
                    Toast.makeText(this, "Agregado: ${imported.title}", Toast.LENGTH_SHORT).show()
                    reloadLibrary(scrollToShelfId = imported.shelfId)
                }
            } catch (e: ImportException) {
                mainHandler.post {
                    if (isFinishing || isDestroyed) return@post
                    setBusy(false)
                    Toast.makeText(this, e.message ?: "No se pudo importar el libro.", Toast.LENGTH_LONG).show()
                }
            } catch (_: Throwable) {
                mainHandler.post {
                    if (isFinishing || isDestroyed) return@post
                    setBusy(false)
                    Toast.makeText(this, "Ocurrió un error al importar el archivo.", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun resolveDisplayName(uri: Uri): String {
        try {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) {
                        val name = c.getString(idx)
                        if (!name.isNullOrBlank()) return name
                    }
                }
            }
        } catch (_: Throwable) {
            // Fallback al último segmento de la URI
        }
        return uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() } ?: "libro.epub"
    }

    private fun runLibraryAction(toastMessage: String, block: () -> Unit) {
        ioExecutor.execute {
            try {
                block()
                mainHandler.post {
                    if (isFinishing || isDestroyed) return@post
                    Toast.makeText(this, toastMessage, Toast.LENGTH_SHORT).show()
                    reloadLibrary()
                }
            } catch (_: Throwable) {
                mainHandler.post {
                    if (isFinishing || isDestroyed) return@post
                    Toast.makeText(this, "No se pudo completar la acción.", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun setBusy(visible: Boolean, message: String = "Importando libro…") {
        busyText.text = message
        busyOverlay.visibility = if (visible) View.VISIBLE else View.GONE
    }

    private fun dp(value: Int): Int = (value * density).toInt()

    companion object {
        private const val REQ_OPEN_DOCUMENT = 4001
        private const val REQ_PICK_COVER = 7002
        private const val KEY_COVER_BOOK = "coverBook"
    }
}
