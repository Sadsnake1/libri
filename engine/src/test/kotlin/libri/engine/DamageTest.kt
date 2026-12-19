package libri.engine

import libri.engine.io.BookError
import libri.engine.layout.ChapterLayout
import libri.engine.layout.LayoutSpec
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

/**
 * A damaged book must never take the app down. Whatever is wrong with a file, the engine either
 * opens it or refuses it in words (a [BookError]); it never throws anything else and never hangs.
 * This cuts and scrambles a good book in a few hundred ways, the same ways every run.
 */
class DamageTest {
    private val good = Books.epub(
        listOf("<h1>A title</h1><p>one <i>two</i> three &amp; four</p><p class=\"x\" id=\"y\">" + "word ".repeat(120) + "</p>", "<p>" + "more ".repeat(40) + "</p>"),
        "p{margin:0;text-indent:1em} h1{font-size:2em;text-align:center} .x{font-style:italic} #y{line-height:1.4}")

    private fun tryBook(bytes: ByteArray): Boolean = try {
        val session = Books.session(bytes)
        val l = ChapterLayout()
        for (c in 0 until session.book.chapterCount) session.layout(c, LayoutSpec(80f, 100f, 16f, "serif", ""), l)
        true
    } catch (e: BookError) {
        false
    }

    @Test(timeout = 120_000) fun aCutOrScrambledBookIsOpenedOrRefusedNeverACrash() {
        val random = Random(7)
        var opened = 0
        var refused = 0
        repeat(600) { round ->
            val bytes = good.copyOf(if (round % 5 == 0) 1 + random.nextInt(good.size) else good.size)
            repeat(1 + random.nextInt(6)) { bytes[random.nextInt(bytes.size)] = random.nextInt(256).toByte() }
            try {
                if (tryBook(bytes)) opened++ else refused++
            } catch (e: Throwable) {
                throw AssertionError("round $round: a damaged book must be opened or refused, but the engine threw $e", e)
            }
        }
        assertTrue("some damaged books still open ($opened) and some are refused ($refused)", opened > 0 && refused > 0)
    }
}
