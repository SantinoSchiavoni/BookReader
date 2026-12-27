package com.bookapp.estantes.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.widget.ImageView
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Caché liviana en memoria (LruCache acotado) y decodificación en segundo plano de tapas.
 * Nunca lee ni decodifica en el hilo principal; usa RGB_565 e inSampleSize <= 240×360.
 */
class CoverCache(maxBytes: Int = 3 * 1024 * 1024) {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val executor: ExecutorService = Executors.newSingleThreadExecutor { r ->
        Thread(r, "estantes-covers").apply { isDaemon = true }
    }

    private val cache = object : LruCache<String, Bitmap>(maxBytes) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    fun loadInto(
        path: String?,
        target: ImageView,
        reqWidth: Int = MAX_COVER_WIDTH,
        reqHeight: Int = MAX_COVER_HEIGHT,
        onResult: (Boolean) -> Unit,
    ) {
        target.tag = path
        if (path.isNullOrBlank()) {
            target.setImageBitmap(null)
            onResult(false)
            return
        }

        val cached = cache.get(path)
        if (cached != null && !cached.isRecycled) {
            target.setImageBitmap(cached)
            onResult(true)
            return
        }

        target.setImageBitmap(null)
        executor.execute {
            val decoded = decodeSampled(path, reqWidth, reqHeight)
            if (decoded != null) {
                cache.put(path, decoded)
            }
            mainHandler.post {
                if (target.tag == path) {
                    target.setImageBitmap(decoded)
                    onResult(decoded != null)
                }
            }
        }
    }

    fun clear() {
        cache.evictAll()
    }

    fun shutdown() {
        executor.shutdownNow()
        cache.evictAll()
    }

    private fun decodeSampled(path: String, reqWidth: Int, reqHeight: Int): Bitmap? {
        val file = File(path)
        if (!file.exists() || !file.isFile) return null
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

            val opts = BitmapFactory.Options().apply {
                inSampleSize = calculateInSampleSize(bounds.outWidth, bounds.outHeight, reqWidth, reqHeight)
                inPreferredConfig = Bitmap.Config.RGB_565
            }
            BitmapFactory.decodeFile(path, opts)
        } catch (_: OutOfMemoryError) {
            cache.evictAll()
            null
        } catch (_: Throwable) {
            null
        }
    }

    private fun calculateInSampleSize(outW: Int, outH: Int, reqW: Int, reqH: Int): Int {
        var inSampleSize = 1
        val targetW = reqW.coerceAtLeast(1)
        val targetH = reqH.coerceAtLeast(1)
        if (outH > targetH || outW > targetW) {
            val halfH = outH / 2
            val halfW = outW / 2
            while ((halfH / inSampleSize) >= targetH && (halfW / inSampleSize) >= targetW) {
                inSampleSize *= 2
            }
        }
        return inSampleSize
    }

    companion object {
        const val MAX_COVER_WIDTH = 240
        const val MAX_COVER_HEIGHT = 360
    }
}
