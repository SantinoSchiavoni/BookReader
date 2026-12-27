package com.bookapp.estantes.ui

import android.app.AlertDialog
import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.bookapp.estantes.R
import com.bookapp.estantes.data.Book
import com.bookapp.estantes.data.BookFormat
import com.bookapp.estantes.data.Library
import com.bookapp.estantes.data.Shelf
import kotlin.math.abs

/**
 * Fábrica cohesiva de diálogos nativos (Material API 24+) en castellano rioplatense.
 * Separa la construcción de menús y formularios de la lógica de coordinación de MainActivity.
 */
object EstantesDialogs {

    fun showBookMenu(
        context: Context,
        book: Book,
        onOpen: () -> Unit,
        onViewCover: () -> Unit,
        onChangeCover: () -> Unit,
        onMove: () -> Unit,
        onRename: () -> Unit,
        onDelete: () -> Unit,
    ) {
        val actions = listOf(
            "Abrir libro" to onOpen,
            "Ver tapa" to onViewCover,
            "Poner foto de portada" to onChangeCover,
            "Mover a otro estante" to onMove,
            "Renombrar" to onRename,
            "Borrar" to onDelete,
        )
        AlertDialog.Builder(context, R.style.EstantesDialogTheme)
            .setTitle(book.title)
            .setItems(actions.map { it.first }.toTypedArray()) { _, which -> actions[which].second() }
            .show()
    }

    fun showCoverPreview(
        context: Context,
        book: Book,
        shelfName: String,
        coverCache: CoverCache,
        palette: ShelfThemePalette,
        onOpen: () -> Unit,
    ) {
        val density = context.resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()

        val container = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(20), dp(18), dp(20), dp(12))
        }

        val coverW = dp(124)
        val coverH = dp(184)
        val spineIdx = abs((book.id * 31L + book.title.hashCode()).toInt()) % palette.spineColors.size
        val fallbackBg = GradientDrawable().apply {
            cornerRadius = dp(6).toFloat()
            setColor(palette.spineColors[spineIdx])
            setStroke(dp(1), palette.spineAccentGold)
        }
        val coverFrame = FrameLayout(context).apply {
            background = fallbackBg
            layoutParams = LinearLayout.LayoutParams(coverW, coverH).apply {
                marginEnd = dp(18)
            }
        }
        val fallbackTitle = TextView(context).apply {
            text = book.title
            typeface = Typeface.SERIF
            gravity = Gravity.CENTER
            setTextColor(palette.spineTextColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setPadding(dp(10), dp(12), dp(10), dp(12))
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
        }
        val coverImg = ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
        }
        coverFrame.addView(fallbackTitle)
        coverFrame.addView(coverImg)

        coverCache.loadInto(
            path = book.coverPath,
            target = coverImg,
            reqWidth = CoverCache.MAX_COVER_WIDTH,
            reqHeight = CoverCache.MAX_COVER_HEIGHT,
        ) { loaded ->
            coverImg.visibility = if (loaded) View.VISIBLE else View.INVISIBLE
            fallbackTitle.visibility = if (loaded) View.GONE else View.VISIBLE
        }

        val infoCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }

        val titleView = TextView(context).apply {
            text = book.title
            typeface = Typeface.SERIF
            setTextColor(palette.titleCream)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
        }
        val authorView = TextView(context).apply {
            text = book.author?.takeIf { it.isNotBlank() } ?: "Autor desconocido"
            setTextColor(palette.subtitleCream)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setPadding(0, dp(6), 0, 0)
        }
        val formatLabel = if (book.format == BookFormat.PDF) "PDF" else "EPUB"
        val progressLabel = when {
            book.format == BookFormat.PDF && book.lastPage > 0 -> "Página ${book.lastPage + 1}"
            book.format == BookFormat.EPUB && (book.lastPage > 0 || book.lastOffset > 0.02f) ->
                "Capítulo ${book.lastPage + 1}"
            else -> "Sin empezar"
        }
        val detailsView = TextView(context).apply {
            text = "Estante: $shelfName\nFormato: $formatLabel\nLectura: $progressLabel"
            setTextColor(palette.listTextSecondary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setPadding(0, dp(12), 0, 0)
        }
        infoCol.addView(titleView)
        infoCol.addView(authorView)
        infoCol.addView(detailsView)

        container.addView(coverFrame)
        container.addView(infoCol)

        AlertDialog.Builder(context, R.style.EstantesDialogTheme)
            .setView(container)
            .setPositiveButton("Leer") { _, _ -> onOpen() }
            .setNegativeButton("Cerrar", null)
            .show()
    }

    fun showShelfPicker(
        context: Context,
        title: String,
        shelves: List<Shelf>,
        selectedShelfId: Long?,
        onPicked: (Shelf) -> Unit,
    ) {
        if (shelves.isEmpty()) return
        val names = Array(shelves.size) { i ->
            val s = shelves[i]
            if (s.id == selectedShelfId) "${s.name} (actual)" else s.name
        }
        AlertDialog.Builder(context, R.style.EstantesDialogTheme)
            .setTitle(title)
            .setItems(names) { _, which -> onPicked(shelves[which]) }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    fun showShelfMenu(
        context: Context,
        shelf: Shelf,
        bookCount: Int,
        onAddBookHere: () -> Unit,
        onRename: () -> Unit,
        onNewShelf: () -> Unit,
        onReorder: () -> Unit,
        onDelete: () -> Unit,
    ) {
        val canDelete = shelf.id != Library.DEFAULT_SHELF_ID
        val actions = ArrayList<Pair<String, () -> Unit>>()
        actions.add("Elegir archivo para este estante" to onAddBookHere)
        actions.add("Ordenar estantes" to onReorder)
        actions.add("Renombrar estante" to onRename)
        actions.add("Nuevo estante" to onNewShelf)
        if (canDelete) actions.add("Borrar estante" to onDelete)
        val items = actions.map { it.first }.toTypedArray()
        val subtitle = BookshelfLayoutBuilder.formatBookCount(bookCount)
        AlertDialog.Builder(context, R.style.EstantesDialogTheme)
            .setTitle("${shelf.name} · $subtitle")
            .setItems(items) { _, which -> actions[which].second() }
            .show()
    }

    /** Lista con flechas; el nuevo orden se aplica con «Listo». */
    fun showReorder(context: Context, shelves: List<Shelf>, onDone: (List<Long>) -> Unit) {
        val order = ArrayList(shelves)
        val density = context.resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()
        val list = android.widget.LinearLayout(context)
        list.orientation = android.widget.LinearLayout.VERTICAL
        list.setPadding(dp(24), dp(8), dp(12), dp(8))
        fun render() {
            list.removeAllViews()
            order.forEachIndexed { i, shelf ->
                val row = android.widget.LinearLayout(context)
                row.gravity = android.view.Gravity.CENTER_VERTICAL
                val name = android.widget.TextView(context)
                name.text = "${i + 1}.  ${shelf.name}"
                name.textSize = 19f
                name.setTextColor(0xFFF3ECE0.toInt())
                row.addView(name, android.widget.LinearLayout.LayoutParams(0, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                fun arrow(label: String, to: Int) {
                    val button = android.widget.TextView(context)
                    button.text = label
                    button.textSize = 24f
                    button.gravity = android.view.Gravity.CENTER
                    button.setTextColor(0xFFF3ECE0.toInt())
                    button.alpha = if (to in order.indices) 1f else 0.25f
                    button.setOnClickListener {
                        if (to in order.indices) {
                            java.util.Collections.swap(order, i, to)
                            render()
                        }
                    }
                    row.addView(button, android.widget.LinearLayout.LayoutParams(dp(60), dp(52)))
                }
                arrow("▲", i - 1)
                arrow("▼", i + 1)
                list.addView(row)
            }
        }
        render()
        val scroll = android.widget.ScrollView(context)
        scroll.addView(list)
        AlertDialog.Builder(context, R.style.EstantesDialogTheme)
            .setTitle("Ordenar estantes")
            .setView(scroll)
            .setPositiveButton("Listo") { _, _ -> onDone(order.map { it.id }) }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    fun showAddMenu(
        context: Context,
        onUploadWifi: () -> Unit,
        onPickFile: () -> Unit,
        onNewShelf: () -> Unit,
    ) {
        val items = arrayOf(
            "Subir libros por WiFi",
            "Elegir archivo (EPUB o PDF)",
            "Nuevo estante",
        )
        AlertDialog.Builder(context, R.style.EstantesDialogTheme)
            .setTitle("Agregar a Estantes")
            .setItems(items) { _, which ->
                when (which) {
                    0 -> onUploadWifi()
                    1 -> onPickFile()
                    2 -> onNewShelf()
                }
            }
            .show()
    }

    fun showSortPicker(
        context: Context,
        current: SortOrder,
        onSelected: (SortOrder) -> Unit,
    ) {
        val values = SortOrder.values()
        val labels = Array(values.size) { values[it].label }
        val checked = values.indexOf(current).coerceAtLeast(0)
        AlertDialog.Builder(context, R.style.EstantesDialogTheme)
            .setTitle("Ordenar libros")
            .setSingleChoiceItems(labels, checked) { dialog, which ->
                onSelected(values[which])
                dialog.dismiss()
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    fun showTextPrompt(
        context: Context,
        title: String,
        hint: String,
        initialValue: String,
        positiveLabel: String,
        onConfirm: (String) -> Unit,
    ) {
        val density = context.resources.displayMetrics.density
        val pad = (20 * density).toInt()
        val container = FrameLayout(context).apply {
            setPadding(pad, (12 * density).toInt(), pad, (4 * density).toInt())
        }
        val input = EditText(context).apply {
            setText(initialValue)
            setHint(hint)
            setTextColor(0xFFF4EEE3.toInt())
            setHintTextColor(0x99C8BFB2.toInt())
            setSingleLine(true)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            setSelection(text.length)
        }
        container.addView(
            input,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ),
        )

        AlertDialog.Builder(context, R.style.EstantesDialogTheme)
            .setTitle(title)
            .setView(container)
            .setPositiveButton(positiveLabel) { _, _ ->
                val cleaned = input.text.toString().trim()
                if (cleaned.isNotEmpty()) {
                    onConfirm(cleaned)
                }
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    fun showConfirmDeleteBook(
        context: Context,
        book: Book,
        onConfirmed: () -> Unit,
    ) {
        AlertDialog.Builder(context, R.style.EstantesDialogTheme)
            .setTitle("Borrar libro")
            .setMessage("¿Seguro que querés borrar «${book.title}» de tu biblioteca? También se elimina el archivo guardado en la tablet.")
            .setPositiveButton("Borrar") { _, _ -> onConfirmed() }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    fun showConfirmDeleteShelf(
        context: Context,
        shelf: Shelf,
        onConfirmed: () -> Unit,
    ) {
        AlertDialog.Builder(context, R.style.EstantesDialogTheme)
            .setTitle("Borrar estante")
            .setMessage("¿Seguro que querés borrar «${shelf.name}»? Los libros que tenga van a pasar a «Sin clasificar».")
            .setPositiveButton("Borrar") { _, _ -> onConfirmed() }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    fun showSettingsDialog(
        context: Context,
        lightingMode: LightingMode,
        shelvesCount: Int,
        booksCount: Int,
        freeSpaceMb: Long,
        onToggleLighting: () -> Unit,
        onManageShelves: () -> Unit,
        onNewShelf: () -> Unit,
        onOpenWifi: () -> Unit,
    ) {
        val lightLabel = if (lightingMode == LightingMode.DAYLIGHT) {
            "Iluminación: Claro (cambiar a Cálido)"
        } else {
            "Iluminación: Cálido (cambiar a Claro)"
        }
        val items = arrayOf(
            lightLabel,
            "Administrar estantes ($shelvesCount)",
            "Crear nuevo estante",
            "Subir libros por WiFi",
            "Biblioteca: ${BookshelfLayoutBuilder.formatBookCount(booksCount)} · $freeSpaceMb MB libres",
        )
        AlertDialog.Builder(context, R.style.EstantesDialogTheme)
            .setTitle("Ajustes")
            .setItems(items) { _, which ->
                when (which) {
                    0 -> onToggleLighting()
                    1 -> onManageShelves()
                    2 -> onNewShelf()
                    3 -> onOpenWifi()
                }
            }
            .setNegativeButton("Cerrar", null)
            .show()
    }
}
