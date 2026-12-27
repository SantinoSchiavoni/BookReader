package com.bookapp.estantes.ui

import android.app.Activity
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import com.bookapp.estantes.R
import com.bookapp.estantes.data.Book
import com.bookapp.estantes.data.BookFormat
import com.bookapp.estantes.data.Libraries
import com.bookapp.estantes.data.Library
import com.bookapp.estantes.reader.ReaderActivity
import com.bookapp.estantes.server.ServerInfo
import com.bookapp.estantes.server.UploadServer
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Pantalla de carga por WiFi:
 * - Arranca UploadServer en onStart y lo detiene en onStop (siempre fuera del hilo principal).
 * - Muestra URL y PIN grandes y legibles.
 * - Mantiene la pantalla encendida mientras está activa.
 * - Lista en tiempo real los libros recibidos durante la sesión.
 */
class WifiActivity : Activity() {

    private lateinit var library: Library
    private lateinit var palette: ShelfThemePalette

    private val mainHandler = Handler(Looper.getMainLooper())
    private val serverExecutor: ExecutorService = Executors.newSingleThreadExecutor { r ->
        Thread(r, "estantes-wifi-ui").apply { isDaemon = true }
    }

    private val serverLock = Any()
    private var uploadServer: UploadServer? = null
    private var started = false

    private val receivedEntries = ArrayList<ReceivedEntry>()
    private var shelfNames: Map<Long, String> = emptyMap()

    private lateinit var bodyContainer: LinearLayout
    private lateinit var infoCardView: LinearLayout
    private lateinit var listCardView: LinearLayout
    private lateinit var statusView: TextView
    private lateinit var urlView: TextView
    private lateinit var pinView: TextView
    private lateinit var retryButton: Button
    private lateinit var receivedHeaderView: TextView
    private lateinit var emptyListView: TextView
    private lateinit var receivedAdapter: ReceivedAdapter

    private val density: Float get() = resources.displayMetrics.density

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        library = Libraries.get(applicationContext)
        palette = ShelfThemePalette.forMode(UiPreferences(this).lightingMode)

        window.statusBarColor = palette.topBarScrim
        window.navigationBarColor = palette.floorBottom

        buildLayout()
    }

    override fun onStart() {
        super.onStart()
        synchronized(serverLock) { started = true }
        startServerAsync()
    }

    override fun onStop() {
        synchronized(serverLock) { started = false }
        stopServerAsync()
        super.onStop()
    }

    override fun onDestroy() {
        super.onDestroy()
        serverExecutor.shutdown()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        applyBodyOrientation(newConfig.orientation == Configuration.ORIENTATION_LANDSCAPE)
    }

    private fun buildLayout() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(palette.listBackground)
        }

        // Barra superior con botón volver y título
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(palette.listCardBackground)
            setPadding(dp(8), dp(8), dp(16), dp(8))
        }
        val backBtn = ImageButton(this).apply {
            setImageResource(R.drawable.ic_back)
            contentDescription = "Volver"
            setBackgroundResource(R.drawable.bg_icon_ripple)
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(dp(10), dp(10), dp(10), dp(10))
            layoutParams = LinearLayout.LayoutParams(dp(44), dp(44))
            setOnClickListener { finish() }
        }
        val wifiIcon = ImageView(this).apply {
            setImageResource(R.drawable.ic_wifi)
            layoutParams = LinearLayout.LayoutParams(dp(22), dp(22)).apply {
                marginStart = dp(6)
                marginEnd = dp(10)
            }
        }
        val title = TextView(this).apply {
            text = "Subir libros por WiFi"
            typeface = Typeface.SERIF
            setTextColor(palette.titleCream)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
        }
        header.addView(backBtn)
        header.addView(wifiIcon)
        header.addView(title)
        root.addView(
            header,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ),
        )

        // Cuerpo en dos columnas en apaisado o vertical según orientación
        val isLandscape = resources.displayMetrics.widthPixels >= resources.displayMetrics.heightPixels
        bodyContainer = LinearLayout(this).apply {
            setPadding(dp(20), dp(18), dp(20), dp(18))
        }

        // Tarjeta izquierda: dirección, PIN e instrucciones
        val infoCardBg = GradientDrawable().apply {
            setColor(palette.listCardBackground)
            cornerRadius = dp(14).toFloat()
            setStroke(dp(1), palette.listCardBorder)
        }
        infoCardView = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = infoCardBg
            setPadding(dp(22), dp(20), dp(22), dp(20))
        }
        val infoCard = infoCardView

        val instructions = TextView(this).apply {
            text = "Abrí esta dirección en el navegador de tu compu o celular (conectados al mismo WiFi) y cargá tus EPUB o PDF."
            setTextColor(palette.listTextSecondary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setLineSpacing(dp(2).toFloat(), 1f)
        }

        val urlLabel = TextView(this).apply {
            text = "DIRECCIÓN"
            setTextColor(palette.listTextSecondary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            letterSpacing = 0.1f
            setPadding(0, dp(18), 0, dp(4))
        }
        urlView = TextView(this).apply {
            text = "Iniciando servidor…"
            typeface = Typeface.MONOSPACE
            setTextColor(palette.titleCream)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            setTextIsSelectable(true)
        }

        val pinLabel = TextView(this).apply {
            text = "PIN DE ACCESO"
            setTextColor(palette.listTextSecondary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            letterSpacing = 0.1f
            setPadding(0, dp(18), 0, dp(4))
        }
        val pinBoxBg = GradientDrawable().apply {
            setColor(palette.listBackground)
            cornerRadius = dp(10).toFloat()
            setStroke(dp(1), palette.spineAccentGold)
        }
        pinView = TextView(this).apply {
            text = "— — — —"
            typeface = Typeface.MONOSPACE
            gravity = Gravity.CENTER
            background = pinBoxBg
            setTextColor(0xFFF0C67A.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 30f)
            setPadding(dp(16), dp(12), dp(16), dp(12))
        }

        statusView = TextView(this).apply {
            text = "La pantalla se va a mantener encendida mientras esta ventana siga abierta."
            setTextColor(palette.listTextSecondary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setPadding(0, dp(16), 0, 0)
        }

        retryButton = Button(this).apply {
            text = "Reintentar"
            visibility = View.GONE
            setOnClickListener { startServerAsync() }
        }

        infoCard.addView(instructions)
        infoCard.addView(urlLabel)
        infoCard.addView(urlView)
        infoCard.addView(pinLabel)
        infoCard.addView(
            pinView,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ),
        )
        infoCard.addView(statusView)
        infoCard.addView(
            retryButton,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = dp(12)
            },
        )

        // Tarjeta derecha: libros recibidos en vivo
        val listCardBg = GradientDrawable().apply {
            setColor(palette.listCardBackground)
            cornerRadius = dp(14).toFloat()
            setStroke(dp(1), palette.listCardBorder)
        }
        listCardView = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = listCardBg
            setPadding(dp(18), dp(16), dp(18), dp(14))
        }
        val listCard = listCardView
        receivedHeaderView = TextView(this).apply {
            text = "Libros recibidos (0)"
            typeface = Typeface.SERIF
            setTextColor(palette.titleCream)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            setPadding(0, 0, 0, dp(10))
        }
        emptyListView = TextView(this).apply {
            text = "Todavía no llegó ningún libro.\nCuando subas archivos desde el navegador van a aparecer acá."
            gravity = Gravity.CENTER
            setTextColor(palette.listTextSecondary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setPadding(dp(16), dp(28), dp(16), dp(28))
        }
        receivedAdapter = ReceivedAdapter()
        val listView = ListView(this).apply {
            divider = null
            dividerHeight = dp(6)
            adapter = receivedAdapter
            setOnItemClickListener { _, _, position, _ ->
                if (position in 0 until receivedEntries.size) {
                    val book = receivedEntries[position].book
                    val intent = Intent(this@WifiActivity, ReaderActivity::class.java).apply {
                        putExtra(ReaderActivity.EXTRA_BOOK_ID, book.id)
                    }
                    startActivity(intent)
                }
            }
        }
        listCard.addView(receivedHeaderView)
        listCard.addView(emptyListView)
        listCard.addView(
            listView,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f,
            ),
        )

        bodyContainer.addView(infoCardView)
        bodyContainer.addView(listCardView)
        applyBodyOrientation(isLandscape)

        root.addView(
            bodyContainer,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f,
            ),
        )
        setContentView(root)
    }

    private fun applyBodyOrientation(isLandscape: Boolean) {
        bodyContainer.orientation = if (isLandscape) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        if (isLandscape) {
            infoCardView.layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply {
                marginEnd = dp(16)
            }
            listCardView.layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
        } else {
            infoCardView.layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                bottomMargin = dp(14)
            }
            listCardView.layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f,
            )
        }
    }

    private fun startServerAsync() {
        mainHandler.post {
            if (isFinishing || isDestroyed) return@post
            urlView.text = "Iniciando servidor…"
            pinView.text = "— — — —"
            retryButton.visibility = View.GONE
            statusView.text = "Preparando la conexión WiFi…"
        }

        try {
            serverExecutor.execute {
                val loadedShelves = try {
                library.shelves()
            } catch (_: Throwable) {
                emptyList()
            }
            val names = HashMap<Long, String>(loadedShelves.size)
            for (i in 0 until loadedShelves.size) {
                names[loadedShelves[i].id] = loadedShelves[i].name
            }

            // Si ya había un servidor previo, cerrarlo antes de crear uno nuevo
            val previous: UploadServer?
            synchronized(serverLock) {
                if (!started) return@execute
                previous = uploadServer
                uploadServer = null
            }
            try {
                previous?.stop()
            } catch (_: Throwable) {
            }

            val server = UploadServer(applicationContext, library) { book ->
                onBookImported(book)
            }
            val info: ServerInfo = try {
                server.start()
            } catch (e: IOException) {
                mainHandler.post {
                    if (isFinishing || isDestroyed) return@post
                    urlView.text = "Sin conexión WiFi"
                    pinView.text = "— — — —"
                    statusView.text = e.message
                        ?: "No se pudo abrir el servidor. Revisá que la tablet esté conectada al WiFi."
                    retryButton.visibility = View.VISIBLE
                }
                return@execute
            } catch (_: Throwable) {
                mainHandler.post {
                    if (isFinishing || isDestroyed) return@post
                    urlView.text = "Error al iniciar"
                    pinView.text = "— — — —"
                    statusView.text = "No se pudo arrancar el servidor de carga."
                    retryButton.visibility = View.VISIBLE
                }
                return@execute
            }

            val shouldStopImmediately: Boolean
            synchronized(serverLock) {
                if (started) {
                    uploadServer = server
                    shouldStopImmediately = false
                } else {
                    shouldStopImmediately = true
                }
            }
            if (shouldStopImmediately) {
                try {
                    server.stop()
                } catch (_: Throwable) {
                }
                return@execute
            }

            mainHandler.post {
                if (isFinishing || isDestroyed) return@post
                shelfNames = names
                urlView.text = info.url
                pinView.text = formatPinSpaced(info.pin)
                retryButton.visibility = View.GONE
                statusView.text = "Servidor activo. La pantalla se mantiene encendida mientras estés acá."
            }
        }
        } catch (_: Throwable) {
        }
    }

    private fun stopServerAsync() {
        try {
            serverExecutor.execute {
                val toStop: UploadServer?
                synchronized(serverLock) {
                    toStop = uploadServer
                    uploadServer = null
                }
                try {
                    toStop?.stop()
                } catch (_: Throwable) {
                }
            }
        } catch (_: Throwable) {
        }
    }

    private fun onBookImported(book: Book) {
        val timeText = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())
        mainHandler.post {
            if (isFinishing || isDestroyed) return@post
            receivedEntries.removeAll { it.book.id == book.id } // un cambio de tapa no es otro libro
            receivedEntries.add(0, ReceivedEntry(book, timeText))
            receivedHeaderView.text = "Libros recibidos (${receivedEntries.size})"
            emptyListView.visibility = View.GONE
            receivedAdapter.notifyDataSetChanged()
        }
    }

    private fun formatPinSpaced(pin: String): String {
        val sb = StringBuilder(pin.length * 2)
        for (i in 0 until pin.length) {
            if (i > 0) sb.append(' ')
            sb.append(pin[i])
        }
        return sb.toString()
    }

    private fun dp(value: Int): Int = (value * density).toInt()

    private class ReceivedEntry(val book: Book, val time: String)

    private inner class ReceivedAdapter : BaseAdapter() {
        override fun getCount(): Int = receivedEntries.size
        override fun getItem(position: Int): ReceivedEntry = receivedEntries[position]
        override fun getItemId(position: Int): Long = receivedEntries[position].book.id

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val view: LinearLayout
            val titleTv: TextView
            val metaTv: TextView

            if (convertView == null) {
                val bg = GradientDrawable().apply {
                    setColor(palette.listBackground)
                    cornerRadius = dp(10).toFloat()
                    setStroke(dp(1), palette.listCardBorder)
                }
                view = LinearLayout(this@WifiActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    background = bg
                    setPadding(dp(14), dp(10), dp(14), dp(10))
                }
                titleTv = TextView(this@WifiActivity).apply {
                    typeface = Typeface.SERIF
                    setTextColor(palette.titleCream)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f)
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                }
                metaTv = TextView(this@WifiActivity).apply {
                    setTextColor(palette.listTextSecondary)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    setPadding(0, dp(3), 0, 0)
                }
                view.addView(titleTv)
                view.addView(metaTv)
                view.tag = Pair(titleTv, metaTv)
            } else {
                view = convertView as LinearLayout
                @Suppress("UNCHECKED_CAST")
                val pair = view.tag as Pair<TextView, TextView>
                titleTv = pair.first
                metaTv = pair.second
            }

            val entry = receivedEntries[position]
            val book = entry.book
            val shelf = shelfNames[book.shelfId] ?: "Sin clasificar"
            val fmt = if (book.format == BookFormat.PDF) "PDF" else "EPUB"
            titleTv.text = book.title
            metaTv.text = "$shelf · $fmt · ${entry.time}"
            return view
        }
    }
}
