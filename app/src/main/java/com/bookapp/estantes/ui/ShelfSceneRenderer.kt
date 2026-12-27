package com.bookapp.estantes.ui

import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Métricas normalizadas en píxeles de la escena pre-renderizada.
 * Garantizan alineación exacta entre el bitmap de la biblioteca y los lomos de los libros.
 */
data class CabinetMetrics(
    val viewportWidth: Int,
    val viewportHeight: Int,
    val floorY: Float,
    val cabinetWidth: Int,
    val cabinetHeight: Int,
    val cabinetTopY: Float,
    val shadowPadLeft: Int,
    val shadowPadTop: Int,
    val shadowPadRight: Int,
    val shadowPadBottom: Int,
    val bayInnerLeft: Float,
    val bayInnerRight: Float,
    val upperBayTop: Float,
    val upperBayFloor: Float,
    val lowerBayTop: Float,
    val lowerBayFloor: Float,
    val sliceLeftEnd: Int,
    val sliceRightStart: Int,
    val titleBaselineY: Float,
    val subtitleBaselineY: Float,
    val titleTextSize: Float,
    val subtitleTextSize: Float,
    val shelfGap: Float,
    val sideMargin: Float,
    /** En vertical, los estantes van en grilla de 2×2 por pantalla. */
    val grid: Boolean = false,
    /** Distancia vertical entre filas de la grilla. */
    val rowPitch: Float = 0f,
) {
    val rows: Int get() = if (grid) 2 else 1
    val bayInnerWidth: Float get() = bayInnerRight - bayInnerLeft
    val upperBayHeight: Float get() = upperBayFloor - upperBayTop
    val lowerBayHeight: Float get() = lowerBayFloor - lowerBayTop
}

/**
 * Conjunto de bitmaps pre-renderizados para la vista de estantes.
 * [wallBitmap] y [floorTileBitmap] usan RGB_565 para cuidar la RAM en dispositivos de 2 GB.
 */
class PreRenderedScene(
    val metrics: CabinetMetrics,
    val wallBitmap: Bitmap,
    val floorTileBitmap: Bitmap,
    val cabinetBitmap: Bitmap,
) {
    fun recycle() {
        if (!wallBitmap.isRecycled) wallBitmap.recycle()
        if (!floorTileBitmap.isRecycled) floorTileBitmap.recycle()
        if (!cabinetBitmap.isRecycled) cabinetBitmap.recycle()
    }
}

/**
 * Pre-renderiza la pared de estuco con luz de ventana diagonal y sombras de hojas,
 * el piso de madera oscura en mosaico horizontal y el mueble blanco envejecido de dos niveles.
 * Solo se ejecuta al cambiar tamaño de pantalla o modo de iluminación; nunca en onDraw.
 */
object ShelfSceneRenderer {

    private class Early(val width: Int, val height: Int, val mode: LightingMode, val task: FutureTask<PreRenderedScene>)

    private var early: Early? = null // solo hilo principal

    /** Al abrir la app, dibuja la escena en otro hilo mientras el principal arma la pantalla. */
    fun prepare(width: Int, height: Int, density: Float, palette: ShelfThemePalette) {
        if (width <= 0 || height <= 0 || early != null) return
        val task = FutureTask { render(width, height, density, palette) }
        early = Early(width, height, palette.mode, task)
        Thread(task, "escena").start()
    }

    /** La escena adelantada si coincide con lo pedido; si no, la dibuja ahora. */
    fun obtain(width: Int, height: Int, density: Float, palette: ShelfThemePalette): PreRenderedScene {
        val ready = early
        early = null
        if (ready != null && ready.width == width && ready.height == height && ready.mode == palette.mode) {
            try {
                return ready.task.get()
            } catch (e: ExecutionException) {
                // Se intenta de nuevo acá abajo.
            }
        }
        return render(width, height, density, palette)
    }

    fun render(width: Int, height: Int, density: Float, palette: ShelfThemePalette): PreRenderedScene {
        val safeW = max(320, width)
        val safeH = max(320, height)
        val metrics = computeMetrics(safeW, safeH, density)
        val wallHeight = if (metrics.grid) safeH else metrics.floorY.roundToInt().coerceAtLeast(1)
        val wallBitmap = renderWall(safeW, wallHeight, density, palette)
        val floorHeight = if (metrics.grid) {
            (metrics.rowPitch * 0.07f).roundToInt().coerceAtLeast(24)
        } else {
            (safeH - metrics.floorY.roundToInt()).coerceAtLeast(24)
        }
        val floorTileWidth = (360f * density).roundToInt().coerceIn(256, 640)
        val floorTileBitmap = renderFloorTile(floorTileWidth, floorHeight, density, palette)
        val cabinetBitmap = renderCabinet(metrics, density, palette)
        return PreRenderedScene(metrics, wallBitmap, floorTileBitmap, cabinetBitmap)
    }

    fun computeMetrics(width: Int, height: Int, density: Float): CabinetMetrics {
        if (width < height) return gridMetrics(width, height, density)
        val isLandscape = true
        val floorY = height * (if (isLandscape) 0.825f else 0.845f)

        val topBarSpace = max(48f * density, height * 0.085f)
        val titleSize = (height * (if (isLandscape) 0.068f else 0.048f))
            .coerceIn(22f * density, 46f * density)
        val subtitleSize = (titleSize * 0.34f).coerceIn(11f * density, 15.5f * density)

        val titleBaselineY = topBarSpace + titleSize * 1.15f
        val subtitleBaselineY = titleBaselineY + subtitleSize * 1.55f

        val cabinetTopY = subtitleBaselineY + height * 0.032f
        val cabinetBottomOnFloorY = floorY + height * 0.038f
        val cabinetHeight = (cabinetBottomOnFloorY - cabinetTopY).roundToInt().coerceAtLeast(160)

        // En landscape (~1280x800), apuntamos a que entren 4 bibliotecas completas y equilibradas.
        val targetVisibleCabinets = if (isLandscape) 4f else 1.75f
        val sideMargin = (width * (if (isLandscape) 0.032f else 0.055f)).coerceAtLeast(14f * density)
        val shelfGap = (width * (if (isLandscape) 0.022f else 0.04f)).coerceIn(14f * density, 32f * density)
        val availableW = width - sideMargin * 2f - shelfGap * (targetVisibleCabinets - 1f)
        val idealW = (availableW / targetVisibleCabinets).roundToInt()
        val aspectClampedW = idealW.coerceIn(
            (cabinetHeight * 0.50f).roundToInt(),
            (cabinetHeight * 0.72f).roundToInt(),
        )
        val cabinetWidth = max(140, aspectClampedW)

        return metricsFor(
            width, height, density, floorY, cabinetWidth, cabinetHeight, cabinetTopY,
            titleBaselineY, subtitleBaselineY, titleSize, subtitleSize, shelfGap, sideMargin,
        )
    }

    /** Dos columnas y dos filas: cuatro bibliotecas completas sin desplazar. */
    private fun gridMetrics(width: Int, height: Int, density: Float): CabinetMetrics {
        val topBar = 64f * density
        val rowPitch = (height - topBar - 12f * density) / 2f
        val titleSize = (rowPitch * 0.072f).coerceIn(22f * density, 44f * density)
        val subtitleSize = (titleSize * 0.36f).coerceIn(12f * density, 15.5f * density)
        val titleBaselineY = topBar + titleSize
        val subtitleBaselineY = titleBaselineY + subtitleSize * 1.5f
        val cabinetTopY = subtitleBaselineY + 10f * density
        val floorY = topBar + rowPitch - rowPitch * 0.07f
        val cabinetHeight = (floorY + rowPitch * 0.025f - cabinetTopY).roundToInt().coerceAtLeast(160)
        val sideMargin = width * 0.05f
        val shelfGap = width * 0.06f
        val columnW = ((width - sideMargin * 2f - shelfGap) / 2f).roundToInt()
        val cabinetWidth = min(columnW, (cabinetHeight * 0.80f).roundToInt()).coerceAtLeast(140)
        val margin = (width - cabinetWidth * 2 - shelfGap) / 2f
        return metricsFor(
            width, height, density, floorY, cabinetWidth, cabinetHeight, cabinetTopY,
            titleBaselineY, subtitleBaselineY, titleSize, subtitleSize, shelfGap, margin,
        ).copy(grid = true, rowPitch = rowPitch)
    }

    private fun metricsFor(
        width: Int,
        height: Int,
        density: Float,
        floorY: Float,
        cabinetWidth: Int,
        cabinetHeight: Int,
        cabinetTopY: Float,
        titleBaselineY: Float,
        subtitleBaselineY: Float,
        titleSize: Float,
        subtitleSize: Float,
        shelfGap: Float,
        sideMargin: Float,
    ): CabinetMetrics {
        val shadowPadLeft = (4f * density).roundToInt()
        val shadowPadTop = (4f * density).roundToInt()
        val shadowPadRight = (18f * density).roundToInt()
        val shadowPadBottom = (16f * density).roundToInt()

        val sideFrame = cabinetWidth * 0.072f
        val corniceH = cabinetHeight * 0.064f
        val plinthH = cabinetHeight * 0.072f
        val midShelfH = cabinetHeight * 0.052f

        val innerTop = corniceH + cabinetHeight * 0.012f
        val innerBottom = cabinetHeight - plinthH
        val availableBayH = innerBottom - innerTop - midShelfH
        val upperH = availableBayH * 0.495f

        val upperBayTop = innerTop + cabinetHeight * 0.012f
        val upperBayFloor = innerTop + upperH
        val lowerBayTop = upperBayFloor + midShelfH + cabinetHeight * 0.012f
        val lowerBayFloor = innerBottom

        val bayInnerLeft = sideFrame + cabinetWidth * 0.018f
        val bayInnerRight = cabinetWidth - sideFrame - cabinetWidth * 0.018f

        val sliceLeftEnd = shadowPadLeft + (sideFrame * 1.45f).roundToInt()
        val sliceRightStart = shadowPadLeft + cabinetWidth - (sideFrame * 1.45f).roundToInt()

        return CabinetMetrics(
            viewportWidth = width,
            viewportHeight = height,
            floorY = floorY,
            cabinetWidth = cabinetWidth,
            cabinetHeight = cabinetHeight,
            cabinetTopY = cabinetTopY,
            shadowPadLeft = shadowPadLeft,
            shadowPadTop = shadowPadTop,
            shadowPadRight = shadowPadRight,
            shadowPadBottom = shadowPadBottom,
            bayInnerLeft = bayInnerLeft,
            bayInnerRight = bayInnerRight,
            upperBayTop = upperBayTop,
            upperBayFloor = upperBayFloor,
            lowerBayTop = lowerBayTop,
            lowerBayFloor = lowerBayFloor,
            sliceLeftEnd = sliceLeftEnd,
            sliceRightStart = sliceRightStart,
            titleBaselineY = titleBaselineY,
            subtitleBaselineY = subtitleBaselineY,
            titleTextSize = titleSize,
            subtitleTextSize = subtitleSize,
            shelfGap = shelfGap,
            sideMargin = sideMargin,
        )
    }

    private fun renderWall(
        width: Int,
        height: Int,
        density: Float,
        palette: ShelfThemePalette,
    ): Bitmap {
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888) // en 16 bits la luz hace anillos
        val canvas = Canvas(bmp)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)

        // 1. Degradado base de pared gris topo cálido
        paint.shader = LinearGradient(
            0f, 0f, 0f, height.toFloat(),
            intArrayOf(palette.wallTop, palette.wallMid, palette.wallBottom),
            floatArrayOf(0f, 0.56f, 1f),
            Shader.TileMode.CLAMP,
        )
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
        paint.shader = null

        // Luz suave desde arriba y bordes apenas más oscuros: da profundidad sin manchas.
        val warm = palette.mode == LightingMode.WARM
        paint.shader = RadialGradient(
            width * 0.5f, height * 0.08f, max(width, height) * 0.75f,
            intArrayOf(if (warm) 0x48FFC477 else 0x38FFF1D6, if (warm) 0x18FFB866 else 0x12FFE9C4, 0x00000000),
            floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP,
        )
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
        paint.shader = RadialGradient(
            width * 0.5f, height * 0.45f, max(width, height) * 0.72f,
            intArrayOf(0x00140E0A, 0x00140E0A, 0x5A140E0A),
            floatArrayOf(0f, 0.58f, 1f), Shader.TileMode.CLAMP,
        )
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
        paint.shader = null

        // 6. Zócalo oscuro en la base de la pared
        val baseboardH = max(10f * density, height * 0.032f)
        val baseY = height - baseboardH
        paint.color = palette.baseboardBody
        canvas.drawRect(0f, baseY, width.toFloat(), height.toFloat(), paint)
        paint.color = palette.baseboardTop
        canvas.drawRect(0f, baseY, width.toFloat(), baseY + max(2f * density, baseboardH * 0.22f), paint)
        paint.color = 0x33120D09
        canvas.drawRect(0f, baseY - 2f * density, width.toFloat(), baseY, paint)

        return bmp
    }

    private fun renderFloorTile(
        width: Int,
        height: Int,
        density: Float,
        palette: ShelfThemePalette,
    ): Bitmap {
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.RGB_565)
        val canvas = Canvas(bmp)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)

        // Base de madera oscura con degradado de profundidad
        paint.shader = LinearGradient(
            0f, 0f, 0f, height.toFloat(),
            intArrayOf(palette.floorTop, palette.floorMid, palette.floorBottom),
            floatArrayOf(0f, 0.48f, 1f),
            Shader.TileMode.CLAMP,
        )
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
        paint.shader = null

        // Tablones horizontales con variación sutil de tono y juntas verticales alternadas
        val plankCount = 5
        var y = 0f
        var seed = 0x10C0FFEE5L
        fun nextRand(): Float {
            seed = seed * 6364136223846793005L + 1442695040888963407L
            return ((seed ushr 33) and 0x7FFFFFFFL).toFloat() / 0x7FFFFFFFL.toFloat()
        }

        val seamPaint = Paint().apply {
            color = palette.floorSeam
            strokeWidth = max(1f, 1.3f * density)
        }
        val grainPaint = Paint().apply {
            color = palette.floorGrain
            strokeWidth = max(1f, 1.0f * density)
        }

        for (row in 0 until plankCount) {
            val weight = 0.72f + row * 0.14f
            val totalWeight = plankCount * 0.72f + (plankCount * (plankCount - 1) * 0.5f) * 0.14f
            val plankH = height * (weight / totalWeight)
            val nextY = if (row == plankCount - 1) height.toFloat() else y + plankH

            // Tono leve alternado por tablón
            paint.color = if ((row and 1) == 0) 0x0CFFFFFF else 0x10000000
            canvas.drawRect(0f, y, width.toFloat(), nextY, paint)

            // Vetas longitudinales sutiles
            val grainLines = 4
            for (g in 0 until grainLines) {
                val gy = y + (nextY - y) * (0.18f + g * 0.21f + (nextRand() - 0.5f) * 0.06f)
                canvas.drawLine(0f, gy, width.toFloat(), gy, grainPaint)
            }

            // Junta horizontal entre tablones
            canvas.drawLine(0f, nextY, width.toFloat(), nextY, seamPaint)

            // Junta vertical desplazada (se repite limpio en mosaico)
            val jointX = ((row * 0.37f + 0.19f) % 1f) * width
            canvas.drawLine(jointX, y, jointX, nextY, seamPaint)

            y = nextY
        }

        // Sombra suave pegada al zócalo
        paint.shader = LinearGradient(
            0f, 0f, 0f, max(12f * density, height * 0.24f),
            intArrayOf(0x66100A07, 0x00100A07),
            floatArrayOf(0f, 1f),
            Shader.TileMode.CLAMP,
        )
        canvas.drawRect(0f, 0f, width.toFloat(), max(12f * density, height * 0.24f), paint)
        paint.shader = null

        return bmp
    }

    private fun renderCabinet(
        m: CabinetMetrics,
        density: Float,
        palette: ShelfThemePalette,
    ): Bitmap {
        val totalW = m.cabinetWidth + m.shadowPadLeft + m.shadowPadRight
        val totalH = m.cabinetHeight + m.shadowPadTop + m.shadowPadBottom
        val bmp = Bitmap.createBitmap(totalW, totalH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)

        val ox = m.shadowPadLeft.toFloat()
        val oy = m.shadowPadTop.toFloat()
        val cw = m.cabinetWidth.toFloat()
        val ch = m.cabinetHeight.toFloat()

        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val rect = RectF()

        // 1. Sombra proyectada en la pared hacia la derecha y en el piso debajo del mueble
        val wallShadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = palette.cabinetShadowColor
            maskFilter = BlurMaskFilter(9f * density, BlurMaskFilter.Blur.NORMAL)
        }
        rect.set(
            ox + 7f * density,
            oy + 5f * density,
            ox + cw + 11f * density,
            oy + ch + 5f * density,
        )
        canvas.drawRoundRect(rect, 3f * density, 3f * density, wallShadowPaint)

        // Sombra de contacto más oscura sobre el piso de madera
        val floorShadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x7A120B07
            maskFilter = BlurMaskFilter(6f * density, BlurMaskFilter.Blur.NORMAL)
        }
        rect.set(
            ox - 1f * density,
            oy + ch - 4f * density,
            ox + cw + 10f * density,
            oy + ch + 8f * density,
        )
        canvas.drawOval(rect, floorShadowPaint)

        // 2. Interior hundido (fondo de ambos estantes con beadboard vertical y oclusión ambiental)
        val innerLeft = ox + m.bayInnerLeft - cw * 0.018f
        val innerRight = ox + m.bayInnerRight + cw * 0.018f
        val innerTop = oy + m.upperBayTop - ch * 0.015f
        val innerBottom = oy + m.lowerBayFloor

        paint.shader = LinearGradient(
            innerLeft, innerTop, innerLeft, innerBottom,
            intArrayOf(palette.cabinetInteriorTop, palette.cabinetInteriorBottom),
            floatArrayOf(0f, 1f),
            Shader.TileMode.CLAMP,
        )
        canvas.drawRect(innerLeft, innerTop, innerRight, innerBottom, paint)
        paint.shader = null

        // Líneas sutiles de machimbre (beadboard) en el fondo del mueble
        val beadPaint = Paint().apply {
            color = palette.cabinetBeadboardLine
            strokeWidth = max(1f, 1f * density)
        }
        val plankStep = max(14f * density, (innerRight - innerLeft) / 9f)
        var bx = innerLeft + plankStep
        while (bx < innerRight - 4f) {
            canvas.drawLine(bx, innerTop, bx, innerBottom, beadPaint)
            bx += plankStep
        }

        // Oclusión ambiental dentro de cada nicho (techo, lateral izquierdo e interior derecho)
        drawBayInnerShadow(canvas, innerLeft, oy + m.upperBayTop - ch * 0.012f, innerRight, oy + m.upperBayFloor, density)
        drawBayInnerShadow(canvas, innerLeft, oy + m.lowerBayTop - ch * 0.012f, innerRight, oy + m.lowerBayFloor, density)

        drawLedStrip(canvas, innerLeft, innerRight, oy + m.upperBayTop - ch * 0.012f, m.upperBayHeight, density, palette)

        // 3. Estante intermedio (repisa con perspectiva superior + canto frontal + sombra inferior)
        val midShelfTop = oy + m.upperBayFloor
        val midShelfBottom = oy + m.lowerBayTop - ch * 0.012f
        val ledgeH = (midShelfBottom - midShelfTop) * 0.34f

        paint.color = palette.cabinetShelfLedge
        canvas.drawRect(innerLeft, midShelfTop, innerRight, midShelfTop + ledgeH, paint)
        paint.color = palette.cabinetShelfFace
        canvas.drawRect(innerLeft, midShelfTop + ledgeH, innerRight, midShelfBottom, paint)
        // Borde superior iluminado y línea inferior marcada
        paint.color = palette.cabinetCorniceTop
        canvas.drawRect(innerLeft, midShelfTop + ledgeH, innerRight, midShelfTop + ledgeH + max(1f, density), paint)
        paint.color = palette.cabinetBevelDark
        canvas.drawRect(innerLeft, midShelfBottom - max(1f, density), innerRight, midShelfBottom, paint)

        drawLedStrip(canvas, innerLeft, innerRight, midShelfBottom, m.upperBayHeight, density, palette)

        // 4. Laterales izquierdo y derecho del mueble (madera pintada blanco envejecido)
        val sideFrame = innerLeft - ox
        val corniceH = ch * 0.064f
        val plinthTop = oy + m.lowerBayFloor

        // Lateral izquierdo
        paint.shader = LinearGradient(
            ox, oy, ox + sideFrame, oy,
            intArrayOf(palette.cabinetOuterLight, palette.cabinetOuterMid, palette.cabinetOuterShade),
            floatArrayOf(0f, 0.65f, 1f),
            Shader.TileMode.CLAMP,
        )
        canvas.drawRect(ox, oy + corniceH * 0.7f, innerLeft, oy + ch, paint)

        // Lateral derecho
        paint.shader = LinearGradient(
            innerRight, oy, ox + cw, oy,
            intArrayOf(palette.cabinetOuterLight, palette.cabinetOuterMid, palette.cabinetOuterShade),
            floatArrayOf(0f, 0.55f, 1f),
            Shader.TileMode.CLAMP,
        )
        canvas.drawRect(innerRight, oy + corniceH * 0.7f, ox + cw, oy + ch, paint)
        paint.shader = null

        // 5. Zócalo / base inferior con pequeño recorte de patas
        val plinthH = oy + ch - plinthTop
        val footW = max(sideFrame * 1.35f, cw * 0.11f)
        val cutoutH = plinthH * 0.24f

        paint.color = palette.cabinetShelfLedge
        canvas.drawRect(innerLeft, plinthTop - ch * 0.008f, innerRight, plinthTop + plinthH * 0.18f, paint)

        paint.shader = LinearGradient(
            ox, plinthTop, ox, oy + ch,
            intArrayOf(palette.cabinetOuterLight, palette.cabinetOuterMid, palette.cabinetOuterShade),
            floatArrayOf(0f, 0.55f, 1f),
            Shader.TileMode.CLAMP,
        )
        val plinthPath = Path().apply {
            moveTo(ox - 1.5f * density, plinthTop + plinthH * 0.14f)
            lineTo(ox + cw + 1.5f * density, plinthTop + plinthH * 0.14f)
            lineTo(ox + cw + 1.5f * density, oy + ch)
            lineTo(ox + cw - footW, oy + ch)
            lineTo(ox + cw - footW - 3f * density, oy + ch - cutoutH)
            lineTo(ox + footW + 3f * density, oy + ch - cutoutH)
            lineTo(ox + footW, oy + ch)
            lineTo(ox - 1.5f * density, oy + ch)
            close()
        }
        canvas.drawPath(plinthPath, paint)
        paint.shader = null

        // 6. Cornisa superior escalonada (moldura clásica)
        val overhang = 3.5f * density
        paint.color = palette.cabinetCorniceTop
        rect.set(ox - overhang, oy, ox + cw + overhang, oy + corniceH * 0.44f)
        canvas.drawRoundRect(rect, 1.5f * density, 1.5f * density, paint)

        paint.shader = LinearGradient(
            ox, oy + corniceH * 0.42f, ox, oy + corniceH * 1.04f,
            intArrayOf(palette.cabinetOuterLight, palette.cabinetOuterMid, palette.cabinetOuterShade),
            floatArrayOf(0f, 0.6f, 1f),
            Shader.TileMode.CLAMP,
        )
        canvas.drawRect(ox - overhang * 0.55f, oy + corniceH * 0.42f, ox + cw + overhang * 0.55f, oy + corniceH * 0.80f, paint)
        canvas.drawRect(ox, oy + corniceH * 0.78f, ox + cw, oy + corniceH * 1.05f, paint)
        paint.shader = null

        // Líneas de biselado para dar relieve fino
        val bevelPaint = Paint().apply {
            color = palette.cabinetBevelDark
            strokeWidth = max(1f, 1f * density)
            style = Paint.Style.STROKE
        }
        canvas.drawLine(ox - overhang, oy + corniceH * 0.44f, ox + cw + overhang, oy + corniceH * 0.44f, bevelPaint)
        canvas.drawLine(ox, oy + corniceH * 1.05f, ox + cw, oy + corniceH * 1.05f, bevelPaint)
        canvas.drawLine(innerLeft, oy + corniceH * 1.05f, innerLeft, plinthTop, bevelPaint)
        canvas.drawLine(innerRight, oy + corniceH * 1.05f, innerRight, plinthTop, bevelPaint)

        // 7. Efecto sutil de pintura blanca envejecida (pátina y desgastes suaves en aristas)
        drawDistressedPatina(canvas, ox, oy, cw, ch, sideFrame, corniceH, plinthTop, density, palette)

        return bmp
    }

    /** La tira de luz queda escondida bajo la tabla: se ve la línea brillante y el halo sobre el fondo. */
    private fun drawLedStrip(
        canvas: Canvas,
        left: Float,
        right: Float,
        top: Float,
        bayHeight: Float,
        density: Float,
        palette: ShelfThemePalette,
    ) {
        val warm = palette.mode == LightingMode.WARM
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)
        paint.shader = LinearGradient(
            0f, top, 0f, top + bayHeight * 0.8f,
            intArrayOf(if (warm) 0xC8FFC873.toInt() else 0x9AFFE0A8.toInt(), if (warm) 0x50FFB45A else 0x38FFD291, 0x00FFC070),
            floatArrayOf(0f, 0.28f, 1f), Shader.TileMode.CLAMP,
        )
        canvas.drawRect(left, top, right, top + bayHeight * 0.8f, paint)
        paint.shader = null
        paint.color = if (warm) 0xFFFFE0A6.toInt() else 0xFFFFF0CF.toInt()
        canvas.drawRect(left + 4f * density, top, right - 4f * density, top + 2.2f * density, paint)
    }

    private fun drawBayInnerShadow(
        canvas: Canvas,
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        density: Float,
    ) {
        val paint = Paint()
        val topShadowH = min((bottom - top) * 0.34f, 34f * density)
        paint.shader = LinearGradient(
            left, top, left, top + topShadowH,
            intArrayOf(0x5A251E18, 0x1E251E18, 0x00251E18),
            floatArrayOf(0f, 0.45f, 1f),
            Shader.TileMode.CLAMP,
        )
        canvas.drawRect(left, top, right, top + topShadowH, paint)

        val sideShadowW = min((right - left) * 0.14f, 20f * density)
        paint.shader = LinearGradient(
            left, top, left + sideShadowW, top,
            intArrayOf(0x42251E18, 0x00251E18),
            floatArrayOf(0f, 1f),
            Shader.TileMode.CLAMP,
        )
        canvas.drawRect(left, top, left + sideShadowW, bottom, paint)

        paint.shader = LinearGradient(
            right, top, right - sideShadowW * 0.7f, top,
            intArrayOf(0x28251E18, 0x00251E18),
            floatArrayOf(0f, 1f),
            Shader.TileMode.CLAMP,
        )
        canvas.drawRect(right - sideShadowW * 0.7f, top, right, bottom, paint)
        paint.shader = null
    }

    private fun drawDistressedPatina(
        canvas: Canvas,
        ox: Float,
        oy: Float,
        cw: Float,
        ch: Float,
        sideFrame: Float,
        corniceH: Float,
        plinthTop: Float,
        density: Float,
        palette: ShelfThemePalette,
    ) {
        val wearPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = palette.cabinetDistressWood
            strokeCap = Paint.Cap.ROUND
            strokeWidth = max(1f, 1.25f * density)
        }
        // Trazos finos de desgaste vertical en los laterales y horizontal en cornisa/zócalo
        val leftX = ox + sideFrame * 0.25f
        val rightX = ox + cw - sideFrame * 0.25f
        canvas.drawLine(leftX, oy + corniceH * 1.4f, leftX, oy + corniceH * 1.4f + ch * 0.14f, wearPaint)
        canvas.drawLine(ox + sideFrame * 0.72f, oy + ch * 0.46f, ox + sideFrame * 0.72f, oy + ch * 0.62f, wearPaint)
        canvas.drawLine(rightX, oy + ch * 0.25f, rightX, oy + ch * 0.43f, wearPaint)
        canvas.drawLine(ox + cw - sideFrame * 0.7f, oy + ch * 0.68f, ox + cw - sideFrame * 0.7f, oy + ch * 0.84f, wearPaint)

        // Desgaste leve en bordes de la cornisa y zócalo
        canvas.drawLine(ox + cw * 0.12f, oy + corniceH * 0.44f, ox + cw * 0.29f, oy + corniceH * 0.44f, wearPaint)
        canvas.drawLine(ox + cw * 0.62f, oy + corniceH * 0.80f, ox + cw * 0.84f, oy + corniceH * 0.80f, wearPaint)
        canvas.drawLine(ox + cw * 0.18f, plinthTop + ch * 0.028f, ox + cw * 0.42f, plinthTop + ch * 0.028f, wearPaint)
        canvas.drawLine(ox + cw * 0.68f, plinthTop + ch * 0.044f, ox + cw * 0.88f, plinthTop + ch * 0.044f, wearPaint)
    }
}
