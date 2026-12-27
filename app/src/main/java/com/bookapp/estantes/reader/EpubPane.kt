package com.bookapp.estantes.reader

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Rect
import android.net.Uri
import android.view.ActionMode
import android.view.Menu
import android.view.MenuItem
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.DecelerateInterpolator
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import com.bookapp.estantes.data.Note
import org.json.JSONArray
import org.json.JSONTokener
import java.io.ByteArrayInputStream
import kotlin.math.abs

/**
 * Un capítulo por vez en un WebView, repartido en columnas: cada columna es una página.
 * El contenido del libro no es confiable: la CSP de cada respuesta prohíbe sus scripts, no hay acceso a
 * archivos y todo pedido se contesta desde el zip. JavaScript está habilitado solo para los guiones
 * propios (resaltados), que entran por evaluateJavascript y no pasan por la CSP.
 */
internal class EpubPane(
    context: Context,
    private val book: EpubBook,
    startIndex: Int,
    startOffset: Float,
    @Volatile private var theme: ReaderTheme,
    textZoom: Int,
    private val host: ReaderPane.Host,
) : ReaderPane {

    private val web = BookWebView(context)
    override val view: View get() = web
    override val count: Int = book.spine.size
    override var index: Int = startIndex.coerceIn(0, count - 1)
        private set

    private var fraction = startOffset.coerceIn(0f, 1f)
    private var generation = 0
    private var loading = true
    private var restore = true
    private var closed = false
    private var selecting = false
    private var notes: List<Note> = emptyList()
    private var painted = false
    private var targetNote = -1L
    private var anchor: String? = null
    private var slideIn = 0
    private var animator: ValueAnimator? = null
    private var animatingTo = -1
    /** Hay imágenes postergadas en el capítulo cargado. Lo escribe el hilo que contesta los pedidos. */
    @Volatile private var deferredImages = false
    private var imagesAt = -1

    private val width get() = web.width.coerceAtLeast(1)

    /** Página actual dentro del capítulo (desde 0). */
    private val page: Int
        get() = if (animatingTo >= 0) animatingTo else ((web.scrollX + width / 2) / width).coerceIn(0, pages - 1)

    private val pages: Int
        // La última columna es el separador vacío que se agrega al final del capítulo.
        get() = ((web.scrollRange() + width / 4) / width - 1).coerceAtLeast(1)

    override val offset: Float
        get() {
            if (loading) return fraction
            val last = pages - 1
            return if (last <= 0) 0f else page.toFloat() / last
        }

    override val subPosition: String get() = if (loading) "" else "${page + 1}/$pages"

    var textZoom: Int
        get() = web.settings.textZoom
        set(value) {
            fraction = offset
            web.settings.textZoom = value
            restore = true
            // El texto se reacomoda sin recargar; se vuelve al mismo punto cuando ya se dibujó.
            restoreAfterDraw(generation)
        }

    init {
        configure(textZoom)
        load(null)
    }

    @SuppressLint("ClickableViewAccessibility", "SetJavaScriptEnabled")
    private fun configure(zoom: Int) {
        web.settings.apply {
            javaScriptEnabled = true // los scripts del libro los bloquea la CSP
            javaScriptCanOpenWindowsAutomatically = false
            allowFileAccess = false
            allowContentAccess = false
            @Suppress("DEPRECATION")
            allowFileAccessFromFileURLs = false
            @Suppress("DEPRECATION")
            allowUniversalAccessFromFileURLs = false
            blockNetworkLoads = true
            domStorageEnabled = false
            setGeolocationEnabled(false)
            cacheMode = WebSettings.LOAD_NO_CACHE
            textZoom = zoom
        }
        web.setBackgroundColor(theme.paper)
        web.isHorizontalScrollBarEnabled = false
        web.isVerticalScrollBarEnabled = false
        web.overScrollMode = View.OVER_SCROLL_NEVER
        web.webViewClient = Client()
        web.setOnTouchListener(Gestures())
        web.onSelection = { active ->
            selecting = active
            // Elegir texto puede correr las columnas; al terminar se vuelve a encajar la página.
            if (!active) web.post { if (!closed && !loading) web.scrollTo(((web.scrollX + width / 2) / width) * width, 0) }
        }
        web.onMenu = { color, askNote, done -> captureSelection(color, askNote, done) }
        web.onScrolled = {
            if (!loading && animatingTo < 0) {
                loadImages(page)
                host.onPositionChanged()
            }
        }
        web.onResized = {
            if (!loading) {
                restore = true
                restoreAfterDraw(generation)
            }
        }
        web.beforeResize = { if (!loading) fraction = offset }
    }

    /** Arrastrar mueve la hoja siguiendo el dedo; los toques en los bordes la pasan. */
    private inner class Gestures : View.OnTouchListener {
        private val slop = ViewConfiguration.get(web.context).scaledTouchSlop
        private var downX = 0f
        private var downY = 0f
        private var base = 0
        private var dragging = false
        private var vertical = false
        private var tracker: VelocityTracker? = null

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouch(v: View, event: MotionEvent): Boolean {
            if (selecting || loading) return false
            val dx = event.x - downX
            val dy = event.y - downY
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    finishAnimation()
                    downX = event.x
                    downY = event.y
                    base = page * width
                    dragging = false
                    vertical = false
                    tracker?.recycle()
                    tracker = VelocityTracker.obtain().also { it.addMovement(event) }
                    return false // el WebView necesita el DOWN para la selección y los enlaces
                }
                MotionEvent.ACTION_MOVE -> {
                    tracker?.addMovement(event)
                    if (!dragging && !vertical && (abs(dx) > slop || abs(dy) > slop)) {
                        if (abs(dx) > abs(dy)) dragging = true else vertical = true
                        cancelWeb(event)
                    }
                    if (dragging) web.scrollTo((base - dx).toInt().coerceIn(0, (pages - 1) * width), 0)
                    return true
                }
                MotionEvent.ACTION_UP -> {
                    tracker?.computeCurrentVelocity(1000)
                    val vx = tracker?.xVelocity ?: 0f
                    if (dragging) {
                        val from = base / width
                        when {
                            dx < -width * 0.15f || vx < -700f -> if (from < pages - 1) animateTo(from + 1) else forward()
                            dx > width * 0.15f || vx > 700f -> if (from > 0) animateTo(from - 1) else back()
                            else -> animateTo(from)
                        }
                        return true
                    }
                    if (vertical) {
                        if (abs(dy) > web.height * 0.07f) if (dy < 0) forward() else back()
                        return true
                    }
                    if (event.eventTime - event.downTime >= ViewConfiguration.getLongPressTimeout()) return false
                    val type = web.hitTestResult.type
                    if (type == WebView.HitTestResult.SRC_ANCHOR_TYPE ||
                        type == WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE
                    ) return false
                    tap(event.x, event.y)
                    return false
                }
                MotionEvent.ACTION_CANCEL -> if (dragging) animateTo(base / width)
            }
            return false
        }

        private fun cancelWeb(event: MotionEvent) {
            val cancel = MotionEvent.obtain(event)
            cancel.action = MotionEvent.ACTION_CANCEL
            web.onTouchEvent(cancel)
            cancel.recycle()
        }
    }

    private fun tap(x: Float, y: Float) {
        val zones = {
            when {
                x < width * 0.33f -> back()
                x > width * 0.67f -> forward()
                else -> host.onToggleMenu()
            }
        }
        if (notes.none { it.highlight && it.page == index }) return zones()
        val density = web.resources.displayMetrics.density
        web.evaluateJavascript("$HIT(${(x + web.scrollX) / density},${y / density})") { value ->
            val id = value?.trim('"')?.toLongOrNull()
            if (closed) return@evaluateJavascript
            if (id != null) host.onNoteTapped(id) else zones()
        }
    }

    private fun captureSelection(color: Int, askNote: Boolean, done: () -> Unit) {
        web.evaluateJavascript(SELECTION) { value ->
            done()
            if (closed) return@evaluateJavascript
            val result = try {
                JSONTokener(value).nextValue() as? JSONArray
            } catch (e: org.json.JSONException) {
                null
            } ?: return@evaluateJavascript
            val quote = result.getString(2).trim()
            if (quote.isNotEmpty()) {
                host.onHighlight(quote.take(2000), "${result.getInt(0)},${result.getInt(1)}", color, askNote)
            }
        }
    }

    override fun setNotes(notes: List<Note>) {
        this.notes = notes
        if (!loading) paintHighlights()
    }

    /** Pide las imágenes postergadas de la página [near] y sus vecinas. */
    private fun loadImages(near: Int) {
        if (near == imagesAt) return
        imagesAt = near
        if (deferredImages) web.evaluateJavascript("$IMAGES($near)", null)
    }

    private fun paintHighlights() {
        val list = JSONArray()
        for (n in notes) {
            if (!n.highlight || n.page != index) continue
            val start = n.data.substringBefore(',').toIntOrNull() ?: continue
            val end = n.data.substringAfter(',').toIntOrNull() ?: continue
            list.put(JSONArray().put(n.id.toString()).put(start).put(end).put(Highlights.css(n.color)))
        }
        if (list.length() == 0 && !painted) return
        painted = list.length() > 0
        web.evaluateJavascript("$PAINT($list)", null)
    }

    override fun isHere(note: Note): Boolean =
        !loading && note.page == index && Math.round(note.offset * (pages - 1)) == page

    override fun goTo(note: Note) {
        targetNote = if (note.highlight) note.id else -1L
        if (note.page == index && !loading) {
            if (note.highlight) locateTarget() else animateTo(Math.round(note.offset * (pages - 1)))
        } else {
            index = note.page.coerceIn(0, count - 1)
            fraction = note.offset
            load(null)
        }
    }

    private fun locateTarget() {
        val id = targetNote
        if (id < 0) return
        targetNote = -1L
        web.evaluateJavascript("$LOCATE('$id')") { value ->
            val left = value?.toFloatOrNull() ?: return@evaluateJavascript
            if (closed || left < 0) return@evaluateJavascript
            val px = left * web.resources.displayMetrics.density
            web.scrollTo((px / width).toInt().coerceIn(0, pages - 1) * width, 0)
            host.onPositionChanged()
        }
    }

    private fun locateAnchor() {
        val id = anchor ?: return
        anchor = null
        web.evaluateJavascript("$ANCHOR(${org.json.JSONObject.quote(id)})") { value ->
            val left = value?.toFloatOrNull() ?: return@evaluateJavascript
            if (closed || left < 0) return@evaluateJavascript
            val px = left * web.resources.displayMetrics.density
            web.scrollTo((px / width).toInt().coerceIn(0, pages - 1) * width, 0)
            host.onPositionChanged()
        }
    }

    override fun snippet(result: (String) -> Unit) {
        web.evaluateJavascript(SNIPPET) { value ->
            result((try { JSONTokener(value).nextValue() as? String } catch (e: org.json.JSONException) { null }).orEmpty())
        }
    }

    /** Salta a una entrada del índice. */
    fun open(chapter: Int, fragment: String?) {
        index = chapter.coerceIn(0, count - 1)
        fraction = 0f
        load(fragment)
    }

    /** Una columna por pantalla: cada columna es una página y no se cortan renglones. */
    private fun css(): String {
        val base = "html{-webkit-text-size-adjust:none;margin:0 !important;padding:0 !important;height:100vh !important}" +
            "body{margin:0 !important;padding:28px 7vw !important;box-sizing:border-box !important;" +
            "height:100vh !important;width:auto !important;max-width:none !important;line-height:1.5;" +
            "-webkit-column-width:86vw;column-width:86vw;-webkit-column-gap:14vw;column-gap:14vw;" +
            "-webkit-column-fill:auto;column-fill:auto}" +
            "img,svg{max-width:100% !important;max-height:calc(100vh - 70px) !important;height:auto;" +
            "page-break-inside:avoid;-webkit-column-break-inside:avoid}" +
            "pre{white-space:pre-wrap !important;word-wrap:break-word;font-size:0.8em}" +
            "table{max-width:100% !important;font-size:0.85em}"
        return base + when (theme) {
            ReaderTheme.DAY ->
                "html{background-color:#faf6ee !important}body{background-color:transparent !important}"
            ReaderTheme.PAPER ->
                "*{color:#2e2110 !important;background-color:transparent !important}" +
                    "html{background-color:#ebd39e !important}" +
                    "img,svg{-webkit-filter:sepia(0.65) brightness(0.9);filter:sepia(0.65) brightness(0.9)}"
            ReaderTheme.NIGHT ->
                "*{color:#cfcac2 !important;background-color:transparent !important}" +
                    "html{background-color:#121212 !important}" +
                    // Las figuras de fondo blanco encandilan de noche.
                    "img,svg{-webkit-filter:brightness(0.62);filter:brightness(0.62)}"
        }
    }

    private fun load(fragment: String?) {
        finishAnimation()
        generation++
        loading = true
        painted = false
        deferredImages = false
        restore = fragment == null
        anchor = fragment?.let { Uri.decode(it) }
        web.loadUrl(BASE + Uri.encode(book.spine[index], "/"))
        host.onPositionChanged()
    }

    private fun show(newIndex: Int, newFraction: Float) {
        slideIn = if (newIndex > index) 1 else -1
        index = newIndex
        fraction = newFraction
        load(null)
    }

    private fun restoreAfterDraw(expected: Int) {
        web.postVisualStateCallback(expected.toLong(), object : WebView.VisualStateCallback() {
            override fun onComplete(requestId: Long) {
                web.post {
                    if (closed || expected != generation) return@post
                    if (restore) web.scrollTo(Math.round(fraction * (pages - 1)) * width, 0)
                    loading = false
                    imagesAt = -1
                    loadImages(page)
                    if (slideIn != 0) {
                        web.translationX = slideIn * width * 0.6f
                        web.animate().translationX(0f).setDuration(TURN_MS).setInterpolator(DecelerateInterpolator())
                        slideIn = 0
                    }
                    locateTarget()
                    locateAnchor()
                    host.onPageShown()
                    host.onPositionChanged()
                }
            }
        })
    }

    private fun animateTo(target: Int) {
        finishAnimation()
        val to = target.coerceIn(0, pages - 1) * width
        if (web.scrollX == to) return
        animatingTo = to / width
        loadImages(animatingTo)
        animator = ValueAnimator.ofInt(web.scrollX, to).apply {
            duration = TURN_MS
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                web.scrollTo(it.animatedValue as Int, 0)
                if (it.animatedValue == to) {
                    animatingTo = -1
                    host.onPositionChanged()
                }
            }
            start()
        }
    }

    private fun finishAnimation() {
        val running = animator ?: return
        animator = null
        if (running.isRunning) running.end()
        animatingTo = -1
    }

    override fun jumpTo(index: Int) {
        val target = index.coerceIn(0, count - 1)
        if (target != this.index) show(target, 0f)
    }

    override fun forward() {
        if (loading) return
        val current = page
        if (current < pages - 1) animateTo(current + 1)
        else if (index < count - 1) show(index + 1, 0f)
    }

    override fun back() {
        if (loading) return
        val current = page
        if (current > 0) animateTo(current - 1)
        else if (index > 0) show(index - 1, 1f)
    }

    override fun setTheme(theme: ReaderTheme) {
        fraction = offset
        this.theme = theme
        web.setBackgroundColor(theme.paper)
        load(null)
    }

    override fun close() {
        finishAnimation()
        closed = true
        web.onScrolled = null
        web.onResized = null
        web.beforeResize = null
        web.onSelection = null
        web.onMenu = null
        web.stopLoading()
        (web.parent as? android.view.ViewGroup)?.removeView(web)
        web.destroy()
        book.close()
    }

    private inner class Client : WebViewClient() {
        // Corre fuera del hilo principal. Todo lo que no salga del zip se responde vacío.
        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse {
            val url = request.url
            val path = url.path?.removePrefix("/")
            if (url.scheme != "https" || url.host != HOST || path.isNullOrEmpty()) return missing()
            return try {
                val type = book.mediaType(path)
                if (type == "application/xhtml+xml" || type == "text/html") {
                    val bytes = book.bytes(path) ?: return missing()
                    val original = EpubParsing.decode(bytes)
                    val light = EpubParsing.deferImages(original, path) { book.heavyImageSize(it) }
                    if (light !== original) deferredImages = true
                    val html = EpubParsing.appendPageEnd(EpubParsing.injectStyle(light, css()))
                    response(type, "UTF-8", ByteArrayInputStream(html.toByteArray(Charsets.UTF_8)))
                } else {
                    response(type, null, book.open(path) ?: return missing())
                }
            } catch (e: Exception) {
                // ZipException, entrada gigante o libro ya cerrado: el recurso no se muestra.
                android.util.Log.w("Estantes", "No se pudo leer $path", e)
                missing()
            }
        }

        private fun response(type: String, encoding: String?, data: java.io.InputStream) =
            WebResourceResponse(type, encoding, 200, "OK", HEADERS, data)

        private fun missing() = WebResourceResponse(
            "text/plain", "UTF-8", 404, "Not Found", HEADERS, ByteArrayInputStream(ByteArray(0)),
        )

        /** Solo se llama por navegaciones que inicia el libro (enlaces, meta refresh). */
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            val url = request.url
            if (url.host != HOST || !request.hasGesture()) return true
            val path = url.path?.removePrefix("/") ?: return true
            val target = book.spine.indexOf(path)
            if (target < 0) return true
            val fragment = url.encodedFragment
            if (target == index) return fragment == null // ancla en el mismo capítulo: la resuelve el WebView
            index = target
            fraction = 0f
            load(fragment)
            return true
        }

        override fun onPageFinished(view: WebView, url: String) {
            if (!closed && loading) {
                paintHighlights()
                restoreAfterDraw(generation)
            }
        }
    }

    private class BookWebView(context: Context) : WebView(context) {
        var onScrolled: (() -> Unit)? = null
        var onResized: (() -> Unit)? = null
        var beforeResize: (() -> Unit)? = null
        var onSelection: ((Boolean) -> Unit)? = null
        var onMenu: ((color: Int, askNote: Boolean, done: () -> Unit) -> Unit)? = null

        fun scrollRange(): Int = computeHorizontalScrollRange()

        /** El menú de texto seleccionado pasa a ser el de resaltar. */
        override fun startActionMode(callback: ActionMode.Callback, type: Int): ActionMode? {
            val wrapper = object : ActionMode.Callback2() {
                private fun fill(menu: Menu) {
                    menu.clear()
                    Highlights.names.forEachIndexed { i, name ->
                        menu.add(Menu.NONE, i, i, name).setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
                    }
                    menu.add(Menu.NONE, NOTE_ITEM, NOTE_ITEM, "Con nota").setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
                }

                override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean {
                    if (!callback.onCreateActionMode(mode, menu)) return false
                    fill(menu)
                    onSelection?.invoke(true)
                    return true
                }

                override fun onPrepareActionMode(mode: ActionMode, menu: Menu): Boolean {
                    fill(menu)
                    return true
                }

                override fun onActionItemClicked(mode: ActionMode, item: MenuItem): Boolean {
                    val note = item.itemId == NOTE_ITEM
                    onMenu?.invoke(if (note) 0 else item.itemId, note) { mode.finish() }
                    return true
                }

                override fun onDestroyActionMode(mode: ActionMode) {
                    callback.onDestroyActionMode(mode)
                    onSelection?.invoke(false)
                }

                override fun onGetContentRect(mode: ActionMode, view: View, outRect: Rect) {
                    if (callback is ActionMode.Callback2) callback.onGetContentRect(mode, view, outRect)
                    else super.onGetContentRect(mode, view, outRect)
                }
            }
            return super.startActionMode(wrapper, type)
        }

        override fun onScrollChanged(l: Int, t: Int, oldl: Int, oldt: Int) {
            super.onScrollChanged(l, t, oldl, oldt)
            onScrolled?.invoke()
        }

        override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
            // Antes de reacomodar el texto, para recordar el punto de lectura (rotación).
            if (ow > 0 && (w != ow || h != oh)) beforeResize?.invoke()
            super.onSizeChanged(w, h, ow, oh)
            if (ow > 0 && (w != ow || h != oh)) onResized?.invoke()
        }

        private companion object { const val NOTE_ITEM = 3 }
    }

    private companion object {
        const val HOST = "libro.invalid"
        const val BASE = "https://$HOST/"
        const val TURN_MS = 220L
        val HEADERS = mapOf(
            "Content-Security-Policy" to
                "default-src 'none'; script-src 'none'; img-src 'self' data:; style-src 'self' 'unsafe-inline'; " +
                "font-src 'self' data:; form-action 'none'",
            "X-DNS-Prefetch-Control" to "off",
        )

        // La imagen va de fondo del SVG vacío que le guarda el lugar: el texto no se mueve cuando llega.
        const val IMAGES = "(function(p){var l=document.querySelectorAll('img[data-est-src]'),w=window.innerWidth;" +
            "for(var i=0;i<l.length;i++){var e=l[i],c=(e.getBoundingClientRect().left+window.pageXOffset)/w;" +
            "if(c<p-2||c>=p+3)continue;var u=new URL(e.getAttribute('data-est-src'),document.baseURI).href,s=e.style;" +
            "e.removeAttribute('data-est-src');s.setProperty('background-image','url(\"'+u+'\")','important');" +
            "s.setProperty('background-size','100% 100%','important');s.setProperty('background-repeat','no-repeat','important');" +
            "s.setProperty('background-origin','content-box','important');s.setProperty('background-clip','content-box','important');" +
            "s.setProperty('background-position','0 0','important');}})"

        // Los subrayados se guardan como posiciones de caracteres dentro del texto del capítulo.
        const val PAINT = "(function(list){" +
            "var old=document.querySelectorAll('span[data-est]');" +
            "for(var i=0;i<old.length;i++){var s=old[i],p=s.parentNode;while(s.firstChild)p.insertBefore(s.firstChild,s);p.removeChild(s);p.normalize();}" +
            "list.forEach(function(h){var w=document.createTreeWalker(document.body,4,null,false),n,pos=0,all=[];" +
            "while(n=w.nextNode()){all.push([n,pos]);pos+=n.nodeValue.length;}" +
            "all.forEach(function(it){var node=it[0],a=Math.max(h[1]-it[1],0),b=Math.min(h[2]-it[1],node.nodeValue.length);" +
            "if(a>=b||!node.nodeValue.slice(a,b).trim())return;" +
            "if(b<node.nodeValue.length)node.splitText(b);if(a>0)node=node.splitText(a);" +
            "var e=document.createElement('span');e.setAttribute('data-est',h[0]);" +
            "e.setAttribute('style','background-color:'+h[3]+' !important');" +
            "node.parentNode.insertBefore(e,node);e.appendChild(node);});});})"
        const val SELECTION = "(function(){var s=window.getSelection();if(!s.rangeCount||s.isCollapsed)return null;" +
            "var r=s.getRangeAt(0);function at(c,o){var x=document.createRange();x.selectNodeContents(document.body);" +
            "x.setEnd(c,o);return x.toString().length;}" +
            "var out=[at(r.startContainer,r.startOffset),at(r.endContainer,r.endOffset),s.toString()];" +
            "s.removeAllRanges();return out;})()"
        // Coordenadas dentro del capítulo (no de la pantalla): así no depende de cómo desplaza cada WebView.
        const val HIT = "(function(x,y){var l=document.querySelectorAll('span[data-est]');" +
            "for(var i=0;i<l.length;i++){var r=l[i].getClientRects();for(var j=0;j<r.length;j++){var q=r[j];" +
            "if(x>=q.left+window.pageXOffset-6&&x<=q.right+window.pageXOffset+6&&y>=q.top+window.pageYOffset-6&&" +
            "y<=q.bottom+window.pageYOffset+6)return l[i].getAttribute('data-est');}}return null;})"

        // Dónde empieza el texto de un ancla: el elemento puede arrancar al pie de la hoja anterior.
        const val ANCHOR = "(function(id){var e=document.getElementById(id)||document.getElementsByName(id)[0];" +
            "if(!e)return -1;var w=document.createTreeWalker(document.body,4,null,false),n;w.currentNode=e;" +
            "while(n=w.nextNode()){if(n.nodeValue.trim()){var r=document.createRange();r.selectNodeContents(n);" +
            "var q=r.getClientRects();if(q.length)return q[0].left+window.pageXOffset;}}" +
            "var c=e.getClientRects();return c.length?c[0].left+window.pageXOffset:-1;})"
        const val LOCATE = "(function(id){var e=document.querySelector('span[data-est=\"'+id+'\"]');" +
            "return e?e.getClientRects()[0].left+window.pageXOffset:-1;})"
        const val SNIPPET = "(function(){var r=document.caretRangeFromPoint(window.innerWidth*0.08,40);" +
            "if(!r||!r.startContainer)return '';var t=r.startContainer.textContent.slice(r.startOffset);" +
            "return t.replace(/\\s+/g,' ').trim().slice(0,70);})()"
    }
}
