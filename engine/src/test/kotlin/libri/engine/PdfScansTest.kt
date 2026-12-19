package libri.engine

import libri.engine.io.ArraySource
import libri.engine.io.ByteSource
import libri.engine.pages.PdfOutline
import libri.engine.pages.PdfScans
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException

/** The scanned-page shortcut: a page that qualifies, and one case for each reason a page must not. PDFs built here. */
class PdfScansTest {
    @Test fun onlyAPageThatIsOneJpegQualifies() {
        val good = "q 600 0 0 800 0 0 cm /Im0 Do Q"
        val rgb = "/ColorSpace /DeviceRGB"
        val exif = byteArrayOf(0xFF.toByte(), 0xE1.toByte(), 0, 34, 'E'.code.toByte(), 'x'.code.toByte(), 'i'.code.toByte(), 'f'.code.toByte(), 0, 0,
            'M'.code.toByte(), 'M'.code.toByte(), 0, 42, 0, 0, 0, 8, 0, 1, 0x01, 0x12, 0, 3, 0, 0, 0, 1, 0, 6, 0, 0, 0, 0, 0, 0)
        val cases = listOf(
            Triple("one jpeg fills the page", pdf(good, rgb, jpeg(30, 40, 3)), true),
            Triple("gray", pdf(good, "/ColorSpace /DeviceGray", jpeg(30, 40, 1)), true),
            Triple("hidden text layer", pdf("$good BT /F1 12 Tf 3 Tr 10 10 Td (hello) Tj ET", rgb, jpeg(30, 40, 3)), true),
            Triple("visible text (a stamp)", pdf("$good BT /F1 12 Tf 10 10 Td (hello) Tj ET", rgb, jpeg(30, 40, 3)), false),
            Triple("a second image", pdf("$good q 10 0 0 10 0 0 cm /Im0 Do Q", rgb, jpeg(30, 40, 3)), false),
            Triple("a path drawn", pdf("$good 0 0 10 10 re f", rgb, jpeg(30, 40, 3)), false),
            Triple("CMYK", pdf(good, "/ColorSpace /DeviceCMYK", jpeg(30, 40, 4)), false),
            Triple("a soft mask", pdf(good, "$rgb /SMask 4 0 R", jpeg(30, 40, 3)), false),
            Triple("a mask", pdf(good, "$rgb /Mask [0 0 0 0 0 0]", jpeg(30, 40, 3)), false),
            Triple("a Decode array", pdf(good, "$rgb /Decode [1 0 1 0 1 0]", jpeg(30, 40, 3)), false),
            Triple("skewed", pdf("q 600 10 0 800 0 0 cm /Im0 Do Q", rgb, jpeg(30, 40, 3)), false),
            Triple("not filling", pdf("q 500 0 0 800 0 0 cm /Im0 Do Q", rgb, jpeg(30, 40, 3)), false),
            Triple("flipped", pdf("q 600 0 0 -800 0 800 cm /Im0 Do Q", rgb, jpeg(30, 40, 3)), false),
            Triple("half a point off", pdf("q 600.5 0 0 799.6 0.3 0 cm /Im0 Do Q", rgb, jpeg(30, 40, 3)), true),
            Triple("two transforms", pdf("q 1 0 0 1 0 0 cm q 600 0 0 800 0 0 cm /Im0 Do Q Q", rgb, jpeg(30, 40, 3)), true),
            Triple("encrypted", pdf(good, rgb, jpeg(30, 40, 3), trailerExtra = "/Encrypt << /Filter /Standard >>"), false),
            Triple("a stamp annotation", pdf(good, rgb, jpeg(30, 40, 3), extraPage = "/Annots [<< /Subtype /Stamp /Rect [0 0 10 10] >>]"), false),
            Triple("a link annotation", pdf(good, rgb, jpeg(30, 40, 3), extraPage = "/Annots [<< /Subtype /Link /Rect [0 0 10 10] >>]"), true),
            Triple("rotated page", pdf(good, rgb, jpeg(30, 40, 3), extraPage = "/Rotate 90"), false),
            Triple("JPEG size differs", pdf(good, rgb, jpeg(31, 40, 3)), false),
            Triple("EXIF turned", pdf(good, rgb, jpeg(30, 40, 3, exif)), false),
            Triple("optional content", pdf("/OC /L1 BDC $good EMC", rgb, jpeg(30, 40, 3)), false),
            Triple("interpolate", pdf(good, "$rgb /Interpolate true", jpeg(30, 40, 3)), false),
        )
        val wrong = cases.filter { (_, bytes, expect) -> (PdfScans(ArraySource(bytes)).picture(0) != null) != expect }.map { it.first }
        assertTrue("wrong answers: $wrong", wrong.isEmpty())
        assertEquals(23, cases.size)
    }

    /**
     * A file that cannot be read any more (the card taken out, the file closed while a page was looked at) is no picture,
     * never an error that escapes: the reading of the PDF's objects turns the failed read into a broken file.
     */
    @Test fun aFileThatStopsBeingReadableIsNoPictureNotAnError() {
        val file = pdf("q 600 0 0 800 0 0 cm /Im0 Do Q", "/ColorSpace /DeviceRGB", jpeg(30, 40, 3))
        // Readable for its last bytes (where the cross-reference table is), gone for the rest.
        val gone = object : ByteSource {
            override val size: Long get() = file.size.toLong()
            override fun read(position: Long, into: ByteArray, offset: Int, length: Int): Int {
                if (position < file.size - 64) throw IOException("the card was taken out")
                val n = minOf(length, (file.size - position).toInt())
                System.arraycopy(file, position.toInt(), into, offset, n)
                return n
            }
        }
        assertEquals(null, PdfScans(gone).picture(0))
        assertEquals(emptyList<Any>(), PdfOutline.read(gone))
    }

    @Test fun aQualifyingPageGivesItsJpegInPlace() {
        val photo = jpeg(30, 40, 3)
        val file = pdf("q 600 0 0 800 0 0 cm /Im0 Do Q", "/ColorSpace /DeviceRGB", photo)
        val scans = PdfScans(ArraySource(file))
        val p = scans.picture(0)
        assertNotNull(p)
        p!!
        assertEquals(30, p.width)
        assertEquals(40, p.height)
        assertArrayEquals(photo, file.copyOfRange(p.position.toInt(), (p.position + p.length).toInt()))
    }

    /**
     * The first page is never held back by Libri's own reading of the file: until [PdfScans.prepare] has
     * run, on a thread of its own, no page is a scan and the page goes to the renderer at once.
     */
    @Test fun noPageWaitsForTheFileToBeRead() {
        val scans = PdfScans(ArraySource(pdf("q 600 0 0 800 0 0 cm /Im0 Do Q", "/ColorSpace /DeviceRGB", jpeg(30, 40, 3))))
        assertEquals(null, scans.pictureIfRead(0))
        assertEquals(true, scans.prepare(1, null))
        assertNotNull(scans.pictureIfRead(0))
    }

    /**
     * A book whose sample of pages has no scan tests no page again; an answer kept from an earlier open is taken as
     * it is: none reads nothing of the file, some skips the sample.
     */
    @Test fun aBookWithNoScanInItsSampleIsNotTestedAgain() {
        val good = "q 600 0 0 800 0 0 cm /Im0 Do Q"
        val rgb = "/ColorSpace /DeviceRGB"
        val text = PdfScans(ArraySource(pdf("BT /F1 12 Tf 10 10 Td (hello) Tj ET", rgb, jpeg(30, 40, 3))))
        assertEquals(false, text.prepare(1, null))
        assertEquals(null, text.pictureIfRead(0))

        val bytes = pdf(good, rgb, jpeg(30, 40, 3))
        var reads = 0
        val counted = object : ByteSource {
            override val size: Long get() = bytes.size.toLong()
            override fun read(position: Long, into: ByteArray, offset: Int, length: Int): Int {
                reads++
                val n = minOf(length, (bytes.size - position).toInt())
                System.arraycopy(bytes, position.toInt(), into, offset, n)
                return n
            }
        }
        val keptNone = PdfScans(counted)
        assertEquals(false, keptNone.prepare(1, false))
        assertEquals(null, keptNone.pictureIfRead(0))
        assertEquals(0, reads)

        val keptSome = PdfScans(ArraySource(bytes))
        assertEquals(true, keptSome.prepare(1, true))
        assertNotNull(keptSome.pictureIfRead(0))
    }

    /**
     * Running out of memory while reading the file (a huge object stream on a small phone) is no picture and no sizes, never
     * an error that escapes the thread it runs on.
     */
    @Test fun runningOutOfMemoryIsNoPictureNotACrash() {
        val bytes = pdf("q 600 0 0 800 0 0 cm /Im0 Do Q", "/ColorSpace /DeviceRGB", jpeg(30, 40, 3))
        val starved = object : ByteSource {
            override val size: Long get() = bytes.size.toLong()
            override fun read(position: Long, into: ByteArray, offset: Int, length: Int): Int = throw OutOfMemoryError("no room")
        }
        val scans = PdfScans(starved)
        assertEquals(null, scans.prepare(1, null))
        assertEquals(null, scans.picture(0))
        assertEquals(null, scans.pageSizes(1))
    }

    /** A sample read with an error gives no answer to keep (it may be a moment's failure), though it is used for now. */
    @Test fun aSampleReadWithAnErrorIsNotKept() {
        val bytes = pdf("BT /F1 12 Tf 10 10 Td (hello) Tj ET", "/ColorSpace /DeviceRGB", jpeg(30, 40, 3))
        var fail = false
        val flaky = object : ByteSource {
            override val size: Long get() = bytes.size.toLong()
            override fun read(position: Long, into: ByteArray, offset: Int, length: Int): Int {
                // The cross-reference at the end reads; the page's objects do not, once the file is open.
                if (fail && position < bytes.size - 400) throw IOException("the provider hiccuped")
                val n = minOf(length, (bytes.size - position).toInt())
                System.arraycopy(bytes, position.toInt(), into, offset, n)
                return n
            }
        }
        val scans = PdfScans(flaky)
        // The file opened (its cross-reference read) before the provider fails.
        assertEquals(0, scans.objectsKept)
        fail = true
        assertEquals(null, scans.prepare(1, null))
        assertEquals(null, scans.pictureIfRead(0))
    }

    /** A file that cannot be read gives no answer to keep: the next open asks again. */
    @Test fun anUnreadableFileKeepsNoAnswer() {
        assertEquals(null, PdfScans(ArraySource(ByteArray(500))).prepare(10, null))
    }

    @Test fun notAPdfIsNeverAScan() {
        val scans = PdfScans(ArraySource(ByteArray(500)))
        assertEquals(null, scans.picture(0))
    }

    /** One page, its content `content`, drawing image Im0 (30 by 40, a JPEG with `imageDict` added) on a 600 by 800 box. */
    private fun pdf(content: String, imageDict: String, jpeg: ByteArray, extraPage: String = "", trailerExtra: String = ""): ByteArray {
        val out = ByteArrayOutputStream()
        val offs = ArrayList<Int>()
        fun w(s: String) = out.write(s.toByteArray(Charsets.ISO_8859_1))
        w("%PDF-1.4\n")
        offs += out.size(); w("1 0 obj << /Type /Catalog /Pages 2 0 R >> endobj\n")
        offs += out.size(); w("2 0 obj << /Type /Pages /Kids [3 0 R] /Count 1 /MediaBox [0 0 600 800] >> endobj\n")
        offs += out.size(); w("3 0 obj << /Type /Page /Parent 2 0 R /Resources << /XObject << /Im0 5 0 R >> >> /Contents 4 0 R $extraPage >> endobj\n")
        offs += out.size(); w("4 0 obj << /Length ${content.length} >> stream\n$content\nendstream endobj\n")
        offs += out.size(); w("5 0 obj << /Type /XObject /Subtype /Image /Width 30 /Height 40 /BitsPerComponent 8 /Filter /DCTDecode /Length ${jpeg.size} $imageDict >> stream\n"); out.write(jpeg); w("\nendstream endobj\n")
        val xref = out.size()
        w("xref\n0 ${offs.size + 1}\n0000000000 65535 f \n")
        for (o in offs) w(String.format("%010d 00000 n \n", o))
        w("trailer << /Size ${offs.size + 1} /Root 1 0 R $trailerExtra >>\nstartxref\n$xref\n%%EOF\n")
        return out.toByteArray()
    }

    /** The start of a JPEG of `w` by `h` with `parts` parts: its frame header, `extra` markers before it, a scan, its end. */
    private fun jpeg(w: Int, h: Int, parts: Int, extra: ByteArray = ByteArray(0)): ByteArray {
        val o = ByteArrayOutputStream()
        o.write(byteArrayOf(0xFF.toByte(), 0xD8.toByte()))
        o.write(extra)
        val len = 8 + 3 * parts
        o.write(byteArrayOf(0xFF.toByte(), 0xC0.toByte(), (len shr 8).toByte(), len.toByte(), 8, (h shr 8).toByte(), h.toByte(), (w shr 8).toByte(), w.toByte(), parts.toByte()))
        repeat(parts) { o.write(byteArrayOf((it + 1).toByte(), 0x11, 0)) }
        o.write(byteArrayOf(0xFF.toByte(), 0xDA.toByte(), 0, 8, 1, 1, 0, 0, 0x3F, 0))
        o.write(byteArrayOf(0x12, 0x34, 0xFF.toByte(), 0xD9.toByte()))
        return o.toByteArray()
    }
}
