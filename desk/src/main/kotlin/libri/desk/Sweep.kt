package libri.desk

import libri.engine.book.BookSession
import libri.engine.book.Page
import libri.engine.book.Reader
import libri.engine.book.ReaderListener
import libri.engine.book.TextBooks
import libri.engine.book.Work
import libri.engine.book.checkedLanguage
import libri.engine.cache.MadeStore
import libri.engine.css.CssTally
import libri.engine.io.BookError
import libri.engine.io.ChannelSource
import libri.engine.layout.ChapterLayout
import libri.engine.layout.LayoutSpec
import libri.engine.text.Hyphenator
import libri.engine.text.TextLanguage
import libri.engine.xml.Name
import java.io.File
import java.security.MessageDigest

/**
 * `sweep <folder>`: opens every book of text in a folder and the folders in it, lays out every chapter at two page
 * sizes (a phone's, and a wide e-reader's at a larger type), each book in its own language, and prints for each book what
 * opening it cost, then the counts of what went odd (SweepLayout, SweepText, the sheets' dropped declarations), what
 * failed, what timed out and the slowest chapters. A book is named only by a short hash of its file, and nothing of its
 * text is printed, so a report can be shared: the books stay in the folder. LIBRI_SET=libri lays out in Libri's way.
 *
 * Books go one at a time, so the times are a chapter's alone, after the first few books are laid out once untimed. A
 * chapter still laying out after LIBRI_SWEEP_LIMIT seconds (30 unless set) is reported as timed out and its book left
 * behind on its own thread.
 */
object Sweep {
    private class Size(val name: String, val width: Float, val height: Float, val fontSize: Float)
    private class Timed(val book: String, val chapter: Int, val size: String, val ms: Double, val pages: Int)
    /** An empty band between two lines of text on one page, in lines of the reader's type: where a book's spacing went odd. */
    private class Gap(val book: String, val chapter: Int, val size: String, val page: Int, val lines: Float)

    /** A book's own line: what it is, its language, and what opening it cost. */
    private class Facts(val name: String, val kind: String) {
        var stated = ""
        var checked = ""
        var chapters = 0
        var openMs = 0.0
        var firstPageMs = -1.0
        var heapMb = 0L
        var words = 0
        var commonest = 0f
    }

    /** What every book is laid out with, at each of [SIZES]. */
    private class Setup(val font: File, val readerCss: (Float) -> String, val hyphens: Hyphenator, val libri: Boolean) {
        fun spec(size: Size, language: String) = LayoutSpec(size.width, size.height, size.fontSize, "serif", readerCss(size.fontSize), language, libriSetting = libri)
    }

    /** A phone's page, and a wide e-reader's at a larger type. */
    private val SIZES = listOf(Size("phone", 335.4375f, 748f, 16f), Size("wide", 680f, 1160f, 20f))

    /**
     * One book's sweep, run on a thread of its own so a chapter that never ends can be left behind: the chapter and size
     * it is at, since when, and what it found, read once it is done.
     */
    private class BookRun(val file: File, val name: String, kind: String) {
        @Volatile var chapter = -1
        @Volatile var size = ""
        @Volatile var since = System.nanoTime()
        @Volatile var done = false
        val found = ArrayList<Timed>()
        val gaps = ArrayList<Gap>()
        val problems = ArrayList<String>()
        val own = SweepTally()
        val fact = Facts(name, kind)
    }

    /** The reader's work for the first page alone: its reading thread's tasks run where they are handed; no page index is made. */
    private object FirstPageOnly : Work {
        override fun reading(task: Runnable) = task.run()
        override fun background(task: Runnable) {}
        override fun main(task: Runnable) = task.run()
    }

    private object KeepsNothing : MadeStore {
        override fun get(kind: String, key: String): ByteArray? = null
        override fun put(kind: String, key: String, bytes: ByteArray) {}
        override fun drop(bookId: String) {}
    }

    /** When the reader handed over its first page. */
    private class FirstPage : ReaderListener {
        @Volatile var at = 0L
        override fun onPages(previous: Page?, current: Page, next: Page?) { if (at == 0L) at = System.nanoTime() }
        override fun onIndexed(known: Int, total: Int) {}
        override fun onError(error: BookError) {}
    }

    private const val LANGUAGE = "Language"
    private const val UNKNOWN = "CSS: declarations of a property the engine does not know"
    private const val UNREAD = "CSS: declarations whose value it does not read"
    private const val SELECTORS = "CSS: selectors it never matches or does not read, by pseudo-class or at-rule"
    /** A name a sheet gives that is printed as it is: a property, a pseudo-class or an at-rule; any other is "(other)". */
    private val CSS_NAME = Regex("^(?:@|::?)?[a-z][a-z0-9-]{0,39}$|^\\(not read\\)$")

    /**
     * The widest empty band between two lines of text on one page of a laid-out chapter, with its page; null when none. A
     * band a picture or a rule stands in is not empty.
     */
    private fun widestGap(l: ChapterLayout, fontSize: Float): Pair<Int, Float>? {
        var best: Pair<Int, Float>? = null
        for (page in 0 until l.pageCount) {
            val first = l.pageRow[page]
            val end = l.pageRow[page + 1]
            fun filled(top: Float, bottom: Float) = (first until end).any { r ->
                l.rowFlags[r] and ChapterLayout.BOX != 0 && l.rowY[r] < bottom && l.rowY[r] + l.rowHeight[r] > top
            }
            val text = (first until end).filter { l.rowFlags[it] and ChapterLayout.BOX == 0 && l.rowSeg1[it] > l.rowSeg0[it] }.sortedBy { l.rowY[it] }
            var below = Float.NaN
            for (row in text) {
                if (!below.isNaN() && l.rowY[row] > below && !filled(below, l.rowY[row])) {
                    val gap = (l.rowY[row] - below) / fontSize
                    if (best == null || gap > best.second) best = page to gap
                }
                below = maxOf(if (below.isNaN()) 0f else below, l.rowY[row] + l.rowHeight[row])
            }
        }
        return best
    }

    private val EXTENSIONS = listOf(".epub", ".kepub", ".fb2", ".fbz", ".fb2.zip", ".mobi", ".azw", ".azw3", ".prc")

    /** The first eight hex digits of the file's SHA-256: the book's name in the report. */
    private fun hashOf(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(1 shl 16)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        return digest.digest().take(4).joinToString("") { "%02x".format(it) }
    }

    /**
     * Sweeps `folder`, the reader's sheet at a type size from `readerCss`; returns how many rows came out wider than the
     * page, a fault in any book (the report's last line says so).
     */
    fun run(folder: File, font: File, readerCss: (Float) -> String, hyphens: Hyphenator, libri: Boolean): Long {
        if (!folder.isDirectory) { println("sweep: $folder is not a folder"); return 0 }
        val setup = Setup(font, readerCss, hyphens, libri)
        val limitMs = ((System.getenv("LIBRI_SWEEP_LIMIT")?.toDoubleOrNull() ?: 30.0) * 1000).toLong()
        val books = folder.walkTopDown().filter { f -> f.isFile && EXTENSIONS.any { f.name.lowercase().endsWith(it) } }.sortedBy { it.path }.toList()
        println("sweep: ${books.size} books, at ${SIZES.joinToString { "${it.name} ${it.width.toInt()} x ${it.height.toInt()} at ${it.fontSize.toInt()} px" }}, " +
            (if (libri) "in Libri's way" else "as the books set themselves (LIBRI_SET=libri for Libri's way)") +
            (if (readerCss(SIZES[0].fontSize).isEmpty()) ", no reader's sheet (LIBRI_CSS=app for the phone's)" else ", with a reader's sheet"))
        warmUp(books, setup)

        val tally = SweepTally()
        SweepLayout.declare(tally)
        SweepText.declare(tally)
        tally.declare(LANGUAGE, false, "books with no stated language", "books whose text is in another language than the one stated")
        tally.declare(UNKNOWN, false)
        tally.declare(UNREAD, false)
        tally.declare(SELECTORS, false)
        val notRead = ArrayList<String>()
        val unopened = ArrayList<String>()
        val failed = ArrayList<String>()
        val timedOut = ArrayList<String>()
        val times = ArrayList<Timed>()
        val gaps = ArrayList<Gap>()
        val facts = ArrayList<Facts>()
        var chapters = 0
        var pages = 0L
        val started = System.nanoTime()

        for ((n, file) in books.withIndex()) {
            val run = BookRun(file, hashOf(file), EXTENSIONS.first { file.name.lowercase().endsWith(it) }.removePrefix("."))
            val worker = Thread({ sweep(run, setup) }, "sweep")
            worker.isDaemon = true
            worker.start()
            while (!run.done) {
                worker.join(100)
                if (!run.done && run.chapter >= 0 && (System.nanoTime() - run.since) / 1_000_000 > limitMs) {
                    timedOut.add("${run.name}, chapter ${run.chapter}, ${run.size}: still laying out after ${"%.1f".format(limitMs / 1000.0)} s")
                    break
                }
            }
            synchronized(run.found) { times.addAll(run.found); chapters += run.found.size; pages += run.found.sumOf { it.pages.toLong() } }
            synchronized(run.gaps) { gaps.addAll(run.gaps) }
            synchronized(run.problems) {
                for (p in run.problems) when {
                    p.startsWith("open:Unsupported") || p.startsWith("open:Protected") -> notRead.add("${run.name}: ${p.removePrefix("open:")}")
                    p.startsWith("open:") -> unopened.add("${run.name}: ${p.removePrefix("open:")}")
                    else -> failed.add("${run.name}, $p")
                }
            }
            // A book left behind still runs: its counts are not taken.
            if (run.done) {
                tally.addAll(run.own)
                if (run.fact.chapters > 0) facts.add(run.fact)
            }
            if ((n + 1) % 50 == 0) println("  ${n + 1} of ${books.size}...")
        }

        println("${books.size} books, $chapters chapters laid out ($pages pages) in %.0f s".format((System.nanoTime() - started) / 1e9))
        printFacts(facts)
        tally.print(SIZES.map { it.name })
        fun list(title: String, items: List<String>) {
            println("$title: ${items.size}")
            for (i in items) println("  $i")
        }
        list("not read, as decided (AZW3, protected)", notRead)
        list("failed to open", unopened)
        list("chapters that failed", failed)
        list("timed out", timedOut)
        println("the ten widest empty bands between lines (in lines of type; a picture between them does not count):")
        for (g in gaps.sortedByDescending { it.lines }.take(10)) println("  %6.1f  %s, chapter %d, %s, page %d".format(g.lines, g.book, g.chapter, g.size, g.page))
        println("the ten slowest chapters:")
        for (t in times.sortedByDescending { it.ms }.take(10)) println("  %8.1f ms  %s, chapter %d, %s (%d pages)".format(t.ms, t.book, t.chapter, t.size, t.pages))
        val wide = tally.total(SweepLayout.LINES, SweepLayout.WIDE)
        println(if (wide == 0L) "faults: none (no row wider than the page)" else "FAULT: $wide rows wider than the page (the books under Lines)")
        return wide
    }

    /**
     * The first books laid out at the phone size, untimed, for at most ten seconds: the JVM compiles the engine as it first
     * runs, which would make the first chapter of a sweep the slowest by far.
     */
    private fun warmUp(books: List<File>, setup: Setup) {
        val warm = Thread({
            for (file in books.take(3)) try {
                val names = Name.interner()
                val text = AwtText(setup.font)
                val session = BookSession(TextBooks.open(ChannelSource.of(file), names), names, text, text, "serif", setup.hyphens)
                val layout = ChapterLayout()
                for (c in 0 until session.book.chapterCount) session.layout(c, setup.spec(SIZES[0], "en"), layout)
            } catch (e: Throwable) {}
        }, "sweep warm").apply { isDaemon = true }
        warm.start()
        warm.join(10_000)
    }

    /** One book, on its worker thread: opened, every chapter laid out at each size and counted, then its first page timed. */
    private fun sweep(run: BookRun, setup: Setup) {
        val name = run.name
        val own = run.own
        val fact = run.fact
        try {
            val names = Name.interner()
            val text = AwtText(setup.font)
            var t = System.nanoTime()
            val book = try {
                TextBooks.open(ChannelSource.of(run.file), names)
            } catch (e: BookError) {
                synchronized(run.problems) { run.problems.add("open:${e.kind}") }
                return
            }
            fact.openMs = (System.nanoTime() - t) / 1e6
            t = System.nanoTime()
            book.contents()
            if (!book.contentsOwn) {
                own.add(SweepText.TWICE, "books whose contents are made from their chapters", name)
                own.add(SweepText.TWICE, "ms making those contents", name, Math.round((System.nanoTime() - t) / 1e6))
            }
            fact.stated = book.details.language.trim()
            fact.checked = book.checkedLanguage()
            fact.chapters = book.chapterCount
            if (fact.stated.isEmpty()) own.add(LANGUAGE, "books with no stated language", name)
            else if (TextLanguage.base(fact.stated) != TextLanguage.base(fact.checked)) own.add(LANGUAGE, "books whose text is in another language than the one stated", name)
            val pictureSizes = HashMap<String, Long>()
            val session = BookSession(book, names, text, text, "serif", setup.hyphens, pictureSizes)
            val css = CssTally()
            session.cssTally = css
            val texts = SweepText(book, name, own)
            val letters = HashMap<Int, Long>()
            val layout = ChapterLayout()
            for ((i, size) in SIZES.withIndex()) {
                val spec = setup.spec(size, fact.checked)
                for (c in 0 until book.chapterCount) {
                    run.chapter = c; run.size = size.name; run.since = System.nanoTime()
                    try {
                        session.layout(c, spec, layout)
                        val ms = (System.nanoTime() - run.since) / 1e6
                        synchronized(run.found) { run.found.add(Timed(name, c, size.name, ms, layout.pageCount)) }
                        widestGap(layout, size.fontSize)?.let { (page, lines) -> synchronized(run.gaps) { run.gaps.add(Gap(name, c, size.name, page, lines)) } }
                        SweepLayout.count(own, name, size.name, session, c, spec, layout, i == 0, letters)
                        if (i == 0) { texts.tree(c, layout); texts.file(c) }
                    } catch (e: Throwable) {
                        if (e is OutOfMemoryError) System.gc()
                        synchronized(run.problems) { run.problems.add("chapter $c, ${size.name}: ${describe(e)}") }
                    }
                }
                // The sheets are parsed at the first size; a style attribute is read again at every layout.
                session.cssTally = null
            }
            texts.finish(pictureSizes)
            for ((k, v) in css.unknown) own.add(UNKNOWN, cssName(k), name, v.toLong())
            for ((k, v) in css.unread) own.add(UNREAD, cssName(k), name, v.toLong())
            for ((k, v) in css.selectors) own.add(SELECTORS, cssName(k), name, v.toLong())
            letters.maxByOrNull { it.value }?.let { fact.commonest = it.key / 2f / SIZES[0].fontSize }
            when {
                fact.commonest == 0f -> {}
                fact.commonest < 0.9f -> own.add(SweepLayout.SIZES, "books whose commonest text size is under 0.9 of the reader's", name)
                fact.commonest > 1.1f -> own.add(SweepLayout.SIZES, "books whose commonest text size is over 1.1 of the reader's", name)
            }
            fact.words = session.words.size
            System.gc()
            fact.heapMb = Runtime.getRuntime().let { it.totalMemory() - it.freeMemory() } / (1L shl 20)
            fact.firstPageMs = firstPageMs(run.file, setup, setup.spec(SIZES[0], fact.checked))
        } catch (e: Throwable) {
            synchronized(run.problems) { run.problems.add("book: ${describe(e)}") }
        } finally {
            run.done = true
        }
    }

    /** The first page through the reader itself, a new one with nothing shaped, in ms; -1 when it handed none over. */
    private fun firstPageMs(file: File, setup: Setup, spec: LayoutSpec): Double {
        val first = FirstPage()
        val names = Name.interner()
        val text = AwtText(setup.font)
        val reader = Reader(TextBooks.open(ChannelSource.of(file), names), "sweep", names, text, text, "serif", KeepsNothing, FirstPageOnly, first, setup.hyphens)
        val t = System.nanoTime()
        reader.open(spec, null, 0.0)
        reader.close()
        return if (first.at > 0L) (first.at - t) / 1e6 else -1.0
    }

    /** Each book's own line, then the median and the most of each. */
    private fun printFacts(facts: List<Facts>) {
        println("each book (its file's hash; its language as laid out, and as stated; opened: its file read; first page: through the reader; the heap with it open and laid out; words kept):")
        for (f in facts) println("  %s  %-5s %s (stated %s)  %d chapters  opened %.1f ms  first page %s  heap %d MB  words %d  commonest size %.2f of the reader's".format(
            f.name, f.kind, f.checked.ifEmpty { "-" }, f.stated.ifEmpty { "-" }, f.chapters, f.openMs,
            if (f.firstPageMs < 0) "none" else "%.1f ms".format(f.firstPageMs), f.heapMb, f.words, f.commonest))
        if (facts.isEmpty()) return
        println("opening and memory, median and most: opened %.1f and %.1f ms; first page %.1f and %.1f ms; heap %d and %d MB; words %d and %d".format(
            median(facts.map { it.openMs }), facts.maxOf { it.openMs }, median(facts.map { it.firstPageMs }.filter { it >= 0 }), facts.maxOf { it.firstPageMs },
            median(facts.map { it.heapMb.toDouble() }).toLong(), facts.maxOf { it.heapMb }, median(facts.map { it.words.toDouble() }).toInt(), facts.maxOf { it.words }))
    }

    /** The middle of `values` (the upper one of an even count); -1 when there are none. */
    private fun median(values: List<Double>): Double = if (values.isEmpty()) -1.0 else values.sorted()[values.size / 2]

    private fun cssName(name: String): String = if (CSS_NAME.matches(name)) name else "(other)"

    /** A failure by its kind and where in the engine: its message is left out, as it may quote the book. */
    private fun describe(e: Throwable): String {
        val cause = if (e is BookError && e.cause != null) e.cause!! else e
        val at = cause.stackTrace.firstOrNull { it.className.startsWith("libri.") }
        return cause.javaClass.simpleName + (if (e is BookError) " (${e.kind})" else "") + (at?.let { " at ${it.fileName}:${it.lineNumber}" } ?: "")
    }
}
