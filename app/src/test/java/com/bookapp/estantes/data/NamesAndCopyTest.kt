package com.bookapp.estantes.data

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class NamesAndCopyTest {
    @Test fun quitaRutas() {
        assertEquals("passwd", Names.sanitizeFileName("../../etc/passwd"))
        assertEquals("a.pdf", Names.sanitizeFileName("C:\\x\\a.pdf"))
        assertEquals("libro", Names.sanitizeFileName(".."))
        assertEquals("libro", Names.sanitizeFileName(null))
    }

    @Test fun quitaControlYAcota() {
        assertEquals("ab c.epub", Names.sanitizeFileName("a\u0000\u202Eb\nc.epub"))
        val long = Names.sanitizeFileName("x".repeat(500) + ".pdf")
        assertTrue(long.length <= 150 && long.endsWith(".pdf"))
    }

    @Test fun tituloDesdeNombre() {
        assertEquals("El arte de la guerra", Names.titleFromFileName("El_arte_de_la_guerra.PDF"))
        assertEquals("Sin título", Names.titleFromFileName("___.pdf"))
    }

    @Test fun copiaRespetaLimites() {
        val data = ByteArray(100)
        assertEquals(100L, FileCopy.copy(ByteArrayInputStream(data), ByteArrayOutputStream(), { 10L }, 100, 1))
        assertThrows(ImportException::class.java) {
            FileCopy.copy(ByteArrayInputStream(data), ByteArrayOutputStream(), { 10L }, 99, 1)
        }
        assertThrows(ImportException::class.java) {
            FileCopy.copy(ByteArrayInputStream(data), ByteArrayOutputStream(), { 0L }, 100, 1)
        }
    }

    @Test fun tamanosDeTapa() {
        assertEquals(4, FileCopy.sampleSize(1000, 1500, 240, 360))
        assertEquals(240 to 360, FileCopy.fit(480, 720, 240, 360))
        assertEquals(100 to 100, FileCopy.fit(100, 100, 240, 360))
    }
}
