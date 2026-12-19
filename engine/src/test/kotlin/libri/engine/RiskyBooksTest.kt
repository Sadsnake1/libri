package libri.engine

import com.sun.management.ThreadMXBean
import libri.engine.book.Page
import libri.engine.book.Reader
import libri.engine.book.ReaderListener
import libri.engine.book.TextBooks
import libri.engine.cache.MadeStore
import libri.engine.epub.EpubBook
import libri.engine.io.ArraySource
import libri.engine.io.BookError
import libri.engine.io.Zip
import libri.engine.layout.ChapterLayout
import libri.engine.layout.LayoutSpec
import libri.engine.render.DisplayList
import libri.engine.xml.Name
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.lang.management.ManagementFactory

/**
 * Faults a book can cause, each as the book that shows it: a table that never finishes laying out, a MOBI that unpacks
 * without end, headers that lie, a page laid out alone that is not the chapter's page, a bad chapter that closes the book.
 */
class RiskyBooksTest {
    private class Seen : ReaderListener {
        val pages = ArrayList<Page>()
        var error: BookError? = null
        override fun onPages(previous: Page?, current: Page, next: Page?) { pages.add(current) }
        override fun onIndexed(known: Int, total: Int) {}
        override fun onError(error: BookError) { this.error = error }
    }

    private class Kept : MadeStore {
        val files = HashMap<String, ByteArray>()
        override fun get(kind: String, key: String): ByteArray? = files["$kind/$key"]
        override fun put(kind: String, key: String, bytes: ByteArray) { files["$kind/$key"] = bytes }
        override fun drop(bookId: String) { files.clear() }
    }

    private fun reader(epub: ByteArray, seen: Seen, kept: Kept = Kept()): Reader {
        val names = Name.interner()
        val text = FakeText()
        return Reader(EpubBook(Zip(ArraySource(epub)), names), "book", names, text, text, "serif", kept, InlineWork, seen)
    }

    private fun words(n: Int, from: Int) = (from until from + n).joinToString(" ") { "w$it" }
    private fun paragraphs(n: Int, from: Int) = (0 until n).joinToString("") { "<p>${words(8, from + it * 8)}</p>" }

    // ---- 1. a table whose cell spans rows the table does not have ----

    /**
     * `rowspan="2"` in a table's last row (a book's sloppy table, not a hostile one). Were the band of rows the cell
     * belongs to grown "while a cell reaches past it", a cell reaching past the last row always would: the layout would
     * never end, on the reading thread and on every index worker.
     */
    @Test(timeout = 20_000) fun aCellSpanningPastTheLastRowIsLaidOut() {
        val bodies = listOf(
            "<table><tr><td rowspan=\"2\">a</td><td>b</td></tr></table><p>after</p>",
            "<table><tr><td>a</td><td>b</td></tr><tr><td rowspan=\"64\">c</td><td rowspan=\"3\">d</td></tr></table><p>after</p>",
            "<table><tbody><tr><th rowspan=\"3\" colspan=\"2\">a</th></tr><tr><td>b</td></tr></tbody></table><p>after</p>",
        )
        val session = Books.session(Books.epub(bodies))
        val l = ChapterLayout()
        for (c in bodies.indices) {
            session.layout(c, LayoutSpec(200f, 300f, 16f, "serif"), l)
            val list = DisplayList()
            session.page(l, 0, 0f, 0f, list)
            val drawn = String(CharArray(list.glyphCount) { list.glyphIds[it].toChar() })
            assertTrue("chapter $c: the table's cells and what follows it are on the page: $drawn", drawn.startsWith("a") && drawn.endsWith("after"))
        }
    }

    // ---- 2. a MOBI built to unpack without end ----

    private fun be32(v: Int): ByteArray = byteArrayOf((v shr 24).toByte(), (v shr 16).toByte(), (v shr 8).toByte(), v.toByte())

    /** A MOBI of Huffman-packed text: `text` is its one text record, with the HUFF record below and `cdic`. */
    private fun huffMobi(text: ByteArray, cdic: ByteArray, textLength: Int): ByteArray {
        // Every code is 8 bits and ends at once; code byte b stands for phrase 255 - b (as OtherBooks.mobi's tables).
        val huff = ByteArray(24 + 1024 + 256)
        "HUFF".toByteArray().copyInto(huff); be32(24).copyInto(huff, 4); be32(24).copyInto(huff, 8); be32(24 + 1024).copyInto(huff, 12)
        for (i in 0 until 256) be32((255 shl 8) or 0x80 or 8).copyInto(huff, 24 + i * 4)
        val r0 = ByteArray(16 + 0xE8 + 32)
        fun put16(at: Int, v: Int) { r0[at] = (v shr 8).toByte(); r0[at + 1] = v.toByte() }
        fun put32(at: Int, v: Int) { be32(v).copyInto(r0, at) }
        put16(0, 17480); put32(4, textLength); put16(8, 1); put16(10, 4096)
        "MOBI".toByteArray().copyInto(r0, 16); put32(20, 0xE8); put32(24, 2); put32(28, 1252); put32(36, 6)
        put32(80, 4); put32(108, -1); put32(112, 2); put32(116, 2)
        val records = listOf(r0, text, huff, cdic)
        val out = ByteArrayOutputStream()
        val header = ByteArray(78)
        "Bomb".toByteArray().copyInto(header)
        "BOOKMOBI".toByteArray().copyInto(header, 60)
        header[77] = records.size.toByte()
        out.write(header)
        var offset = 78 + records.size * 8 + 2
        for ((i, r) in records.withIndex()) { out.write(be32(offset)); out.write(be32(i * 2)); offset += r.size }
        out.write(ByteArray(2))
        for (r in records) out.write(r)
        return out.toByteArray()
    }

    /** A dictionary of 256 phrases: `phrase(k)` gives phrase k's bytes and whether it is plain text (else it is codes). */
    private fun cdic(phrase: (Int) -> Pair<ByteArray, Boolean>): ByteArray {
        val offsets = ByteArray(512)
        val phrases = ByteArrayOutputStream()
        for (k in 0 until 256) {
            val off = 512 + phrases.size()
            offsets[k * 2] = (off shr 8).toByte(); offsets[k * 2 + 1] = off.toByte()
            val (bytes, plain) = phrase(k)
            val word = bytes.size or (if (plain) 0x8000 else 0)
            phrases.write(word shr 8); phrases.write(word and 0xFF); phrases.write(bytes)
        }
        return "CDIC".toByteArray() + be32(16) + be32(256) + be32(8) + offsets + phrases.toByteArray()
    }

    /**
     * Each of eight phrases is the next one 60 times over, and the text is the first of them: 60^8 bytes from a file of
     * two thousand. It is too large, and said so at once: with the size looked at only after each record, it would be
     * unpacked until the memory ran out, when the book is opened and when its folder is scanned for its title and cover.
     */
    @Test(timeout = 30_000) fun aHuffmanPhraseMadeOfItselfManyTimesOverIsRefused() {
        val bomb = cdic { k -> if (k < 8) ByteArray(60) { (255 - (k + 1)).toByte() } to false else byteArrayOf('x'.code.toByte()) to true }
        val file = huffMobi(byteArrayOf(255.toByte()), bomb, 1000)
        try {
            TextBooks.open(ArraySource(file), Name.interner())
            fail("a book of 60^8 bytes was opened")
        } catch (e: BookError) {
            assertEquals(BookError.Kind.TooLarge, e.kind)
        }
    }

    /** The same tables used honestly still read: a phrase of codes is unpacked once and its text is the book's. */
    @Test fun aHuffmanBookWithPhrasesOfPhrasesStillReads() {
        val honest = cdic { k ->
            when (k) {
                0 -> byteArrayOf((255 - 1).toByte(), (255 - 1).toByte()) to false // phrase 1, twice
                1 -> byteArrayOf((255 - 'a'.code).toByte(), (255 - 'b'.code).toByte()) to false // "ab"
                else -> byteArrayOf(k.toByte()) to true
            }
        }
        val html = "<p>"
        val packed = html.map { (255 - it.code).toByte() }.toByteArray() + byteArrayOf(255.toByte(), (255 - '!'.code).toByte())
        val book = TextBooks.open(ArraySource(huffMobi(packed, honest, 8)), Name.interner())
        val text = String(book.chapterBytes(0), Charsets.UTF_8)
        assertTrue("the text is unpacked through both phrases: $text", text.contains("<p>abab!"))
    }

    // ---- 3. headers that lie ----

    /**
     * A MOBI whose header's numbers are far past the file (where its full name is, how long its MOBI header is, where its
     * Huffman records are) is a damaged book, or opens on what can be read; it is never another fault escaping from
     * [TextBooks.open], which promises a [BookError] (the app's import and its reader catch nothing else by name).
     */
    @Test fun aMobiHeaderThatLiesIsABookErrorOrABook() {
        val good = OtherBooks.mobi("<html><body><p>one two three</p></body></html>", title = "Kept")
        val r0 = ((good[78].toInt() and 0xFF) shl 24) or ((good[79].toInt() and 0xFF) shl 16) or ((good[80].toInt() and 0xFF) shl 8) or (good[81].toInt() and 0xFF)
        val lies = listOf(
            // The full name: at 0x7FFFFFF0, 0x40 long (their sum wraps round to a small number).
            "name" to mapOf(84 to 0x7FFFFFF0, 88 to 0x40),
            // The MOBI header's length: the EXTH block would start past the end of all memory.
            "mobi length" to mapOf(20 to 0x7FFFFFF0),
            "mobi length, negative" to mapOf(20 to -16),
            // Huffman text with its records said to be far away, or none at all.
            "huffman far" to mapOf(0 to (17480 shl 16), 112 to 0x7FFFFFFF, 116 to 0x7FFFFFFF),
            "huffman wrapping" to mapOf(0 to (17480 shl 16), 112 to 1, 116 to 0x7FFFFFFF),
        )
        for ((what, patch) in lies) {
            val bad = good.copyOf()
            for ((at, v) in patch) be32(v).copyInto(bad, r0 + at)
            try {
                val book = TextBooks.open(ArraySource(bad), Name.interner())
                assertTrue("$what: what can be read is read", book.details.title.isNotEmpty())
            } catch (e: BookError) {
                assertTrue("$what: ${e.kind}", e.kind == BookError.Kind.Damaged || e.kind == BookError.Kind.TooLarge)
            }
        }
        // Huffman said, with no MOBI header to name its records: damaged, not a null pointer.
        val bare = good.copyOf()
        bare[r0] = (17480 shr 8).toByte(); bare[r0 + 1] = 17480.toByte()
        "XXXX".toByteArray().copyInto(bare, r0 + 16)
        try {
            TextBooks.open(ArraySource(bare), Name.interner())
            fail("Huffman text with no tables was opened")
        } catch (e: BookError) {
            assertEquals(BookError.Kind.Damaged, e.kind)
        }
    }

    /**
     * A zip entry of a few bytes whose directory says it holds 60 MB (under the limit) is read as the few bytes it holds, and
     * no room is made for the 60 MB on its word (400 MB, a phone's whole heap, would kill the app while it scans a folder
     * for covers). One that says more than the limit (64 MB) is refused as too large before anything is read.
     */
    @Test fun anEntryThatLiesAboutItsSizeIsGivenNoRoomForIt() {
        val data = "body { margin: 0 } ".repeat(40).toByteArray()
        val zip = Books.zip(mapOf("a.css" to data))
        // The directory's entry: its uncompressed size, at 24 from its signature.
        var at = -1
        for (p in 0..zip.size - 4) if (Zip.u32(zip, p) == 0x02014b50L) at = p
        assertTrue(at > 0)
        fun say(said: Int) { zip[at + 24] = said.toByte(); zip[at + 25] = (said shr 8).toByte(); zip[at + 26] = (said shr 16).toByte(); zip[at + 27] = (said shr 24).toByte() }
        say(400 * 1024 * 1024)
        try { Zip(ArraySource(zip)).read("a.css"); fail("400 MB taken") } catch (e: BookError) { assertEquals(BookError.Kind.TooLarge, e.kind) }
        say(60 * 1024 * 1024)
        val z = Zip(ArraySource(zip))
        val threads = ManagementFactory.getThreadMXBean() as? ThreadMXBean
        assumeTrue("this JVM does not count a thread's allocations", threads != null && threads.isThreadAllocatedMemorySupported)
        threads!!
        val me = Thread.currentThread().id // threadId() is Java 19; Android has only id
        val before = threads.getThreadAllocatedBytes(me)
        val read = z.read("a.css")
        val taken = threads.getThreadAllocatedBytes(me) - before
        assertArrayEquals(data, read)
        assertTrue("reading ${data.size} bytes took $taken bytes of memory", taken < 8L * 1024 * 1024)
    }

    // ---- 4. a page laid out alone is the chapter's page ----

    private fun drawn(p: Page): String = String(CharArray(p.list.glyphCount) { p.list.glyphIds[it].toChar() }) + "|${p.list.pictureCount}"

    /**
     * A book opened again has its page index saved, and the page to show is laid out alone and shown at once, before its
     * chapter is laid out. That page must be the chapter's page, letter for letter: the screen keeps what it drew for a
     * page whose chapter and number did not change. The case: the part's layout stops at a picture inside an inline
     * element (`<span><img/>words</span> more words`), and the words after the picture inside the span must not be set
     * as a paragraph cut short, its lines broken otherwise than the whole paragraph's.
     */
    @Test fun thePageLaidOutAloneIsThePageOfTheWholeChapter() {
        val picture = "<img src=\"../img/p.png\" width=\"10\" height=\"10\"/>"
        val chapter = "<p>${words(157, 0)}<span>$picture${words(9, 500)}</span> ${words(60, 600)}</p><p>${words(40, 800)}</p>"
        // Lines far apart for the type's size (a reader's wide line spacing: the slider goes to 2.6), so the rows before a
        // page reach further down than the part's layout guesses, and it stops at the picture.
        assertEveryPageAloneIsTheChaptersPage(chapter, LayoutSpec(200f, 200f, 16f, "serif", "p{line-height:40px;text-align:justify !important}"))
    }

    /**
     * A floating element of one to three letters is a drop cap, but not one that also holds a picture. Laid out as a cap
     * with the picture on a row of its own before it, it would put rows out of their paragraphs' order and count one
     * paragraph more than a part laid out from further on (which passes over a cap without looking inside it), so a page
     * laid out alone would begin a paragraph late. Such an element is set in the line, its picture on its own row, counted
     * alike both ways.
     */
    @Test fun lettersWithAPictureAreNoDropCap() {
        val picture = "<img src=\"../img/p.png\" width=\"10\" height=\"10\"/>"
        val chapter = "<p><span style=\"float:left;font-size:40px\">${picture}A</span>${words(30, 0)}</p>" +
            (1..12).joinToString("") { "<p>${words(25, it * 100)}</p>" }
        val extra = mapOf("OEBPS/img/p.png" to OtherBooks.png(10, 10))
        val spec = LayoutSpec(200f, 200f, 16f, "serif", "p{line-height:20px}")
        val session = Books.session(Books.epub(listOf(chapter), css = "p{margin:0}", extra = extra))
        val l = ChapterLayout()
        session.layout(0, spec, l)
        for (row in 1 until l.rowCount) assertTrue("row $row is of a paragraph not before row ${row - 1}'s", l.rowParagraph[row] >= l.rowParagraph[row - 1])
        assertEveryPageAloneIsTheChaptersPage(chapter, spec)
    }

    /** A paragraph opening with a floating element of one letter on either side of a block inside it (tag soup's `<span>A<div>B</div>C</span>`). */
    private fun lettersAroundABlock(after: String) =
        "<p><span style=\"float:left;font-size:40px\">A<div>B</div>C</span>${words(30, 0)}</p>$after" + (1..12).joinToString("") { "<p>${words(25, it * 100)}</p>" }

    /**
     * Nor is a floating element a drop cap when it holds a block: laid out as one, the letter before the block would be set
     * as a paragraph of its own and the block as another while the cap waited, and the cap's row, with the letter after the
     * block, would come after theirs though it is the paragraph before them. Set in the line, its rows stand in order.
     */
    @Test fun lettersAroundABlockAreNoDropCap() {
        val l = ChapterLayout()
        Books.session(Books.epub(listOf(lettersAroundABlock("")), css = "p{margin:0}")).layout(0, LayoutSpec(200f, 200f, 16f, "serif", "p{line-height:20px}"), l)
        for (row in 1 until l.rowCount) assertTrue("row $row is of a paragraph not before row ${row - 1}'s", l.rowParagraph[row] >= l.rowParagraph[row - 1])
    }

    /**
     * And a part laid out from a later paragraph, which passes over a cap without looking inside it, would not count the
     * paragraphs the block made: after a rule that ends the float (so the part is not laid out again from the cap), a page
     * laid out alone would begin two paragraphs after the chapter's page.
     */
    @Test fun aPageAfterLettersAroundABlockIsTheChaptersPage() {
        assertEveryPageAloneIsTheChaptersPage(lettersAroundABlock("<hr/>"), LayoutSpec(200f, 200f, 16f, "serif", "p{line-height:20px}"))
    }

    private fun assertEveryPageAloneIsTheChaptersPage(chapter: String, spec: LayoutSpec) {
        val epub = Books.epub(listOf(chapter), css = "p{margin:0}", extra = mapOf("OEBPS/img/p.png" to OtherBooks.png(10, 10)))
        val kept = Kept()
        val first = Seen()
        val r = reader(epub, first, kept)
        r.open(spec, null, 0.0)
        assertNull(first.error)
        val pages = first.pages.last().chapterPages
        assertTrue("the chapter has several pages: $pages", pages > 3)
        // Every page as the chapter laid out whole has it.
        val whole = ArrayList<String>()
        whole.add(drawn(first.pages.last()))
        while (r.next()) whole.add(drawn(first.pages.last()))
        assertEquals(pages, whole.size)
        r.close()
        assertTrue("the index was saved", kept.files.isNotEmpty())
        // Opened again at each page: the first page handed over is the page laid out alone.
        for (p in 0 until pages) {
            val seen = Seen()
            val again = reader(epub, seen, kept)
            again.open(spec, null, (p + 0.5) / pages)
            assertNull(seen.error)
            val quick = seen.pages.first()
            val settled = seen.pages.last()
            assertEquals("page $p: the page shown first is the page settled on", settled.index, quick.index)
            assertEquals("page ${quick.index}: laid out alone it draws what the chapter's page draws", whole[quick.index], drawn(quick))
            assertEquals(whole[settled.index], drawn(settled))
            again.close()
        }
    }

    // ---- 5. a chapter that cannot be read, in the middle of a book ----

    /** Sets the compression method of `entry` to one no reader knows (99), in its local header and in the directory. */
    private fun unpackable(zip: ByteArray, entry: String): ByteArray {
        val out = zip.copyOf()
        val name = entry.toByteArray()
        for (p in 0..out.size - name.size) {
            if ((name.indices).any { out[p + it] != name[it] }) continue
            if (p >= 30 && Zip.u32(out, p - 30) == 0x04034b50L) { out[p - 30 + 8] = 99; out[p - 30 + 9] = 0 }
            if (p >= 46 && Zip.u32(out, p - 46) == 0x02014b50L) { out[p - 46 + 10] = 99; out[p - 46 + 11] = 0 }
        }
        return out
    }

    /**
     * One chapter of three cannot be unpacked. A turn passes over such a chapter, both ways, with no error for the screen:
     * the screen closes the book on an error, so an error told when the last page of the chapter before is shown (as the
     * page after it is made ready) would leave nothing past the first chapter to read.
     */
    @Test fun aTurnPassesOverAChapterThatCannotBeRead() {
        val good = Books.epub(listOf(paragraphs(10, 0), paragraphs(10, 100), paragraphs(10, 200)))
        val seen = Seen()
        val r = reader(unpackable(good, "OEBPS/text/c1.xhtml"), seen)
        r.open(LayoutSpec(80f, 100f, 16f, "serif", "p{line-height:20px}"), null, 0.0)
        var turns = 0
        while (r.next() && turns < 200) turns++
        assertNull("no error for the reader: ${seen.error}", seen.error)
        assertEquals("the last page shown is the last chapter's", 2, seen.pages.last().chapter)
        assertEquals(seen.pages.last().chapterPages - 1, seen.pages.last().index)
        // And back again, over the same chapter, to the book's first page.
        while (r.previous() && turns < 400) turns++
        assertNull(seen.error)
        assertEquals(0, seen.pages.last().chapter)
        assertEquals(0, seen.pages.last().index)
        assertNotNull(seen.pages.firstOrNull { it.chapter == 2 })
        assertNull("the chapter that cannot be read was never shown", seen.pages.firstOrNull { it.chapter == 1 })
    }

    // ---- 6. a chapter with nothing on its pages ----

    /**
     * A book whose first file lays out to nothing (an empty cover page, a cover drawn in SVG, a cover picture of a kind
     * the engine cannot size) does not open on bare paper, nor does a contents entry or the slider leading into such a
     * chapter. The nearest page with something on it is shown instead: the next, or at the book's end the one before.
     */
    @Test fun aChapterWithNothingOnItsPagesIsNoPlaceToStand() {
        val drawn = "<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 10 10\"><rect width=\"10\" height=\"10\"/></svg>"
        val spec = LayoutSpec(200f, 300f, 16f, "serif")
        for (first in listOf("", drawn, "<img src=\"../img/c.avif\"/>")) {
            val seen = Seen()
            val r = reader(Books.epub(listOf(first, "<p>one two three</p>", "", "<p>four</p>", ""), extra = mapOf("OEBPS/img/c.avif" to ByteArray(64))), seen)
            r.open(spec, null, 0.0)
            assertNull(seen.error)
            assertEquals("the book opens on its first page with something on it", 1, seen.pages.last().chapter)
            assertTrue(seen.pages.last().list.glyphCount > 0)
            r.goToChapter(2, null)
            assertEquals("an empty chapter in the middle leads to the next page", 3, seen.pages.last().chapter)
            r.goToChapter(4, null)
            assertEquals("an empty last chapter leads back to the last page", 3, seen.pages.last().chapter)
            assertTrue(seen.pages.last().list.glyphCount > 0)
            r.close()
        }
    }
}
