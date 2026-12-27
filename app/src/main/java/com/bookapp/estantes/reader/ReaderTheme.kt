package com.bookapp.estantes.reader

import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter

/** Modos de lectura. PAPER imita papel beige y recorta casi todo el azul de la pantalla. */
internal enum class ReaderTheme(val label: String) {
    DAY("Día"), PAPER("Papel"), NIGHT("Noche");

    fun next(): ReaderTheme = values()[(ordinal + 1) % values().size]

    /** Fondo de la página, ya con el tinte del modo. */
    val paper: Int
        get() = when (this) {
            DAY -> Color.rgb(0xFA, 0xF6, 0xEE)
            PAPER -> Color.rgb(0xEB, 0xD3, 0x9E)
            NIGHT -> Color.rgb(0x12, 0x12, 0x12)
        }

    /** Color alrededor de una página de PDF. */
    val surround: Int
        get() = when (this) {
            DAY -> Color.WHITE
            PAPER -> Color.rgb(235, 209, 148)
            NIGHT -> Color.rgb(19, 19, 19) // igual al blanco de la página ya invertido
        }

    /** Filtro para las páginas de PDF, que vienen como imagen. */
    fun pdfFilter(): ColorMatrixColorFilter? = when (this) {
        DAY -> null
        // Multiplica cada canal: el blanco queda beige (235, 209, 148) y el negro sigue negro.
        PAPER -> ColorMatrixColorFilter(
            ColorMatrix().apply { setScale(0.92f, 0.82f, 0.58f, 1f) },
        )
        NIGHT -> ColorMatrixColorFilter(
            ColorMatrix(
                floatArrayOf(
                    -0.75f, 0f, 0f, 0f, 210f,
                    0f, -0.75f, 0f, 0f, 210f,
                    0f, 0f, -0.75f, 0f, 210f,
                    0f, 0f, 0f, 1f, 0f,
                ),
            ),
        )
    }
}
