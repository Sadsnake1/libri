package libri.engine

import libri.engine.io.ArraySource
import libri.engine.pages.PdfPageHit
import libri.engine.pages.PdfText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.Deflater

/**
 * Page text, case-insensitive search, single-point and range selection, and plain-text web links read from a PDF's
 * content streams and fonts (engine/pages/PdfText), for Android devices without PDFium's text APIs. PDFs built here.
 */
class PdfTextTest {
    @Test fun extractsPositionedTextKerningLinesAndEncodings() {
        val content = """
            BT
            /F1 12 Tf
            72 720 Td
            [(The) -260 (l) -15 (amp) -260 (shone)] TJ
            0 -18 Td
            (Don\222t stop \205 \301!) Tj
            ET
        """.trimIndent()
        val font = """
            << /Type /Font /Subtype /Type1 /BaseFont /Helvetica
               /FirstChar 32 /LastChar 255 /Widths [${(32..255).joinToString(" ") { if (it == 32) "278" else "556" }}]
               /Encoding << /Type /Encoding /BaseEncoding /WinAnsiEncoding /Differences [193 /fi] >> >>
        """.trimIndent()
        val reader = PdfText(ArraySource(singlePagePdf(content, "/Font << /F1 5 0 R >>", extraObjects = mapOf(5 to font))))
        val text = reader.text(0)
        assertEquals("The lamp shone\nDon’t stop … fi!", text)

        // Case-insensitive search, including across a line break.
        val hits = reader.matches(0, "LAMP")
        assertEquals(1, hits.size)
        assertEquals(4, hits[0].start)
        assertEquals("lamp", text.substring(hits[0].start, hits[0].start + 4))
        assertEquals(4, hits[0].boxes.size)
        assertTrue(hits[0].boxes[0] > 85f && hits[0].boxes[2] > hits[0].boxes[0])
        assertTrue(hits[0].boxes[1] in 65f..82f && hits[0].boxes[3] > hits[0].boxes[1])

        val across = reader.matches(0, "shone don’t")
        assertEquals(1, across.size)
        assertEquals("two lines give two boxes", 8, across[0].boxes.size)
        assertTrue(across[0].boxes[1] < across[0].boxes[5])
    }

    /**
     * A page whose font has no Unicode map (a CID font with no ToUnicode, its codes glyph numbers) shows glyphs and gives
     * no words: its text is unread, not absent, so a search can say why it finds nothing. A page with no text is neither.
     */
    @Test fun aFontWithNoUnicodeMapLeavesItsPageUnread() {
        val bytes = buildPdf(
            objects = mapOf(
                1 to "<< /Type /Catalog /Pages 2 0 R >>",
                2 to "<< /Type /Pages /Kids [3 0 R 9 0 R] /Count 2 /MediaBox [0 0 600 800] >>",
                3 to "<< /Type /Page /Parent 2 0 R /Resources << /Font << /F1 5 0 R >> >> /Contents 4 0 R >>",
                5 to "<< /Type /Font /Subtype /Type0 /BaseFont /Custom /Encoding /Identity-H /DescendantFonts [6 0 R] >>",
                6 to "<< /Type /Font /Subtype /CIDFontType2 /BaseFont /Custom /DW 600 >>",
                9 to "<< /Type /Page /Parent 2 0 R /Contents 10 0 R >>",
            ),
            streams = mapOf(
                4 to ("" to "BT /F1 14 Tf 100 700 Td <0003000400050006> Tj ET".toByteArray(Charsets.ISO_8859_1)),
                10 to ("" to "0 0 m 100 100 l S".toByteArray(Charsets.ISO_8859_1)),
            ),
        )
        val reader = PdfText(ArraySource(bytes))
        assertEquals("", reader.text(0))
        assertTrue("glyphs shown, no words: unread", reader.unread(0))
        assertEquals(emptyList<PdfPageHit>(), reader.matches(0, "a"))
        assertEquals("a page with no text is not unread", false, reader.unread(1))
    }

    /** A word hyphenated at a line's end is found whole, as the phone's own PDF search finds it from Android 15. */
    @Test fun findsAWordHyphenatedAtALinesEnd() {
        val content = """
            BT
            /F1 12 Tf
            72 720 Td
            (A committee of Con-) Tj
            0 -18 Td
            (gress met; Congress rose.) Tj
            ET
        """.trimIndent()
        val font = """
            << /Type /Font /Subtype /Type1 /BaseFont /Helvetica
               /FirstChar 32 /LastChar 255 /Widths [${(32..255).joinToString(" ") { if (it == 32) "278" else "556" }}] >>
        """.trimIndent()
        val reader = PdfText(ArraySource(singlePagePdf(content, "/Font << /F1 5 0 R >>", extraObjects = mapOf(5 to font))))
        val hits = reader.matches(0, "congress")
        assertEquals(2, hits.size)
        assertEquals("the broken one outlined on both its lines", 8, hits[0].boxes.size)
        assertEquals(4, hits[1].boxes.size)
        // A hyphen the search asks for, or one that ends no line, is matched as a hyphen.
        assertEquals(0, reader.matches(0, "ofcon").size)
        assertEquals(1, reader.matches(0, "con-").size)
    }

    @Test fun decodesType0CidFontsWithToUnicodeCMapAndFormXObjects() {
        val cmap = """
            /CIDInit /ProcSet findresource begin 12 dict begin begincmap
            1 begincodespacerange <0000> <FFFF> endcodespacerange
            3 beginbfchar
            <0001> <0042>
            <0002> <006F>
            <0003> <006F0078>
            endbfchar
            1 beginbfrange
            <0010> <0012> <0031>
            endbfrange
            endcmap CMapName currentdict /CMap defineresource pop end end
        """.trimIndent()
        val formStream = "BT /F1 14 Tf 100 700 Td <000100020003> Tj 250 0 Td <001000110012> Tj ET"
        val pageContent = "q 1 0 0 1 0 0 cm /Fm0 Do Q"
        val bytes = buildPdf(
            objects = mapOf(
                1 to "<< /Type /Catalog /Pages 2 0 R >>",
                2 to "<< /Type /Pages /Kids [3 0 R] /Count 1 /MediaBox [0 0 600 800] >>",
                3 to "<< /Type /Page /Parent 2 0 R /Resources << /XObject << /Fm0 7 0 R >> >> /Contents 4 0 R >>",
                5 to "<< /Type /Font /Subtype /Type0 /BaseFont /Custom /Encoding /Identity-H /DescendantFonts [6 0 R] /ToUnicode 8 0 R >>",
                6 to "<< /Type /Font /Subtype /CIDFontType2 /BaseFont /Custom /DW 600 /W [1 [650 550 1100] 16 18 500] >>",
            ),
            streams = mapOf(
                4 to ("" to pageContent.toByteArray(Charsets.ISO_8859_1)),
                7 to ("/Type /XObject /Subtype /Form /BBox [0 0 600 800] /Resources << /Font << /F1 5 0 R >> >>" to formStream.toByteArray(Charsets.ISO_8859_1)),
                8 to ("/Filter /FlateDecode" to deflate(cmap.toByteArray(Charsets.ISO_8859_1))),
            ),
        )
        val reader = PdfText(ArraySource(bytes))
        assertEquals("Boox 123", reader.text(0))
        val hit = reader.matches(0, "boox")
        assertEquals(1, hit.size)
        assertEquals(0, hit[0].start)
    }

    @Test fun selectsWordAtPointRangeAcrossLinesAndNothingInMargins() {
        val content = """
            BT
            /F1 12 Tf
            72 720 Td
            (First line of words) Tj
            0 -20 Td
            (Second reader's line) Tj
            ET
        """.trimIndent()
        val font = "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding >>"
        val reader = PdfText(ArraySource(singlePagePdf(content, "/Font << /F1 5 0 R >>", extraObjects = mapOf(5 to font))))

        // Long-press on "First" (near x = 78, shown y = 800 - 720 = 80).
        val firstWord = reader.select(0, 78f, 76f, 78f, 76f)
        assertNotNull(firstWord)
        assertEquals("First", firstWord!!.text)
        assertEquals(4, firstWord.boxes.size)

        // Long-press on apostrophe word "reader's" on line 2 (near shown y = 96).
        val secondMatch = reader.matches(0, "reader's").single()
        val midX = (secondMatch.boxes[0] + secondMatch.boxes[2]) * 0.5f
        val midY = (secondMatch.boxes[1] + secondMatch.boxes[3]) * 0.5f
        val apostropheWord = reader.select(0, midX, midY, midX, midY)
        assertNotNull(apostropheWord)
        assertEquals("reader's", apostropheWord!!.text)

        // Empty margin selects nothing.
        assertNull(reader.select(0, 520f, 720f, 520f, 720f))

        // Dragging backward from the end of "reader's" on line 2 to line 1 returns boxes and text in reading order.
        val endX = secondMatch.boxes[2] - 1f
        val range = reader.select(0, endX, midY, 78f, 76f)
        assertNotNull(range)
        assertEquals("First line of words\nSecond reader's", range!!.text)
        assertEquals("one box per line in reading order", 8, range.boxes.size)
        assertTrue(range.boxes[1] < range.boxes[5])
    }

    @Test fun findsPlainTextWebLinksTurnsRotatedBoxesAndSkipsInlineImages() {
        // Inline image contains unbalanced '(' and '<' bytes that would break lexing if BI..ID..EI were not skipped.
        val content = """
            BI /W 2 /H 2 /BPC 8 /CS /G ID (<<not-a-string EI
            BT /F1 10 Tf 100 700 Td (Visit https://example.com/libri.) Tj ET
        """.trimIndent()
        val font = "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>"
        val reader = PdfText(ArraySource(singlePagePdf(content, "/Font << /F1 5 0 R >>", pageExtra = "/Rotate 90 /CropBox [50 50 550 750]", extraObjects = mapOf(5 to font))))
        assertEquals("Visit https://example.com/libri.", reader.text(0))
        val links = reader.links(0)
        assertEquals(1, links.size)
        assertEquals(-1, links[0].page)
        assertEquals("https://example.com/libri", links[0].url)
        // Rotated 90 deg with CropBox [50 50 550 750]: user y ~ 700 becomes shown x ~ 650, user x ~ 100 becomes shown y ~ 50.
        assertTrue("shown x ${links[0].box[0]}", links[0].box[0] > 600f)
        assertTrue("shown y ${links[0].box[1]}", links[0].box[1] in 40f..250f)
    }

    @Test fun asciiHexAscii85BrokenAndLockedFilesNeverThrow() {
        val hexContent = "BT /F1 12 Tf 72 700 Td (Hex words) Tj ET"
            .toByteArray(Charsets.ISO_8859_1)
            .joinToString("") { "%02X".format(it.toInt() and 0xFF) } + ">"
        val bytes = buildPdf(
            objects = mapOf(
                1 to "<< /Type /Catalog /Pages 2 0 R >>",
                2 to "<< /Type /Pages /Kids [3 0 R] /Count 1 /MediaBox [0 0 600 800] >>",
                3 to "<< /Type /Page /Parent 2 0 R /Resources << /Font << /F1 5 0 R >> >> /Contents 4 0 R >>",
                5 to "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>",
            ),
            streams = mapOf(4 to ("/Filter /ASCIIHexDecode" to hexContent.toByteArray(Charsets.ISO_8859_1))),
        )
        assertEquals("Hex words", PdfText(ArraySource(bytes)).text(0))

        // Two filters in turn: ASCII85 over Flate.
        val chained = buildPdf(
            objects = mapOf(
                1 to "<< /Type /Catalog /Pages 2 0 R >>",
                2 to "<< /Type /Pages /Kids [3 0 R] /Count 1 /MediaBox [0 0 600 800] >>",
                3 to "<< /Type /Page /Parent 2 0 R /Resources << /Font << /F1 5 0 R >> >> /Contents 4 0 R >>",
                5 to "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>",
            ),
            streams = mapOf(
                4 to ("/Filter [/ASCII85Decode /FlateDecode]" to
                    ascii85(deflate("BT /F1 12 Tf 72 700 Td (Packed words) Tj ET".toByteArray(Charsets.ISO_8859_1))).toByteArray(Charsets.ISO_8859_1)),
            ),
        )
        assertEquals("Packed words", PdfText(ArraySource(chained)).text(0))

        // A file that asks for a password has no text to read.
        val locked = buildPdf(
            objects = mapOf(
                1 to "<< /Type /Catalog /Pages 2 0 R >>",
                2 to "<< /Type /Pages /Kids [3 0 R] /Count 1 /MediaBox [0 0 600 800] >>",
                3 to "<< /Type /Page /Parent 2 0 R /Resources << /Font << /F1 5 0 R >> >> /Contents 4 0 R >>",
                5 to "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>",
                6 to "<< /Filter /Standard /V 1 /R 2 >>",
            ),
            streams = mapOf(4 to ("" to "BT /F1 12 Tf 72 700 Td (Hidden words) Tj ET".toByteArray(Charsets.ISO_8859_1))),
            trailer = "/Encrypt 6 0 R",
        )
        assertEquals("", PdfText(ArraySource(locked)).text(0))
        assertEquals(emptyList<Any>(), PdfText(ArraySource(locked)).matches(0, "words"))

        val broken = PdfText(ArraySource(ByteArray(128) { 'x'.code.toByte() }))
        assertEquals("", broken.text(0))
        assertEquals(emptyList<Any>(), broken.matches(0, "x"))
        assertNull(broken.select(0, 10f, 10f, 10f, 10f))
        assertEquals(emptyList<Any>(), broken.links(0))
    }

    private fun singlePagePdf(
        content: String,
        resources: String,
        pageExtra: String = "",
        extraObjects: Map<Int, String> = emptyMap(),
    ): ByteArray = buildPdf(
        objects = mapOf(
            1 to "<< /Type /Catalog /Pages 2 0 R >>",
            2 to "<< /Type /Pages /Kids [3 0 R] /Count 1 /MediaBox [0 0 600 800] >>",
            3 to "<< /Type /Page /Parent 2 0 R /Resources << $resources >> /Contents 4 0 R $pageExtra >>",
        ) + extraObjects,
        streams = mapOf(4 to ("" to content.toByteArray(Charsets.ISO_8859_1))),
    )

    private fun deflate(input: ByteArray): ByteArray {
        val deflater = Deflater()
        deflater.setInput(input)
        deflater.finish()
        val buf = ByteArray(input.size + 64)
        val n = deflater.deflate(buf)
        deflater.end()
        return buf.copyOf(n)
    }

    /** ASCII85 of `data`, four bytes to five chars ('z' not used), ended by "~>". */
    private fun ascii85(data: ByteArray): String {
        val out = StringBuilder()
        var i = 0
        while (i < data.size) {
            val n = minOf(4, data.size - i)
            var v = 0L
            for (k in 0 until 4) v = (v shl 8) or (if (k < n) data[i + k].toLong() and 0xFF else 0L)
            val chars = CharArray(5)
            for (k in 4 downTo 0) {
                chars[k] = '!' + (v % 85).toInt()
                v /= 85
            }
            out.append(chars, 0, n + 1)
            i += 4
        }
        return out.append("~>").toString()
    }

    private fun buildPdf(objects: Map<Int, String>, streams: Map<Int, Pair<String, ByteArray>>, trailer: String = ""): ByteArray {
        val out = ByteArrayOutputStream()
        fun w(s: String) = out.write(s.toByteArray(Charsets.ISO_8859_1))
        w("%PDF-1.5\n")
        val offsets = HashMap<Int, Int>()
        val allIds = (objects.keys + streams.keys).sorted()
        for (id in allIds) {
            offsets[id] = out.size()
            val body = objects[id]
            if (body != null) {
                w("$id 0 obj $body endobj\n")
            } else {
                val (dictExtra, data) = streams.getValue(id)
                w("$id 0 obj << /Length ${data.size} $dictExtra >> stream\n")
                out.write(data)
                w("\nendstream endobj\n")
            }
        }
        val last = allIds.maxOrNull() ?: 0
        val xref = out.size()
        w("xref\n0 ${last + 1}\n0000000000 65535 f \n")
        for (n in 1..last) w(if (n in offsets) String.format("%010d 00000 n \n", offsets[n]) else "0000000000 00000 f \n")
        w("trailer << /Size ${last + 1} /Root 1 0 R $trailer >>\nstartxref\n$xref\n%%EOF\n")
        return out.toByteArray()
    }
}
