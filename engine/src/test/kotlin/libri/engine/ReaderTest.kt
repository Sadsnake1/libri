package libri.engine

import libri.engine.book.ContentsEntry
import libri.engine.book.Page
import libri.engine.book.Reader
import libri.engine.book.ReaderListener
import libri.engine.book.Work
import libri.engine.cache.MadeStore
import libri.engine.cache.PageIndex
import libri.engine.epub.EpubBook
import libri.engine.io.ArraySource
import libri.engine.io.BookError
import libri.engine.io.Zip
import libri.engine.layout.LayoutSpec
import libri.engine.layout.TextPiece
import libri.engine.place.Place
import libri.engine.text.Fonts
import libri.engine.text.GlyphBuffer
import libri.engine.text.Shaper
import libri.engine.xml.Name
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderTest {
    private class Seen(private val text: FakeText? = null) : ReaderListener {
        val firstOfEach = ArrayList<Page>()
        val nextOfEach = ArrayList<Page?>()
        var shapedAtFirstPage = -1
        var previous: Page? = null
        lateinit var current: Page
        var next: Page? = null
        var handed = 0
        var indexed = 0
        var of = 0
        var error: BookError? = null
        /** Each line told ([ReaderListener.onLine]): the page, its top, and how many handovers had come by then. */
        val lines = ArrayList<Triple<Page, Float, Int>>()
        override fun onPages(previous: Page?, current: Page, next: Page?) { this.previous = previous; this.current = current; this.next = next; handed++; firstOfEach.add(current); nextOfEach.add(next); if (handed == 1) shapedAtFirstPage = text?.shapedRuns ?: -1 }
        override fun onLine(page: Page, top: Float) { lines.add(Triple(page, top, handed)) }
        override fun onIndexed(known: Int, total: Int) { indexed = known; of = total }
        override fun onError(error: BookError) { this.error = error }
    }

    private class Kept : MadeStore {
        val files = HashMap<String, ByteArray>()
        override fun get(kind: String, key: String): ByteArray? = files["$kind/$key"]
        override fun put(kind: String, key: String, bytes: ByteArray) { files["$kind/$key"] = bytes }
        override fun drop(bookId: String) { files.clear() }
    }

    private fun words(n: Int, from: Int) = (from until from + n).joinToString(" ") { "w$it" }
    /** Two chapters: fifteen paragraphs of eight words, then five. A page holds five lines of two words, so pages and paragraphs do not line up. */
    private fun paragraphs(n: Int, from: Int) = (0 until n).joinToString("") { "<p>${words(8, from + it * 8)}</p>" }
    private fun book(): ByteArray = Books.epub(listOf(paragraphs(15, 100), paragraphs(5, 300)))
    private fun spec(size: Float = 16f) = LayoutSpec(80f, 100f, size, "serif", "p{line-height:20px}")

    private fun reader(seen: Seen, made: MadeStore = Kept(), text: FakeText = FakeText()): Reader {
        val names = Name.interner()
        return Reader(EpubBook(Zip(ArraySource(book())), names), "book-1-1", names, text, text, "serif", made, InlineWork, seen)
    }

    private fun at(page: Page) = (page.place.node.toLong() shl 32) or page.place.offset.toLong()

    @Test fun eachPageKnowsTheContentsEntryItIsIn() {
        // A book whose few files each hold several chapters: the head must name the chapter being read, not the file's
        // last. A page is in the last entry that starts on it or before it, found by where the entry's anchor is in its
        // file.
        val nav = ("<?xml version=\"1.0\"?><html xmlns=\"http://www.w3.org/1999/xhtml\" xmlns:epub=\"http://www.idpf.org/2007/ops\"><body><nav epub:type=\"toc\"><ol>" +
            "<li><a href=\"text/c0.xhtml#a\">A</a></li><li><a href=\"text/c0.xhtml#b\">B</a></li>" +
            "<li><a href=\"text/c0.xhtml#c\">C</a></li><li><a href=\"text/c1.xhtml\">D</a></li></ol></nav></body></html>").toByteArray()
        val one = "<h2 id=\"a\">A</h2>" + paragraphs(5, 100) + "<h2 id=\"b\">B</h2>" + paragraphs(5, 200) + "<div id=\"c\"><h2>C</h2>" + paragraphs(5, 300) + "</div>"
        val bytes = Books.epub(listOf(one, paragraphs(3, 400)), items = "<item id=\"nav\" href=\"nav.xhtml\" media-type=\"application/xhtml+xml\" properties=\"nav\"/>",
            extra = mapOf("OEBPS/nav.xhtml" to nav))
        val names = Name.interner()
        val book = EpubBook(Zip(ArraySource(bytes)), names)
        val seen = Seen()
        val r = Reader(book, "book-2-1", names, FakeText(), FakeText(), "serif", Kept(), InlineWork, seen, contents = book.contents())
        r.open(spec(), null, 0.0)
        val entries = ArrayList<Int>()
        val opens = ArrayList<Boolean>()
        val texts = ArrayList<String>()
        do {
            entries += seen.current.entry
            opens += seen.current.entryOpens
            r.piecesOf(seen.current) { pieces -> texts += pieces.joinToString(" ") { it.text } }
        } while (r.next())
        assertEquals("every entry met, in order", listOf(0, 1, 2, 3), entries.distinct())
        assertEquals("never back", entries.sorted(), entries)
        // The page that shows B's heading is in B, not still in A; the one before it is in A.
        val b = texts.indexOfFirst { it.split(' ').contains("B") }
        assertEquals(1, entries[b])
        assertEquals(0, entries[b - 1])
        // B begins on that page; the one before is inside A, which began on the first.
        assertTrue(opens[b]); assertFalse(opens[b - 1]); assertTrue(opens[0])
        assertEquals("each entry begins on one page", 4, opens.count { it })
    }

    @Test fun aPageSaysTheFirstContentsEntryThatStartsOnIt() {
        // A part and its first chapter start on the same page: a key back from the chapter's start must not go to the
        // part, the same page, but to what comes before both. The page says the first entry that starts on it.
        val nav = ("<?xml version=\"1.0\"?><html xmlns=\"http://www.w3.org/1999/xhtml\" xmlns:epub=\"http://www.idpf.org/2007/ops\"><body><nav epub:type=\"toc\"><ol>" +
            "<li><a href=\"text/c0.xhtml\">Part I</a><ol><li><a href=\"text/c0.xhtml#a\">One</a></li><li><a href=\"text/c0.xhtml#b\">Two</a></li></ol></li>" +
            "<li><a href=\"text/c1.xhtml\">Part II</a></li></ol></nav></body></html>").toByteArray()
        val one = "<h2 id=\"a\">One</h2>" + paragraphs(5, 100) + "<h2 id=\"b\">Two</h2>" + paragraphs(5, 200)
        val bytes = Books.epub(listOf(one, paragraphs(3, 400)), items = "<item id=\"nav\" href=\"nav.xhtml\" media-type=\"application/xhtml+xml\" properties=\"nav\"/>",
            extra = mapOf("OEBPS/nav.xhtml" to nav))
        val names = Name.interner()
        val book = EpubBook(Zip(ArraySource(bytes)), names)
        val seen = Seen()
        val r = Reader(book, "book-3-1", names, FakeText(), FakeText(), "serif", Kept(), InlineWork, seen, contents = book.contents())
        r.open(spec(), null, 0.0)
        val pages = ArrayList<Page>()
        do pages += seen.current while (r.next())
        assertEquals("the first page is in One", 1, pages[0].entry)
        assertEquals("Part I starts on it first", 0, pages[0].entryFirst)
        val two = pages.indexOfFirst { it.entry == 2 }
        assertTrue(pages[two].entryOpens)
        assertEquals("only Two starts on its page", 2, pages[two].entryFirst)
        assertEquals("nothing starts on a page inside One", -1, pages[1].entryFirst)
    }

    @Test fun aPageSaysWhenTheNextBeginsAnEntryAtItsTop() {
        // One file, three entries, set in Libri's way: Two begins on a page of its own (a forced break), its heading lowered by
        // the chapter opening's empty row and its border drawn before its words; Three in the middle of a line. Only the page
        // before Two's ends an entry (scrolled text stops there, as at a file's end); the file's last page does not (the
        // file's end says it).
        val nav = ("<?xml version=\"1.0\"?><html xmlns=\"http://www.w3.org/1999/xhtml\" xmlns:epub=\"http://www.idpf.org/2007/ops\"><body><nav epub:type=\"toc\"><ol>" +
            "<li><a href=\"text/c0.xhtml#a\">One</a></li><li><a href=\"text/c0.xhtml#b\">Two</a></li><li><a href=\"text/c0.xhtml#c\">Three</a></li></ol></nav></body></html>").toByteArray()
        val one = "<h2 id=\"a\">One</h2>" + paragraphs(12, 100) + "<h2 id=\"b\" style=\"page-break-before:always;border-top:2px solid\">Two</h2>" + paragraphs(16, 200) +
            "<p>w900 <span id=\"c\">w901</span></p>" + paragraphs(16, 300)
        val bytes = Books.epub(listOf(one, paragraphs(3, 400)), items = "<item id=\"nav\" href=\"nav.xhtml\" media-type=\"application/xhtml+xml\" properties=\"nav\"/>",
            extra = mapOf("OEBPS/nav.xhtml" to nav))
        val names = Name.interner()
        val book = EpubBook(Zip(ArraySource(bytes)), names)
        val seen = Seen()
        val r = Reader(book, "book-6-1", names, FakeText(), FakeText(), "serif", Kept(), InlineWork, seen, contents = book.contents())
        r.open(LayoutSpec(80f, 400f, 16f, "serif", "p{line-height:20px}", libriSetting = true), null, 0.0)
        val pages = ArrayList<Page>()
        do pages += seen.current while (r.next())
        // A page ends where the one after it begins; a file's last says nothing.
        for ((a, b) in pages.zipWithNext()) assertEquals(if (a.chapter == b.chapter) b.place else null, a.end)
        val two = pages.indexOfFirst { it.entry == 1 }
        val three = pages.indexOfFirst { it.entry == 2 }
        assertTrue("Three begins pages after Two", three > two + 1)
        assertEquals("only the page before Two's ends an entry", listOf(two - 1), pages.indices.filter { pages[it].endsEntry })
    }

    @Test fun anEntryListedOutOfReadingOrderEndsNoPage() {
        // A list of illustrations at the contents' end sends into One, to a picture on a page of its own (a forced break):
        // the page before it is no end of an entry, so scrolled text runs on into the picture rather than stopping there
        // and jumping to Two, the next entry, skipping the rest of One. One's own end of file still says it.
        val nav = ("<?xml version=\"1.0\"?><html xmlns=\"http://www.w3.org/1999/xhtml\" xmlns:epub=\"http://www.idpf.org/2007/ops\"><body><nav epub:type=\"toc\"><ol>" +
            "<li><a href=\"text/c0.xhtml#a\">One</a></li><li><a href=\"text/c1.xhtml\">Two</a></li>" +
            "<li><a href=\"text/c0.xhtml#p\">Illustrations</a></li></ol></nav></body></html>").toByteArray()
        val one = "<h2 id=\"a\">One</h2>" + paragraphs(12, 100) + "<div id=\"p\" style=\"page-break-before:always\"><p>w500</p></div>" + paragraphs(16, 200)
        val bytes = Books.epub(listOf(one, paragraphs(3, 400)), items = "<item id=\"nav\" href=\"nav.xhtml\" media-type=\"application/xhtml+xml\" properties=\"nav\"/>",
            extra = mapOf("OEBPS/nav.xhtml" to nav))
        val names = Name.interner()
        val book = EpubBook(Zip(ArraySource(bytes)), names)
        val seen = Seen()
        val r = Reader(book, "book-6-2", names, FakeText(), FakeText(), "serif", Kept(), InlineWork, seen, contents = book.contents())
        r.open(LayoutSpec(80f, 400f, 16f, "serif", "p{line-height:20px}", libriSetting = true), null, 0.0)
        val pages = ArrayList<Page>()
        do pages += seen.current while (r.next())
        val picture = pages.indexOfFirst { it.chapter == 0 && it.entry == 2 }
        assertTrue("the listed place begins a page of its own inside One", picture > 0 && pages[picture - 1].chapter == 0)
        assertTrue("no page of One ends an entry", pages.none { it.chapter == 0 && it.endsEntry })
    }

    @Test fun aChapterSetInTheCoversFileStartsAtItsWords() {
        // Some books set the cover picture and chapter one in one file, and their contents send chapter one to that file: the
        // screen gives the cover a row of its own before the book's (here entry 0). Chapter one starts at its words, so the
        // cover's page is in Cover, the next in One, and a jump to One lands past the cover.
        val first = "<p><img src=\"cover.png\" alt=\"\"/></p><h2>One</h2>" + paragraphs(5, 100)
        val bytes = Books.epub(listOf(first, paragraphs(3, 400)), items = "<item id=\"cover\" href=\"text/cover.png\" media-type=\"image/png\"/>",
            extra = mapOf("OEBPS/text/cover.png" to OtherBooks.png(300, 400)))
        val names = Name.interner()
        val book = EpubBook(Zip(ArraySource(bytes)), names)
        val contents = listOf(ContentsEntry("Cover", 0, null, 0), ContentsEntry("One", 0, null, 0),
            ContentsEntry("Two", 1, null, 0))
        val seen = Seen()
        val r = Reader(book, "book-4-1", names, FakeText(), FakeText(), "serif", Kept(), InlineWork, seen, contents = contents)
        r.open(spec(), null, 0.0)
        assertEquals("the cover alone on the first page", 0, seen.current.list.glyphCount)
        assertEquals("the cover's page is in Cover", 0, seen.current.entry)
        r.next()
        assertEquals("the next page is in One", 1, seen.current.entry)
        assertTrue(seen.current.entryOpens)
        r.goToEntry(1)
        assertEquals(0, seen.current.chapter)
        assertEquals("a jump to One lands past the cover", 1, seen.current.index)
        r.goToEntry(0)
        assertEquals(0, seen.current.index)
        r.goToEntry(2)
        assertEquals(1, seen.current.chapter)
    }

    @Test fun anEntryWhoseParagraphRunsOverPagesBeginsOnOneOfThem() {
        // B's anchor is on a paragraph of sixty words, six pages here: only the page its first word is on opens B (a key back
        // from the next page goes to B's start, not past it).
        val nav = ("<?xml version=\"1.0\"?><html xmlns=\"http://www.w3.org/1999/xhtml\" xmlns:epub=\"http://www.idpf.org/2007/ops\"><body><nav epub:type=\"toc\"><ol>" +
            "<li><a href=\"text/c0.xhtml#a\">A</a></li><li><a href=\"text/c0.xhtml#b\">B</a></li></ol></nav></body></html>").toByteArray()
        val one = "<p id=\"a\">" + words(8, 100) + "</p><p id=\"b\">" + words(60, 200) + "</p>"
        val bytes = Books.epub(listOf(one), items = "<item id=\"nav\" href=\"nav.xhtml\" media-type=\"application/xhtml+xml\" properties=\"nav\"/>",
            extra = mapOf("OEBPS/nav.xhtml" to nav))
        val names = Name.interner()
        val book = EpubBook(Zip(ArraySource(bytes)), names)
        val seen = Seen()
        val r = Reader(book, "book-5-1", names, FakeText(), FakeText(), "serif", Kept(), InlineWork, seen, contents = book.contents())
        r.open(spec(), null, 0.0)
        val pages = ArrayList<Page>()
        do pages += seen.current while (r.next())
        assertTrue("B runs over several pages", pages.count { it.entry == 1 } > 2)
        assertEquals("B begins on one of them", 1, pages.count { it.entry == 1 && it.entryOpens })
        assertEquals(1, pages.count { it.entryFirst == 1 })
    }

    @Test fun aBookOpenedAgainWithItsShapedWordsShapesNoneOfThemAgain() {
        // A kept book reopened: the reader is given the words the last one shaped (KeptBooks keeps them), so the same
        // pages ask the platform for nothing; a reader made afresh shapes them all again.
        val text = FakeText()
        val first = reader(Seen(), text = text)
        first.open(spec(), null, 0.0)
        val shapedOnce = text.shapedRuns
        assertTrue(shapedOnce > 0)
        val kept = first.shapedWords
        assertTrue("it says how much it holds", kept.bytes > 0)
        first.close()
        val names = Name.interner()
        val again = Reader(EpubBook(Zip(ArraySource(book())), names), "book-1-1", names, text, text, "serif", Kept(), InlineWork, Seen(), words = kept)
        again.open(spec(), null, 0.0)
        assertEquals("nothing shaped again", shapedOnce, text.shapedRuns)
        val fresh = reader(Seen(), text = text)
        fresh.open(spec(), null, 0.0)
        assertTrue("a fresh reader shapes again", text.shapedRuns > shapedOnce)
    }

    @Test fun aPageSaysWhereEachOfItsLinesStarts() {
        // Scrolled text comes to rest on a line: each page lists its rows' tops, from its first row's.
        val seen = Seen()
        reader(seen).open(spec(), null, 0.0)
        for (page in listOf(seen.current, seen.next!!)) {
            assertTrue(page.rowTops.size >= 3)
            assertArrayEquals(FloatArray(page.rowTops.size) { it * 20f }, page.rowTops, 0.01f)
            // And where each ends, its line box's foot: scrolled text at rest shows only lines that end above its foot.
            assertArrayEquals(FloatArray(page.rowTops.size) { it * 20f + 20f }, page.rowBottoms, 0.01f)
        }
    }

    @Test fun opensOnTheFirstPageWithTheNextOneReady() {
        val seen = Seen()
        val r = reader(seen)
        r.open(spec(), null, 0.0)
        assertNull(seen.error); assertNull(seen.previous)
        assertEquals(0, seen.current.chapter); assertEquals(0, seen.current.index)
        assertEquals(1, seen.next!!.index); assertTrue(seen.current.list.glyphCount > 0)
        assertFalse("there is nothing before the first page", r.previous())
    }

    @Test fun aNewBooksFirstPageIsLaidOutAloneAndIsTheSamePage() {
        val seen = Seen()
        val text = FakeText()
        val r = reader(seen, text = text)
        r.open(spec(), null, 0.0)
        val quick = seen.firstOfEach[0]
        val full = seen.current
        assertTrue("it was handed over before its neighbors", seen.handed >= 2)
        assertEquals(0, quick.index)
        assertEquals(full.list.glyphCount, quick.list.glyphCount)
        assertArrayEquals(full.list.glyphIds.copyOf(full.list.glyphCount), quick.list.glyphIds.copyOf(quick.list.glyphCount))
        assertArrayEquals(full.list.glyphPositions.copyOf(full.list.glyphCount * 2), quick.list.glyphPositions.copyOf(quick.list.glyphCount * 2), 0f)
    }

    @Test fun turnsThroughAChaptersEndAndBack() {
        val seen = Seen()
        val r = reader(seen)
        r.open(spec(), null, 0.0)
        var turns = 0
        while (seen.current.chapter == 0 && turns < 100) { assertTrue(r.next()); turns++ }
        assertEquals(1, seen.current.chapter); assertEquals(0, seen.current.index)
        assertEquals("the page before is the last of the chapter before", 0, seen.previous!!.chapter)
        assertEquals(turns - 1, seen.previous!!.index)
        assertTrue(r.previous())
        assertEquals(0, seen.current.chapter); assertEquals(turns - 1, seen.current.index)
        assertEquals(1, seen.next!!.chapter)
    }

    @Test fun stopsAtTheBooksEnd() {
        val seen = Seen()
        val r = reader(seen)
        r.open(spec(), null, 0.0)
        var guard = 0
        while (r.next() && guard++ < 200) { /* turn */ }
        assertEquals(1, seen.current.chapter); assertNull(seen.next)
        assertFalse(r.next())
    }

    @Test fun aNewTypeSizeKeepsTheFirstWordOnThePage() {
        val seen = Seen()
        val r = reader(seen)
        r.open(spec(), null, 0.0)
        repeat(3) { r.next() }
        val word = at(seen.current)
        r.respec(spec(20f))
        assertTrue("the page starts at or before the word", at(seen.current) <= word)
        assertTrue("and the next page starts after it", at(seen.next!!) > word)
    }

    // A new layout shows the page holding the place's word but keeps the place itself: taking that page's first word as
    // the place (at or before the old one) would start the next layout from there and drift back a page at a time.
    @Test fun aSizeAndBackAgainReturnsTheSameFirstWord() {
        val seen = Seen()
        val r = reader(seen)
        r.open(spec(), null, 0.0)
        repeat(5) { r.next() }
        val word = at(seen.current)
        r.respec(spec(20f))
        r.respec(spec())
        assertEquals("A, B, then A again: the page shown first", word, at(seen.current))
    }

    @Test fun twentyChangesOfTypeSizeKeepThePlace() {
        val seen = Seen()
        val r = reader(seen)
        r.open(spec(), null, 0.0)
        repeat(5) { r.next() }
        val word = at(seen.current)
        // Up a size and back, ten times over: each return to the first size is a chance to drift.
        for (i in 0 until 20) r.respec(spec(if (i % 2 == 0) 20f else 16f))
        assertEquals("after twenty sizes, the page at the first size is the same page", word, at(seen.current))
    }

    @Test fun aTurnAfterANewSizeStartsFromThePageShown() {
        val seen = Seen()
        val r = reader(seen)
        r.open(spec(), null, 0.0)
        repeat(3) { r.next() }
        r.respec(spec(20f))
        val shown = at(seen.current)
        r.next(); r.previous()
        assertEquals("a turn forward and back at the new size lands on the page it left", shown, at(seen.current))
    }

    // An index saved under the same key that no longer fits the layout (a font or the hyphenation changed, which the key
    // does not name) is made again, not used as it is.
    @Test fun aSavedIndexThatNoLongerFitsIsMadeAgain() {
        val made = Kept()
        val seen = Seen()
        reader(seen, made).open(spec(), null, 0.0)
        val key = made.files.keys.single { it.startsWith("index/") }
        val right = made.files.getValue(key)
        // The same key, the first chapter's pages wrong.
        val wrong = PageIndex.read(right, 2, spec().key)!!
        val bad = PageIndex(2, spec().key)
        bad.set(0, intArrayOf(0, 0))
        bad.set(1, wrong.startsIn(1)!!)
        made.files[key] = bad.write()
        val again = Seen()
        reader(again, made).open(spec(), null, 0.0)
        assertArrayEquals("made again and saved as it is", right, made.files.getValue(key))
        assertEquals(seen.current.of, again.current.of)
    }

    @Test fun pageNumbersComeWhenTheWholeBookIsKnownAndTheIndexIsSaved() {
        val seen = Seen()
        val made = Kept()
        val r = reader(seen, made)
        r.open(spec(), null, 0.0)
        assertEquals(2, seen.indexed); assertEquals(2, seen.of)
        assertEquals(0, seen.current.number); assertTrue(seen.current.of > 5)
        assertEquals(1, made.files.size)
        assertTrue(r.goToPage(seen.current.of - 1))
        assertEquals(1, seen.current.chapter); assertNull(seen.next)
        assertEquals(seen.current.of - 1, seen.current.number)
        assertEquals("the last page of its chapter", seen.current.chapterPages - 1, seen.current.index)
    }

    @Test fun opensAtASavedCfiOnTheSameWords() {
        val made = Kept()
        val first = Seen()
        val r = reader(first, made)
        r.open(spec(), null, 0.0)
        repeat(9) { r.next() }
        val left = first.current
        var cfi = ""
        r.cfiOf(left.place) { cfi = it }
        assertTrue(cfi, cfi.startsWith("epubcfi(/6/2!/4/"))
        r.close()

        val fresh = Seen()
        reader(fresh).open(spec(), cfi, 0.0)
        assertEquals("with no saved index the CFI alone finds the page", left.index, fresh.current.index)
        assertEquals(left.chapter, fresh.current.chapter)

        val again = Seen()
        reader(again, made).open(spec(), cfi, left.fraction)
        assertTrue("with the index saved the page comes at once and stays", again.firstOfEach.all { it.index == left.index && it.chapter == left.chapter })

        val lost = Seen()
        reader(lost).open(spec(), "epubcfi(/6/40!/4/2/1:0)", 0.0)
        assertEquals("a CFI from another book is passed over", 0, lost.current.index)
    }

    @Test fun aBookOpenedBeforeShowsItsSavedPageAfterLayingOutThatPageAlone() {
        val made = Kept()
        val first = Seen()
        val r = reader(first, made)
        r.open(spec(), null, 0.0)
        repeat(7) { r.next() } // well into the first chapter
        val left = first.current
        r.close()

        val text = FakeText()
        val seen = Seen(text)
        val again = reader(seen, made, text)
        again.open(spec(), null, left.fraction)
        val quick = seen.firstOfEach[0]
        assertEquals(left.chapter, quick.chapter); assertEquals(left.index, quick.index)
        assertEquals("page numbers are there from the first page handed over", left.number, quick.number)
        assertEquals(left.list.glyphCount, quick.list.glyphCount)
        assertArrayEquals(left.list.glyphIds.copyOf(left.list.glyphCount), quick.list.glyphIds.copyOf(quick.list.glyphCount))
        assertArrayEquals(left.list.glyphPositions.copyOf(left.list.glyphCount * 2), quick.list.glyphPositions.copyOf(quick.list.glyphCount * 2), 0.01f) // the same to a hundredth of a pixel
        assertEquals(left.index, seen.current.index); assertEquals(left.index - 1, seen.previous!!.index)
        assertTrue("only the paragraphs that page touches were shaped, not the chapter's 120 words: ${seen.shapedAtFirstPage}", seen.shapedAtFirstPage in 1..40)
    }

    @Test fun goesByFractionAndComesBack() {
        val seen = Seen()
        val r = reader(seen)
        r.open(spec(), null, 0.0)
        r.goToFraction(0.99)
        assertEquals(1, seen.current.chapter)
        assertTrue(r.back())
        assertEquals(0, seen.current.chapter); assertEquals(0, seen.current.index)
        assertFalse(r.back())
    }

    @Test fun givesAPagesTextAParagraphAtATimeForTheScreenReader() {
        val seen = Seen()
        val r = reader(seen)
        r.open(spec(), null, 0.0)
        var pieces: List<TextPiece> = emptyList()
        r.piecesOf(seen.current) { pieces = it }
        assertEquals("the first paragraph whole, as the page shows it", words(8, 100), pieces[0].text)
        assertTrue("in reading order, nothing past the page's foot", pieces.zipWithNext().all { (a, b) -> b.top >= a.bottom } && pieces.all { it.bottom <= 100.01f && !it.picture })
        var next: List<TextPiece> = emptyList()
        r.piecesOf(seen.next!!) { next = it }
        val read = (pieces + next).flatMap { it.text.split(' ') }.map { it.removePrefix("w").toInt() }
        assertEquals("the next page goes on from the word after this one's last", (100 until 100 + read.size).toList(), read)
    }

    private fun sameDrawing(a: Page, b: Page) {
        assertEquals(a.place, b.place)
        assertEquals(a.list.glyphCount, b.list.glyphCount)
        assertArrayEquals(a.list.glyphIds.copyOf(a.list.glyphCount), b.list.glyphIds.copyOf(b.list.glyphCount))
        assertArrayEquals(a.list.glyphPositions.copyOf(a.list.glyphCount * 2), b.list.glyphPositions.copyOf(b.list.glyphCount * 2), 0.01f)
    }

    /** A book whose first chapter is long (some 70,000 characters), then a short one. */
    // Scrolled text reopened at a line deep in its page (left after a fast fling): the line's top came only when asked
    // after the page, behind its neighbors' layout, so the page showed from its top and then jumped (2026-12-20). Now it
    // comes with the first page handed, with the page after, whose lines show under it.
    @Test fun scrolledTextReopenedAtALineIsToldItsTopWithTheFirstPage() {
        val made = Kept()
        val first = Seen()
        val r = reader(first, made)
        r.open(spec(), null, 0.0)
        repeat(7) { r.next() }
        val left = first.current
        var line: Place? = null
        r.placeFrom(left, 65f) { line = it } // the fourth of the page's five lines
        val place = line!!
        var top = -1f
        r.lineTop(left, place) { top = it ?: -1f }
        assertTrue("the line is below the page's top: $top", top > 0f)
        var cfi = ""
        r.cfiOf(place) { cfi = it }
        r.close()

        val seen = Seen()
        reader(seen, made).open(spec(), cfi, left.fraction, land = true)
        assertNull(seen.error)
        assertEquals(left.index, seen.firstOfEach[0].index)
        assertTrue("told with the first page handed: ${seen.lines}", seen.lines.isNotEmpty() && seen.lines[0].third == 1)
        assertEquals(left.index, seen.lines[0].first.index)
        assertEquals(top, seen.lines[0].second, 0.01f)
        assertEquals("the page after came with it", left.index + 1, seen.nextOfEach[0]?.index)

        val paged = Seen()
        reader(paged, made).open(spec(), cfi, left.fraction)
        assertTrue("not asked for, no line is told", paged.lines.isEmpty())
        assertNull("and the quick page comes alone, as before", paged.nextOfEach[0])
    }

    private fun longBook(): ByteArray = Books.epub(listOf(paragraphs(1100, 100), paragraphs(5, 20000)))
    private fun longReader(seen: Seen, made: MadeStore = Kept(), text: FakeText = FakeText()): Reader {
        val names = Name.interner()
        return Reader(EpubBook(Zip(ArraySource(longBook())), names), "book-9-1", names, text, text, "serif", made, InlineWork, seen)
    }

    // A book opened at its saved place deep in a long chapter before its page index for these settings is saved (a huge
    // chapter takes seconds to lay out on a phone): the saved page is laid out alone, from its own paragraph, and shown
    // before the chapter is.
    @Test fun aSavedPlaceWithNoIndexShowsItsPageBeforeItsChapterIsLaidOut() {
        val first = Seen()
        val r = longReader(first)
        r.open(spec(), null, 0.9) // deep in the first chapter
        val left = first.current
        assertEquals(0, left.chapter)
        var cfi = ""
        r.cfiOf(left.place) { cfi = it }
        r.close()

        val text = FakeText()
        val seen = Seen(text)
        longReader(seen, Kept(), text).open(spec(), cfi, left.fraction)
        assertNull(seen.error)
        val quick = seen.firstOfEach[0]
        assertEquals(left.chapter, quick.chapter)
        sameDrawing(left, quick)
        assertEquals("its chapter's page count is not known yet", -1, quick.chapterPages)
        assertTrue("only the paragraphs from the page's own were shaped, not the chapter's 8,800 words: ${seen.shapedAtFirstPage}", seen.shapedAtFirstPage in 1..40)
        assertTrue("the page after it came with it, ready for a turn", seen.nextOfEach[0] != null && seen.handed >= 2)
        // Then the chapter is laid out and the same page comes again with its number and its neighbors.
        assertEquals(left.index, seen.current.index)
        assertEquals(left.chapterPages, seen.current.chapterPages)
        sameDrawing(left, seen.current)
        assertEquals(left.index - 1, seen.previous!!.index)
    }

    // A place saved under other settings (a page height since changed, a layout of another build) is no page's first word
    // now. The first page shown must be the chapter's own page that holds it, not one cut at the place's line that the
    // chapter's page then replaces: the text was seen to rearrange itself as the book opened.
    @Test fun aPlaceSavedUnderOtherSettingsShowsTheChaptersOwnPageFirst() {
        val first = Seen()
        val r = reader(first)
        r.open(spec(), null, 0.0)
        repeat(9) { r.next() }
        val left = first.current
        var cfi = ""
        r.cfiOf(left.place) { cfi = it }
        r.close()

        val seen = Seen()
        // Other settings: a page a little shorter, so the saved word falls inside a page of the new layout.
        val other = LayoutSpec(80f, 70f, 16f, "serif", "p{line-height:20px}")
        reader(seen, Kept()).open(other, cfi, left.fraction)
        assertNull(seen.error)
        val shownFirst = seen.firstOfEach[0]
        sameDrawing(seen.current, shownFirst)
        assertEquals("the first page handed is the chapter's own, with its number", seen.current.index, shownFirst.index)
    }

    private val capped = "p{margin:0}.cap{float:left;font-size:3em;line-height:1}"

    // A capital floated at a chapter's start reaches only as far down as it is tall: a page from a saved place far after
    // it is laid out from its own paragraph, not from the float's (which laid the whole chapter out first). The book's own
    // cap, and Libri's under a heading with Drop caps on.
    @Test fun aSavedPlaceFarAfterAFloatedCapShowsItsPageBeforeItsChapterIsLaidOut() {
        val own = Books.epub(listOf("<p><span class=\"cap\">T</span>${words(30, 1)}</p>" + paragraphs(1100, 100), paragraphs(5, 20000)), capped)
        val made = Books.epub(listOf("<h2>Chapter</h2><p>The ${words(30, 1)}</p>" + paragraphs(1100, 100), paragraphs(5, 20000)))
        val caps = LayoutSpec(80f, 100f, 16f, "serif", "p{line-height:20px}", "en", dropCaps = true, libriSetting = true)
        for ((bytes, spec) in listOf(own to spec(), made to caps)) {
            fun capped(seen: Seen, text: FakeText = FakeText()): Reader {
                val names = Name.interner()
                return Reader(EpubBook(Zip(ArraySource(bytes)), names), "book-10-1", names, text, text, "serif", Kept(), InlineWork, seen)
            }
            val first = Seen()
            val r = capped(first)
            r.open(spec, null, 0.9)
            val left = first.current
            var cfi = ""
            r.cfiOf(left.place) { cfi = it }
            r.close()

            val text = FakeText()
            val seen = Seen(text)
            capped(seen, text).open(spec, cfi, left.fraction)
            assertNull(seen.error)
            sameDrawing(left, seen.firstOfEach[0])
            assertTrue("Drop caps ${spec.dropCaps}: only the paragraphs from the page's own were shaped, not the chapter's 8,800 words: ${seen.shapedAtFirstPage}", seen.shapedAtFirstPage in 1..40)
        }
    }

    // Reopened with its page index kept, a book that floats its own capitals gets a quick first page, and it is the page
    // the reader settles on; with Drop caps on too (Libri's cap is made neither inside the book's nor after it).
    @Test fun aBookWithItsOwnFloatedCapsReopensOnAQuickPageThatIsTheRightOne() {
        val bytes = Books.epub((1..3).map { "<h2>Chapter $it</h2><p><span class=\"cap\">T</span>${words(30, it * 10000)}</p>" + paragraphs(300, it * 10000 + 100) }, capped)
        for (caps in listOf(false, true)) {
            val spec = LayoutSpec(80f, 100f, 16f, "serif", "p{line-height:20px}", "en", dropCaps = caps, libriSetting = true)
            val made = Kept()
            for (f in listOf(0.2, 0.5, 0.8)) {
                val names = Name.interner()
                Reader(EpubBook(Zip(ArraySource(bytes)), names), "book-11-1", names, FakeText(), FakeText(), "serif", made, InlineWork, Seen()).apply { open(spec, null, f); close() }
                val text = FakeText()
                val seen = Seen(text)
                val again = Name.interner()
                Reader(EpubBook(Zip(ArraySource(bytes)), again), "book-11-1", again, text, text, "serif", made, InlineWork, seen).open(spec, null, f)
                assertNull(seen.error)
                sameDrawing(seen.current, seen.firstOfEach[0])
                assertTrue("Drop caps $caps, at $f: a quick first page, not its chapter's 2,430 words: ${seen.shapedAtFirstPage}", seen.shapedAtFirstPage in 1..100)
            }
        }
    }

    /** What every hand-over brought, with how many words had been shaped by then. */
    private class Handed(private val text: FakeText) : ReaderListener {
        val pages = ArrayList<Page>()
        val nexts = ArrayList<Page?>()
        val shaped = ArrayList<Int>()
        override fun onPages(previous: Page?, current: Page, next: Page?) { pages += current; nexts += next; shaped += text.shapedRuns }
        override fun onIndexed(known: Int, total: Int) {}
        override fun onError(error: BookError) { throw AssertionError(error) }
    }

    /** A reader of `bytes` opened at its first page with its page index already saved, so nothing else is laid out yet. */
    private fun openedBefore(bytes: ByteArray, text: FakeText, seen: ReaderListener): Reader {
        val made = Kept()
        val names = Name.interner()
        Reader(EpubBook(Zip(ArraySource(bytes)), names), "book-3-1", names, FakeText(), FakeText(), "serif", made, InlineWork, Handed(FakeText())).apply { open(spec(), null, 0.0); close() }
        val again = Name.interner()
        return Reader(EpubBook(Zip(ArraySource(bytes)), again), "book-3-1", again, text, text, "serif", made, InlineWork, seen).also { it.open(spec(), null, 0.0) }
    }

    // A jump to a chapter not visited yet shows its first page once the chapter's first pages are laid out, not the whole
    // chapter: on a phone shaping a big chapter's words is most of a jump.
    @Test fun aJumpShowsTheChaptersFirstPageBeforeTheWholeChapterIsLaidOut() {
        val bytes = Books.epub(listOf(paragraphs(3, 100), paragraphs(30, 1000)))
        val text = FakeText()
        val seen = Handed(text)
        val r = openedBefore(bytes, text, seen)
        val before = text.shapedRuns
        val from = seen.pages.size
        r.goToChapter(1, null)
        val quick = seen.pages[from]
        val last = seen.pages.last()
        assertEquals(1, quick.chapter); assertEquals(0, quick.index)
        assertTrue("a few pages' words shaped, not the chapter's 240: ${seen.shaped[from] - before}", seen.shaped[from] - before in 1..60)
        assertEquals(1, last.chapter); assertEquals(0, last.index)
        sameDrawing(last, quick)
        assertTrue("then the whole chapter", text.shapedRuns - before > 200)
    }

    // A contents entry's anchor may stand anywhere on its page: the chapter is laid out from its start to a page past the
    // anchor, so the page shown first is the chapter's own, its number too.
    @Test fun aJumpToAnAnchorShowsItsPageBeforeTheWholeChapterIsLaidOut() {
        val bytes = Books.epub(listOf(paragraphs(3, 100), paragraphs(10, 1000) + "<p id=\"x\">${words(8, 2000)}</p>" + paragraphs(30, 3000)))
        val text = FakeText()
        val seen = Handed(text)
        val r = openedBefore(bytes, text, seen)
        val before = text.shapedRuns
        val from = seen.pages.size
        r.goToChapter(1, "x")
        val quick = seen.pages[from]
        val last = seen.pages.last()
        assertEquals(1, last.chapter)
        assertTrue("the anchor's page, past the first", last.index > 3)
        assertEquals(last.index, quick.index)
        sameDrawing(last, quick)
        assertTrue("the words up to a page past the anchor shaped, not the chapter's 330: ${seen.shaped[from] - before}", seen.shaped[from] - before in 1..150)
    }

    // A link to an empty anchor just before a chapter's page break (how a Project Gutenberg book's own contents page links
    // its chapters) goes to the page its words are on, the chapter's own, not the page before the break.
    @Test fun aJumpToAnEmptyAnchorBeforeAPageBreakGoesWhereItsWordsAre() {
        val chapter = paragraphs(6, 1000) + "<p><a id=\"link2\"></a></p><h2 id=\"head2\" style=\"page-break-before:always\">${words(3, 1900)}</h2>" + paragraphs(6, 2000)
        val bytes = Books.epub(listOf(paragraphs(3, 100), chapter))
        val text = FakeText()
        val seen = Handed(text)
        val r = openedBefore(bytes, text, seen)
        r.goToChapter(1, "head2")
        val heading = seen.pages.last()
        assertEquals(1, heading.chapter)
        assertTrue("the heading begins a page past the first", heading.index > 0)
        r.goToChapter(1, "link2")
        val anchor = seen.pages.last()
        assertEquals(1, anchor.chapter)
        assertEquals("the anchor's words' page, not the one before the break", heading.index, anchor.index)
        // The anchor inside the heading, the break on the chapter's block round it (Project Gutenberg's newer books).
        val inside = paragraphs(6, 1000) + "<div style=\"page-break-before:always\"><h2 id=\"head3\"><a id=\"link3\"></a> ${words(3, 1900)}</h2>" + paragraphs(6, 2000) + "</div>"
        val r3 = openedBefore(Books.epub(listOf(paragraphs(3, 100), inside)), text, seen)
        r3.goToChapter(1, "head3")
        val h3 = seen.pages.last()
        assertTrue("the heading begins a page past the first", h3.index > 0)
        r3.goToChapter(1, "link3")
        assertEquals("inside the heading too", h3.index, seen.pages.last().index)
    }

    // Project Gutenberg's own contents page links each chapter to an empty anchor in a paragraph, then a spacer of empty
    // lines, then the heading, which its stylesheet starts on a new page: the anchor and the spacer end the page before.
    // The jump goes to the heading's page, where the anchor's first words are.
    @Test fun aJumpToAGutenbergAnchorGoesToItsHeadingsPage() {
        val chapter = paragraphs(6, 1000) +
            "<p><a id=\"link2HCH0001\"><!--  H2 anchor --> </a></p><div style=\"height: 4em;\"><br/><br/><br/><br/></div>" +
            "<h2 id=\"pgepubid00005\" style=\"page-break-before:always\">${words(3, 1900)}</h2>" + paragraphs(6, 2000)
        val text = FakeText()
        val seen = Handed(text)
        val r = openedBefore(Books.epub(listOf(paragraphs(3, 100), chapter)), text, seen)
        r.goToChapter(1, "pgepubid00005")
        val heading = seen.pages.last()
        assertTrue("the heading begins a page past the first", heading.index > 0)
        r.goToChapter(1, "link2HCH0001")
        assertEquals("the heading's page, not the spacer's", heading.index, seen.pages.last().index)
    }

    // The same anchor left at the end of a file, the book cut into files at the chapter's heading (as Project Gutenberg's
    // books are): nothing of it shows after it in its file, so the jump goes to the next file, where its chapter begins.
    @Test fun aJumpToAnAnchorAtItsFilesEndGoesToTheNextFile() {
        val end = paragraphs(6, 1000) + "<p><a id=\"link2\"> </a></p><div style=\"height:4em\"><br/><br/></div>"
        val bytes = Books.epub(listOf(paragraphs(3, 100), end, "<h2>${words(3, 1900)}</h2>" + paragraphs(6, 2000)))
        val text = FakeText()
        val seen = Handed(text)
        val r = openedBefore(bytes, text, seen)
        r.goToChapter(1, "link2")
        val shown = seen.pages.last()
        assertEquals("the chapter after the anchor's file", 2, shown.chapter)
        assertEquals(0, shown.index)
        // An anchor with words after it in its file stays in its file.
        r.goToChapter(1, null)
        assertEquals(1, seen.pages.last().chapter)
    }

    // A chapter the jump's first pages already lay out whole is kept as it is, and reads on like any other.
    @Test fun aJumpToAShortChapterReadsOnFromIt() {
        val bytes = Books.epub(listOf(paragraphs(3, 100), paragraphs(2, 1000), paragraphs(3, 2000)))
        val text = FakeText()
        val seen = Handed(text)
        val r = openedBefore(bytes, text, seen)
        r.goToChapter(1, null)
        val shown = seen.pages.last()
        assertEquals(1, shown.chapter); assertEquals(0, shown.index); assertEquals(4, shown.chapterPages)
        assertTrue(r.next())
        assertEquals(1, seen.pages.last().index)
        var guard = 0
        while (seen.pages.last().chapter == 1 && guard++ < 20) assertTrue(r.next())
        assertEquals(2, seen.pages.last().chapter); assertEquals(0, seen.pages.last().index)
        assertTrue(r.previous())
        assertEquals(1, seen.pages.last().chapter); assertEquals(3, seen.pages.last().index)
    }

    // ---- the place kept when the page's size changes at opening ----

    /** The reading thread as a queue the test empties, so a call made while a task runs waits its turn as on the phone. */
    private class QueuedWork : Work {
        private val queue = java.util.ArrayDeque<Runnable>()
        override fun reading(task: Runnable) { queue.add(task) }
        override fun background(task: Runnable) {}
        override fun main(task: Runnable) = task.run()
        fun run() { while (true) (queue.poll() ?: break).run() }
    }

    /** A shaper that calls `hook` once, when it is first asked for a word starting with `trigger`. */
    private class HookText(private val trigger: String, private val inner: FakeText = FakeText()) : Fonts by inner, Shaper {
        var hook: (() -> Unit)? = null
        override fun shape(face: Int, text: CharArray, start: Int, end: Int, rtl: Boolean, out: GlyphBuffer): Float {
            val h = hook
            if (h != null && String(text, start, end - start).startsWith(trigger)) { hook = null; h() }
            return inner.shape(face, text, start, end, rtl, out)
        }
    }

    private fun narrow(w: Float = 80f) = LayoutSpec(w, 100f, 16f, "serif", "p{line-height:20px}")
    private val threeChapters by lazy { Books.epub(listOf(paragraphs(10, 100), paragraphs(300, 10000), paragraphs(5, 90000))) }

    private fun savedPlace(): String {
        val names = Name.interner(); val seen = Seen(); val text = FakeText()
        val r = Reader(EpubBook(Zip(ArraySource(threeChapters)), names), "b", names, text, text, "serif", Kept(), InlineWork, seen)
        r.open(narrow(), null, 0.0)
        r.goToFraction(0.5)
        var cfi = ""
        r.cfiOf(seen.current.place) { cfi = it }
        return cfi
    }

    private fun openedAt(cfi: String, resize: Boolean): Page {
        val names = Name.interner(); val seen = Seen(); val work = QueuedWork()
        // A word near the long chapter's end: only the chapter's full layout shapes it.
        val text = HookText("w12300")
        val r = Reader(EpubBook(Zip(ArraySource(threeChapters)), names), "b", names, text, text, "serif", Kept(), work, seen)
        if (resize) text.hook = { r.respec(narrow(90f)) }
        r.open(narrow(), cfi, 0.5)
        work.run()
        return seen.current
    }

    /** Guard: opened at a saved place with nothing changing, the book shows that place. */
    @Test fun aBookOpensAtItsSavedPlace() {
        val p = openedAt(savedPlace(), resize = false)
        assertEquals(1, p.chapter)
        assertEquals(0.5, p.fraction, 0.05)
    }

    /** The page's size changes while the chapter is first laid out (bars hiding, the phone turned): the place stays. */
    @Test fun thePlaceIsKeptWhenThePagesSizeChangesAtOpening() {
        val p = openedAt(savedPlace(), resize = true)
        assertEquals("the chapter of the saved place", 1, p.chapter)
        assertEquals("the saved place, not the book's start", 0.5, p.fraction, 0.05)
    }
}
