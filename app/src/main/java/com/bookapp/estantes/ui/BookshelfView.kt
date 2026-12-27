package com.bookapp.estantes.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.text.TextPaint
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.widget.OverScroller
import com.bookapp.estantes.data.Book
import com.bookapp.estantes.data.Shelf
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Vista principal de estantes: pared cálida con luz diagonal y hojas, piso de madera en mosaico,
 * bibliotecas blancas envejecidas de dos niveles y lomos verticales con libros inclinados.
 *
 * Restricción estricta de rendimiento (Snapdragon 425 / Adreno 308):
 * - Cero asignaciones en onDraw.
 * - Fondo, piso y mueble pre-renderizados a Bitmap.
 * - Solo se dibujan los estantes y libros visibles en pantalla.
 */
class BookshelfView(context: Context) : View(context) {

    interface Listener {
        fun onBookTap(book: Book)
        fun onBookLongPress(book: Book)
        fun onShelfTap(shelf: Shelf)
        fun onShelfLongPress(shelf: Shelf)
    }

    var listener: Listener? = null

    /** Avisa el tamaño de la escena dibujada, para adelantarla la próxima vez. */
    var onSceneSize: ((width: Int, height: Int) -> Unit)? = null

    private val density: Float = resources.displayMetrics.density
    private val touchSlop: Int = ViewConfiguration.get(context).scaledTouchSlop
    private val minFlingVelocity: Int = ViewConfiguration.get(context).scaledMinimumFlingVelocity
    private val maxFlingVelocity: Int = ViewConfiguration.get(context).scaledMaximumFlingVelocity

    private val scroller = OverScroller(context)
    private var velocityTracker: VelocityTracker? = null
    private var isDragging = false
    private var downX = 0f
    private var downY = 0f
    private var lastTouchX = 0f
    private var scrollOffsetX = 0f
    private var maxScrollX = 0f

    private var palette: ShelfThemePalette = ShelfThemePalette.DAYLIGHT
    private var scene: PreRenderedScene? = null
    private var layout: BookshelfWorldLayout? = null

    private var currentShelves: List<Shelf> = emptyList()
    private var currentBooks: List<Book> = emptyList()
    private var currentQuery: String = ""
    private var extras = ShelfExtras()
    private var decorBitmaps: Array<android.graphics.Bitmap> = emptyArray()
    private val lampPaint = Paint()
    private val coverRect = RectF()

    // Objetos reutilizables en onDraw (CERO asignaciones por frame)
    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val solidPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }
    private val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.SERIF
        textScaleX = 0.84f // Serif condensada estilo editorial
        textAlign = Paint.Align.CENTER
    }
    private val subtitlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.SANS_SERIF
        textAlign = Paint.Align.CENTER
    }
    private val spineTitlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.SERIF
        textScaleX = 0.92f
        textAlign = Paint.Align.CENTER
    }
    private val emptyHintPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.SERIF
        textAlign = Paint.Align.CENTER
    }

    private val tmpSrc = Rect()
    private val tmpDst = RectF()
    private val tmpRect = RectF()

    private val gestureDetector = GestureDetector(
        context,
        object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean = true

            override fun onSingleTapUp(e: MotionEvent): Boolean {
                val target = hitTest(e.x, e.y)
                when (target) {
                    is HitTarget.BookHit -> listener?.onBookTap(target.book)
                    is HitTarget.ShelfHeaderHit -> listener?.onShelfTap(target.shelf)
                    is HitTarget.ShelfEmptyHit -> listener?.onShelfTap(target.shelf)
                    HitTarget.None -> Unit
                }
                return target != HitTarget.None
            }

            override fun onLongPress(e: MotionEvent) {
                if (isDragging) return
                val target = hitTest(e.x, e.y)
                when (target) {
                    is HitTarget.BookHit -> {
                        performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
                        listener?.onBookLongPress(target.book)
                    }
                    is HitTarget.ShelfHeaderHit -> {
                        performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
                        listener?.onShelfLongPress(target.shelf)
                    }
                    is HitTarget.ShelfEmptyHit -> {
                        performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
                        listener?.onShelfLongPress(target.shelf)
                    }
                    HitTarget.None -> Unit
                }
            }
        },
    )

    /** [books] ya filtrados y ordenados. */
    fun setData(shelves: List<Shelf>, books: List<Book>, query: String, shown: ShelfExtras) {
        // Al volver del lector casi nunca cambió nada: no se rearma ni se redibuja.
        if (layout != null && shelves == currentShelves && books == currentBooks && query == currentQuery && shown == extras) return
        extras = shown
        currentShelves = shelves
        currentBooks = books
        currentQuery = query
        rebuildLayoutOnly()
        invalidate()
    }

    fun setLightingMode(mode: LightingMode) {
        val next = ShelfThemePalette.forMode(mode)
        if (next.mode == palette.mode && scene != null) return
        palette = next
        if (width > 0 && height > 0) {
            rebuildSceneAndLayout(width, height)
            invalidate()
        }
    }

    fun scrollToShelf(shelfId: Long) {
        val currentLayout = layout ?: return
        val shelves = currentLayout.shelves
        for (i in 0 until shelves.size) {
            if (shelves[i].shelf.id == shelfId) {
                val grid = scene?.metrics?.grid == true
                val targetX = if (grid) {
                    ((shelves[i].left / width).toInt() * width).toFloat().coerceIn(0f, maxScrollX)
                } else {
                    (shelves[i].left - (width - shelves[i].width) * 0.5f).coerceIn(0f, maxScrollX)
                }
                scroller.forceFinished(true)
                val startX = scrollOffsetX.roundToInt()
                val dx = targetX.roundToInt() - startX
                if (dx != 0) {
                    scroller.startScroll(startX, 0, dx, 0, 320)
                    postInvalidateOnAnimation()
                }
                return
            }
        }
    }

    fun releaseBitmaps() {
        scene?.recycle()
        scene = null
        decorBitmaps.forEach { it.recycle() }
        decorBitmaps = emptyArray()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w > 0 && h > 0) {
            rebuildSceneAndLayout(w, h)
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (scene == null && width > 0 && height > 0) {
            rebuildSceneAndLayout(width, height)
        }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        velocityTracker?.recycle()
        velocityTracker = null
        releaseBitmaps()
    }

    private fun rebuildSceneAndLayout(w: Int, h: Int) {
        scene?.recycle()
        val rendered = ShelfSceneRenderer.obtain(w, h, density, palette)
        onSceneSize?.invoke(w, h)
        scene = rendered
        val m = rendered.metrics
        decorBitmaps.forEach { it.recycle() }
        decorBitmaps = ShelfDecor.render(m.lowerBayHeight * 0.74f, palette)
        // Luz cálida que baja desde la tira escondida en cada tabla.
        lampPaint.shader = android.graphics.LinearGradient(
            0f, 0f, 0f, m.upperBayHeight * 0.55f,
            if (palette.mode == LightingMode.WARM) 0x40FFC066 else 0x24FFD89A, 0x00FFC880,
            android.graphics.Shader.TileMode.CLAMP,
        )
        rebuildLayoutOnly()
    }

    private fun rebuildLayoutOnly() {
        val activeScene = scene ?: return
        val m = activeScene.metrics
        titlePaint.textSize = m.titleTextSize
        subtitlePaint.textSize = m.subtitleTextSize
        emptyHintPaint.textSize = 18f * density

        val built = BookshelfLayoutBuilder.build(
            shelves = currentShelves,
            sortedBooks = currentBooks,
            query = currentQuery,
            metrics = m,
            density = density,
            palette = palette,
            titlePaint = titlePaint,
            spinePaint = spineTitlePaint,
            extras = extras,
            decorSizes = decorBitmaps.map { it.width to it.height },
        )
        layout = built
        maxScrollX = max(0f, built.totalWidth - width.toFloat())
        scrollOffsetX = scrollOffsetX.coerceIn(0f, maxScrollX)
    }

    private fun hitTest(viewX: Float, viewY: Float): HitTarget {
        val activeLayout = layout ?: return HitTarget.None
        val activeScene = scene ?: return HitTarget.None
        return activeLayout.hitTest(viewX + scrollOffsetX, viewY, activeScene.metrics)
    }

    override fun computeScroll() {
        if (scroller.computeScrollOffset()) {
            scrollOffsetX = scroller.currX.toFloat().coerceIn(0f, maxScrollX)
            postInvalidateOnAnimation()
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        gestureDetector.onTouchEvent(event)

        if (velocityTracker == null) {
            velocityTracker = VelocityTracker.obtain()
        }
        velocityTracker?.addMovement(event)

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (!scroller.isFinished) scroller.abortAnimation()
                downX = event.x
                downY = event.y
                lastTouchX = event.x
                isDragging = false
            }

            MotionEvent.ACTION_MOVE -> {
                val dxFromDown = abs(event.x - downX)
                val dyFromDown = abs(event.y - downY)
                if (!isDragging && dxFromDown > touchSlop && dxFromDown >= dyFromDown * 0.7f) {
                    isDragging = true
                    parent?.requestDisallowInterceptTouchEvent(true)
                }
                if (isDragging) {
                    val delta = lastTouchX - event.x
                    scrollOffsetX = (scrollOffsetX + delta).coerceIn(0f, maxScrollX)
                    invalidate()
                }
                lastTouchX = event.x
            }

            MotionEvent.ACTION_UP -> {
                if (isDragging && scene?.metrics?.grid == true) {
                    velocityTracker?.computeCurrentVelocity(1000, maxFlingVelocity.toFloat())
                    snapToPage(event.x - downX, velocityTracker?.xVelocity ?: 0f)
                } else if (isDragging) {
                    val vt = velocityTracker
                    if (vt != null) {
                        vt.computeCurrentVelocity(1000, maxFlingVelocity.toFloat())
                        val vx = vt.xVelocity
                        if (abs(vx) >= minFlingVelocity && maxScrollX > 0f) {
                            scroller.fling(
                                scrollOffsetX.roundToInt(),
                                0,
                                (-vx).roundToInt(),
                                0,
                                0,
                                maxScrollX.roundToInt(),
                                0,
                                0,
                            )
                            postInvalidateOnAnimation()
                        }
                    }
                }
                isDragging = false
                velocityTracker?.recycle()
                velocityTracker = null
            }

            MotionEvent.ACTION_CANCEL -> {
                isDragging = false
                velocityTracker?.recycle()
                velocityTracker = null
            }
        }
        return true
    }

    private fun snapToPage(dragged: Float, velocityX: Float) {
        val pageW = width.toFloat()
        var page = (scrollOffsetX / pageW).roundToInt()
        val start = ((scrollOffsetX + dragged) / pageW).roundToInt()
        // Un deslizamiento corto o rápido alcanza para pasar de pantalla.
        if (page == start && (abs(dragged) > pageW * 0.15f || abs(velocityX) > minFlingVelocity * 8)) {
            page += if (dragged < 0) 1 else -1
        }
        val target = (page * pageW).coerceIn(0f, maxScrollX).roundToInt()
        val from = scrollOffsetX.roundToInt()
        scroller.startScroll(from, 0, target - from, 0, 260)
        postInvalidateOnAnimation()
    }

    override fun onDraw(canvas: Canvas) {
        val activeScene = scene ?: return
        val m = activeScene.metrics
        val pal = palette

        // 1. Pared pre-renderizada (RGB_565, un solo blit opaco)
        canvas.drawBitmap(activeScene.wallBitmap, 0f, 0f, null)

        // 2. Piso de madera en mosaico horizontal desplazado con el scroll (uno por fila)
        val floorBmp = activeScene.floorTileBitmap
        val tileW = floorBmp.width
        if (tileW > 0) {
            val offsetMod = ((scrollOffsetX.roundToInt() % tileW) + tileW) % tileW
            val vw = width.toFloat()
            for (row in 0 until m.rows) {
                val floorTop = m.floorY + row * m.rowPitch
                var fx = -offsetMod.toFloat()
                while (fx < vw) {
                    canvas.drawBitmap(floorBmp, fx, floorTop, null)
                    fx += tileW
                }
            }
        }

        val activeLayout = layout ?: return
        val shelves = activeLayout.shelves
        if (shelves.isEmpty()) {
            emptyHintPaint.color = pal.titleCream
            val msg = if (currentQuery.isNotBlank()) {
                "No se encontraron libros para esa búsqueda"
            } else {
                "Tocá + para sumar tus primeros libros"
            }
            canvas.drawText(msg, width * 0.5f, height * 0.48f, emptyHintPaint)
            return
        }

        // 3. Dibujar SOLO los estantes y libros visibles en pantalla
        val visLeft = scrollOffsetX - m.shadowPadRight
        val visRight = scrollOffsetX + width + m.shadowPadLeft
        val cabBmp = activeScene.cabinetBitmap
        val cabBmpW = cabBmp.width
        val cabBmpH = cabBmp.height

        canvas.save()
        canvas.translate(-scrollOffsetX, 0f)

        for (i in 0 until shelves.size) {
            val sp = shelves[i]
            if (sp.right < visLeft || sp.left > visRight) continue

            canvas.save()
            canvas.translate(0f, sp.top)

            // 3a. Título grande en serif condensada crema + "N libros" debajo
            val centerX = sp.left + sp.width * 0.5f
            titlePaint.textSize = sp.nameTextSize
            titlePaint.color = pal.titleShadow
            canvas.drawText(sp.displayName, centerX + 1.5f * density, m.titleBaselineY + 2f * density, titlePaint)
            titlePaint.color = pal.titleCream
            canvas.drawText(sp.displayName, centerX, m.titleBaselineY, titlePaint)

            subtitlePaint.color = pal.titleShadow
            canvas.drawText(sp.countLabel, centerX + 1f * density, m.subtitleBaselineY + 1.2f * density, subtitlePaint)
            subtitlePaint.color = pal.subtitleCream
            canvas.drawText(sp.countLabel, centerX, m.subtitleBaselineY, subtitlePaint)

            // 3b. Mueble pre-renderizado (blit directo para tamaño normal, 3-slice si es más ancho)
            val dstLeft = sp.left - m.shadowPadLeft
            val dstTop = m.cabinetTopY - m.shadowPadTop
            if (abs(sp.width - m.cabinetWidth) < 1f) {
                canvas.drawBitmap(cabBmp, dstLeft, dstTop, bitmapPaint)
            } else {
                drawStretchedCabinet(canvas, cabBmp, cabBmpW, cabBmpH, m, dstLeft, dstTop, sp.width)
            }

            canvas.restore() // los lomos ya traen la fila en su posición

            for (j in 0 until sp.decor.size) {
                val d = sp.decor[j]
                val bitmap = decorBitmaps.getOrNull(d.kind) ?: continue
                canvas.drawBitmap(bitmap, d.left, d.bottom - bitmap.height + 2f, bitmapPaint)
            }

            // 3c. Lomos de libros dentro de los dos niveles
            val books = sp.books
            for (j in 0 until books.size) {
                if (books[j].front) drawFrontCover(canvas, books[j], pal) else drawBookSpine(canvas, books[j], pal)
            }

            drawLamp(canvas, sp, sp.top + m.cabinetTopY + m.upperBayTop, m.upperBayHeight)
            drawLamp(canvas, sp, sp.top + m.cabinetTopY + m.lowerBayTop, m.upperBayHeight)
        }

        canvas.restore()

        // 4. Indicador sutil de posición horizontal cuando hay más estantes fuera de pantalla
        if (maxScrollX > 4f) {
            val trackW = min(width * 0.28f, 220f * density)
            val trackH = max(2.5f * density, 2.5f)
            val trackLeft = (width - trackW) * 0.5f
            val trackTop = height - 10f * density
            tmpRect.set(trackLeft, trackTop, trackLeft + trackW, trackTop + trackH)
            solidPaint.color = pal.scrollTrack
            canvas.drawRoundRect(tmpRect, trackH, trackH, solidPaint)

            val thumbRatio = (width.toFloat() / activeLayout.totalWidth).coerceIn(0.16f, 0.9f)
            val thumbW = trackW * thumbRatio
            val scrollFraction = (scrollOffsetX / maxScrollX).coerceIn(0f, 1f)
            val thumbLeft = trackLeft + (trackW - thumbW) * scrollFraction
            tmpRect.set(thumbLeft, trackTop, thumbLeft + thumbW, trackTop + trackH)
            solidPaint.color = pal.scrollThumb
            canvas.drawRoundRect(tmpRect, trackH, trackH, solidPaint)
        }
    }

    private fun drawLamp(canvas: Canvas, sp: ShelfPlacement, top: Float, bayHeight: Float) {
        canvas.save()
        canvas.translate(0f, top)
        canvas.drawRect(sp.bayLeft, 0f, sp.bayRight, bayHeight * 0.55f, lampPaint)
        canvas.restore()
    }

    private fun drawFrontCover(canvas: Canvas, bp: BookPlacement, pal: ShelfThemePalette) {
        val cover = extras.currentCover ?: return
        val left = bp.pivotX
        val top = bp.pivotY - bp.height
        solidPaint.color = 0x4019120D
        canvas.drawRect(left + 4f * density, top + 4f * density, left + bp.width + 6f * density, bp.pivotY, solidPaint)
        coverRect.set(left, top, left + bp.width, bp.pivotY)
        canvas.drawBitmap(cover, null, coverRect, bitmapPaint)
        solidPaint.color = 0x40FFF4DE
        canvas.drawRect(left, top, left + 1.5f * density, bp.pivotY, solidPaint)
        // Avance de lectura al pie de la tapa.
        val barTop = bp.pivotY - 6f * density
        solidPaint.color = 0xB0201812.toInt()
        canvas.drawRect(left, barTop, left + bp.width, bp.pivotY, solidPaint)
        solidPaint.color = 0xFFE3B866.toInt()
        canvas.drawRect(left, barTop + 1.5f * density, left + bp.width * bp.progress, bp.pivotY - 1.5f * density, solidPaint)
        solidPaint.color = 0xFFA8322A.toInt() // el mismo señalador rojo del lector
        canvas.drawRect(left + bp.width * 0.78f, top - 2f * density, left + bp.width * 0.88f, top + 12f * density, solidPaint)
    }

    private fun drawStretchedCabinet(
        canvas: Canvas,
        bmp: android.graphics.Bitmap,
        bmpW: Int,
        bmpH: Int,
        m: CabinetMetrics,
        dstLeft: Float,
        dstTop: Float,
        targetCabinetW: Float,
    ) {
        val leftW = m.sliceLeftEnd
        val rightW = bmpW - m.sliceRightStart
        val totalDstW = targetCabinetW + m.shadowPadLeft + m.shadowPadRight
        val dstBottom = dstTop + bmpH

        // Segmento izquierdo
        tmpSrc.set(0, 0, leftW, bmpH)
        tmpDst.set(dstLeft, dstTop, dstLeft + leftW, dstBottom)
        canvas.drawBitmap(bmp, tmpSrc, tmpDst, bitmapPaint)

        // Segmento central estirado
        tmpSrc.set(leftW, 0, m.sliceRightStart, bmpH)
        tmpDst.set(dstLeft + leftW, dstTop, dstLeft + totalDstW - rightW, dstBottom)
        canvas.drawBitmap(bmp, tmpSrc, tmpDst, bitmapPaint)

        // Segmento derecho
        tmpSrc.set(m.sliceRightStart, 0, bmpW, bmpH)
        tmpDst.set(dstLeft + totalDstW - rightW, dstTop, dstLeft + totalDstW, dstBottom)
        canvas.drawBitmap(bmp, tmpSrc, tmpDst, bitmapPaint)
    }

    private fun drawBookSpine(canvas: Canvas, bp: BookPlacement, pal: ShelfThemePalette) {
        val w = bp.width
        val h = bp.height
        val r = 1.6f * density

        canvas.save()
        canvas.translate(bp.pivotX, bp.pivotY)
        if (bp.leanDeg != 0f) {
            canvas.rotate(-bp.leanDeg)
        }

        // Sombra suave proyectada detrás/a la derecha del lomo
        solidPaint.color = 0x3819120D
        tmpRect.set(1.5f * density, -h + 1.5f * density, w + 2.2f * density, 0f)
        canvas.drawRoundRect(tmpRect, r, r, solidPaint)

        // Cuerpo principal del lomo
        solidPaint.color = bp.baseColor
        tmpRect.set(0f, -h, w, 0f)
        canvas.drawRoundRect(tmpRect, r, r, solidPaint)

        // Relieve redondeado del lomo: brillo suave izquierdo + sombra de curvatura derecha
        solidPaint.color = bp.highlightColor
        val lipW = max(1.5f * density, w * 0.14f)
        canvas.drawRect(0.8f * density, -h + r, 0.8f * density + lipW, -r, solidPaint)

        solidPaint.color = bp.shadeColor
        val shadeW = max(2f * density, w * 0.22f)
        canvas.drawRect(w - shadeW, -h + r, w - 0.5f * density, -r, solidPaint)

        // Borde superior sutil de encuadernación
        solidPaint.color = 0x26FFF8EC
        canvas.drawRect(r, -h, w - r, -h + max(1f, 1.4f * density), solidPaint)

        // Bandas decorativas clásicas doradas/crema según estilo determinista
        if (bp.bandStyle != 0) {
            strokePaint.color = pal.spineAccentGold
            strokePaint.strokeWidth = max(1f, 1.1f * density)
            val topBandY = -h + 7f * density
            val botBandY = -7f * density
            canvas.drawLine(1.5f * density, topBandY, w - 1.5f * density, topBandY, strokePaint)
            canvas.drawLine(1.5f * density, botBandY, w - 1.5f * density, botBandY, strokePaint)
            if (bp.bandStyle == 2) {
                canvas.drawLine(1.5f * density, topBandY + 3f * density, w - 1.5f * density, topBandY + 3f * density, strokePaint)
                canvas.drawLine(1.5f * density, botBandY - 3f * density, w - 1.5f * density, botBandY - 3f * density, strokePaint)
            }
        }

        // Marca sutil de lectura en progreso (pequeño señalador dorado en el tope)
        if (bp.hasProgress) {
            solidPaint.color = pal.spineAccentGold
            val ribbonW = max(2.2f * density, w * 0.16f)
            val ribbonLeft = (w - ribbonW) * 0.5f
            canvas.drawRect(ribbonLeft, -h - 1f * density, ribbonLeft + ribbonW, -h + 5.5f * density, solidPaint)
        }

        // Avance de lectura: una línea dorada al pie, tan larga como lo leído.
        if (bp.progress > 0f) {
            solidPaint.color = 0x90201812.toInt()
            canvas.drawRect(1.5f * density, -3.5f * density, w - 1.5f * density, -1f * density, solidPaint)
            solidPaint.color = 0xFFE3B866.toInt()
            canvas.drawRect(1.5f * density, -3.5f * density, 1.5f * density + (w - 3f * density) * bp.progress, -1f * density, solidPaint)
        }

        // Título vertical en el lomo (leído de abajo hacia arriba, -90°)
        if (bp.displayTitle.isNotEmpty()) {
            spineTitlePaint.textSize = bp.titleTextSize
            spineTitlePaint.color = pal.spineTextColor
            canvas.save()
            canvas.translate(w * 0.5f, -h * 0.5f)
            canvas.rotate(-90f)
            val baselineOffset = -(spineTitlePaint.ascent() + spineTitlePaint.descent()) * 0.5f
            canvas.drawText(bp.displayTitle, 0f, baselineOffset, spineTitlePaint)
            canvas.restore()
        }

        canvas.restore()
    }
}
