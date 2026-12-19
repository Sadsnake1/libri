package libri.desk

import libri.core.reader.BookFont
import libri.core.reader.BuiltInFont
import libri.core.reader.DEFAULT_SETTINGS
import libri.core.reader.bookCss
import libri.engine.book.BookSession
import libri.engine.book.Reader
import libri.engine.book.SearchHit
import libri.engine.book.TextBooks
import libri.engine.io.ChannelSource
import libri.engine.layout.ChapterLayout
import libri.engine.layout.LayoutSpec
import libri.engine.place.Search
import libri.engine.render.DisplayList
import libri.engine.text.Hyphenator
import libri.engine.util.IntList
import libri.engine.xml.Name
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.system.exitProcess

/**
 * The desk tool: the engine on a computer, for work that needs no phone.
 *
 *   render <book>      <chapter> <page> <out.png>   draws one page ("table" for the page: the first with a table)
 *   bench  <book> <chapter> [runs]             times the engine on one chapter
 *   open   <book> <chapter> [at] [runs]        times the reader opening at a saved place with no page index (Opening)
 *   jump   <book> <chapter> [runs] [at]        times the reader's jump to a chapter not visited yet; with `at`, into it (Opening)
 *   book   <book>                              lays out the whole book, counts pages
 *   search <book> <words…>                     times the reader's search of the whole book
 *   info   <book>                              prints its details and contents list
 *   sweep  <folder>                            every book in it at two page sizes: what it costs, what went odd, failed or was slowest, by counts only (Sweep)
 *   height <tile.png> <dx> <dy> <lit> <flat> <height.png> [relit.png]   a paper's height from its lit tile (Heighten)
 *
 * The page is 390 × 844 px with a 335.4375 × 748 text area at 3× unless LIBRI_PAGE says otherwise
 * ("width,height,textWidth,textHeight,scale,fontSize"). LIBRI_FONT names the reading font file (else the shipped Literata);
 * LIBRI_CSS, when set, is the reader's sheet (as the app's ReaderCss writes it, e.g. "p{text-align:justify}");
 * LIBRI_CSS=app is the phone's own sheet at Libri's default settings (justified, hyphens, its line height), at the page's
 * type size: a sweep with it sets the books as a reader first sees them.
 * LIBRI_SET=libri lays out in Libri's way of setting a book (LayoutSpec.libriSetting), as the reader's Chapter openings.
 * LIBRI_FIRST_FIT=1 sets every paragraph by first fit (the engine's fallback) instead of total fit, to compare;
 * LIBRI_HYPHENS=stand-in hyphenates with [StandInHyphens], a rough rule for timing the hyphenation path (the desk
 * has no real hyphenator).
 */
fun main(args: Array<String>) {
    if (args.size < 2) { println("render <epub> <chapter> <page> <out.png> | bench <epub> <chapter> [runs] | book <epub> | search <epub> <words> | sweep <folder>"); return }
    val page = (System.getenv("LIBRI_PAGE") ?: "390,844,335.4375,748,3,16").split(',').map { it.toFloat() }
    val font = System.getenv("LIBRI_FONT")?.let { File(it) }?.takeIf { it.exists() } ?: File("app/src/main/assets/fonts/Literata.ttf")
    val sheet = System.getenv("LIBRI_CSS")
    fun sheetAt(fontSize: Float): String = if (sheet == "app") appSheet(fontSize) else sheet ?: ""
    val readerCss = sheetAt(page[5])
    val hyphens = if (System.getenv("LIBRI_HYPHENS") == "stand-in") StandInHyphens else Hyphenator.None
    val spec = LayoutSpec(page[2], page[3], page[5], "serif", readerCss, "en", libriSetting = System.getenv("LIBRI_SET") == "libri")
    val left = (page[0] - page[2]) / 2f
    val top = (page[1] - page[3]) / 2f
    fun open(text: AwtText): BookSession {
        val names = Name.interner()
        return BookSession(TextBooks.open(ChannelSource.of(File(args[1])), names), names, text, text, "serif", hyphens)
            .also { it.firstFitOnly = System.getenv("LIBRI_FIRST_FIT") == "1" }
    }
    if (args[0] == "height") { Heighten.run(args); return }
    when (args[0]) {
        "render" -> {
            val text = AwtText(font)
            val session = open(text)
            val layout = ChapterLayout()
            session.layout(args[2].toInt(), spec, layout)
            val list = DisplayList()
            // "table" for the page: the first page with a table on it.
            val pageNumber = if (args[3] == "table") (0 until layout.rowCount).firstOrNull { layout.rowFlags[it] and ChapterLayout.BAND != 0 }?.let { layout.pageOfRow(it) } ?: 0 else args[3].toInt()
            session.page(layout, pageNumber, left, top, list)
            val image = BufferedImage((page[0] * page[4]).toInt(), (page[1] * page[4]).toInt(), BufferedImage.TYPE_INT_RGB)
            val g = image.createGraphics()
            g.color = Color.WHITE
            g.fillRect(0, 0, image.width, image.height)
            list.draw(AwtPen(g, text, page[4], Color.BLACK))
            g.dispose()
            ImageIO.write(image, "png", File(args[4]))
            println("pages ${layout.pageCount} rows ${layout.rowCount} paragraphs ${layout.paragraphs} glyphs ${list.glyphCount} runs ${list.runCount}")
        }
        // A chapter's markup as the engine reads it, for looking into a book that lays out oddly: html <book> <chapter>.
        "html" -> {
            val names = Name.interner()
            val book = TextBooks.open(ChannelSource.of(File(args[1])), names)
            println(String(book.chapterBytes(args[2].toInt()), Charsets.UTF_8))
        }
        "bench" -> {
            val chapter = args[2].toInt()
            val runs = args.getOrNull(3)?.toInt() ?: 30
            // Cold: a fresh session, nothing shaped, the code not yet compiled by the JVM.
            var t = System.nanoTime()
            var text = AwtText(font)
            var session = open(text)
            val coldOpen = (System.nanoTime() - t) / 1e6
            val layout = ChapterLayout()
            session.layout(chapter, spec, layout)
            val list = DisplayList()
            session.page(layout, 0, left, top, list)
            val cold = (System.nanoTime() - t) / 1e6
            println("first run in a new process: %.1f ms, of it opening the book %.1f ms (%d pages, %d rows, %d words shaped)".format(cold, coldOpen, layout.pageCount, layout.rowCount, session.words.size))
            // Warm code, fresh session each time: what opening a chapter costs once the app has run a while.
            val fresh = DoubleArray(runs)
            val opening = DoubleArray(runs)
            val shaping = DoubleArray(runs)
            for (r in 0 until runs) {
                text = AwtText(font)
                t = System.nanoTime()
                session = open(text)
                opening[r] = (System.nanoTime() - t) / 1e6
                session.layout(0, spec, layout) // the book's sheets and fonts, as an open book has them
                t = System.nanoTime()
                session.layout(chapter, spec, layout)
                session.page(layout, 0, left, top, list)
                fresh[r] = (System.nanoTime() - t) / 1e6
                shaping[r] = session.timing.layout
            }
            // Warm session: every word shaped already. This is a second visit, or a new type size.
            val again = DoubleArray(runs)
            val againLayout = DoubleArray(runs)
            val againLines = DoubleArray(runs)
            val bigger = DoubleArray(runs)
            val one = DoubleArray(runs)
            val turn = DoubleArray(runs)
            val large = LayoutSpec(page[2], page[3], page[5] * 1.25f, "serif", readerCss, "en")
            for (r in 0 until runs) {
                t = System.nanoTime(); session.layout(chapter, spec, layout); session.page(layout, 0, left, top, list); again[r] = (System.nanoTime() - t) / 1e6; againLayout[r] = session.timing.layout; againLines[r] = session.timing.lines
                val middle = layout.pageRow[layout.pageCount / 2]
                val paragraph = layout.rowParagraph[middle]
                t = System.nanoTime(); session.page(layout, layout.pageCount / 2, left, top, list); turn[r] = (System.nanoTime() - t) / 1e6
                t = System.nanoTime(); session.layout(chapter, large, layout); session.page(layout, 0, left, top, list); bigger[r] = (System.nanoTime() - t) / 1e6
                t = System.nanoTime(); session.layout(chapter, spec, layout, paragraph, spec.height * 1.5f); session.page(layout, 0, left, top, list); one[r] = (System.nanoTime() - t) / 1e6
            }
            fun median(a: DoubleArray): Double = a.sorted()[a.size / 2]
            println("book opened (its file read, nothing laid out): %.2f ms".format(median(opening)))
            println("chapter opened, words not yet shaped: %.2f ms (layout %.2f)".format(median(fresh), median(shaping)))
            println("same chapter again, words shaped:     %.2f ms (layout %.2f, lines %.3f)".format(median(again), median(againLayout), median(againLines)))
            println("new type size:                        %.2f ms".format(median(bigger)))
            println("one page alone from a saved place:    %.2f ms".format(median(one)))
            println("building the next page's glyph list:  %.3f ms".format(median(turn)))
            // Line breaking alone (Paragraph.layout: words cut and looked up, breaks chosen, rows made), by first fit and by
            // total fit in turns on the same warm session, so the two are timed alike.
            val firstLines = DoubleArray(runs)
            val totalLines = DoubleArray(runs)
            val was = session.firstFitOnly
            for (r in 0 until runs) {
                session.firstFitOnly = true; session.layout(chapter, spec, layout); firstLines[r] = session.timing.lines
                session.firstFitOnly = false; session.layout(chapter, spec, layout); totalLines[r] = session.timing.lines
            }
            session.firstFitOnly = was
            println("line breaking, words shaped:          first fit %.3f ms, total fit %.3f ms (%.2f times; %d of %d paragraphs left to first fit)".format(median(firstLines), median(totalLines), median(totalLines) / median(firstLines), session.timing.firstFit, layout.paragraphs))
            val tm = session.timing
            println("last layout by step: parse %.2f styles %.2f layout %.2f paginate %.3f".format(tm.parse, tm.styles, tm.layout, tm.paginate))
        }
        "book" -> {
            val text = AwtText(font)
            val session = open(text)
            val layout = ChapterLayout()
            for (round in 0..2) {
                val t = System.nanoTime()
                var pages = 0
                var rows = 0
                for (c in 0 until session.book.chapterCount) { session.layout(c, spec, layout); pages += layout.pageCount; rows += layout.rowCount }
                println("round $round: ${session.book.chapterCount} chapters, $pages pages, $rows rows in %.0f ms (%d words shaped so far)".format((System.nanoTime() - t) / 1e6, session.words.size))
            }
        }
        // A row wider than the page is a fault: the sweep then ends with status 1, for a script to stop on.
        "sweep" -> if (Sweep.run(File(args[1]), font, ::sheetAt, hyphens, libri = spec.libriSetting) > 0) exitProcess(1)
        "open" -> Opening.open(File(args[1]), font, spec, args[2].toInt(), args.getOrNull(3)?.toDouble() ?: 0.5, args.getOrNull(4)?.toInt() ?: 10, hyphens)
        "jump" -> Opening.jump(File(args[1]), font, spec, args[2].toInt(), args.getOrNull(3)?.toInt() ?: 10, hyphens, args.getOrNull(4)?.toDouble() ?: -1.0)
        "info" -> {
            val book = TextBooks.open(ChannelSource.of(File(args[1])), Name.interner())
            val d = book.details
            println("title: ${d.title}"); println("authors: ${d.authors}"); println("language: ${d.language}"); println("id: ${d.identifier}")
            println("cover: ${d.coverPath} (${d.coverPath?.let { book.resource(it)?.size } ?: 0} bytes)"); println("chapters: ${book.chapterCount}")
            for (e in book.contents()) println("  ".repeat(e.depth) + "${e.title} -> ${e.chapter}" + (e.fragment?.let { "#$it" } ?: ""))
        }
        "search" -> {
            val query = args.drop(2).joinToString(" ")
            val book = TextBooks.open(ChannelSource.of(File(args[1])), Name.interner())
            for (round in 0..2) {
                val t = System.nanoTime()
                var first: SearchHit? = null
                val total = Search(book).find(query, Reader.SEARCH_LIMIT) { if (first == null) first = it.firstOrNull(); true }
                println("round $round: $total finds in ${book.chapterCount} chapters in %.0f ms".format((System.nanoTime() - t) / 1e6))
                if (round == 0) first?.let { println("first: chapter ${it.chapter}, ${it.cfi}: ${it.excerpt}") }
            }
        }
    }
}

/**
 * A stand-in for the phone's hyphenation, for timing only: a word may break before a consonant that
 * stands between two vowels ("o-ver") and between two consonants that stand between vowels ("win-ter").
 * Rough, and wrong for many words, but it asks and answers about as often as a real one.
 */
object StandInHyphens : Hyphenator {
    private fun vowel(c: Char): Boolean = "aeiouyàáâäăèéêëìíîïòóôöùúûü".indexOf(c.lowercaseChar()) >= 0
    override fun points(text: CharArray, start: Int, end: Int, language: String, into: IntList) {
        for (i in start + 1 until end - 1) {
            val before = vowel(text[i - 1])
            if (!vowel(text[i]) && vowel(text[i + 1]) && before) into.add(i - start)
            else if (i + 2 < end && before && !vowel(text[i]) && !vowel(text[i + 1]) && vowel(text[i + 2])) into.add(i + 1 - start)
        }
    }
}

/** The phone's own reader sheet (core ReaderCss) at Libri's default settings and type size `fontSize`, for LIBRI_CSS=app. */
private fun appSheet(fontSize: Float): String = bookCss(DEFAULT_SETTINGS.copy(fontSize = fontSize.toDouble()),
    listOf(BuiltInFont.LITERATA, BuiltInFont.SANS, BuiltInFont.BASKERVILLE, BuiltInFont.MERRIWEATHER, BuiltInFont.READERLY, BuiltInFont.LEXEND)
        .associateWith { BookFont(it) })
