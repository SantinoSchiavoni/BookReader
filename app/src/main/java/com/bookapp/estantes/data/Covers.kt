package com.bookapp.estantes.data

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import java.io.File
import java.io.IOException

/** Miniaturas JPEG de como mucho 240×360. */
internal object Covers {
    private const val MAX_W = 240
    private const val MAX_H = 360
    private const val QUALITY = 82
    private const val MAX_PIXELS = 40_000_000L

    /** false si la imagen no se puede decodificar; el libro queda sin tapa. */
    fun fromImage(bytes: ByteArray, out: File): Boolean = try {
        val options = BitmapFactory.Options()
        options.inJustDecodeBounds = true
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        val w = options.outWidth
        val h = options.outHeight
        if (w <= 0 || h <= 0 || w.toLong() * h > MAX_PIXELS) {
            false
        } else {
            options.inJustDecodeBounds = false
            options.inSampleSize = FileCopy.sampleSize(w, h, MAX_W, MAX_H)
            options.inPreferredConfig = Bitmap.Config.RGB_565
            val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
            if (decoded == null) {
                false
            } else {
                val (tw, th) = FileCopy.fit(decoded.width, decoded.height, MAX_W, MAX_H)
                val scaled = Bitmap.createScaledBitmap(decoded, tw, th, true)
                if (scaled !== decoded) decoded.recycle()
                save(scaled, out)
            }
        }
    } catch (e: Exception) {
        out.delete()
        false
    } catch (e: OutOfMemoryError) {
        out.delete()
        false
    }

    /**
     * Valida el PDF y dibuja la página 1. Lanza [ImportException] si el PDF no se puede abrir.
     * Sincronizado porque PdfRenderer no admite uso concurrente.
     */
    @Synchronized
    fun fromPdf(pdf: File, out: File): Boolean {
        val descriptor = ParcelFileDescriptor.open(pdf, ParcelFileDescriptor.MODE_READ_ONLY)
        val renderer = try {
            PdfRenderer(descriptor)
        } catch (e: SecurityException) {
            descriptor.close()
            throw ImportException("El PDF está protegido con contraseña.", e)
        } catch (e: IOException) {
            descriptor.close()
            throw ImportException("El PDF está dañado o no se puede leer.", e)
        }
        return renderer.use {
            if (it.pageCount < 1) throw ImportException("El PDF no tiene páginas.")
            try {
                it.openPage(0).use { page ->
                    val (w, h) = FileCopy.fit(page.width * 4, page.height * 4, MAX_W, MAX_H)
                    val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                    bitmap.eraseColor(Color.WHITE)
                    page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    save(bitmap, out)
                }
            } catch (e: Exception) {
                out.delete()
                false
            }
        }
    }

    private fun save(bitmap: Bitmap, out: File): Boolean {
        val ok = out.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, QUALITY, it) }
        bitmap.recycle()
        if (!ok) out.delete()
        return ok
    }
}
