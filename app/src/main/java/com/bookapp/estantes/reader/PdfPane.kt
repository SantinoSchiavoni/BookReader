package com.bookapp.estantes.reader

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.util.Log
import android.util.SparseArray
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.widget.OverScroller
import android.animation.ValueAnimator
import android.view.animation.DecelerateInterpolator
import com.bookapp.estantes.data.Note
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.sqrt

/** PdfRenderer no es thread-safe: después de construido se usa solo desde el hilo de dibujo de PdfPane. */
internal class PdfDocument(file: File) : Closeable {
    val renderer: PdfRenderer
    val pageCount: Int

    init {
        val descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        try {
            renderer = PdfRenderer(descriptor) // se queda con el descriptor y lo cierra
        } catch (e: Exception) {
            descriptor.close()
            throw e
        }
        pageCount = renderer.pageCount
        if (pageCount == 0) {
            renderer.close()
            throw IOException("El PDF no tiene páginas.")
        }
    }

    override fun close() = renderer.close()
}

/**
 * Una página a la vez, ajustada al ancho o entera, con pellizco para acercar. La página siguiente
 * se dibuja por adelantado para que pasar de página sea inmediato.
 */
internal class PdfPane(
    context: Context,
    private val document: PdfDocument,
    startPage: Int,
    theme: ReaderTheme,
    fitWidth: Boolean,
    cropMargins: Boolean,
    private val host: ReaderPane.Host,
) : ReaderPane {

    private data class Request(
        val page: Int,
        val width: Int,
        val height: Int,
        val zoom: Float,
        val fitWidth: Boolean,
        val crop: Boolean,
    )

    private class Rendered(val request: Request, val bitmap: Bitmap, val area: Rect, val fullWidth: Int, val fullHeight: Int) {
        val pageWidth get() = area.width()
        val pageHeight get() = area.height()
    }

    private val pageView = PageView(context)
    override val view: View get() = pageView
    override val count: Int = document.pageCount
    override var index: Int = startPage.coerceIn(0, count - 1)
        private set
    override val offset: Float get() = 0f

    var fitWidth: Boolean = fitWidth
        set(value) {
            field = value
            zoom = 1f
            pageView.resetPosition()
            request()
        }

    var cropMargins: Boolean = cropMargins
        set(value) {
            field = value
            zoom = 1f
            pageView.resetPosition()
            request()
        }

    private val crops = SparseArray<Rect>() // solo se toca en el hilo de dibujo
    private var zoom = 1f
    private var atBottom = false
    private var closed = false
    private val thread = Executors.newSingleThreadExecutor { task -> Thread(task, "pdf-render") }
    @Volatile private var latest: Request? = null
    private var notes: List<Note> = emptyList()
    var highlightMode = false
    var highlightColor = 0

    init {
        pageView.setTheme(theme)
    }

    private fun request() {
        if (closed || pageView.width == 0 || pageView.height == 0) return
        val request = Request(index, pageView.width, pageView.height, zoom, fitWidth, cropMargins)
        latest = request
        if (pageView.promote(request)) delivered() else thread.execute { work(request) }
        // La anterior y la siguiente quedan listas para que la hoja se mueva sin esperas.
        for (near in intArrayOf(index + 1, index - 1)) {
            // Con zoom cada hoja pesa mucho: no se preparan las vecinas.
            if (near < 0 || near >= count || zoom > 1f) continue
            val wanted = request.copy(page = near)
            if (!pageView.has(wanted)) thread.execute { prepare(wanted, request) }
        }
    }

    private fun work(request: Request) {
        if (request != latest) return // ya se pidió otra cosa
        draw(request) { result ->
            if (closed || result.request != latest) result.bitmap.recycle()
            else {
                pageView.put(result)
                delivered()
            }
        }
    }

    private fun prepare(wanted: Request, current: Request) {
        if (current != latest) return
        draw(wanted) { result ->
            if (closed || current != latest || pageView.has(wanted)) result.bitmap.recycle() else pageView.put(result)
        }
    }

    private fun draw(request: Request, done: (Rendered) -> Unit) {
        try {
            val result = render(request)
            pageView.post { done(result) }
        } catch (e: Exception) {
            pageView.post { if (!closed) host.onError("No se pudo mostrar la página.") }
        } catch (e: OutOfMemoryError) {
            pageView.post { if (!closed) host.onError("No hay memoria para mostrar la página.") }
        }
    }

    private fun delivered() {
        host.onPageShown()
        host.onPositionChanged()
    }

    override fun setNotes(notes: List<Note>) {
        this.notes = notes
        pageView.invalidate()
    }

    override fun isHere(note: Note): Boolean = note.page == index

    override fun goTo(note: Note) = jumpTo(note.page)

    private fun render(request: Request): Rendered {
        val started = System.nanoTime()
        val page = document.renderer.openPage(request.page)
        try {
            val full = Rect(0, 0, page.width.coerceAtLeast(1), page.height.coerceAtLeast(1))
            val area = if (request.crop) {
                crops.get(request.page) ?: contentArea(page, full).also { crops.put(request.page, it) }
            } else full
            val pw = area.width()
            val ph = area.height()
            var scale = baseScale(pw, ph, request.width, request.height, request.fitWidth) * request.zoom
            scale = minOf(scale, sqrt(MAX_PIXELS / (pw.toFloat() * ph)), MAX_SIDE / pw, MAX_SIDE / ph)
            // PdfRenderer solo acepta ARGB_8888.
            val bitmap = Bitmap.createBitmap(
                (pw * scale).toInt().coerceAtLeast(1), (ph * scale).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888,
            )
            bitmap.eraseColor(Color.WHITE)
            val matrix = Matrix()
            matrix.setTranslate(-area.left.toFloat(), -area.top.toFloat())
            matrix.postScale(scale, scale)
            page.render(bitmap, null, matrix, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            Log.i("Estantes", "PDF pág ${request.page + 1} dibujada en ${(System.nanoTime() - started) / 1_000_000} ms")
            return Rendered(request, bitmap, area, full.width(), full.height())
        } finally {
            page.close()
        }
    }

    /**
     * Zona de la página que tiene contenido, mirando una versión chica. Sirve para no gastar pantalla
     * en márgenes en blanco. Nunca recorta a menos del 60 % de cada lado.
     */
    private fun contentArea(page: PdfRenderer.Page, full: Rect): Rect {
        val w = 200
        val h = (w * full.height() / full.width()).coerceIn(1, 800)
        val small = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        small.eraseColor(Color.WHITE)
        page.render(small, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
        val pixels = IntArray(w * h)
        small.getPixels(pixels, 0, w, 0, 0, w, h)
        small.recycle()
        fun ink(at: Int): Boolean {
            val c = pixels[at]
            return ((c shr 16) and 0xFF) < 238 || ((c shr 8) and 0xFF) < 238 || (c and 0xFF) < 238
        }
        // Desde los bordes hacia adentro: solo se miran los márgenes, no toda la página.
        var top = 0
        while (top < h && (0 until w).none { ink(top * w + it) }) top++
        if (top == h) return full
        var bottom = h - 1
        while ((0 until w).none { ink(bottom * w + it) }) bottom--
        var left = 0
        while ((top..bottom).none { ink(it * w + left) }) left++
        var right = w - 1
        while ((top..bottom).none { ink(it * w + right) }) right--
        val sx = full.width() / w.toFloat()
        val sy = full.height() / h.toFloat()
        val pad = full.width() * 0.025f
        var l = left * sx - pad
        var r = (right + 1) * sx + pad
        var t = top * sy - pad
        var b = (bottom + 1) * sy + pad
        val minW = full.width() * 0.6f
        val minH = full.height() * 0.6f
        if (r - l < minW) {
            val center = (l + r) / 2f
            l = center - minW / 2f
            r = center + minW / 2f
        }
        if (b - t < minH) b = t + minH // una página corta queda arriba, como en papel
        return Rect(
            l.toInt().coerceAtLeast(0), t.toInt().coerceAtLeast(0),
            r.toInt().coerceAtMost(full.width()), b.toInt().coerceAtMost(full.height()),
        )
    }

    private fun baseScale(pw: Int, ph: Int, width: Int, height: Int, fitWidth: Boolean): Float =
        if (fitWidth) width / pw.toFloat() else minOf(width / pw.toFloat(), height / ph.toFloat())

    override fun jumpTo(index: Int) = turn(index, false)

    /** [from]: desplazamiento desde donde entra la hoja nueva; 0 = sin animación. */
    private fun turn(page: Int, bottom: Boolean, from: Float = 0f) {
        val target = page.coerceIn(0, count - 1)
        if (target == index) return pageView.slideBack()
        val step = target - index
        index = target
        atBottom = bottom
        request()
        if (step == 1 || step == -1) {
            pageView.slideFrom(if (from != 0f) from else step * pageView.width.toFloat())
        }
        host.onPositionChanged()
    }

    override fun forward() {
        if (pageView.shownPage == index && pageView.scrollDown()) return
        turn(index + 1, false)
    }

    override fun back() {
        if (pageView.shownPage == index && pageView.scrollUp()) return
        turn(index - 1, true)
    }

    override fun setTheme(theme: ReaderTheme) = pageView.setTheme(theme)

    override fun close() {
        closed = true
        latest = null
        pageView.release()
        thread.execute { document.close() }
        thread.shutdown()
    }

    @SuppressLint("ViewConstructor")
    private inner class PageView(context: Context) : View(context) {
        private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        private val target = RectF()
        private val scroller = OverScroller(context)
        private var page: Rendered? = null
        private val ready = ArrayList<Rendered>(4) // páginas dibujadas; solo hilo principal
        private var scale = 1f
        private var x0 = 0f
        private var y0 = 0f
        private var scaling = false
        private var slide = 0f
        private var slider: ValueAnimator? = null
        private val mark = Paint()
        private var draftX = 0f
        private var draftY = 0f
        private var draftX2 = 0f
        private var draftY2 = 0f
        private var drafting = false
        private var dragging = false
        private var downX = 0f
        private var downY = 0f

        fun has(request: Request) = ready.any { it.request == request }

        fun put(result: Rendered) {
            result.bitmap.prepareToDraw() // sube a la GPU ya, no en el primer cuadro del pase de página
            ready.add(result)
            if (result.request == latest) show(result) else invalidate()
        }

        fun promote(request: Request): Boolean {
            val found = ready.firstOrNull { it.request == request } ?: return false
            show(found)
            return true
        }

        /** Solo se conservan la página actual y sus vecinas, con el mismo tamaño y zoom. */
        private fun evict(current: Request) {
            val it = ready.iterator()
            while (it.hasNext()) {
                val r = it.next()
                if (r !== page && (abs(r.request.page - current.page) > 1 || r.request != current.copy(page = r.request.page))) {
                    r.bitmap.recycle()
                    it.remove()
                }
            }
        }

        fun slideFrom(start: Float) {
            slider?.cancel()
            slide = start
            slider = ValueAnimator.ofFloat(start, 0f).apply {
                duration = 220
                interpolator = DecelerateInterpolator()
                addUpdateListener {
                    slide = it.animatedValue as Float
                    invalidate()
                }
                start()
            }
        }

        fun slideBack() {
            if (slide != 0f) slideFrom(slide)
        }

        val shownPage: Int get() = page?.request?.page ?: -1

        private val contentWidth get() = (page?.pageWidth ?: 0) * scale
        private val contentHeight get() = (page?.pageHeight ?: 0) * scale
        private val maxX get() = (contentWidth - width).coerceAtLeast(0f)
        private val maxY get() = (contentHeight - height).coerceAtLeast(0f)

        fun show(result: Rendered) {
            val old = page
            page = result
            val request = result.request
            scale = baseScale(result.pageWidth, result.pageHeight, width, height, request.fitWidth) * request.zoom
            if (old == null || old.request.page != request.page) {
                scroller.forceFinished(true)
                x0 = 0f
                y0 = if (atBottom) maxY else 0f
                atBottom = false
            }
            clamp()
            evict(request)
            invalidate()
        }

        fun resetPosition() {
            scroller.forceFinished(true)
            x0 = 0f
            y0 = 0f
        }

        fun release() {
            scroller.forceFinished(true)
            slider?.cancel()
            ready.forEach { it.bitmap.recycle() }
            ready.clear()
            page = null
        }

        fun setTheme(theme: ReaderTheme) {
            paint.colorFilter = theme.pdfFilter()
            setBackgroundColor(theme.surround)
            invalidate()
        }

        fun scrollDown(): Boolean {
            if (y0 >= maxY - 2f) return false
            scroller.forceFinished(true)
            y0 = minOf(y0 + height * 0.9f, maxY)
            invalidate()
            return true
        }

        fun scrollUp(): Boolean {
            if (y0 <= 2f) return false
            scroller.forceFinished(true)
            y0 = maxOf(y0 - height * 0.9f, 0f)
            invalidate()
            return true
        }

        private fun clamp() {
            x0 = x0.coerceIn(0f, maxX)
            y0 = y0.coerceIn(0f, maxY)
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            request()
        }

        override fun onDraw(canvas: Canvas) {
            val current = page ?: return
            val w = contentWidth
            val h = contentHeight
            val left = (if (w < width) (width - w) / 2f else -x0) + slide
            val top = if (h < height) (height - h) / 2f else -y0
            // Mientras llega el dibujo de la página nueva se sigue viendo la anterior, sin mover.
            val stale = current.request.page != index
            drawPage(canvas, current, if (stale) left - slide else left, top, scale)
            if (slide == 0f || stale) return
            val side = if (slide > 0) -1 else 1
            val near = ready.firstOrNull { it.request == current.request.copy(page = current.request.page + side) } ?: return
            val s = baseScale(near.pageWidth, near.pageHeight, width, height, near.request.fitWidth) * near.request.zoom
            val nw = near.pageWidth * s
            val nh = near.pageHeight * s
            val nx = (if (nw < width) (width - nw) / 2f else 0f) + slide + side * width
            drawPage(canvas, near, nx, if (nh < height) (height - nh) / 2f else 0f, s)
        }

        private fun drawPage(canvas: Canvas, r: Rendered, left: Float, top: Float, s: Float) {
            target.set(left, top, left + r.pageWidth * s, top + r.pageHeight * s)
            canvas.drawBitmap(r.bitmap, null, target, paint)
            for (i in notes.indices) {
                val note = notes[i]
                if (!note.highlight || note.page != r.request.page) continue
                val box = boxes.get(note.id.toInt()) ?: parseBox(note.data)?.also { boxes.put(note.id.toInt(), it) } ?: continue
                mark.color = Highlights.argb(note.color)
                canvas.drawRect(
                    left + (box[0] * r.fullWidth - r.area.left) * s, top + (box[1] * r.fullHeight - r.area.top) * s,
                    left + (box[2] * r.fullWidth - r.area.left) * s, top + (box[3] * r.fullHeight - r.area.top) * s, mark,
                )
            }
            if (drafting && r === page) {
                mark.color = Highlights.argb(highlightColor)
                canvas.drawRect(minOf(draftX, draftX2), minOf(draftY, draftY2), maxOf(draftX, draftX2), maxOf(draftY, draftY2), mark)
            }
        }

        private val boxes = SparseArray<FloatArray>()

        private fun parseBox(data: String): FloatArray? {
            val parts = data.split(',').mapNotNull { it.toFloatOrNull() }
            return if (parts.size == 4) parts.toFloatArray() else null
        }

        /** Pantalla -> fracción de la página completa (sin recorte). */
        private fun fraction(x: Float, y: Float): Pair<Float, Float>? {
            val r = page ?: return null
            val left = if (contentWidth < width) (width - contentWidth) / 2f else -x0
            val top = if (contentHeight < height) (height - contentHeight) / 2f else -y0
            return Pair(
                (((x - left) / scale + r.area.left) / r.fullWidth).coerceIn(0f, 1f),
                (((y - top) / scale + r.area.top) / r.fullHeight).coerceIn(0f, 1f),
            )
        }

        private fun noteAt(x: Float, y: Float): Note? {
            val (fx, fy) = fraction(x, y) ?: return null
            return notes.lastOrNull { n ->
                n.highlight && n.page == index && parseBox(n.data)?.let { fx >= it[0] && fx <= it[2] && fy >= it[1] && fy <= it[3] } == true
            }
        }

        /** Modo resaltador: una pasada horizontal marca un renglón; en diagonal, un bloque. */
        private fun draftTouch(event: MotionEvent) {
            val line = contentHeight * 0.012f
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    draftX = event.x
                    draftY = event.y
                    draftX2 = event.x
                    draftY2 = event.y
                    drafting = true
                }
                MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP -> {
                    draftX2 = event.x
                    draftY2 = event.y
                }
            }
            if (event.actionMasked == MotionEvent.ACTION_UP && drafting) {
                drafting = false
                var y1 = minOf(draftY, draftY2)
                var y2 = maxOf(draftY, draftY2)
                if (y2 - y1 < line * 3) {
                    y1 = draftY - line
                    y2 = draftY + line
                }
                val a = fraction(minOf(draftX, draftX2), y1)
                val b = fraction(maxOf(draftX, draftX2), y2)
                if (a != null && b != null && abs(draftX2 - draftX) > width * 0.04f) {
                    host.onHighlight("", "${a.first},${a.second},${b.first},${b.second}", highlightColor, true)
                } else {
                    noteAt(event.x, event.y)?.let { host.onNoteTapped(it.id) }
                        ?: if (abs(draftX2 - draftX) <= width * 0.04f) host.onToggleMenu() else Unit
                }
            }
            if (event.actionMasked == MotionEvent.ACTION_CANCEL) drafting = false
            invalidate()
        }

        override fun computeScroll() {
            if (scroller.computeScrollOffset()) {
                x0 = scroller.currX.toFloat()
                y0 = scroller.currY.toFloat()
                clamp()
                postInvalidateOnAnimation()
            }
        }

        private val gestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean {
                scroller.forceFinished(true)
                return true
            }

            override fun onSingleTapUp(e: MotionEvent): Boolean {
                val note = noteAt(e.x, e.y)
                if (note != null) {
                    host.onNoteTapped(note.id)
                    return true
                }
                when {
                    e.x < width * 0.33f -> back()
                    e.x > width * 0.67f -> forward()
                    else -> host.onToggleMenu()
                }
                return true
            }

            override fun onScroll(e1: MotionEvent?, e2: MotionEvent, distanceX: Float, distanceY: Float): Boolean {
                if (scaling || e1 == null) return false
                val dx = e2.x - e1.x
                if (!dragging && maxX < 2f && abs(dx) > abs(e2.y - e1.y) && (contentHeight <= height + 2f)) dragging = true
                if (dragging) {
                    // En la primera y la última hoja el arrastre opone resistencia.
                    val edge = (index == 0 && dx > 0) || (index == count - 1 && dx < 0)
                    slide = if (edge) dx * 0.25f else dx
                    invalidate()
                    return true
                }
                x0 += distanceX
                y0 += distanceY
                clamp()
                invalidate()
                return true
            }

            override fun onFling(e1: MotionEvent?, e2: MotionEvent, velocityX: Float, velocityY: Float): Boolean {
                if (e1 == null || scaling || dragging) return false
                val dx = e2.x - e1.x
                val dy = e2.y - e1.y
                val horizontal = abs(dx) > width * 0.07f && abs(dx) > 1.2f * abs(dy)
                // Si la página entra entera, deslizar hacia arriba o abajo también la pasa.
                if (!horizontal && maxX < 2f && maxY < 2f && abs(dy) > height * 0.07f) {
                    if (dy < 0) turn(index + 1, false) else turn(index - 1, false)
                    return true
                }
                // Con la página acercada, deslizar de costado solo cambia de página desde el borde.
                if (horizontal && (maxX < 2f || (dx < 0 && x0 >= maxX - 2f) || (dx > 0 && x0 <= 2f))) {
                    if (dx < 0) turn(index + 1, false) else turn(index - 1, false)
                } else {
                    scroller.fling(
                        x0.toInt(), y0.toInt(), -velocityX.toInt(), -velocityY.toInt(),
                        0, maxX.toInt(), 0, maxY.toInt(),
                    )
                    postInvalidateOnAnimation()
                }
                return true
            }
        })

        private fun releaseDrag(x: Float) {
            dragging = false
            val dx = x - downX
            if (abs(dx) > width * 0.15f) {
                val step = if (dx < 0) 1 else -1
                turn(index + step, false, slide + step * width)
            } else slideBack()
        }

        private val pinch = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
                if (page == null) return false
                scaling = true
                scroller.forceFinished(true)
                return true
            }

            override fun onScale(detector: ScaleGestureDetector): Boolean {
                val old = zoom
                zoom = (zoom * detector.scaleFactor).coerceIn(1f, MAX_ZOOM)
                val factor = zoom / old
                scale *= factor
                x0 = (x0 + detector.focusX) * factor - detector.focusX
                y0 = (y0 + detector.focusY) * factor - detector.focusY
                clamp()
                invalidate()
                return true
            }

            // Mientras dura el pellizco se estira el bitmap; al soltar se redibuja nítido.
            override fun onScaleEnd(detector: ScaleGestureDetector) = request()
        })

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (highlightMode && event.pointerCount == 1) {
                draftTouch(event)
                return true
            }
            if (drafting) { // apoyó otro dedo a mitad de un resaltado: es un pellizco
                drafting = false
                invalidate()
            }
            if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                scaling = false
                dragging = false
                downX = event.x
                downY = event.y
                slider?.cancel()
                slide = 0f
            }
            if (dragging && (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL)) {
                releaseDrag(if (event.actionMasked == MotionEvent.ACTION_UP) event.x else downX)
                // El arrastre ya pasó la hoja: si el detector viera el UP, un gesto rápido la pasaría dos veces.
                val cancel = MotionEvent.obtain(event)
                cancel.action = MotionEvent.ACTION_CANCEL
                gestures.onTouchEvent(cancel)
                cancel.recycle()
                return true
            }
            pinch.onTouchEvent(event)
            // Durante un pellizco no se interpretan toques ni deslizamientos.
            if (event.actionMasked == MotionEvent.ACTION_POINTER_DOWN) {
                val cancel = MotionEvent.obtain(event)
                cancel.action = MotionEvent.ACTION_CANCEL
                gestures.onTouchEvent(cancel)
                cancel.recycle()
                scaling = true
            }
            if (!scaling) gestures.onTouchEvent(event)
            return true
        }
    }

    private companion object {
        const val MAX_PIXELS = 4_000_000f // ~16 MB por bitmap
        const val MAX_SIDE = 4096f // límite de textura de la GPU
        const val MAX_ZOOM = 3f
    }
}
