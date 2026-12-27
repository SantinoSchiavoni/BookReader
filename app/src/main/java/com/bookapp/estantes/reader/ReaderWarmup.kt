package com.bookapp.estantes.reader

import android.content.Context
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.util.Log
import android.webkit.WebSettings
import com.bookapp.estantes.data.BookFormat
import java.io.File
import java.util.concurrent.Executors

/** Prepara los motores de lectura mientras se miran los estantes: es lo más lento de abrir el primer libro. */
object ReaderWarmup {
    private val worker by lazy { Executors.newSingleThreadExecutor { Thread(it, "reader-warmup") } }
    private val asked = HashSet<BookFormat>() // solo hilo principal

    /** Queda abierto a propósito mientras viva el proceso. */
    private var pdfKeeper: PdfRenderer? = null

    /** Se llama desde el hilo principal. Cada motor se prepara una sola vez por proceso. */
    fun start(context: Context, format: BookFormat) {
        if (!asked.add(format)) return
        val app = context.applicationContext
        worker.execute {
            try {
                when (format) {
                    // Carga la biblioteca nativa acá; el arranque lo termina el WebView en el hilo principal.
                    BookFormat.EPUB -> WebSettings.getDefaultUserAgent(app)
                    BookFormat.PDF -> keepPdfium(app)
                }
            } catch (e: Throwable) {
                // Es solo un adelanto: si hay un problema de verdad, lo avisa el lector al abrir el libro.
                Log.w("Estantes", "No se pudo precargar el lector de $format", e)
            }
        }
    }

    /**
     * Android inicia pdfium con el primer PDF abierto y lo apaga al cerrar el último, y cada inicio lee
     * todas las fuentes del sistema. Con un documento mínimo siempre abierto, eso pasa una sola vez.
     */
    private fun keepPdfium(app: Context) {
        val file = File.createTempFile("vacio", ".pdf", app.cacheDir)
        try {
            file.writeBytes(emptyPdf())
            val descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            try {
                pdfKeeper = PdfRenderer(descriptor)
            } catch (e: Exception) {
                descriptor.close()
                throw e
            }
        } finally {
            file.delete() // el descriptor abierto sigue sirviendo
        }
    }

    private fun emptyPdf(): ByteArray {
        val out = StringBuilder("%PDF-1.4\n")
        val offsets = ArrayList<Int>()
        for (body in arrayOf(
            "<</Type/Catalog/Pages 2 0 R>>",
            "<</Type/Pages/Kids[3 0 R]/Count 1>>",
            "<</Type/Page/Parent 2 0 R/MediaBox[0 0 9 9]>>",
        )) {
            offsets.add(out.length)
            out.append(offsets.size).append(" 0 obj\n").append(body).append("\nendobj\n")
        }
        val xref = out.length
        out.append("xref\n0 4\n0000000000 65535 f \n")
        for (at in offsets) out.append(at.toString().padStart(10, '0')).append(" 00000 n \n")
        out.append("trailer\n<</Size 4/Root 1 0 R>>\nstartxref\n").append(xref).append("\n%%EOF\n")
        return out.toString().toByteArray(Charsets.US_ASCII)
    }
}
