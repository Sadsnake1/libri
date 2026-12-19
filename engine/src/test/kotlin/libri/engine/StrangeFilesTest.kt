package libri.engine

import libri.engine.io.ArraySource
import libri.engine.io.BookError
import libri.engine.io.Zip
import libri.engine.pages.Comic
import libri.engine.pages.PdfLinks
import libri.engine.pages.PdfOutline
import libri.engine.pages.PdfScans
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.Locale
import java.util.Random

/**
 * Strangers' files beside the books of text, made in code: comics and PDFs, a few hundred each, broken on purpose
 * (lying sizes, thousands of entries, loops, lying lengths, deep nesting) and at random (bytes changed, the file cut).
 * Each is read as far as it goes. A comic may refuse itself as the book's fault (BookError); a PDF's outline, links and
 * scans give what they can. Anything else is a fault of the reader, listed by its case.
 */
class StrangeFilesTest {
    private fun cbz(pages: Int, info: Boolean = true): ByteArray {
        val entries = LinkedHashMap<String, ByteArray>()
        for (i in 1..pages) entries["p%03d.png".format(Locale.US, i)] = OtherBooks.png(40, 60)
        if (info) entries["ComicInfo.xml"] = "<ComicInfo><Title>Made</Title><Manga>YesAndRightToLeft</Manga></ComicInfo>".toByteArray()
        return Books.zip(entries, stored = entries.keys.filter { it.endsWith(".png") }.toSet())
    }

    /** Null when read, or refused as the book's fault; else what went wrong in the reader. */
    private fun comic(bytes: ByteArray): String? = try {
        val source = ArraySource(bytes)
        val c = Comic(source, Zip(source))
        for (i in 0 until minOf(c.pages.size, 8)) { c.head(i, 64); c.bytes(i) }
        c.byteSizes()
        null
    } catch (e: BookError) {
        null
    } catch (e: Throwable) {
        e.toString()
    }

    /** The zip's central-directory sizes of every entry set to `size` (a lie). */
    private fun lyingSizes(zip: ByteArray, size: Long): ByteArray {
        val out = zip.copyOf()
        for (p in 0..out.size - 46) {
            if (Zip.u32(out, p) != 0x02014b50L) continue
            for (field in intArrayOf(20, 24)) for (k in 0 until 4) out[p + field + k] = (size ushr (8 * k)).toByte()
        }
        return out
    }

    /** `count` variants of `seed`, each with up to 16 bytes changed, one in four cut short too. */
    private fun mutated(seed: ByteArray, count: Int, rng: Random): List<ByteArray> = List(count) {
        val b = seed.copyOf()
        repeat(1 + rng.nextInt(16)) { b[rng.nextInt(b.size)] = rng.nextInt(256).toByte() }
        if (rng.nextInt(4) == 0) b.copyOf(rng.nextInt(b.size)) else b
    }

    @Test fun comicsBrokenOnPurposeAndAtRandomCostNoMoreThanTheBook() {
        val faults = ArrayList<String>()
        fun check(case: String, bytes: ByteArray) { comic(bytes)?.let { faults += "$case: $it" } }
        val seed = cbz(6)
        check("the seed", seed)
        check("5,000 entries", cbz(5_000, info = false))
        check("the sizes lie, past the limit", lyingSizes(seed, 0x7FFFFFF0L))
        check("the sizes lie, a little", lyingSizes(seed, 70_000L))
        check("compressed, the sizes lie", lyingSizes(Books.zip(mapOf("a.png" to OtherBooks.png(40, 60))), 0x7FFFFFF0L))
        check("no pictures", Books.zip(mapOf("a.txt" to "x".toByteArray())))
        check("empty", ByteArray(0))
        val rng = Random(13)
        for ((i, b) in mutated(seed, 300, rng).withIndex()) check("random $i", b)
        assertEquals("faults", emptyList<String>(), faults)
    }

    /** A PDF of `objects` (number to body), with a classic cross-reference table; `trailer` added to the trailer's dictionary. */
    private fun pdf(objects: Map<Int, String>, trailer: String = ""): ByteArray {
        val out = ByteArrayOutputStream()
        fun w(s: String) = out.write(s.toByteArray(Charsets.ISO_8859_1))
        val offsets = HashMap<Int, Int>()
        w("%PDF-1.4\n")
        for ((n, body) in objects.toSortedMap()) { offsets[n] = out.size(); w("$n 0 obj $body endobj\n") }
        val last = objects.keys.maxOrNull() ?: 0
        val xref = out.size()
        w("xref\n0 ${last + 1}\n0000000000 65535 f \n")
        for (n in 1..last) w(if (n in offsets) String.format(Locale.US, "%010d 00000 n \n", offsets[n]) else "0000000000 00000 f \n")
        w("trailer << /Size ${last + 1} /Root 1 0 R $trailer >>\nstartxref\n$xref\n%%EOF\n")
        return out.toByteArray()
    }

    private val seedObjects = mapOf(
        1 to "<< /Type /Catalog /Pages 2 0 R /Outlines 6 0 R >>",
        2 to "<< /Type /Pages /Kids [3 0 R 4 0 R] /Count 2 >>",
        3 to "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 300 400] /Contents 5 0 R /Annots [<< /Type /Annot /Subtype /Link /Rect [10 10 50 30] /Dest [4 0 R /Fit] >>] >>",
        4 to "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 300 400] /Contents 5 0 R >>",
        5 to "<< /Length 18 >>\nstream\nBT /F1 12 Tf ET\nendstream",
        6 to "<< /Type /Outlines /First 7 0 R /Last 8 0 R /Count 2 >>",
        7 to "<< /Title (One) /Parent 6 0 R /Next 8 0 R /Dest [3 0 R /Fit] >>",
        8 to "<< /Title (Two) /Parent 6 0 R /Prev 7 0 R /Dest [4 0 R /Fit] >>",
    )

    /** Null when the readers gave what they could; else what went wrong in one. */
    private fun pdfRead(bytes: ByteArray): String? = try {
        val source = ArraySource(bytes)
        PdfOutline.read(source)
        val links = PdfLinks(source)
        for (p in 0 until 3) links.on(p)
        PdfScans(source).prepare(2, null)
        null
    } catch (e: Throwable) {
        e.toString()
    }

    @Test fun pdfsBrokenOnPurposeAndAtRandomGiveWhatTheyCan() {
        val faults = ArrayList<String>()
        fun check(case: String, bytes: ByteArray) {
            val t0 = System.nanoTime()
            pdfRead(bytes)?.let { faults += "$case: $it" }
            val s = (System.nanoTime() - t0) / 1e9
            if (s > 2.0) faults += "$case: took %.1f s".format(Locale.US, s)
        }
        val seed = pdf(seedObjects)
        check("the seed", seed)
        check("an outline that loops", pdf(seedObjects + (8 to "<< /Title (Two) /Parent 6 0 R /Next 7 0 R /Dest [4 0 R /Fit] >>")))
        check("an outline child of itself", pdf(seedObjects + (7 to "<< /Title (One) /Parent 6 0 R /First 7 0 R /Next 8 0 R >>")))
        check("pages that hold themselves", pdf(seedObjects + (2 to "<< /Type /Pages /Kids [2 0 R 3 0 R] /Count 2 >>")))
        check("an object that is itself", pdf(seedObjects + (9 to "9 0 R")))
        check("a length that lies", pdf(seedObjects + (5 to "<< /Length 999999999 >>\nstream\nBT ET\nendstream")))
        check("a length that is a loop", pdf(seedObjects + (5 to "<< /Length 5 0 R >>\nstream\nBT ET\nendstream")))
        check("arrays 100,000 deep", pdf(seedObjects + (9 to "[".repeat(100_000) + "]".repeat(100_000))))
        check("dictionaries 50,000 deep", pdf(seedObjects + (9 to "<< /A ".repeat(50_000) + "1" + " >>".repeat(50_000))))
        check("a cross-reference that points nowhere", seed.copyOf(seed.size - 40) + "startxref\n999999999\n%%EOF\n".toByteArray())
        check("no cross-reference", "%PDF-1.4\n1 0 obj << >> endobj\n%%EOF\n".toByteArray())
        val rng = Random(17)
        for ((i, b) in mutated(seed, 300, rng).withIndex()) check("random $i", b)
        assertTrue("faults: $faults", faults.isEmpty())
    }
}
