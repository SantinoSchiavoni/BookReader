package com.bookapp.estantes.data

import android.app.Activity
import android.content.Intent
import android.content.pm.ActivityInfo
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import java.io.File

/** Recibe un libro compartido o abierto desde otra app, pregunta el estante y lo importa. */
class ImportActivity : Activity() {
    private var importing = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "Agregar a un estante"
        val uri = sourceUri()
        if (uri == null || !isAllowed(uri)) {
            toast("No se pudo abrir el archivo.")
            finish()
            return
        }
        showProgress("Cargando estantes…")
        val app = applicationContext
        Thread {
            val shelves = try {
                Libraries.get(app).shelves()
            } catch (e: Exception) {
                null
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (shelves == null) {
                    toast("No se pudo abrir la biblioteca.")
                    finish()
                } else {
                    showShelves(shelves, uri)
                }
            }
        }.start()
    }

    @Suppress("DEPRECATION")
    private fun sourceUri(): Uri? = when (intent.action) {
        Intent.ACTION_VIEW -> intent.data
        Intent.ACTION_SEND -> intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
        else -> null
    }

    /** La activity es exportada: otra app no puede hacernos leer nuestros propios archivos privados. */
    private fun isAllowed(uri: Uri): Boolean = when (uri.scheme) {
        "content" -> true
        "file" -> try {
            val path = File(uri.path.orEmpty()).canonicalPath
            val own = File(applicationInfo.dataDir).canonicalPath
            !path.startsWith("$own/") && !path.startsWith("/proc/")
        } catch (e: Exception) {
            false
        }
        else -> false
    }

    private fun showShelves(shelves: List<Shelf>, uri: Uri) {
        val list = ListView(this)
        list.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, shelves.map { it.name })
        list.setOnItemClickListener { _, _, position, _ -> startImport(uri, shelves[position].id) }
        setContentView(list)
    }

    private fun showProgress(message: String) {
        val pad = (24 * resources.displayMetrics.density).toInt()
        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        box.gravity = Gravity.CENTER_HORIZONTAL
        box.setPadding(pad, pad, pad, pad)
        val wrap = ViewGroup.LayoutParams.WRAP_CONTENT
        box.addView(ProgressBar(this), LinearLayout.LayoutParams(wrap, wrap))
        val text = TextView(this)
        text.text = message
        text.textSize = 18f
        text.textAlignment = View.TEXT_ALIGNMENT_CENTER
        box.addView(text, LinearLayout.LayoutParams(wrap, wrap))
        setContentView(box)
    }

    private fun startImport(uri: Uri, shelfId: Long) {
        if (importing) return
        importing = true
        // Una rotación recrearía la activity y permitiría importar dos veces.
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LOCKED
        setFinishOnTouchOutside(false)
        showProgress("Agregando el libro…")
        val app = applicationContext
        Thread {
            val message = try {
                val name = displayName(uri)
                val stream = contentResolver.openInputStream(uri) ?: throw ImportException("No se pudo abrir el archivo.")
                val book = stream.use { Libraries.get(app).import(it, name, shelfId) }
                "Agregado: ${book.title}"
            } catch (e: ImportException) {
                e.message ?: "No se pudo agregar el libro."
            } catch (e: Exception) {
                "No se pudo abrir el archivo."
            }
            runOnUiThread {
                Toast.makeText(app, message, Toast.LENGTH_LONG).show()
                finish()
            }
        }.start()
    }

    private fun displayName(uri: Uri): String {
        if (uri.scheme == "content") {
            try {
                contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                    if (it.moveToFirst()) it.getString(0)?.let { name -> return Names.sanitizeFileName(name) }
                }
            } catch (e: Exception) {
                // Proveedor sin nombre: se usa el de la URI.
            }
        }
        return Names.sanitizeFileName(uri.lastPathSegment)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        @Suppress("DEPRECATION")
        if (!importing) super.onBackPressed()
    }

    private fun toast(message: String) = Toast.makeText(applicationContext, message, Toast.LENGTH_LONG).show()
}
