package com.bookapp.estantes.data

import java.io.File
import java.io.InputStream
import java.io.OutputStream

/** Copia acotada y detección de formato. Sin clases de Android. */
object FileCopy {
    const val MAX_BOOK_BYTES = 200L * 1024 * 1024
    /** Margen que siempre se deja libre en la tablet. */
    const val MIN_FREE_BYTES = 50L * 1024 * 1024
    const val NO_SPACE = "No hay espacio suficiente en la tablet. Borrá algo y probá de nuevo."
    const val TOO_BIG = "El archivo supera el máximo de 200 MB."
    private const val SPACE_CHECK_EVERY = 1L * 1024 * 1024

    fun copy(
        input: InputStream,
        output: OutputStream,
        freeBytes: () -> Long,
        maxBytes: Long = MAX_BOOK_BYTES,
        minFree: Long = MIN_FREE_BYTES,
    ): Long {
        val buffer = ByteArray(32 * 1024)
        var total = 0L
        var nextCheck = 0L
        while (true) {
            if (total >= nextCheck) {
                if (freeBytes() < minFree) throw ImportException(NO_SPACE)
                nextCheck = total + SPACE_CHECK_EVERY
            }
            val n = input.read(buffer)
            if (n < 0) return total
            total += n
            if (total > maxBytes) throw ImportException(TOO_BIG)
            output.write(buffer, 0, n)
        }
    }

    /** Se decide por el contenido, no por la extensión. Un ZIP es solo candidato a EPUB. */
    fun sniff(file: File): BookFormat? {
        val head = ByteArray(1024)
        var size = 0
        file.inputStream().use {
            while (size < head.size) {
                val n = it.read(head, size, head.size - size)
                if (n < 0) break
                size += n
            }
        }
        if (size >= 4 && head[0] == 'P'.code.toByte() && head[1] == 'K'.code.toByte() &&
            head[2] == 3.toByte() && head[3] == 4.toByte()
        ) return BookFormat.EPUB
        // El encabezado PDF puede venir precedido por algo de basura.
        return if (String(head, 0, size, Charsets.ISO_8859_1).contains("%PDF-")) BookFormat.PDF else null
    }

    /** Mayor potencia de 2 que deja la imagen todavía igual o más grande que el destino. */
    fun sampleSize(width: Int, height: Int, maxWidth: Int, maxHeight: Int): Int {
        var sample = 1
        while (width / (sample * 2) >= maxWidth || height / (sample * 2) >= maxHeight) sample *= 2
        return sample
    }

    /** Tamaño que entra en el máximo manteniendo proporción, sin agrandar. */
    fun fit(width: Int, height: Int, maxWidth: Int, maxHeight: Int): Pair<Int, Int> {
        val scale = minOf(1f, maxWidth.toFloat() / width, maxHeight.toFloat() / height)
        return maxOf(1, (width * scale).toInt()) to maxOf(1, (height * scale).toInt())
    }
}
