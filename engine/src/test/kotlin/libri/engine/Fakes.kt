package libri.engine

import libri.engine.book.BookSession
import libri.engine.book.Work
import libri.engine.epub.EpubBook
import libri.engine.io.ArraySource
import libri.engine.io.Zip
import libri.engine.text.FaceMetrics
import libri.engine.text.Fonts
import libri.engine.text.GlyphBuffer
import libri.engine.text.Hyphenator
import libri.engine.text.Shaper
import libri.engine.util.IntList
import libri.engine.xml.Name
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Text with no font: every character is half an em wide, a space a quarter. Layout tests use it so
 * their numbers can be worked out by hand and never change with a font or a platform.
 */
class FakeText : Fonts, Shaper {
    companion object { const val FALLBACK = 77 }
    var shapedRuns = 0
    private val faces = ArrayList<String>()

    override fun load(bytes: ByteArray, weight: Int, italic: Boolean): Int = if (bytes.isNotEmpty() && bytes[0] == 'F'.code.toByte()) add("file") else -1
    override fun named(family: String, weight: Int, italic: Boolean): Int = if (family == "nowhere") -1 else add("$family|$weight|$italic")
    override fun metrics(face: Int, into: FaceMetrics) { into.ascent = 0.8f; into.descent = 0.2f; into.lineGap = 0f }

    /** Whether faces answer with small capitals of their own ([smallCaps]), named "…|smcp"; else the engine makes them. */
    var smallCapsFaces = false
    override fun smallCaps(face: Int): Int = if (smallCapsFaces) add(faceName(face) + "|smcp") else -1

    /** A face at an optical size, named "…@opsz" (every face of this fake has the axis). */
    override fun opticalSize(face: Int, opsz: Float): Int = add(faceName(face) + "@" + opsz.toInt())

    override fun shape(face: Int, text: CharArray, start: Int, end: Int, rtl: Boolean, out: GlyphBuffer): Float {
        shapedRuns++
        var x = 0f
        for (i in start until end) {
            // 'Ω' stands for a character the face lacks: the glyph comes from the fallback face.
            out.add(text[i].code, x, 0f, if (text[i] == 'Ω') FALLBACK else -1)
            val advance = if (text[i] == ' ') 0.25f else 0.5f
            out.advance(advance)
            x += advance
        }
        return x
    }

    /** A face's name as it was asked for, "serif|400|false"; the fallback's is "fallback". For [PageText]. */
    fun faceName(face: Int): String = if (face == FALLBACK) "fallback" else faces.getOrNull(face) ?: "face$face"

    private fun add(name: String): Int {
        val at = faces.indexOf(name)
        if (at >= 0) return at
        faces.add(name)
        return faces.size - 1
    }
}

/** Books made in memory: never a real book in the repository. */
object Books {
    fun zip(entries: Map<String, ByteArray>, stored: Set<String> = emptySet()): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            for ((name, data) in entries) {
                val e = ZipEntry(name)
                if (name in stored) {
                    e.method = ZipEntry.STORED
                    e.size = data.size.toLong()
                    e.compressedSize = data.size.toLong()
                    e.crc = CRC32().also { it.update(data) }.value
                }
                z.putNextEntry(e)
                z.write(data)
                z.closeEntry()
            }
        }
        return out.toByteArray()
    }

    fun chapter(body: String, head: String = "<link rel=\"stylesheet\" href=\"../css/book.css\"/>"): String =
        "<?xml version=\"1.0\" encoding=\"utf-8\"?><html xmlns=\"http://www.w3.org/1999/xhtml\"><head><title>t</title>$head</head><body>$body</body></html>"

    /**
     * An EPUB with the given chapter bodies (files `OEBPS/text/c0.xhtml`…, items `c0`…) and one sheet. `items` adds
     * to the manifest (paths from `OEBPS/`, files in `extra`); `spine` replaces the reading order's itemrefs; `language`
     * is the language the package states.
     */
    fun epub(chapters: List<String>, css: String = "p{margin:0}", extra: Map<String, ByteArray> = emptyMap(), items: String = "", spine: String? = null,
             language: String = "en"): ByteArray {
        val files = LinkedHashMap<String, ByteArray>()
        files["mimetype"] = "application/epub+zip".toByteArray()
        files["META-INF/container.xml"] = "<?xml version=\"1.0\"?><container version=\"1.0\" xmlns=\"urn:oasis:names:tc:opendocument:xmlns:container\"><rootfiles><rootfile full-path=\"OEBPS/content.opf\" media-type=\"application/oebps-package+xml\"/></rootfiles></container>".toByteArray()
        val manifest = StringBuilder("<item id=\"css\" href=\"css/book.css\" media-type=\"text/css\"/>").append(items)
        val order = StringBuilder()
        chapters.forEachIndexed { i, body ->
            files["OEBPS/text/c$i.xhtml"] = chapter(body).toByteArray()
            manifest.append("<item id=\"c$i\" href=\"text/c$i.xhtml\" media-type=\"application/xhtml+xml\"/>")
            order.append("<itemref idref=\"c$i\"/>")
        }
        files["OEBPS/css/book.css"] = css.toByteArray()
        files["OEBPS/content.opf"] = ("<?xml version=\"1.0\"?><package xmlns=\"http://www.idpf.org/2007/opf\" version=\"3.0\"><metadata xmlns:dc=\"http://purl.org/dc/elements/1.1/\">" +
            "<dc:title>A Test Book</dc:title><dc:creator>Nobody</dc:creator><dc:language>$language</dc:language><dc:identifier>urn:test</dc:identifier></metadata>" +
            "<manifest>$manifest</manifest><spine>${spine ?: order}</spine></package>").toByteArray()
        files.putAll(extra)
        return zip(files, setOf("mimetype"))
    }

    fun session(epub: ByteArray, text: FakeText = FakeText(), hyphens: Hyphenator = Hyphenator.None): BookSession {
        val names = Name.interner()
        return BookSession(EpubBook(Zip(ArraySource(epub)), names), names, text, text, "serif", hyphens)
    }
}

/** Hyphenation with no language: a word may break between any two of its letters (the engine keeps two before and three after). */
object EveryPoint : Hyphenator {
    override fun points(text: CharArray, start: Int, end: Int, language: String, into: IntList) {
        for (i in 1 until end - start) into.add(i)
    }
}

/** Work that runs everything where it is called, in order, so a test needs no waiting. */
object InlineWork : Work {
    override fun reading(task: Runnable) = task.run()
    override fun background(task: Runnable) = task.run()
    override fun main(task: Runnable) = task.run()
}

/** FB2 and MOBI files made in memory. */
object OtherBooks {
    /** A PNG header saying `w` × `h`: enough for the engine, which reads a picture's size and never decodes it. */
    fun png(w: Int, h: Int): ByteArray {
        val b = ByteArray(32)
        byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte()).copyInto(b)
        for (k in 0..3) { b[16 + k] = (w shr (24 - 8 * k)).toByte(); b[20 + k] = (h shr (24 - 8 * k)).toByte() }
        return b
    }

    /** An FB2 in windows-1251 whose description names `title` by Лев Толстой with a cover, `bodies` as written, and one picture `cover.png`. */
    fun fb2(bodies: String, title: String = "Книга", stylesheet: String = ""): ByteArray {
        val cover = Base64.getMimeEncoder().encodeToString(png(300, 400))
        val xml = "<?xml version=\"1.0\" encoding=\"windows-1251\"?>\n<FictionBook xmlns=\"http://www.gribuser.ru/xml/fictionbook/2.0\" xmlns:l=\"http://www.w3.org/1999/xlink\">" +
            (if (stylesheet.isEmpty()) "" else "<stylesheet type=\"text/css\">$stylesheet</stylesheet>") +
            "<description><title-info><genre>prose</genre><author><first-name>Лев</first-name><last-name>Толстой</last-name></author>" +
            "<book-title>$title</book-title><coverpage><image l:href=\"#cover.png\"/></coverpage><lang>ru</lang></title-info>" +
            "<document-info><id>fb2-test</id></document-info></description>$bodies<binary id=\"cover.png\" content-type=\"image/png\">$cover</binary></FictionBook>"
        return xml.toByteArray(charset("windows-1251"))
    }

    /**
     * A MOBI: `html` as its text in windows-1252 (UTF-8 when `utf8`), cut into records of `recordSize` bytes, each packed
     * by PalmDOC (or by the plain Huffman tables below when `huff`) and given a multibyte and one more trailing entry;
     * then `pictures`. EXTH holds `title` (503), `author` (100) and the first picture as the cover (201). `version` 8 makes a
     * KF8-only book; `encryption` a locked one.
     */
    fun mobi(
        html: String, pictures: List<ByteArray> = emptyList(), title: String = "A Mobi", author: String = "Somebody", utf8: Boolean = false,
        huff: Boolean = false, version: Int = 6, encryption: Int = 0, recordSize: Int = 4096, codePage: Int = if (utf8) 65001 else 1252,
    ): ByteArray {
        val text = html.toByteArray(if (codePage == 65001) Charsets.UTF_8 else charset("windows-$codePage"))
        val records = ArrayList<ByteArray>()
        records.add(ByteArray(0)) // record 0, made below
        var at = 0
        while (at < text.size) {
            val n = minOf(recordSize, text.size - at)
            val packed = if (huff) huffPack(text, at, n) else palmDoc(text, at, n)
            // Trailing entries: the multibyte one (no bytes carried over: a count of 0), then an indexing entry of three bytes.
            records.add(packed + byteArrayOf(0, 7, 9, (0x80 or 3).toByte()))
            at += n
        }
        val textRecords = records.size - 1
        var huffAt = 0
        if (huff) { huffAt = records.size; records.add(huffRecord()); records.add(cdicRecord()) }
        val firstImage = records.size
        records.addAll(pictures)
        val exth = ByteArrayOutputStream()
        fun entry(type: Int, value: ByteArray) { exth.write(be32(type)); exth.write(be32(value.size + 8)); exth.write(value) }
        entry(100, author.toByteArray(Charsets.UTF_8))
        entry(503, title.toByteArray(Charsets.UTF_8))
        if (pictures.isNotEmpty()) entry(201, be32(0))
        val exthBody = exth.toByteArray()
        val exthLength = 12 + exthBody.size
        val mobiLength = 0xE8
        val r0 = ByteArray(16 + mobiLength + exthLength + 32)
        fun put16(at: Int, v: Int) { r0[at] = (v shr 8).toByte(); r0[at + 1] = v.toByte() }
        fun put32(at: Int, v: Int) { be32(v).copyInto(r0, at) }
        put16(0, if (huff) 17480 else 2); put32(4, text.size); put16(8, textRecords); put16(10, recordSize); put16(12, encryption)
        "MOBI".toByteArray().copyInto(r0, 16); put32(20, mobiLength); put32(24, 2); put32(28, codePage); put32(36, version)
        put32(80, firstImage); put32(108, if (pictures.isEmpty()) -1 else firstImage)
        if (huff) { put32(112, huffAt); put32(116, 2) }
        put32(128, 0x40)
        put32(0xF0, 3) // trailing entries: multibyte, and one more
        val exthAt = 16 + mobiLength
        "EXTH".toByteArray().copyInto(r0, exthAt); put32(exthAt + 4, exthLength); put32(exthAt + 8, if (pictures.isNotEmpty()) 3 else 2)
        exthBody.copyInto(r0, exthAt + 12)
        records[0] = r0
        val out = ByteArrayOutputStream()
        val header = ByteArray(78)
        "Test_Book".toByteArray().copyInto(header)
        "BOOKMOBI".toByteArray().copyInto(header, 60)
        header[76] = (records.size shr 8).toByte(); header[77] = records.size.toByte()
        out.write(header)
        var offset = 78 + records.size * 8 + 2
        for ((i, r) in records.withIndex()) { out.write(be32(offset)); out.write(be32(i * 2)); offset += r.size }
        out.write(ByteArray(2))
        for (r in records) out.write(r)
        return out.toByteArray()
    }

    private fun be32(v: Int): ByteArray = byteArrayOf((v shr 24).toByte(), (v shr 16).toByte(), (v shr 8).toByte(), v.toByte())

    /** PalmDOC packing, plainly: repeats of 3 to 10 bytes up to 2,047 back become pairs, a space before a letter one byte, odd bytes escaped. */
    private fun palmDoc(b: ByteArray, from: Int, n: Int): ByteArray {
        val out = ByteArrayOutputStream()
        var i = from
        val end = from + n
        while (i < end) {
            var bestLength = 0
            var bestBack = 0
            var j = maxOf(from, i - 2047)
            while (j < i) {
                var k = 0
                while (k < 10 && i + k < end && b[j + k] == b[i + k]) k++
                if (k >= 3 && k > bestLength) { bestLength = k; bestBack = i - j }
                j++
            }
            if (bestLength >= 3) {
                val pair = 0x8000 or (bestBack shl 3) or (bestLength - 3)
                out.write(pair shr 8); out.write(pair and 0xFF)
                i += bestLength
                continue
            }
            val c = b[i].toInt() and 0xFF
            if (c == ' '.code && i + 1 < end && (b[i + 1].toInt() and 0xFF) in 0x40..0x7F) { out.write(b[i + 1].toInt() xor 0x80); i += 2; continue }
            if (c in 1..8 || c >= 0x80) { out.write(1); out.write(c) } else out.write(c)
            i++
        }
        return out.toByteArray()
    }

    /**
     * Huffman tables as plain as they come: every code is 8 bits and ends at once, and code byte b stands for phrase 255 - b.
     * Phrase k (k > 0) is the plain byte k; phrase 0 is not plain: it holds the codes of "ab", unpacked when it is first met.
     */
    private fun huffPack(b: ByteArray, from: Int, n: Int): ByteArray {
        val out = ByteArrayOutputStream()
        var i = from
        while (i < from + n) {
            if (i + 1 < from + n && b[i] == 'a'.code.toByte() && b[i + 1] == 'b'.code.toByte()) { out.write(255); i += 2; continue }
            out.write(255 - (b[i].toInt() and 0xFF))
            i++
        }
        return out.toByteArray()
    }

    private fun huffRecord(): ByteArray {
        val r = ByteArray(24 + 1024 + 256)
        "HUFF".toByteArray().copyInto(r); be32(24).copyInto(r, 4); be32(24).copyInto(r, 8); be32(24 + 1024).copyInto(r, 12)
        for (i in 0 until 256) be32((255 shl 8) or 0x80 or 8).copyInto(r, 24 + i * 4)
        return r
    }

    private fun cdicRecord(): ByteArray {
        val out = ByteArrayOutputStream()
        val offsets = ByteArray(512)
        val phrases = ByteArrayOutputStream()
        for (k in 0 until 256) {
            val off = 512 + phrases.size()
            offsets[k * 2] = (off shr 8).toByte(); offsets[k * 2 + 1] = off.toByte()
            if (k == 0) { phrases.write(0); phrases.write(2); phrases.write(255 - 'a'.code); phrases.write(255 - 'b'.code) }
            else { phrases.write(0x80); phrases.write(1); phrases.write(k) }
        }
        out.write("CDIC".toByteArray()); out.write(be32(16)); out.write(be32(256)); out.write(be32(8))
        out.write(offsets)
        out.write(phrases.toByteArray())
        return out.toByteArray()
    }
}
