package libri.engine

import java.io.ByteArrayOutputStream
import java.io.File
import libri.engine.epub.EpubBook
import libri.engine.io.ArraySource
import libri.engine.io.BookError
import libri.engine.io.ChannelSource
import libri.engine.io.Decode
import libri.engine.io.Paths
import libri.engine.io.Zip
import libri.engine.pages.Comic
import libri.engine.render.PictureProbe
import libri.engine.util.Interner
import libri.engine.xml.Name
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class IoTest {
    // A file written over in place while it is open (a sync tool writing into the same file): the source still says the
    // size it was opened at, and its size now says the file changed, so a kept book is opened afresh, not read through
    // its old package and zip directory.
    @Test fun aChannelSaysItsFileChangedSizeSinceItWasOpened() {
        val f = File.createTempFile("libri-kept", ".epub")
        try {
            f.writeBytes(ByteArray(1000))
            val s = ChannelSource.of(f)
            assertEquals(1000L, s.sizeNow())
            f.writeBytes(ByteArray(2000))
            assertEquals("the size it was opened at", 1000L, s.size)
            assertEquals("the size now", 2000L, s.sizeNow())
            s.close()
            assertEquals("closed: not known", -1L, s.sizeNow())
        } finally {
            f.delete()
        }
    }

    @Test fun internerGivesOneNumberPerText() {
        val names = Interner(4)
        val seen = HashMap<String, Int>()
        for (i in 0 until 5000) seen["word$i"] = names.intern("word$i")
        assertEquals(5000, names.size)
        for ((text, id) in seen) {
            assertEquals(id, names.intern(text))
            assertEquals(text, names.text(id))
        }
        assertEquals(-1, names.find("never"))
        val chars = "xxword7yy".toCharArray()
        assertEquals(seen["word7"], names.find(chars, 2, 7))
    }

    @Test fun zipReadsStoredAndDeflated() {
        val big = ByteArray(200_000) { (it % 7).toByte() }
        val zip = Zip(ArraySource(Books.zip(linkedMapOf("mimetype" to "abc".toByteArray(), "OEBPS/Ch 1.xhtml" to big), setOf("mimetype"))))
        assertEquals(2, zip.entries.size)
        assertArrayEquals("abc".toByteArray(), zip.read("mimetype"))
        assertArrayEquals(big, zip.read("OEBPS/Ch 1.xhtml"))
    }

    @Test fun zipFindsNamesTheForgivingWay() {
        val zip = Zip(ArraySource(Books.zip(mapOf("OEBPS/Ch 1.xhtml" to byteArrayOf(1)))))
        assertNotNull(zip.find("OEBPS/Ch%201.xhtml"))
        assertNotNull(zip.find("oebps/ch 1.XHTML"))
        assertNull(zip.find("OEBPS/Ch 2.xhtml"))
    }

    @Test fun zipRefusesAnEntryOverItsLimit() {
        val zip = Zip(ArraySource(Books.zip(mapOf("a" to ByteArray(10_000)))))
        try {
            zip.read(zip.entries[0], 1000)
            fail("read past the limit")
        } catch (e: BookError) {
            assertEquals(BookError.Kind.TooLarge, e.kind)
        }
    }

    @Test fun notAZipIsDamaged() {
        try {
            Zip(ArraySource(ByteArray(500)))
            fail("opened")
        } catch (e: BookError) {
            assertEquals(BookError.Kind.Damaged, e.kind)
        }
    }

    // A zip64 directory whose count reads as negative is a damaged book, as every caller expects, not an
    // IllegalArgumentException from making the list of entries.
    @Test fun aZip64CountThatReadsNegativeIsDamaged() {
        val file = ByteArray(56 + 20 + 22)
        fun put(at: Int, value: Long, bytes: Int) { for (i in 0 until bytes) file[at + i] = (value ushr (8 * i)).toByte() }
        put(0, 0x06064b50L, 4); put(4, 44L, 8)
        put(24, -1L, 8); put(32, -1L, 8) // the entries, on this disk and in all: every bit set
        put(56, 0x07064b50L, 4); put(56 + 8, 0L, 8); put(56 + 16, 1L, 4)
        put(76, 0x06054b50L, 4); put(76 + 8, 0xFFFFL, 2); put(76 + 10, 0xFFFFL, 2)
        val e = try { Zip(ArraySource(file)); null } catch (x: BookError) { x }
        assertEquals(BookError.Kind.Damaged, e?.kind)
    }

    @Test fun pathsStayInsideTheBook() {
        assertEquals("OEBPS/css/a.css", Paths.resolve("OEBPS/text/c1.xhtml", "../css/a.css"))
        assertEquals("a.css", Paths.resolve("OEBPS/c1.xhtml", "../../../a.css"))
        assertEquals("OEBPS/c2.xhtml", Paths.resolve("OEBPS/c1.xhtml", "c2.xhtml#note"))
        assertEquals("x/y", Paths.clean(".\\x\\.\\y"))
        assertEquals("a b é", Paths.percentDecode("a%20b%20%C3%A9"))
        assertEquals("100%", Paths.percentDecode("100%"))
    }

    @Test fun decodesByWhatTheFileSays() {
        fun text(bytes: ByteArray) = Decode.text(bytes).let { String(it.chars, 0, it.length) }
        assertEquals("é€😀", text("é€😀".toByteArray()))
        assertEquals("é", text(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + "é".toByteArray()))
        assertEquals("<?xml version=\"1.0\" encoding=\"windows-1252\"?><a>é</a>", text("<?xml version=\"1.0\" encoding=\"windows-1252\"?><a>é</a>".toByteArray(charset("windows-1252"))))
        // A high byte with nothing of UTF-8 round it is an 8-bit file's letter, not a damaged one.
        assertEquals("aÿb", text(byteArrayOf('a'.code.toByte(), 0xFF.toByte(), 'b'.code.toByte())))
    }

    @Test fun eightBitTextIsReadWhenTheFileSaysSoOrSaysNothing() {
        // Each of these is read in its 8-bit code page, not as garbage.
        fun text(bytes: ByteArray) = Decode.text(bytes).let { String(it.chars, 0, it.length) }
        val cp1251 = charset("windows-1251")
        val russian = "<p>Привет, как поживаете? Всё хорошо.</p>"
        // An FB2 in windows-1251 with no declaration, and with one that says utf-8.
        assertEquals(russian, text(russian.toByteArray(cp1251)))
        val saysUtf8 = "<?xml version=\"1.0\" encoding=\"utf-8\"?>$russian"
        assertEquals(saysUtf8, text(saysUtf8.toByteArray(cp1251)))
        // A declaration after a blank line.
        val late = "\n  <?xml version=\"1.0\" encoding=\"windows-1251\"?>$russian"
        assertEquals(late, text(late.toByteArray(cp1251)))
        // An HTML chapter that names its charset only in a meta.
        val html = "<html><head><meta http-equiv=\"Content-Type\" content=\"text/html; charset=windows-1251\"/></head><body>$russian</body></html>"
        assertEquals(html, text(html.toByteArray(cp1251)))
        // Western text in windows-1252 with nothing said; ISO-8859-1 named, read as the windows-1252 it always is.
        val french = "<p>Un café crème, à côté — “déjà”.</p>"
        assertEquals(french, text(french.toByteArray(charset("windows-1252"))))
        val latin1 = "<?xml version=\"1.0\" encoding=\"ISO-8859-1\"?><p>“Quoted”</p>"
        assertEquals(latin1, text(latin1.toByteArray(charset("windows-1252"))))
        // UTF-8 with one bad byte among good ones stays UTF-8.
        assertEquals("é€�ü", text("é€".toByteArray() + byteArrayOf(0xFF.toByte()) + "ü".toByteArray()))
    }

    @Test fun readsAPictureSizeFromItsFirstBytes() {
        val png = ByteArray(24)
        byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte()).copyInto(png)
        png[18] = 0x02; png[19] = 0x58 // 600
        png[22] = 0x03; png[23] = 0x20 // 800
        val size = IntArray(2)
        assertTrue(PictureProbe.size(png, size))
        assertEquals(600, size[0]); assertEquals(800, size[1])
    }

    @Test fun readsTheSizeOfABmpAnAvifAndAHeic() {
        val size = IntArray(2)
        // BMP with the usual 40-byte header, stored top down (a negative height).
        val bmp = ByteArray(54)
        bmp[0] = 'B'.code.toByte(); bmp[1] = 'M'.code.toByte(); bmp[14] = 40
        bmp[18] = 0x58; bmp[19] = 0x02 // 600
        val h = -800
        for (k in 0..3) bmp[22 + k] = (h shr (8 * k)).toByte()
        assertTrue(PictureProbe.size(bmp, size)); assertEquals(600, size[0]); assertEquals(800, size[1])
        // AVIF and HEIC: ftyp, then a meta box holding ispe 1200 × 900.
        for (brand in listOf("avif", "heic")) {
            val out = ByteArrayOutputStream()
            fun box(type: String, body: ByteArray) { val s = 8 + body.size; out.write(byteArrayOf((s shr 24).toByte(), (s shr 16).toByte(), (s shr 8).toByte(), s.toByte())); out.write(type.toByteArray()); out.write(body) }
            box("ftyp", (brand + "\u0000\u0000\u0000\u0000mif1").toByteArray(Charsets.ISO_8859_1))
            box("ispe", byteArrayOf(0, 0, 0, 0, 0, 0, 0x04, 0xB0.toByte(), 0, 0, 0x03, 0x84.toByte()))
            assertTrue(brand, PictureProbe.size(out.toByteArray(), size)); assertEquals(1200, size[0]); assertEquals(900, size[1])
        }
        // Not a picture: no size.
        assertFalse(PictureProbe.size("plain words, not a picture".toByteArray(), size))
    }

    /** The review's F: a `#` in a file's name is a character of it, not a link's fragment. */
    @Test fun aNameWithANumberSignIsItsOwn() {
        val page = OtherBooks.png(30, 40)
        for (names in listOf(listOf("Night Owl #1/001.jpg", "Night Owl #1/002.jpg"), listOf("Night Owl #1.jpg", "Night Owl #2.jpg"))) {
            val comic = ArraySource(Books.zip(names.associateWith { page })).let { Comic(it, Zip(it)) }
            assertEquals(names, comic.pages.map { it.name })
        }
        assertEquals("a/b#2.xhtml", Paths.clean("./a\\b#2.xhtml"))
        assertEquals("text/part#1.xhtml", Paths.resolve("text/nav.xhtml", "part%231.xhtml#top"))
        assertEquals("a 100%.xhtml", Paths.resolve("", "a%20100%25.xhtml"))
        val items = "<item id=\"p1\" href=\"text/part%231.xhtml\" media-type=\"application/xhtml+xml\"/><item id=\"p2\" href=\"text/part%232.xhtml\" media-type=\"application/xhtml+xml\"/>"
        val epub = Books.epub(listOf("<p>front</p>"), items = items, spine = "<itemref idref=\"p1\"/><itemref idref=\"p2\"/>",
            extra = mapOf("OEBPS/text/part#1.xhtml" to Books.chapter("<p>one</p>").toByteArray(), "OEBPS/text/part#2.xhtml" to Books.chapter("<p>two</p>").toByteArray()))
        val book = EpubBook(Zip(ArraySource(epub)), Name.interner())
        assertEquals(listOf(true, true), listOf("one", "two").mapIndexed { i, w -> w in String(book.chapterBytes(i)) })
        assertEquals(1, book.chapterOf(Paths.resolve("OEBPS/text/part#1.xhtml", "part%232.xhtml")))
    }

    /** The review's H: "utf-16" said over a file of single bytes. */
    @Test fun aFileThatSaysUtf16AndIsNotIsReadAsUtf8() {
        for (name in listOf("utf-16", "UTF-16LE", "utf-32")) {
            val text = Decode.text("<?xml version=\"1.0\" encoding=\"$name\"?><p>Țară</p>".toByteArray())
            assertTrue(name, "Țară" in String(text.chars, 0, text.length))
        }
        val real = Decode.text("\uFEFF<?xml version=\"1.0\" encoding=\"utf-16\"?><p>Țară</p>".toByteArray(Charsets.UTF_16LE))
        assertTrue("one that is", "Țară" in String(real.chars, 0, real.length))
    }
}
