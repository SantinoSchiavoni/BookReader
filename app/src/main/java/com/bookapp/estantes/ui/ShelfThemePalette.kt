package com.bookapp.estantes.ui

import android.graphics.Color

/**
 * Paleta inmutable para la escena de estantes y pantallas auxiliares.
 * Centraliza el modo Claro (luz de ventana) y el modo Cálido (lámpara nocturna)
 * para evitar ramas condicionales dispersas durante el dibujo.
 */
data class ShelfThemePalette(
    val mode: LightingMode,
    val wallTop: Int,
    val wallMid: Int,
    val wallBottom: Int,
    val wallGrainLight: Int,
    val wallGrainDark: Int,
    val windowLightBright: Int,
    val windowLightSoft: Int,
    val leafShadowColor: Int,
    val baseboardTop: Int,
    val baseboardBody: Int,
    val floorTop: Int,
    val floorMid: Int,
    val floorBottom: Int,
    val floorSeam: Int,
    val floorGrain: Int,
    val floorSunWash: Int,
    val cabinetOuterLight: Int,
    val cabinetOuterMid: Int,
    val cabinetOuterShade: Int,
    val cabinetCorniceTop: Int,
    val cabinetBevelDark: Int,
    val cabinetDistressWood: Int,
    val cabinetInteriorTop: Int,
    val cabinetInteriorBottom: Int,
    val cabinetBeadboardLine: Int,
    val cabinetShelfLedge: Int,
    val cabinetShelfFace: Int,
    val cabinetShadowColor: Int,
    val titleCream: Int,
    val titleShadow: Int,
    val subtitleCream: Int,
    val topBarScrim: Int,
    val iconTint: Int,
    val lampActiveTint: Int,
    val listBackground: Int,
    val listCardBackground: Int,
    val listCardBorder: Int,
    val listTextPrimary: Int,
    val listTextSecondary: Int,
    val scrollTrack: Int,
    val scrollThumb: Int,
    val spineColors: IntArray,
    val spineTextColor: Int,
    val spineAccentGold: Int,
) {
    companion object {
        // Verdes bosque/oliva, rojos carmesí/terracota, ocres/mostaza y azules pizarra/petróleo.
        private val SPINES_DAYLIGHT = intArrayOf(
            0xFF3E5F47.toInt(), // Verde bosque
            0xFF567054.toInt(), // Verde salvia oscuro
            0xFF2F4F44.toInt(), // Verde pino profundo
            0xFF8F3830.toInt(), // Rojo borgoña cálido
            0xFFA64B3A.toInt(), // Terracota
            0xFF7B2F2D.toInt(), // Carmesí oscuro
            0xFFC49246.toInt(), // Ocre dorado
            0xFFB57F39.toInt(), // Mostaza tostado
            0xFF9F7A43.toInt(), // Bronce ocre
            0xFF344F68.toInt(), // Azul marino apagado
            0xFF436175.toInt(), // Azul pizarra
            0xFF2B4655.toInt(), // Azul petróleo
            0xFF6B5A45.toInt(), // Cuero avellana
            0xFF5E4352.toInt(), // Ciruela envejecido
        )

        private val SPINES_WARM = intArrayOf(
            0xFF34503B.toInt(),
            0xFF495F47.toInt(),
            0xFF284239.toInt(),
            0xFF7E3129.toInt(),
            0xFF934233.toInt(),
            0xFF6B2826.toInt(),
            0xFFB2823D.toInt(),
            0xFFA06F30.toInt(),
            0xFF8D6B39.toInt(),
            0xFF2D4358.toInt(),
            0xFF395264.toInt(),
            0xFF243B48.toInt(),
            0xFF5C4D3B.toInt(),
            0xFF503945.toInt(),
        )

        val DAYLIGHT = ShelfThemePalette(
            mode = LightingMode.DAYLIGHT,
            wallTop = 0xFF8F857A.toInt(),
            wallMid = 0xFF7C7268.toInt(),
            wallBottom = 0xFF655C53.toInt(),
            wallGrainLight = 0x10FFFFFF,
            wallGrainDark = 0x102A231C,
            windowLightBright = 0x3CF8EFE0,
            windowLightSoft = 0x1EF5E8D0,
            leafShadowColor = 0x2A3A332B,
            baseboardTop = 0xFF5D5248.toInt(),
            baseboardBody = 0xFF443931.toInt(),
            floorTop = 0xFF3C2D23.toInt(),
            floorMid = 0xFF31241C.toInt(),
            floorBottom = 0xFF241A14.toInt(),
            floorSeam = 0x66160F0B,
            floorGrain = 0x1C594435,
            floorSunWash = 0x20EAD8B8,
            cabinetOuterLight = 0xFFEEE8DC.toInt(),
            cabinetOuterMid = 0xFFE2DBD0.toInt(),
            cabinetOuterShade = 0xFFCEC5B7.toInt(),
            cabinetCorniceTop = 0xFFF5F0E6.toInt(),
            cabinetBevelDark = 0xFFA59B8C.toInt(),
            cabinetDistressWood = 0x4A8C7D6B,
            cabinetInteriorTop = 0xFF6E6357.toInt(),
            cabinetInteriorBottom = 0xFF8E8376.toInt(),
            cabinetBeadboardLine = 0x22665D52,
            cabinetShelfLedge = 0xFFD9D1C4.toInt(),
            cabinetShelfFace = 0xFFEAE3D6.toInt(),
            cabinetShadowColor = 0x521E1610,
            titleCream = 0xFFF6F0E5.toInt(),
            titleShadow = 0x58231B15,
            subtitleCream = 0xD8EFE7DA.toInt(),
            topBarScrim = 0x52211B16,
            iconTint = 0xFFF7F2E9.toInt(),
            lampActiveTint = 0xFFF7F2E9.toInt(),
            listBackground = 0xFF312A24.toInt(),
            listCardBackground = 0xFF3D342D.toInt(),
            listCardBorder = 0xFF53483F.toInt(),
            listTextPrimary = 0xFFF5EFE4.toInt(),
            listTextSecondary = 0xFFC8BFB2.toInt(),
            scrollTrack = 0x33F5EFE4,
            scrollThumb = 0x99F5EFE4.toInt(),
            spineColors = SPINES_DAYLIGHT,
            spineTextColor = 0xFFF4ECDE.toInt(),
            spineAccentGold = 0xA8EBD7AE.toInt(),
        )

        val WARM = ShelfThemePalette(
            mode = LightingMode.WARM,
            wallTop = 0xFF54483D.toInt(),
            wallMid = 0xFF433930.toInt(),
            wallBottom = 0xFF322A23.toInt(),
            wallGrainLight = 0x0EFCE6C2,
            wallGrainDark = 0x1619120D,
            windowLightBright = 0x3CF2B96E,
            windowLightSoft = 0x1EE5A352,
            leafShadowColor = 0x301B140E,
            baseboardTop = 0xFF3E332B.toInt(),
            baseboardBody = 0xFF2D241E.toInt(),
            floorTop = 0xFF2B1F18.toInt(),
            floorMid = 0xFF221812.toInt(),
            floorBottom = 0xFF17100C.toInt(),
            floorSeam = 0x770E0906,
            floorGrain = 0x1A4B372A,
            floorSunWash = 0x26EBB368,
            cabinetOuterLight = 0xFFD9CDBA.toInt(),
            cabinetOuterMid = 0xFFCBBFA9.toInt(),
            cabinetOuterShade = 0xFFB3A58E.toInt(),
            cabinetCorniceTop = 0xFFE5D9C4.toInt(),
            cabinetBevelDark = 0xFF877A68.toInt(),
            cabinetDistressWood = 0x556D5D4B,
            cabinetInteriorTop = 0xFF4F4438.toInt(),
            cabinetInteriorBottom = 0xFF6D6050.toInt(),
            cabinetBeadboardLine = 0x28473D33,
            cabinetShelfLedge = 0xFFC0B39E.toInt(),
            cabinetShelfFace = 0xFFD5C8B3.toInt(),
            cabinetShadowColor = 0x6A120C08,
            titleCream = 0xFFF6E9D2.toInt(),
            titleShadow = 0x72150E09,
            subtitleCream = 0xD2E8D8BE.toInt(),
            topBarScrim = 0x6616100B,
            iconTint = 0xFFF6E9D2.toInt(),
            lampActiveTint = 0xFFF0BE71.toInt(),
            listBackground = 0xFF231C17.toInt(),
            listCardBackground = 0xFF2F2620.toInt(),
            listCardBorder = 0xFF473B32.toInt(),
            listTextPrimary = 0xFFF6E9D2.toInt(),
            listTextSecondary = 0xFFC6B69F.toInt(),
            scrollTrack = 0x2EF6E9D2,
            scrollThumb = 0x99EBB86C.toInt(),
            spineColors = SPINES_WARM,
            spineTextColor = 0xFFF5E9D3.toInt(),
            spineAccentGold = 0xB8E6C484.toInt(),
        )

        fun forMode(mode: LightingMode): ShelfThemePalette =
            if (mode == LightingMode.WARM) WARM else DAYLIGHT

        /** Aclara u oscurece un color sin asignar objetos adicionales. */
        fun shade(color: Int, factor: Float): Int {
            val a = Color.alpha(color)
            val r = (Color.red(color) * factor).toInt().coerceIn(0, 255)
            val g = (Color.green(color) * factor).toInt().coerceIn(0, 255)
            val b = (Color.blue(color) * factor).toInt().coerceIn(0, 255)
            return Color.argb(a, r, g, b)
        }
    }
}
