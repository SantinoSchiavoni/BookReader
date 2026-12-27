package com.bookapp.estantes.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader

/** Adornos para los huecos de los estantes. Se dibujan una sola vez, junto con la escena. */
internal object ShelfDecor {
    const val PLANT = 0
    const val VASE = 1
    const val STACK = 2

    fun render(height: Float, palette: ShelfThemePalette): Array<Bitmap> {
        val h = height.toInt().coerceAtLeast(48)
        val warm = if (palette.mode == LightingMode.WARM) 0.86f else 1f
        fun c(color: Long) = ShelfThemePalette.shade(color.toInt(), warm)
        return arrayOf(plant(h, ::c), vase((h * 0.8f).toInt(), ::c), stack((h * 0.42f).toInt(), ::c))
    }

    private fun shadow(canvas: Canvas, cx: Float, bottom: Float, half: Float) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        paint.shader = RadialGradient(cx, bottom, half, 0x55120C08, 0x00120C08, Shader.TileMode.CLAMP)
        canvas.save()
        canvas.scale(1f, 0.16f, cx, bottom)
        canvas.drawCircle(cx, bottom, half, paint)
        canvas.restore()
    }

    private fun body(left: Float, right: Float, light: Int, dark: Int): Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = LinearGradient(left, 0f, right, 0f, intArrayOf(light, light, dark), floatArrayOf(0f, 0.3f, 1f), Shader.TileMode.CLAMP)
    }

    private fun plant(h: Int, c: (Long) -> Int): Bitmap {
        val w = (h * 0.74f).toInt()
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val cx = w / 2f
        shadow(canvas, cx, h - 3f, w * 0.46f)
        val potTop = h * 0.64f
        val leaf = Paint(Paint.ANTI_ALIAS_FLAG)
        val stem = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = h * 0.012f
            color = c(0xFF4C6347)
        }
        // Hojas en abanico: ángulo desde la vertical, largo y tono.
        val leaves = arrayOf(
            floatArrayOf(-68f, 0.36f, 0f), floatArrayOf(62f, 0.38f, 1f), floatArrayOf(-42f, 0.48f, 1f),
            floatArrayOf(40f, 0.50f, 0f), floatArrayOf(-18f, 0.58f, 2f), floatArrayOf(16f, 0.54f, 1f),
            floatArrayOf(-2f, 0.42f, 0f), floatArrayOf(-86f, 0.26f, 2f), floatArrayOf(84f, 0.28f, 0f),
        )
        val greens = longArrayOf(0xFF4F6B49, 0xFF66825A, 0xFF7C9569)
        val shape = Path()
        for (l in leaves) {
            val len = h * l[1]
            canvas.save()
            canvas.translate(cx, potTop + h * 0.02f)
            canvas.rotate(l[0])
            canvas.drawLine(0f, 0f, 0f, -len * 0.55f, stem)
            leaf.color = c(greens[l[2].toInt()])
            shape.reset()
            shape.moveTo(0f, -len * 0.36f)
            shape.quadTo(len * 0.24f, -len * 0.68f, 0f, -len)
            shape.quadTo(-len * 0.24f, -len * 0.68f, 0f, -len * 0.36f)
            canvas.drawPath(shape, leaf)
            canvas.restore()
        }
        val pot = Path().apply {
            moveTo(cx - w * 0.27f, potTop)
            lineTo(cx + w * 0.27f, potTop)
            lineTo(cx + w * 0.20f, h - 4f)
            lineTo(cx - w * 0.20f, h - 4f)
            close()
        }
        canvas.drawPath(pot, body(cx - w * 0.27f, cx + w * 0.27f, c(0xFFC07B57), c(0xFF8E5138)))
        val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = c(0xFFCB8862) }
        canvas.drawRect(cx - w * 0.29f, potTop, cx + w * 0.29f, potTop + h * 0.045f, rim)
        return bitmap
    }

    private fun vase(h: Int, c: (Long) -> Int): Bitmap {
        val w = (h * 0.62f).toInt()
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val cx = w / 2f
        shadow(canvas, cx, h - 3f, w * 0.48f)
        // Ramas secas
        val twig = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = h * 0.011f
            strokeCap = Paint.Cap.ROUND
            color = c(0xFF7A6248)
        }
        val bud = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = c(0xFFD8C39A) }
        val tips = arrayOf(0.16f to 0.20f, 0.36f to 0.05f, 0.64f to 0.12f, 0.84f to 0.26f, 0.52f to 0.22f)
        for ((tx, ty) in tips) {
            val path = Path()
            path.moveTo(cx, h * 0.52f)
            path.quadTo(cx, h * 0.34f, w * tx, h * ty)
            canvas.drawPath(path, twig)
            canvas.drawCircle(w * tx, h * ty, h * 0.022f, bud)
        }
        val shape = Path().apply {
            moveTo(cx - w * 0.09f, h * 0.46f)
            lineTo(cx + w * 0.09f, h * 0.46f)
            cubicTo(cx + w * 0.07f, h * 0.58f, cx + w * 0.34f, h * 0.62f, cx + w * 0.32f, h * 0.78f)
            cubicTo(cx + w * 0.31f, h * 0.90f, cx + w * 0.22f, h * 0.97f, cx + w * 0.17f, h - 4f)
            lineTo(cx - w * 0.17f, h - 4f)
            cubicTo(cx - w * 0.22f, h * 0.97f, cx - w * 0.31f, h * 0.90f, cx - w * 0.32f, h * 0.78f)
            cubicTo(cx - w * 0.34f, h * 0.62f, cx - w * 0.07f, h * 0.58f, cx - w * 0.09f, h * 0.46f)
            close()
        }
        canvas.drawPath(shape, body(cx - w * 0.32f, cx + w * 0.32f, c(0xFF5F7C86), c(0xFF2F454E)))
        val glint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x40FFFFFF }
        canvas.drawOval(RectF(cx - w * 0.22f, h * 0.68f, cx - w * 0.13f, h * 0.84f), glint)
        return bitmap
    }

    /** Tres libros acostados. */
    private fun stack(h: Int, c: (Long) -> Int): Bitmap {
        val w = (h * 2.1f).toInt()
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        shadow(canvas, w / 2f, h - 3f, w * 0.5f)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val each = (h - 4f) / 3f
        val books = arrayOf(
            Triple(0.00f, 0.96f, 0xFF344F68), Triple(0.07f, 0.98f, 0xFF8F3830), Triple(0.13f, 0.86f, 0xFF7E7358),
        )
        books.forEachIndexed { i, (from, to, color) ->
            val bottom = h - 4f - i * each
            paint.color = c(color)
            canvas.drawRoundRect(RectF(w * from, bottom - each + 1f, w * to, bottom), 3f, 3f, paint)
            paint.color = c(0xFFE9DFC8) // canto de las hojas
            canvas.drawRect(w * to - w * 0.07f, bottom - each * 0.80f, w * to - 2f, bottom - each * 0.18f, paint)
            paint.color = 0x70EBD7AE
            canvas.drawRect(w * from + w * 0.08f, bottom - each + 2f, w * from + w * 0.10f, bottom - 1f, paint)
        }
        return bitmap
    }
}
