package com.bookapp.estantes.ui

import android.graphics.Paint
import android.text.TextPaint
import android.text.TextUtils
import com.bookapp.estantes.data.Book
import com.bookapp.estantes.data.BookFormat
import com.bookapp.estantes.data.Shelf
import java.text.Normalizer
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Resultado precalculado de la geometría de un lomo de libro.
 * Todas las cadenas, colores y coordenadas se resuelven fuera de onDraw.
 */
class BookPlacement(
    val book: Book,
    val pivotX: Float,
    val pivotY: Float,
    val width: Float,
    val height: Float,
    val leanDeg: Float,
    val cosLean: Float,
    val sinLean: Float,
    val baseColor: Int,
    val highlightColor: Int,
    val shadeColor: Int,
    val bandStyle: Int,
    val displayTitle: String,
    val titleTextSize: Float,
    val hasProgress: Boolean,
    val isPdf: Boolean,
    /** 0..1 leído; 0 si todavía no se empezó. */
    val progress: Float = 0f,
    /** El libro que se está leyendo se muestra de frente, con su tapa. */
    val front: Boolean = false,
) {
    fun contains(worldX: Float, y: Float): Boolean {
        val dx = worldX - pivotX
        val dy = y - pivotY
        val localX: Float
        val localY: Float
        if (leanDeg == 0f) {
            localX = dx
            localY = dy
        } else {
            localX = dx * cosLean - dy * sinLean
            localY = dx * sinLean + dy * cosLean
        }
        return localX >= -2f && localX <= width + 2f && localY >= -height - 2f && localY <= 2f
    }
}

class DecorPlacement(val kind: Int, val left: Float, val bottom: Float)

/** Geometría precalculada de un estante completo (título, mueble y sus libros). */
class ShelfPlacement(
    val shelf: Shelf,
    val left: Float,
    val width: Float,
    val right: Float,
    val headerTop: Float,
    val headerBottom: Float,
    val displayName: String,
    val nameTextSize: Float,
    val countLabel: String,
    val books: List<BookPlacement>,
    /** Desplazamiento vertical de la fila (0 en horizontal y en la fila de arriba). */
    val top: Float = 0f,
    val decor: List<DecorPlacement> = emptyList(),
    /** Los dos niveles, para dibujar la luz sobre los libros. */
    val bayLeft: Float = 0f,
    val bayRight: Float = 0f,
)

sealed class HitTarget {
    object None : HitTarget()
    class BookHit(val book: Book) : HitTarget()
    class ShelfHeaderHit(val shelf: Shelf) : HitTarget()
    class ShelfEmptyHit(val shelf: Shelf) : HitTarget()
}

class BookshelfWorldLayout(
    val shelves: List<ShelfPlacement>,
    val totalWidth: Float,
    val totalMatchedBooks: Int,
) {
    fun hitTest(worldX: Float, y: Float, metrics: CabinetMetrics): HitTarget {
        for (i in 0 until shelves.size) {
            val sp = shelves[i]
            if (worldX < sp.left - 8f || worldX > sp.right + 8f) continue
            val rowY = y - sp.top
            // En la grilla hay dos estantes en la misma columna: cada uno responde solo en su fila.
            if (metrics.grid && (rowY < sp.headerTop || rowY > metrics.cabinetTopY + metrics.cabinetHeight)) continue

            // Primero chequear libros (tienen prioridad si se toca dentro del mueble)
            val books = sp.books
            for (j in books.size - 1 downTo 0) {
                if (books[j].contains(worldX, y)) {
                    return HitTarget.BookHit(books[j].book)
                }
            }

            // Encabezado del estante (nombre y cantidad)
            if (rowY >= sp.headerTop && rowY <= sp.headerBottom) {
                return HitTarget.ShelfHeaderHit(sp.shelf)
            }

            // Cuerpo vacío del mueble
            if (rowY >= metrics.cabinetTopY && rowY <= metrics.cabinetTopY + metrics.cabinetHeight) {
                return HitTarget.ShelfEmptyHit(sp.shelf)
            }
        }
        return HitTarget.None
    }
}

/**
 * Calcula el posicionamiento de estantes, muebles y lomos (incluyendo inclinación natural)
 * a partir de los datos de la biblioteca, el criterio de orden y el filtro de búsqueda.
 */
object BookshelfLayoutBuilder {

    private val DIACRITICS_REGEX = Regex("\\p{InCombiningDiacriticalMarks}+")

    fun normalizeQuery(text: String): String {
        if (text.isEmpty()) return ""
        val decomposed = Normalizer.normalize(text.trim(), Normalizer.Form.NFD)
        return DIACRITICS_REGEX.replace(decomposed, "").lowercase()
    }

    fun filterAndSort(books: List<Book>, query: String, sortOrder: SortOrder): List<Book> {
        val normQuery = normalizeQuery(query)
        val filtered = if (normQuery.isEmpty()) {
            books
        } else {
            books.filter { book ->
                normalizeQuery(book.title).contains(normQuery) ||
                    (book.author != null && normalizeQuery(book.author).contains(normQuery))
            }
        }
        return when (sortOrder) {
            // La clave se calcula una vez por libro, no en cada comparación.
            SortOrder.TITLE -> filtered.map { normalizeQuery(it.title) to it }.sortedBy { it.first }.map { it.second }
            SortOrder.AUTHOR -> filtered.sortedWith(
                compareBy<Book>(
                    { it.author.isNullOrBlank() },
                    { normalizeQuery(it.author ?: "") },
                    { normalizeQuery(it.title) },
                ),
            )
            SortOrder.RECENT -> filtered.sortedByDescending { it.addedAt }
            SortOrder.LAST_READ -> filtered.sortedWith(
                compareByDescending<Book> { it.lastPage > 0 || it.lastOffset > 0f }
                    .thenByDescending { it.lastPage }
                    .thenByDescending { it.addedAt },
            )
        }
    }

    fun build(
        shelves: List<Shelf>,
        sortedBooks: List<Book>,
        query: String,
        metrics: CabinetMetrics,
        density: Float,
        palette: ShelfThemePalette,
        titlePaint: TextPaint,
        spinePaint: TextPaint,
        extras: ShelfExtras = ShelfExtras(),
        decorSizes: List<Pair<Int, Int>> = emptyList(),
    ): BookshelfWorldLayout {
        val booksByShelf = HashMap<Long, ArrayList<Book>>(shelves.size)
        for (i in 0 until sortedBooks.size) {
            val b = sortedBooks[i]
            val list = booksByShelf.getOrPut(b.shelfId) { ArrayList() }
            list.add(b)
        }

        val hasQuery = query.isNotBlank()
        val placements = ArrayList<ShelfPlacement>(shelves.size)
        var cursorX = metrics.sideMargin

        val minSpineW = max(15f * density, metrics.bayInnerWidth / 11f)
        val baseSpineW = max(19f * density, metrics.bayInnerWidth / 6.9f)
        val maxSpineW = max(27f * density, metrics.bayInnerWidth / 5.2f)
        val spineGap = max(1.2f * density, 1.5f * density)

        // En la grilla los muebles no se ensanchan: un estante muy lleno sigue en otro mueble.
        val perCabinet = max(2, ((metrics.bayInnerWidth - 8f * density) / (minSpineW + spineGap)).toInt() * 2)
        val cabinets = ArrayList<Triple<Shelf, List<Book>, Int>>(shelves.size)
        for (shelf in shelves) {
            val all: List<Book> = booksByShelf[shelf.id] ?: emptyList()
            // Durante una búsqueda activa, ocultamos estantes sin resultados para encontrar rápido
            if (hasQuery && all.isEmpty()) continue
            if (metrics.grid && all.size > perCabinet) {
                all.chunked(perCabinet).forEach { cabinets.add(Triple(shelf, it, all.size)) }
            } else {
                cabinets.add(Triple(shelf, all, all.size))
            }
        }

        for (sIdx in 0 until cabinets.size) {
            val (shelf, shelfBooks, shelfTotal) = cabinets[sIdx]
            val rowTop = if (metrics.grid) (sIdx % 4 / 2) * metrics.rowPitch else 0f
            if (metrics.grid) {
                cursorX = (sIdx / 4) * metrics.viewportWidth + metrics.sideMargin +
                    (sIdx % 2) * (metrics.cabinetWidth + metrics.shelfGap)
            }

            val front = shelfBooks.firstOrNull { it.id == extras.currentId && extras.currentCover != null }
            val spines = if (front == null) shelfBooks else shelfBooks.filter { it !== front }

            // El nivel de arriba se llena primero; con el libro de frente entran menos lomos a su lado.
            val upperCount = when {
                front != null -> if (spines.size <= 2) spines.size else spines.size / 3
                spines.size <= 3 -> spines.size
                else -> (spines.size + 1) / 2
            }
            val lowerCount = spines.size - upperCount
            val maxRowCount = max(upperCount + if (front != null) 3 else 0, lowerCount)

            // Si un estante tiene muchos libros, ensanchamos suavemente su mueble (3-slice)
            val neededBayW = maxRowCount * (minSpineW + spineGap) + 8f * density
            val extraWidth = if (metrics.grid) 0f else max(0f, neededBayW - metrics.bayInnerWidth)
            val cabinetW = metrics.cabinetWidth + extraWidth
            val bayWidth = metrics.bayInnerWidth + extraWidth
            val bayLeft = cursorX + metrics.bayInnerLeft

            val bookPlacements = ArrayList<BookPlacement>(shelfBooks.size)
            val upperTop = rowTop + metrics.cabinetTopY + metrics.upperBayTop
            val upperFloor = rowTop + metrics.cabinetTopY + metrics.upperBayFloor
            val lowerTop = rowTop + metrics.cabinetTopY + metrics.lowerBayTop
            val lowerFloor = rowTop + metrics.cabinetTopY + metrics.lowerBayFloor

            var frontW = 0f
            if (front != null) {
                val cover = extras.currentCover!!
                var h = (upperFloor - upperTop) * 0.90f
                var w = h * cover.width / cover.height
                val limit = bayWidth * 0.54f
                if (w > limit) {
                    h *= limit / w
                    w = limit
                }
                frontW = w + 8f * density
                bookPlacements.add(
                    BookPlacement(
                        book = front, pivotX = bayLeft + 4f * density, pivotY = upperFloor, width = w, height = h,
                        leanDeg = 0f, cosLean = 1f, sinLean = 0f, baseColor = 0, highlightColor = 0, shadeColor = 0,
                        bandStyle = 0, displayTitle = "", titleTextSize = 0f, hasProgress = true,
                        isPdf = front.format == BookFormat.PDF, progress = extras.progress[front.id] ?: 0f, front = true,
                    ),
                )
            }

            fun bay(list: List<Book>, left: Float, width: Float, top: Float, floor: Float, seed: Long) = layoutBay(
                books = list, bayLeft = left, bayWidth = width, bayTopY = top, bayFloorY = floor,
                baseSpineW = baseSpineW, minSpineW = minSpineW, maxSpineW = maxSpineW, spineGap = spineGap,
                density = density, palette = palette, spinePaint = spinePaint, baySeed = seed,
                out = bookPlacements, extras = extras,
            )
            if (upperCount > 0) {
                bay(spines.subList(0, upperCount), bayLeft + frontW, bayWidth - frontW, upperTop, upperFloor, shelf.id * 31L + 1L)
            }
            if (lowerCount > 0) {
                bay(spines.subList(upperCount, spines.size), bayLeft, bayWidth, lowerTop, lowerFloor, shelf.id * 31L + 2L)
            }

            // Un adorno en cada hueco que quede, apoyado contra el costado derecho.
            val decor = ArrayList<DecorPlacement>(2)
            if (decorSizes.size == 3) {
                val bayRight = bayLeft + bayWidth
                fun place(floor: Float, shift: Int, usedRight: Float) {
                    val kinds = intArrayOf(ShelfDecor.PLANT, ShelfDecor.STACK, ShelfDecor.VASE)
                    val start = Math.floorMod((shelf.id + sIdx).toInt() + shift, kinds.size)
                    for (i in kinds.indices) {
                        val kind = kinds[(start + i) % kinds.size]
                        val width = decorSizes[kind].first
                        if (bayRight - usedRight >= width + 10f * density) {
                            decor.add(DecorPlacement(kind, bayRight - width - 4f * density, floor))
                            return
                        }
                    }
                }
                fun usedUpTo(floor: Float): Float = bookPlacements.filter { it.pivotY == floor }
                    .maxOfOrNull { it.pivotX + it.width } ?: bayLeft
                place(lowerFloor, 0, usedUpTo(lowerFloor))
                place(upperFloor, 1, usedUpTo(upperFloor))
            }

            // Ajuste del título en serif condensada para que jamás se superponga con el vecino
            val maxTitleW = cabinetW + metrics.shelfGap * 0.45f
            var resolvedTitleSize = metrics.titleTextSize
            titlePaint.textSize = resolvedTitleSize
            var measured = titlePaint.measureText(shelf.name)
            if (measured > maxTitleW && measured > 0f) {
                resolvedTitleSize = max(metrics.titleTextSize * 0.62f, resolvedTitleSize * (maxTitleW / measured))
                titlePaint.textSize = resolvedTitleSize
            }
            val displayName = TextUtils.ellipsize(shelf.name, titlePaint, maxTitleW, TextUtils.TruncateAt.END).toString()
            val countLabel = formatBookCount(shelfTotal)

            val headerTop = metrics.titleBaselineY - metrics.titleTextSize * 1.15f
            val headerBottom = metrics.subtitleBaselineY + metrics.subtitleTextSize * 0.7f

            placements.add(
                ShelfPlacement(
                    shelf = shelf,
                    left = cursorX,
                    width = cabinetW,
                    right = cursorX + cabinetW,
                    headerTop = headerTop,
                    headerBottom = headerBottom,
                    displayName = displayName,
                    nameTextSize = resolvedTitleSize,
                    countLabel = countLabel,
                    books = bookPlacements,
                    top = rowTop,
                    decor = decor,
                    bayLeft = bayLeft,
                    bayRight = bayLeft + bayWidth,
                ),
            )
            cursorX += cabinetW + metrics.shelfGap
        }

        val totalWidth = when {
            placements.isEmpty() -> metrics.viewportWidth.toFloat()
            metrics.grid -> ((cabinets.size + 3) / 4) * metrics.viewportWidth.toFloat()
            else -> max(metrics.viewportWidth.toFloat(), cursorX - metrics.shelfGap + metrics.sideMargin)
        }
        return BookshelfWorldLayout(placements, totalWidth, sortedBooks.size)
    }

    private fun layoutBay(
        books: List<Book>,
        bayLeft: Float,
        bayWidth: Float,
        bayTopY: Float,
        bayFloorY: Float,
        baseSpineW: Float,
        minSpineW: Float,
        maxSpineW: Float,
        spineGap: Float,
        density: Float,
        palette: ShelfThemePalette,
        spinePaint: TextPaint,
        baySeed: Long,
        out: MutableList<BookPlacement>,
        extras: ShelfExtras,
    ) {
        val bayHeight = bayFloorY - bayTopY
        val count = books.size
        if (count == 0) return

        // Precalcular anchos y alturas deterministas por libro
        val widths = FloatArray(count)
        val heights = FloatArray(count)
        var rawTotalW = 0f

        for (i in 0 until count) {
            val b = books[i]
            val hHash = deterministicHash(b.id, b.title)
            val widthFactor = 0.84f + ((hHash and 0xFF) / 255f) * 0.42f
            val heightFactor = 0.80f + (((hHash ushr 8) and 0xFF) / 255f) * 0.16f
            val w = (baseSpineW * widthFactor).coerceIn(minSpineW, maxSpineW)
            val h = (bayHeight * heightFactor).coerceIn(bayHeight * 0.78f, bayHeight * 0.96f)
            widths[i] = w
            heights[i] = h
            rawTotalW += w + spineGap
        }

        // Si el conjunto excede el nicho, escalar anchos proporcionalmente
        val maxContentW = bayWidth - 2f * density
        if (rawTotalW > maxContentW && rawTotalW > 0f) {
            val scale = maxContentW / rawTotalW
            for (i in 0 until count) {
                widths[i] = max(12f * density, widths[i] * scale)
            }
        }

        // Decidir si el último libro del nivel se apoya inclinado (natural como en la referencia)
        val usedWithoutLast = run {
            var sum = 0f
            for (i in 0 until count - 1) sum += widths[i] + spineGap
            sum
        }
        val lastW = widths[count - 1]
        val lastH = heights[count - 1]
        val spareAfterUpright = maxContentW - (usedWithoutLast + lastW)

        val leanChoice = abs((baySeed * 17L + books[count - 1].id * 13L).toInt()) % 5
        val wantsLean = leanChoice != 0 // ~80% de los niveles con espacio libre muestran un libro inclinado
        val candidateDeg = 8.5f + (leanChoice * 1.15f)
        val candidateRad = Math.toRadians(candidateDeg.toDouble())
        val extraLeanSpace = (lastH * sin(candidateRad)).toFloat() +
            (lastW * cos(candidateRad)).toFloat() - lastW + 2f * density
        val leanLast = wantsLean && spareAfterUpright >= extraLeanSpace && count >= 1

        var x = bayLeft + 1.5f * density
        val spinePalette = palette.spineColors

        for (i in 0 until count) {
            val b = books[i]
            val w = widths[i]
            val h = heights[i]
            val hash = deterministicHash(b.id, b.title)

            // Evitar dos libros contiguos exactamente del mismo color cuando sea posible
            var colorIdx = abs(hash) % spinePalette.size
            if (i > 0 && out.isNotEmpty() && spinePalette[colorIdx] == out[out.size - 1].baseColor) {
                colorIdx = (colorIdx + 3) % spinePalette.size
            }
            // El color sale de la tapa; si no tiene, de la paleta.
            val coverColor = extras.colors[b.id]
            val baseColor = if (coverColor == null) spinePalette[colorIdx]
            else if (palette.mode == LightingMode.WARM) ShelfThemePalette.shade(coverColor, 0.86f) else coverColor
            val highlightColor = ShelfThemePalette.shade(baseColor, 1.18f)
            val shadeColor = ShelfThemePalette.shade(baseColor, 0.72f)
            val bandStyle = abs(hash ushr 16) % 4

            val isLeaning = leanLast && i == count - 1
            val deg = if (isLeaning) candidateDeg else 0f
            val cosL = if (isLeaning) cos(candidateRad).toFloat() else 1f
            val sinL = if (isLeaning) sin(candidateRad).toFloat() else 0f

            val pivotX = if (isLeaning) {
                val anchorX = if (i == 0) bayLeft + 1.5f * density else x
                anchorX + (h * sinL) + 0.5f * density
            } else {
                x
            }

            // Pre-truncar el título vertical para cero asignaciones en onDraw
            val textSize = (w * 0.42f).coerceIn(9f * density, 17f * density)
            spinePaint.textSize = textSize
            val maxTextSpan = max(12f * density, h - 20f * density)
            val displayTitle = TextUtils.ellipsize(
                b.title.trim(),
                spinePaint,
                maxTextSpan,
                TextUtils.TruncateAt.END,
            ).toString()

            out.add(
                BookPlacement(
                    book = b,
                    pivotX = pivotX,
                    pivotY = bayFloorY,
                    width = w,
                    height = h,
                    leanDeg = deg,
                    cosLean = cosL,
                    sinLean = sinL,
                    baseColor = baseColor,
                    highlightColor = highlightColor,
                    shadeColor = shadeColor,
                    bandStyle = bandStyle,
                    displayTitle = displayTitle,
                    titleTextSize = textSize,
                    hasProgress = b.lastPage > 0 || b.lastOffset > 0.02f,
                    isPdf = b.format == BookFormat.PDF,
                    progress = extras.progress[b.id] ?: 0f,
                ),
            )

            x += w + spineGap
        }
    }

    fun formatBookCount(count: Int): String = when (count) {
        1 -> "1 libro"
        else -> "$count libros"
    }

    private fun deterministicHash(id: Long, title: String): Int {
        var h = (id * 2654435761L).toInt()
        for (i in 0 until min(title.length, 24)) {
            h = h * 31 + title[i].code
        }
        return h
    }
}
