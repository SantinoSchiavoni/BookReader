package com.bookapp.estantes.ui

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.bookapp.estantes.data.Book
import com.bookapp.estantes.data.BookFormat
import com.bookapp.estantes.data.Shelf
import kotlin.math.abs

/**
 * Adaptador con patrón ViewHolder para la vista en lista de Estantes.
 * Decodifica tapas fuera del hilo principal mediante [CoverCache] y muestra
 * una miniatura estilizada con el color del lomo cuando el libro no tiene tapa.
 */
class BookListAdapter(
    private val context: Context,
    private val coverCache: CoverCache,
) : BaseAdapter() {

    private val density = context.resources.displayMetrics.density
    private var books: List<Book> = emptyList()
    private var shelfNames: Map<Long, String> = emptyMap()
    private var palette: ShelfThemePalette = ShelfThemePalette.DAYLIGHT

    fun update(books: List<Book>, shelves: List<Shelf>, palette: ShelfThemePalette) {
        this.books = books
        val map = HashMap<Long, String>(shelves.size)
        for (i in 0 until shelves.size) {
            map[shelves[i].id] = shelves[i].name
        }
        this.shelfNames = map
        this.palette = palette
        notifyDataSetChanged()
    }

    override fun getCount(): Int = books.size

    override fun getItem(position: Int): Book = books[position]

    override fun getItemId(position: Int): Long = books[position].id

    override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
        val rowView: View
        val holder: Holder
        if (convertView == null) {
            holder = createRowView()
            rowView = holder.root
            rowView.tag = holder
        } else {
            rowView = convertView
            holder = rowView.tag as Holder
        }

        val book = books[position]
        val pal = palette

        holder.cardBg.setColor(pal.listCardBackground)
        holder.cardBg.setStroke(dp(1), pal.listCardBorder)

        holder.titleView.text = book.title
        holder.titleView.setTextColor(pal.listTextPrimary)

        val authorText = if (book.author.isNullOrBlank()) "Autor desconocido" else book.author
        holder.authorView.text = authorText
        holder.authorView.setTextColor(pal.listTextSecondary)

        val shelfName = shelfNames[book.shelfId] ?: "Sin clasificar"
        val formatLabel = if (book.format == BookFormat.PDF) "PDF" else "EPUB"
        val progressText = when {
            book.format == BookFormat.PDF && book.lastPage > 0 -> " · Pág. ${book.lastPage + 1}"
            book.format == BookFormat.EPUB && (book.lastPage > 0 || book.lastOffset > 0.02f) -> " · En lectura"
            else -> ""
        }
        holder.metaView.text = "$shelfName · $formatLabel$progressText"
        holder.metaView.setTextColor(pal.listTextSecondary)

        // Fondo de tapa de respaldo con el color del libro
        val spineIdx = abs((book.id * 31L + book.title.hashCode()).toInt()) % pal.spineColors.size
        holder.placeholderBg.setColor(pal.spineColors[spineIdx])
        holder.placeholderText.text = book.title.take(2).uppercase()
        holder.placeholderText.setTextColor(pal.spineTextColor)

        coverCache.loadInto(
            path = book.coverPath,
            target = holder.coverImage,
            reqWidth = dp(48),
            reqHeight = dp(68),
        ) { hasCover ->
            holder.coverImage.visibility = if (hasCover) View.VISIBLE else View.INVISIBLE
            holder.placeholderText.visibility = if (hasCover) View.GONE else View.VISIBLE
        }

        return rowView
    }

    private fun createRowView(): Holder {
        val outer = FrameLayout(context).apply {
            setPadding(dp(16), dp(5), dp(16), dp(5))
        }

        val cardBg = GradientDrawable().apply {
            cornerRadius = dp(10).toFloat()
        }
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = cardBg
            setPadding(dp(12), dp(10), dp(14), dp(10))
        }

        val coverW = dp(44)
        val coverH = dp(62)
        val placeholderBg = GradientDrawable().apply {
            cornerRadius = dp(4).toFloat()
        }
        val coverFrame = FrameLayout(context).apply {
            background = placeholderBg
            layoutParams = LinearLayout.LayoutParams(coverW, coverH).apply {
                marginEnd = dp(14)
            }
        }
        val placeholderText = TextView(context).apply {
            typeface = Typeface.SERIF
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            gravity = Gravity.CENTER
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
        }
        val coverImage = ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
        }
        coverFrame.addView(placeholderText)
        coverFrame.addView(coverImage)

        val textCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val titleView = TextView(context).apply {
            typeface = Typeface.SERIF
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16.5f)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }
        val authorView = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, dp(2), 0, 0)
        }
        val metaView = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, dp(4), 0, 0)
        }
        textCol.addView(titleView)
        textCol.addView(authorView)
        textCol.addView(metaView)

        card.addView(coverFrame)
        card.addView(textCol)
        outer.addView(
            card,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ),
        )

        return Holder(
            root = outer,
            cardBg = cardBg,
            placeholderBg = placeholderBg,
            coverImage = coverImage,
            placeholderText = placeholderText,
            titleView = titleView,
            authorView = authorView,
            metaView = metaView,
        )
    }

    private fun dp(value: Int): Int = (value * density).toInt()

    private class Holder(
        val root: View,
        val cardBg: GradientDrawable,
        val placeholderBg: GradientDrawable,
        val coverImage: ImageView,
        val placeholderText: TextView,
        val titleView: TextView,
        val authorView: TextView,
        val metaView: TextView,
    )
}
