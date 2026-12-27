package com.bookapp.estantes.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class EpubParsingTest {
    @Test
    fun findsOpfInContainer() {
        val xml = "<container><rootfiles><rootfile full-path=\"OEBPS/content.opf\"/></rootfiles></container>"
        assertEquals("OEBPS/content.opf", EpubParsing.opfPath(xml))
    }

    @Test
    fun readsSpineInOrder() {
        val opf = """<opf:package><opf:manifest>
            <opf:item id="b" href="Text/dos%20b.xhtml" media-type="application/xhtml+xml"/>
            <opf:item href='Text/uno.xhtml' id='a' media-type='application/xhtml+xml' />
            <!-- <opf:item id="c" href="no.xhtml"/> -->
            </opf:manifest><opf:spine toc="ncx"><opf:itemref idref="a"/><opf:itemref idref="b"/>
            <opf:itemref idref="c"/></opf:spine></opf:package>"""
        val result = EpubParsing.parsePackage(opf, "OEBPS/content.opf")
        assertEquals(listOf("OEBPS/Text/uno.xhtml", "OEBPS/Text/dos b.xhtml"), result.spine)
    }

    @Test
    fun resolvesRelativePaths() {
        assertEquals("img/a+b.png", EpubParsing.resolve("OEBPS/content.opf", "../img/a+b.png#x"))
        assertNull(EpubParsing.resolve("content.opf", "../../etc/passwd"))
        assertNull(EpubParsing.resolve("content.opf", "https://example.com/x"))
        assertNull(EpubParsing.resolve("content.opf", "file:///sdcard/x"))
    }

    @Test
    fun decodesDeclaredCharset() {
        val bytes = "<?xml version=\"1.0\" encoding=\"ISO-8859-1\"?><p>año</p>".toByteArray(Charsets.ISO_8859_1)
        assertEquals("<p>año</p>", EpubParsing.decode(bytes))
    }

    @Test
    fun injectsStyleBeforeHeadEnd() {
        assertEquals(
            "<head><style type=\"text/css\">a{}</style></head>",
            EpubParsing.injectStyle("<head></head>", "a{}"),
        )
    }

    @org.junit.Test
    fun `el separador de fin de capitulo queda dentro del body`() {
        val html = EpubParsing.appendPageEnd("<html><body><p>a</p></body></html>")
        org.junit.Assert.assertTrue(html.indexOf("column-break-before") in 0 until html.indexOf("</body>"))
    }

    @org.junit.Test
    fun `lee el indice ncx con niveles y anclas`() {
        val ncx = "<ncx><navMap><navPoint><navLabel><text>Uno</text></navLabel><content src=\"a.xhtml\"/>" +
            "<navPoint><navLabel><text>Uno &amp; medio</text></navLabel><content src=\"a.xhtml#m\"/></navPoint>" +
            "</navPoint></navMap></ncx>"
        val toc = EpubParsing.parseNcx(ncx, "OEBPS/toc.ncx")
        org.junit.Assert.assertEquals(listOf("Uno", "Uno & medio"), toc.map { it.title })
        org.junit.Assert.assertEquals("OEBPS/a.xhtml", toc[1].path)
        org.junit.Assert.assertEquals("m", toc[1].fragment)
        org.junit.Assert.assertEquals(listOf(0, 1), toc.map { it.depth })
    }

    @org.junit.Test
    fun `lee el indice de navegacion epub 3`() {
        val nav = "<html><body><nav epub:type=\"toc\"><ol><li><a href=\"c1.xhtml\"><span>Intro</span></a>" +
            "<ol><li><a href=\"c1.xhtml#s\">Parte</a></li></ol></li></ol></nav></body></html>"
        val toc = EpubParsing.parseNav(nav, "OEBPS/nav.xhtml")
        org.junit.Assert.assertEquals(listOf("Intro", "Parte"), toc.map { it.title })
        org.junit.Assert.assertEquals(listOf(0, 1), toc.map { it.depth })
    }

    @Test
    fun toleratesOddOpfMarkup() {
        val opf = "<package><metadata><meta name=cover content=\"x\"/><title>a = b > c</title></metadata><manifest>" +
            "<item\n  id = 'a'\thref=\"a&amp;b.xhtml\" title=\"1 > 0\" media-type=\"text/html\"/>" +
            "<items id=\"z\" href=\"z.xhtml\"/><item id=\"n\" properties=\"scripted nav\" href=\"nav.xhtml\"></item>" +
            "</manifest><spine><itemref linear=\"no\" idref=\"a\"/><itemref idref=\"z\"/></spine></package>"
        val result = EpubParsing.parsePackage(opf, "content.opf")
        assertEquals(listOf("a&b.xhtml"), result.spine)
        assertEquals("text/html", result.items["a&b.xhtml"]?.mediaType)
        assertEquals("nav.xhtml", result.nav)
    }

    @Test
    fun defersOnlyKnownImages() {
        val html = "<p><img alt='a > b' src=\"i/a%20b.png\"/><img src='no.png'><img srcset='x' src='i/a b.png'/></p>"
        val out = EpubParsing.deferImages(html, "t/c.html") { if (it == "t/i/a b.png") intArrayOf(30, 20) else null }
        assertEquals(
            "<p><img alt='a > b' src=\"data:image/svg+xml,%3Csvg xmlns='http://www.w3.org/2000/svg' width='30' " +
                "height='20' viewBox='0 0 30 20'/%3E\" data-est-src=\"i/a%20b.png\"/>" +
                "<img src='no.png'><img srcset='x' src='i/a b.png'/></p>",
            out,
        )
        assertEquals("<p>nada</p>", EpubParsing.deferImages("<p>nada</p>", "c.html") { null })
    }

    @Test
    fun readsImageSizes() {
        fun size(vararg b: Int) = EpubParsing.imageSize(ByteArray(b.size) { b[it].toByte() }.inputStream())?.toList()
        assertEquals(
            listOf(600, 400),
            size(0x89, 0x50, 0x4E, 0x47, 13, 10, 26, 10, 0, 0, 0, 13, 0x49, 0x48, 0x44, 0x52, 0, 0, 2, 88, 0, 0, 1, 144),
        )
        assertEquals(listOf(258, 3), size(0x47, 0x49, 0x46, 0x38, 0x39, 0x61, 2, 1, 3, 0))
        assertEquals(
            listOf(600, 400),
            size(0xFF, 0xD8, 0xFF, 0xE0, 0, 4, 1, 1, 0xFF, 0xC0, 0, 17, 8, 1, 144, 2, 88),
        )
        // Con Exif puede venir girada: se deja como está.
        assertNull(size(0xFF, 0xD8, 0xFF, 0xE1, 0, 4, 1, 1, 0xFF, 0xC0, 0, 17, 8, 1, 144, 2, 88))
        assertNull(size(0x52, 0x49, 0x46, 0x46))
    }
}
