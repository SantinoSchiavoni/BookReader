package com.bookapp.estantes.data

import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class EpubParserTest {
    @get:Rule val folder = TemporaryFolder()

    private val container = """<?xml version="1.0"?>
        <container xmlns="urn:oasis:names:tc:opendocument:xmlns:container" version="1.0">
          <rootfiles><rootfile full-path="OEBPS/content.opf"/></rootfiles>
        </container>"""

    private fun parse(opf: String): EpubInfo {
        val file = folder.newFile()
        ZipOutputStream(file.outputStream()).use { zip ->
            for ((name, text) in listOf("META-INF/container.xml" to container, "OEBPS/content.opf" to opf)) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(text.toByteArray())
                zip.closeEntry()
            }
        }
        return ZipFile(file).use { EpubParser.parse(it) }
    }

    private fun opf(metadata: String, manifest: String) = """<?xml version="1.0" encoding="utf-8"?>
        <package xmlns="http://www.idpf.org/2007/opf" version="2.0">
          <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">$metadata</metadata>
          <manifest>$manifest<item id="c1" href="Text/cap%201.xhtml" media-type="application/xhtml+xml"/></manifest>
          <spine><itemref idref="c1"/></spine>
        </package>"""

    @Test fun leeMetadatosYTapaEpub2() {
        val info = parse(
            opf(
                "<dc:title> La  Odisea </dc:title><dc:creator>Homero</dc:creator><meta name=\"cover\" content=\"img\"/>",
                "<item id=\"img\" href=\"Images/t.jpg\" media-type=\"image/jpeg\"/>",
            )
        )
        assertEquals("La Odisea", info.title)
        assertEquals("Homero", info.author)
        assertEquals("OEBPS/Images/t.jpg", info.coverPath)
        assertEquals(listOf("OEBPS/Text/cap 1.xhtml"), info.spine)
    }

    @Test fun tapaEpub3YSinAutor() {
        val info = parse(opf("", "<item id=\"x\" href=\"../p.png\" media-type=\"image/png\" properties=\"cover-image\"/>"))
        assertEquals("p.png", info.coverPath)
        assertNull(info.title)
        assertNull(info.author)
    }

    @Test fun noSeSaleDeLaRaiz() {
        assertNull(EpubParser.resolvePath("OEBPS", "../../x"))
        assertNull(EpubParser.resolvePath("", "%2E%2E/x"))
        assertNull(EpubParser.resolvePath("", "http://ejemplo.com/a.jpg"))
        assertEquals("a/b.html", EpubParser.resolvePath("a", "./b.html#ancla"))
    }

    @Test fun rechazaEntidades() {
        val bomb = "<?xml version=\"1.0\"?><!DOCTYPE p [<!ENTITY a \"aaaa\">]><package/>"
        assertThrows(IOException::class.java) { parse(bomb) }
    }

    @Test fun rechazaEntradaGigante() {
        assertThrows(IOException::class.java) { parse(" ".repeat(3 * 1024 * 1024)) }
    }
}
