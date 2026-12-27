package com.bookapp.estantes.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import com.bookapp.estantes.data.Book
import java.io.File

/**
 * Lo que los estantes muestran además de los datos de la base: color de cada tapa, avance de lectura y el
 * libro que se está leyendo (de frente). Se arma fuera del hilo principal.
 */
data class ShelfExtras(
    val colors: Map<Long, Int> = emptyMap(),
    val progress: Map<Long, Float> = emptyMap(),
    val currentId: Long = -1L,
    val currentCover: Bitmap? = null,
) {
    companion object {
        private const val SIZE_W = 240
        private const val NO_COLOR = 1 // tapa sin color propio: el lomo usa la paleta
        private var lastPath: String? = null
        private var lastCover: Bitmap? = null

        @Synchronized
        fun load(context: Context, books: List<Book>): ShelfExtras {
            val reader = context.getSharedPreferences("reader", Context.MODE_PRIVATE)
            val cache = context.getSharedPreferences("spines2", Context.MODE_PRIVATE)
            val editor = cache.edit()
            val colors = HashMap<Long, Int>()
            val progress = HashMap<Long, Float>()
            for (book in books) {
                reader.getFloat("progress_${book.id}", 0f).let { if (it > 0f) progress[book.id] = it.coerceAtMost(1f) }
                val path = book.coverPath ?: continue
                // La clave es el nombre del archivo: una tapa nueva tiene nombre nuevo.
                val key = File(path).name
                var color = cache.getInt(key, 0)
                if (color == 0) {
                    color = spineColor(path) ?: continue
                    editor.putInt(key, color)
                }
                if (color != NO_COLOR) colors[book.id] = color
            }
            editor.apply()
            val currentId = reader.getLong("lastBook", -1L)
            val path = books.firstOrNull { it.id == currentId }?.coverPath
            if (path != lastPath) {
                lastPath = path
                lastCover = path?.let { decode(it, 1) }
            }
            return ShelfExtras(colors, progress, currentId, lastCover)
        }

        private fun decode(path: String, sample: Int): Bitmap? = try {
            val options = BitmapFactory.Options()
            options.inSampleSize = sample
            options.inPreferredConfig = Bitmap.Config.RGB_565
            BitmapFactory.decodeFile(path, options)
        } catch (e: OutOfMemoryError) {
            null
        }

        /** Tono dominante de la tapa, oscurecido lo justo para que el título claro se lea; null si no se pudo leer. */
        private fun spineColor(path: String): Int? {
            val bitmap = decode(path, SIZE_W / 30) ?: return null
            val pixels = IntArray(bitmap.width * bitmap.height)
            bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
            bitmap.recycle()
            val weight = FloatArray(12)
            val sums = Array(12) { FloatArray(3) }
            val hsv = FloatArray(3)
            for (p in pixels) {
                Color.colorToHSV(p, hsv)
                // Blancos, negros y grises casi no cuentan: interesa el color de la tapa.
                val w = hsv[1] * hsv[1] * (if (hsv[2] < 0.2f) 0.1f else 1f)
                val bucket = (hsv[0] / 30f).toInt().coerceIn(0, 11)
                weight[bucket] += w
                for (i in 0 until 3) sums[bucket][i] += hsv[i] * w
            }
            var best = 0
            for (i in 1 until 12) if (weight[i] > weight[best]) best = i
            if (weight[best] < pixels.size * 0.006f) return NO_COLOR
            val w = weight[best]
            return Color.HSVToColor(
                floatArrayOf(
                    sums[best][0] / w,
                    (sums[best][1] / w).coerceIn(0.35f, 0.72f),
                    (sums[best][2] / w).coerceIn(0.30f, 0.58f),
                ),
            )
        }
    }
}
