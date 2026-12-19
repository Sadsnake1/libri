package libri.engine

import com.sun.management.ThreadMXBean
import libri.engine.book.ContentsEntry
import libri.engine.io.ArraySource
import libri.engine.pages.PdfOutline
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.lang.management.ManagementFactory
import java.util.zip.Deflater

/** A PDF's outline: titles, nesting, every way an entry names its page, and files that are broken or go round. PDFs built here. */
class PdfOutlineTest {
    /** Five pages in a tree two deep: object 3 is page 0; 5, 6, 7 and 8 (under 4) are pages 1 to 4. */
    private val pages = mapOf(
        2 to "<< /Type /Pages /Kids [3 0 R 4 0 R] /Count 5 >>",
        3 to "<< /Type /Page /Parent 2 0 R >>",
        4 to "<< /Type /Pages /Parent 2 0 R /Kids [5 0 R 6 0 R 7 0 R 8 0 R] /Count 4 >>",
        5 to "<< /Type /Page /Parent 4 0 R >>",
        6 to "<< /Type /Page /Parent 4 0 R >>",
        7 to "<< /Type /Page /Parent 4 0 R >>",
        8 to "<< /Type /Page /Parent 4 0 R >>",
    )

    private val catalog = "<< /Type /Catalog /Pages 2 0 R /Outlines 10 0 R /Names << /Dests 30 0 R >> /Dests 40 0 R >>"

    /** Every way to a page, a nested level, a link out, and a last item whose /Next goes back to the first. */
    private val outline = mapOf(
        10 to "<< /Type /Outlines /First 11 0 R /Last 16 0 R >>",
        11 to "<< /Title (Cover) /Dest [3 0 R /Fit] /Next 12 0 R >>",
        12 to "<< /Title <FEFF005000610072007400200031003A0020000900C9> /Dest [5 0 R /XYZ 0 0 0] /First 13 0 R /Next 14 0 R >>",
        13 to "<< /Title (Chapter \\223rst \\(one\\)) /A << /S /GoTo /D (ch.one) >> /Next 15 0 R >>",
        15 to "<< /Title (\\200 Old style) /Dest /old >>",
        14 to "<< /Title (Web) /A << /S /URI /URI (http://example.com) >> /Next 16 0 R >>",
        16 to "<< /Title (Round) /Dest [6 0 R /Fit] /Next 11 0 R >>",
        30 to "<< /Kids [31 0 R 32 0 R] >>",
        31 to "<< /Limits [(a) (b)] /Names [(a) [3 0 R /Fit] (b) [3 0 R /Fit]] >>",
        32 to "<< /Limits [(c) (d)] /Names [(ch.one) << /D [7 0 R /Fit] >> (d) [3 0 R /Fit]] >>",
        40 to "<< /old [8 0 R /Fit] >>",
    )

    private val expected = listOf(
        Triple("Cover", 0, 0),
        Triple("Part 1: É", 1, 0),
        Triple("Chapter ﬁrst (one)", 3, 1),
        Triple("• Old style", 4, 1),
        Triple("Web", -1, 0),
        Triple("Round", 2, 0),
    )

    @Test fun everyWayToAPageIsFollowed() {
        val got = read(pdf(mapOf(1 to catalog) + pages + outline))
        assertEquals(expected, got.map { Triple(it.title, it.chapter, it.depth) })
        assertEquals(null, got[0].fragment)
    }

    @Test fun objectsPackedInAStreamWithACrossReferenceStream() {
        val all = mapOf(1 to catalog) + pages + outline
        val got = read(pdf(all, packed = setOf(4, 5, 6, 11, 12, 13, 15, 31, 32, 40)))
        assertEquals(expected, got.map { Triple(it.title, it.chapter, it.depth) })
    }

    @Test fun aNameTreeWithWrongLimitsIsStillRead() {
        val wrong = outline + mapOf(32 to "<< /Limits [(x) (z)] /Names [(ch.one) [7 0 R /Fit]] >>")
        val got = read(pdf(mapOf(1 to catalog) + pages + wrong))
        assertEquals(3, got[2].chapter)
    }

    @Test fun brokenPartsLeaveWhatCanBeRead() {
        val broken = mapOf(
            1 to "<< /Type /Catalog /Pages 2 0 R /Outlines 10 0 R >>",
            10 to "<< /First 11 0 R >>",
            // A page that is not there, a child that is its own parent's sibling, a destination that is not one.
            11 to "<< /Title (Gone) /Dest [99 0 R /Fit] /First 12 0 R /Next 13 0 R >>",
            12 to "<< /Title (Self) /Dest [5 0 R /Fit] /First 12 0 R /Next 11 0 R >>",
            13 to "<< /Title (Odd) /Dest 42 /Next 14 0 R >>",
            14 to "<< /Title (Number) /Dest [2 /Fit] /Next 98 0 R >>",
        )
        val got = read(pdf(broken + pages))
        assertEquals(listOf(Triple("Gone", -1, 0), Triple("Self", 1, 1), Triple("Odd", -1, 0), Triple("Number", 2, 0)),
            got.map { Triple(it.title, it.chapter, it.depth) })
    }

    @Test fun noOutlineNoFileAndALockedFileGiveNothing() {
        assertEquals(emptyList<ContentsEntry>(), read(pdf(mapOf(1 to "<< /Type /Catalog /Pages 2 0 R >>") + pages)))
        assertEquals(emptyList<ContentsEntry>(), read(ByteArray(300) { 'x'.code.toByte() }))
        assertEquals(emptyList<ContentsEntry>(), read(ByteArray(0)))
        val locked = pdf(mapOf(1 to catalog) + pages + outline, trailer = "/Encrypt << /Filter /Standard /V 1 /R 2 >>")
        assertEquals(emptyList<ContentsEntry>(), read(locked))
    }

    @Test fun aFileCutShortGivesWhatItHas() {
        val whole = pdf(mapOf(1 to catalog) + pages + outline)
        // The cross-reference is at the end: without it nothing is found, and nothing is thrown.
        assertEquals(emptyList<ContentsEntry>(), read(whole.copyOf(whole.size / 2)))
    }

    // A predictor's /Columns 250000000 must not make a 250 MB row whatever the stream holds (an OutOfMemoryError is caught
    // by nobody). Seen in what reading the file takes: nothing near that.
    @Test fun aPredictorRowWiderThanItsStreamIsRefusedNotMade() {
        val out = ByteArrayOutputStream()
        fun w(s: String) = out.write(s.toByteArray(Charsets.ISO_8859_1))
        w("%PDF-1.5\n1 0 obj << /Type /Catalog /Pages 2 0 R /Outlines 3 0 R >> endobj\n2 0 obj << /Type /Pages /Kids [] /Count 0 >> endobj\n")
        val deflater = Deflater()
        deflater.setInput(ByteArray(64))
        deflater.finish()
        val packed = ByteArray(256)
        val n = deflater.deflate(packed)
        val xrefAt = out.size()
        w("4 0 obj << /Type /XRef /Size 5 /W [1 4 2] /Root 1 0 R /Filter /FlateDecode /DecodeParms << /Predictor 12 /Columns 250000000 >> /Length $n >> stream\n")
        out.write(packed, 0, n)
        w("\nendstream endobj\nstartxref\n$xrefAt\n%%EOF\n")
        val threads = ManagementFactory.getThreadMXBean() as ThreadMXBean
        val id = Thread.currentThread().id
        val before = threads.getThreadAllocatedBytes(id)
        assertEquals(emptyList<ContentsEntry>(), read(out.toByteArray()))
        val took = threads.getThreadAllocatedBytes(id) - before
        assertTrue("reading it took $took bytes", took < 20_000_000L)
    }

    private fun read(bytes: ByteArray): List<ContentsEntry> = PdfOutline.read(ArraySource(bytes))

    /**
     * A PDF of `objects` (number to body). With none `packed`, a classic cross-reference table; else those objects go in
     * one object stream and the file's cross-reference is a stream.
     */
    private fun pdf(objects: Map<Int, String>, trailer: String = "", packed: Set<Int> = emptySet()): ByteArray {
        val out = ByteArrayOutputStream()
        fun w(s: String) = out.write(s.toByteArray(Charsets.ISO_8859_1))
        val offsets = HashMap<Int, Int>()
        w("%PDF-1.5\n")
        for ((n, body) in objects.toSortedMap()) {
            if (n in packed) continue
            offsets[n] = out.size()
            w("$n 0 obj $body endobj\n")
        }
        val last = objects.keys.maxOrNull() ?: 0
        if (packed.isEmpty()) {
            val xref = out.size()
            w("xref\n0 ${last + 1}\n0000000000 65535 f \n")
            for (n in 1..last) w(if (n in offsets) String.format("%010d 00000 n \n", offsets[n]) else "0000000000 00000 f \n")
            w("trailer << /Size ${last + 1} /Root 1 0 R $trailer >>\nstartxref\n$xref\n%%EOF\n")
            return out.toByteArray()
        }
        // The object stream: "number offset" pairs, then the objects.
        val stream = last + 1
        val inStream = packed.sorted()
        val bodies = StringBuilder()
        val heads = StringBuilder()
        for (n in inStream) { heads.append("$n ${bodies.length} "); bodies.append(objects.getValue(n)).append('\n') }
        val data = heads.toString() + bodies
        offsets[stream] = out.size()
        w("$stream 0 obj << /Type /ObjStm /N ${inStream.size} /First ${heads.length} /Length ${data.length} >> stream\n$data\nendstream endobj\n")
        // The cross-reference stream: type (1), field 2 (4 bytes), field 3 (2 bytes), for every object to itself.
        val xrefNum = stream + 1
        val xrefAt = out.size()
        offsets[xrefNum] = xrefAt
        val rows = ByteArrayOutputStream()
        fun row(type: Int, a: Int, b: Int) {
            rows.write(type)
            for (s in intArrayOf(24, 16, 8, 0)) rows.write((a shr s) and 0xFF)
            rows.write((b shr 8) and 0xFF); rows.write(b and 0xFF)
        }
        for (n in 0..xrefNum) when {
            n in offsets -> row(1, offsets.getValue(n), 0)
            n in packed -> row(2, stream, inStream.indexOf(n))
            else -> row(0, 0, 0)
        }
        val table = rows.toByteArray()
        w("$xrefNum 0 obj << /Type /XRef /Size ${xrefNum + 1} /W [1 4 2] /Root 1 0 R $trailer /Length ${table.size} >> stream\n")
        out.write(table)
        w("\nendstream endobj\nstartxref\n$xrefAt\n%%EOF\n")
        return out.toByteArray()
    }
}
