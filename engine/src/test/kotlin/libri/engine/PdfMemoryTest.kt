package libri.engine

import libri.engine.io.ArraySource
import libri.engine.pages.PdfScans
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

/**
 * Libri's own reader of a PDF keeps what it read so far, within bounds: a book read through does not
 * keep every page's objects, nor every object stream decoded. PDFs built here.
 */
class PdfMemoryTest {
    @Test fun readingEveryPageKeepsAFewThousandObjectsAtMost() {
        val scans = PdfScans(ArraySource(pages(2100, packed = 0)))
        for (i in 0 until 2100) scans.picture(i)
        assertTrue("kept ${scans.objectsKept}", scans.objectsKept <= 4096)
        // What was let go is read again when asked.
        assertNotNull(scans.pageSizes(2100))
        assertEquals(600f, scans.pageSizes(2100)!![0], 0.01f)
    }

    @Test fun fourObjectStreamsAreKeptDecodedAtMost() {
        val scans = PdfScans(ArraySource(pages(40, packed = 10)))
        val sizes = scans.pageSizes(40)
        assertNotNull(sizes)
        assertEquals(800f, sizes!![79], 0.01f)
        assertTrue("kept ${scans.streamsKept}", scans.streamsKept <= 4)
    }

    /**
     * `n` pages of text, 600 by 800, under one page tree node. With `packed` > 0 the page dictionaries go into that many
     * object streams, the cross-reference then a stream itself (as the outline test builds them).
     */
    private fun pages(n: Int, packed: Int): ByteArray {
        val objects = LinkedHashMap<Int, String>()
        objects[1] = "<< /Type /Catalog /Pages 2 0 R >>"
        val kids = (0 until n).joinToString(" ") { "${3 + it} 0 R" }
        objects[2] = "<< /Type /Pages /Kids [$kids] /Count $n /MediaBox [0 0 600 800] >>"
        val content = 3 + n
        for (i in 0 until n) objects[3 + i] = "<< /Type /Page /Parent 2 0 R /Contents $content 0 R >>"
        val text = "BT /F1 12 Tf 10 10 Td (words) Tj ET"
        val out = ByteArrayOutputStream()
        fun w(s: String) = out.write(s.toByteArray(Charsets.ISO_8859_1))
        w("%PDF-1.5\n")
        val offsets = HashMap<Int, Int>()
        if (packed == 0) {
            for ((num, body) in objects) { offsets[num] = out.size(); w("$num 0 obj $body endobj\n") }
            offsets[content] = out.size(); w("$content 0 obj << /Length ${text.length} >> stream\n$text\nendstream endobj\n")
            val xref = out.size()
            val size = content + 1
            w("xref\n0 $size\n0000000000 65535 f \n")
            for (num in 1 until size) w(String.format("%010d 00000 n \n", offsets.getValue(num)))
            w("trailer << /Size $size /Root 1 0 R >>\nstartxref\n$xref\n%%EOF\n")
            return out.toByteArray()
        }
        // The catalog and the tree node plain; the pages spread over `packed` object streams.
        for (num in 1..2) { offsets[num] = out.size(); w("$num 0 obj ${objects.getValue(num)} endobj\n") }
        offsets[content] = out.size(); w("$content 0 obj << /Length ${text.length} >> stream\n$text\nendstream endobj\n")
        val where = HashMap<Int, Pair<Int, Int>>()
        val pageNums = (0 until n).map { 3 + it }
        val per = (n + packed - 1) / packed
        var stream = content + 1
        for (group in pageNums.chunked(per)) {
            val heads = StringBuilder()
            val bodies = StringBuilder()
            group.forEachIndexed { k, num -> heads.append("$num ${bodies.length} "); bodies.append(objects.getValue(num)).append('\n'); where[num] = stream to k }
            val data = heads.toString() + bodies
            offsets[stream] = out.size()
            w("$stream 0 obj << /Type /ObjStm /N ${group.size} /First ${heads.length} /Length ${data.length} >> stream\n$data\nendstream endobj\n")
            stream++
        }
        val xrefNum = stream
        val xrefAt = out.size()
        offsets[xrefNum] = xrefAt
        val rows = ByteArrayOutputStream()
        fun row(type: Int, a: Int, b: Int) {
            rows.write(type)
            for (s in intArrayOf(24, 16, 8, 0)) rows.write((a shr s) and 0xFF)
            rows.write((b shr 8) and 0xFF); rows.write(b and 0xFF)
        }
        for (num in 0..xrefNum) when {
            num in offsets -> row(1, offsets.getValue(num), 0)
            num in where -> row(2, where.getValue(num).first, where.getValue(num).second)
            else -> row(0, 0, 0)
        }
        val table = rows.toByteArray()
        w("$xrefNum 0 obj << /Type /XRef /Size ${xrefNum + 1} /W [1 4 2] /Root 1 0 R /Length ${table.size} >> stream\n")
        out.write(table)
        w("\nendstream endobj\nstartxref\n$xrefAt\n%%EOF\n")
        return out.toByteArray()
    }
}
