package libri.engine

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
import libri.engine.layout.ChapterLayout
import libri.engine.layout.LayoutSpec
import libri.engine.text.Fonts
import libri.engine.text.Shaper
import libri.engine.xml.Name
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections
import java.util.Random
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** The whole book's page index, made on several threads at once: the same pages as one session laying chapters out in order. */
class ParallelIndexTest {
    private class Kept : MadeStore {
        val files = ConcurrentHashMap<String, ByteArray>()
        override fun get(kind: String, key: String): ByteArray? = files["$kind/$key"]
        override fun put(kind: String, key: String, bytes: ByteArray) { files["$kind/$key"] = bytes }
        override fun drop(bookId: String) { files.clear() }
    }

    private class Seen : ReaderListener {
        val pages = Collections.synchronizedList(ArrayList<Page>())
        @Volatile var error: BookError? = null
        @Volatile var complete = CountDownLatch(1)
        var indexedCalls = 0
        override fun onPages(previous: Page?, current: Page, next: Page?) { pages.add(current) }
        override fun onIndexed(known: Int, total: Int) { indexedCalls++; if (known == total) complete.countDown() }
        override fun onError(error: BookError) { this.error = error }
    }

    /** The app's threads: one reading thread, a pool for background work, and a main thread; a task that throws fails the test. */
    private class Threads(override val spare: Int) : Work {
        private val readingThread = Executors.newSingleThreadExecutor()
        private val pool = Executors.newFixedThreadPool(spare)
        private val mainThread = Executors.newSingleThreadExecutor()
        val thrown = AtomicReference<Throwable?>()
        private fun guarded(task: Runnable) = Runnable { try { task.run() } catch (e: Throwable) { thrown.compareAndSet(null, e) } }
        override fun reading(task: Runnable) { readingThread.execute(guarded(task)) }
        override fun background(task: Runnable) { pool.execute(guarded(task)) }
        override fun main(task: Runnable) { mainThread.execute(guarded(task)) }
        fun stop() { readingThread.shutdownNow(); pool.shutdownNow(); mainThread.shutdownNow() }
    }

    /** Every queue run by hand, so a test can put tasks in the order a race would. */
    private class ByHand : Work {
        val reading = ArrayDeque<Runnable>()
        val background = ArrayDeque<Runnable>()
        override val spare = 3
        override fun reading(task: Runnable) { reading.add(task) }
        override fun background(task: Runnable) { background.add(task) }
        override fun main(task: Runnable) = task.run()
        fun runReading() { while (reading.isNotEmpty()) reading.removeFirst().run() }
        fun runBackground() { while (background.isNotEmpty()) background.removeFirst().run() }
    }

    /** A book of many chapters of everything a layout meets: plain and justified paragraphs, line breaks, lists, tables, floats, drop caps, page breaks. */
    private fun manyChapters(n: Int, seed: Long): ByteArray {
        val random = Random(seed)
        fun word() = buildString { repeat(2 + random.nextInt(9)) { append('a' + random.nextInt(26)) } }
        fun words(k: Int) = (0 until k).joinToString(" ") { word() }
        val chapters = (0 until n).map { c ->
            buildString {
                append("<h2>Chapter $c</h2>")
                repeat(3 + random.nextInt(30)) {
                    when (random.nextInt(12)) {
                        0 -> append("<p><br/></p>")
                        1 -> append("<ul><li>${words(5)}</li><li>${words(12)}</li></ul>")
                        2 -> append("<table><tr><td>${words(3)}</td><td>${words(9)}</td></tr></table>")
                        3 -> append("<p><span style=\"float:left;font-size:40px\">${'A' + random.nextInt(26)}</span>${words(40)}</p>")
                        4 -> append("<p><img src=\"../pic.png\" style=\"float:right;width:30px;height:90px\"/>${words(30)}</p>")
                        5 -> append("<p>${words(10)}<br/>${words(10)}</p>")
                        6 -> append("<p><em>${words(6)}</em> ${words(20)} <b>${words(3)}</b></p>")
                        7 -> append("<blockquote><p>${words(25)}</p></blockquote>")
                        else -> append("<p>${words(10 + random.nextInt(80))}</p>")
                    }
                }
            }
        }
        return Books.epub(chapters, css = "p{margin:0 0 4px 0}h2{font-size:24px;page-break-before:always}", extra = mapOf("OEBPS/pic.png" to OtherBooks.png(30, 90)))
    }

    private val spec = LayoutSpec(200f, 300f, 16f, "serif", "p{line-height:20px;text-align:justify !important}", "en")
    private val bigger = LayoutSpec(200f, 300f, 20f, "serif", "p{line-height:24px}", "en")

    /** Where every page starts, from one session laying the chapters out in order: what the index must say. */
    private fun inOrder(book: ByteArray, spec: LayoutSpec): List<IntArray> {
        val session = Books.session(book, FakeText(), EveryPoint)
        val l = ChapterLayout()
        return (0 until session.book.chapterCount).map { session.layout(it, spec, l); PageIndex.startsOf(l) }
    }

    private fun assertSameIndex(expected: List<IntArray>, saved: ByteArray?, spec: LayoutSpec) {
        assertNotNull("the index was saved", saved)
        val index = PageIndex.read(saved!!, expected.size, spec.key)!!
        assertTrue(index.complete)
        for (c in expected.indices) {
            assertEquals("pages in chapter $c", expected[c].size / 2, index.pagesIn(c))
            for (p in 0 until index.pagesIn(c)) {
                assertEquals("chapter $c page $p's paragraph", expected[c][p * 2], index.paragraphOf(c, p))
                assertEquals("chapter $c page $p's rows before", expected[c][p * 2 + 1], index.rowsBefore(c, p))
            }
        }
    }

    private fun reader(book: ByteArray, made: MadeStore, work: Work, seen: ReaderListener, text: Pair<Fonts, Shaper>): Reader {
        val names = Name.interner()
        return Reader(EpubBook(Zip(ArraySource(book)), names), "many", names, text.first, text.second, "serif", made, work, seen, EveryPoint)
    }

    private fun fake(parallel: Boolean): Pair<Fonts, Shaper> {
        val text = FakeText()
        if (!parallel) return text to text
        val both = object : Fonts by text, Shaper by text { override val parallel = true }
        return both to both
    }

    @Test(timeout = 120_000) fun theIndexMadeOnSeveralThreadsIsTheIndexMadeInOrder() {
        val book = manyChapters(80, 7)
        val expected = inOrder(book, spec)
        for (parallelShaping in listOf(false, true)) {
            val made = Kept()
            val seen = Seen()
            val work = Threads(4)
            try {
                val r = reader(book, made, work, seen, fake(parallelShaping))
                r.open(spec, null, 0.0)
                assertTrue("the index completes", seen.complete.await(100, TimeUnit.SECONDS))
                assertNull(work.thrown.get())
                assertNull(seen.error)
                assertSameIndex(expected, made.get("index", "many-" + spec.key), spec)
                // A new type size: every word shaped already, so every worker lays out at once, whatever the shaper.
                val latch = CountDownLatch(1)
                Thread.sleep(50) // the first index's last word to the main thread
                seen.complete = latch
                r.respec(bigger)
                assertTrue(latch.await(100, TimeUnit.SECONDS))
                assertNull(work.thrown.get())
                assertSameIndex(inOrder(book, bigger), made.get("index", "many-" + bigger.key), bigger)
                r.close()
            } finally {
                work.stop()
            }
        }
    }

    // A word shaped first by an index worker is shared with the reading thread through SharedText, its glyphs' faces packed
    // in the shared word. A letter the face lacks ('Ω' in FakeText) is drawn with the fallback face: that must survive the
    // copy, which nothing else here checks.
    @Test(timeout = 60_000) fun aWordShapedByAnIndexWorkerKeepsItsFallbackFace() {
        val chapters = (0 until 8).map { c -> "<h2>Chapter $c</h2><p>" + (if (c == 5) "Ωmega ωΩω " else "") + "plain words here and there</p>" }
        val book = Books.epub(chapters)
        val made = Kept()
        val seen = Seen()
        val work = Threads(4)
        try {
            val r = reader(book, made, work, seen, fake(true))
            r.open(spec, null, 0.0)
            assertTrue("the index completes", seen.complete.await(30, TimeUnit.SECONDS))
            seen.pages.clear()
            r.goToChapter(5, null)
            var page: Page? = null
            val until = System.currentTimeMillis() + 20_000
            while (page == null && System.currentTimeMillis() < until) {
                page = synchronized(seen.pages) { seen.pages.lastOrNull { it.chapter == 5 } }
                if (page == null) Thread.sleep(10)
            }
            assertNotNull("chapter 5 is shown", page)
            assertNull(work.thrown.get())
            val faces = (0 until page!!.list.runCount).map { page.list.runFace[it] }
            assertTrue("the fallback face survives the shared word: $faces", FakeText.FALLBACK in faces)
            r.close()
        } finally {
            work.stop()
        }
    }

    @Test fun inlineWorkMakesTheSameIndex() {
        val book = manyChapters(25, 11)
        val made = Kept()
        val seen = Seen()
        reader(book, made, InlineWork, seen, fake(false)).open(spec, null, 0.0)
        assertNull(seen.error)
        assertSameIndex(inOrder(book, spec), made.get("index", "many-" + spec.key), spec)
        assertTrue("the page shown has its number", seen.pages.last().number >= 0)
    }

    @Test fun thePagesShownWithTheirNumbersAreNeverOlderThanATurn() {
        val book = manyChapters(6, 3)
        val work = ByHand()
        val seen = Seen()
        val r = reader(book, Kept(), work, seen, fake(false))
        r.open(spec, null, 0.0)
        work.runReading()
        assertEquals(0, seen.pages.last().index)
        work.runBackground() // every chapter laid out; their numbers wait for the reading thread
        assertTrue(work.reading.isNotEmpty())
        val before = seen.pages.size
        assertTrue(r.next()) // a turn, after the numbers in the reading thread's queue
        work.runReading()
        val after = seen.pages.subList(before, seen.pages.size)
        assertTrue("a page came", after.isNotEmpty())
        for (p in after) assertEquals("only the page turned to is shown once the turn is asked for", 1, p.index)
        assertTrue("and with its number", after.last().number == 1)
    }

    @Test fun closingStopsTheIndexAtOnce() {
        val book = manyChapters(10, 5)
        val work = ByHand()
        val seen = Seen()
        val text = FakeText()
        val r = reader(book, Kept(), work, seen, text to text)
        r.open(spec, null, 0.0)
        work.runReading()
        val shaped = text.shapedRuns
        val calls = seen.indexedCalls
        r.close()
        work.runBackground()
        assertEquals("nothing more is laid out", shaped, text.shapedRuns)
        work.runReading()
        work.runBackground()
        assertEquals("nothing more is said", calls, seen.indexedCalls)
    }

    @Test fun aNewSpecDropsTheIndexUnderWayAndMakesItsOwn() {
        val book = manyChapters(10, 9)
        val work = ByHand()
        val seen = Seen()
        val made = Kept()
        val r = reader(book, made, work, seen, fake(false))
        r.open(spec, null, 0.0)
        work.runReading()
        r.respec(bigger)
        while (work.reading.isNotEmpty() || work.background.isNotEmpty()) { work.runReading(); work.runBackground() }
        assertNull(made.get("index", "many-" + spec.key))
        assertSameIndex(inOrder(book, bigger), made.get("index", "many-" + bigger.key), bigger)
        assertNull(seen.error)
    }
}
