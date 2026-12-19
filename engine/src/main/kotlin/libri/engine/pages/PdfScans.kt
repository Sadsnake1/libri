package libri.engine.pages

import libri.engine.io.ByteSource
import java.io.ByteArrayOutputStream
import java.util.IdentityHashMap

/** A page of a PDF that is nothing but one photo: where the photo's bytes are in the file, and its size. */
class ScanPicture(
    /** The JPEG's bytes in the file, handed to the platform's decoder as they are. */
    @JvmField val position: Long,
    @JvmField val length: Long,
    @JvmField val width: Int,
    @JvmField val height: Int,
)

/**
 * The shortcut for scanned PDFs: a page that is one JPEG and nothing else is handed straight to the platform's picture
 * decoder at screen size. It must look exactly as the PDF engine would show it, so a page qualifies only when ALL holds:
 *
 *  - not encrypted, not rotated, no UserUnit, no drawing annotation, no optional content;
 *  - its content only places one image filling the page's box, give or take a point, upright, no skew or flip (color and
 *    line settings and invisible text allowed);
 *  - the image is a plain 8-bit gray or RGB JPEG of the size it says, with no mask, Decode array, interpolation, EXIF
 *    turn or ICC profile of its own (the platform's decoder honors those, the PDF code does not).
 *
 * Thread-safe: one lock, answers kept. The reader asks through [pictureIfRead], never waiting for [prepare].
 */
class PdfScans(source: ByteSource) {
    /** The file's objects, read at the first question, on the thread that asks. */
    private val file: PdfFile? by lazy {
        try { PdfFile(source).takeIf { !it.encrypted } } catch (e: Exception) { null } catch (e: StackOverflowError) { null } catch (e: OutOfMemoryError) { null }
    }
    private val answers = HashMap<Int, ScanPicture?>()
    /** Pages whose question ended in an error rather than an answer (read under the lock). */
    private var errors = 0
    /** Set by [prepare]: the file's objects read (or known not to matter), and whether no page needs testing. */
    @Volatile private var read = false
    @Volatile private var noScans = false

    /** Reads the file's objects and samples ten pages unless `kept` answers; returns whether any page may be a scan, to keep. */
    fun prepare(pageCount: Int, kept: Boolean?): Boolean? {
        if (kept == false) { noScans = true; read = true; return false }
        if (file == null) { noScans = true; read = true; return null }
        val before = errors
        val some = kept ?: sample(pageCount).any { picture(it) != null }
        noScans = !some
        read = true
        // A sampled page that could not be read may be a passing failure: used, not kept.
        return if (kept == null && errors != before) null else some
    }

    /** [picture] once [prepare] has run and the book may have scans; null at once otherwise (the page is rendered). */
    fun pictureIfRead(page: Int): ScanPicture? = if (!read || noScans) null else picture(page)

    /** The photo that is page `page`, or null when the page must be drawn by the PDF engine. Cheap to ask again: answers are kept. */
    @Synchronized
    fun picture(page: Int): ScanPicture? {
        if (answers.containsKey(page)) return answers[page]
        val f = file ?: return null
        f.trim()
        val answer = try { check(f, page) } catch (e: PdfBroken) { errors++; null } catch (e: RuntimeException) { errors++; null } catch (e: StackOverflowError) { errors++; null } catch (e: OutOfMemoryError) { errors++; null }
        answers[page] = answer
        return answer
    }

    /** Every page's size in points as the PDF engine shows it, width then height; null unless every one of `pageCount` reads. */
    @Synchronized
    fun pageSizes(pageCount: Int): FloatArray? {
        val f = file ?: return null
        f.trim()
        val out = FloatArray(pageCount * 2)
        var n = 0
        val seen = IdentityHashMap<PdfDict, Boolean>()
        // A node and what its pages inherit from it; false when the tree is not as it must be.
        fun walk(node: PdfDict, media: Any?, crop: Any?, rotate: Any?, depth: Int): Boolean {
            if (depth > 64 || seen.put(node, true) != null) return false
            val m = node["MediaBox"] ?: media
            val c = node["CropBox"] ?: crop
            val r = node["Rotate"] ?: rotate
            if (f.name(node["Type"]) == "Page" || node["Kids"] == null) {
                if (n >= pageCount) return false
                val turn = f.number(r)?.toInt() ?: 0
                val box = f.shownBox(PdfFile.Page(node, null, f.array(m), f.array(c), turn)) ?: return false
                val unit = f.number(node["UserUnit"])?.takeIf { it > 0 } ?: 1.0
                var w = (box[2] - box[0]) * unit
                var h = (box[3] - box[1]) * unit
                if ((turn % 360 + 360) % 180 == 90) { val k = w; w = h; h = k }
                out[n * 2] = w.toFloat()
                out[n * 2 + 1] = h.toFloat()
                n++
                return true
            }
            val kids = f.array(node["Kids"]) ?: return false
            for (k in kids) if (!walk(f.dict(k) ?: return false, m, c, r, depth + 1)) return false
            return true
        }
        return try {
            val tree = f.dict(f.dict(f.trailer["Root"])?.get("Pages")) ?: return null
            if (walk(tree, null, null, null, 0) && n == pageCount) out else null
        } catch (e: PdfBroken) { null } catch (e: RuntimeException) { null } catch (e: StackOverflowError) { null } catch (e: OutOfMemoryError) { null }
    }

    /** How many of the file's objects, and of its object streams decoded, are kept now. */
    val objectsKept: Int @Synchronized get() = file?.objectsKept ?: 0
    val streamsKept: Int @Synchronized get() = file?.streamsKept ?: 0

    /** Ten pages through the book, the first and the last among them (every page of a short one). */
    private fun sample(pageCount: Int): List<Int> =
        if (pageCount <= 10) (0 until pageCount).toList() else (0 until 10).map { (it.toLong() * (pageCount - 1) / 9).toInt() }.distinct()

    private fun check(f: PdfFile, index: Int): ScanPicture? {
        val page = f.page(index)
        if (page.rotate % 360 != 0) return null
        val user = f.number(page.dict["UserUnit"])
        if (user != null && user != 1.0) return null
        val box = f.shownBox(page) ?: return null
        if (!annotationsDoNotDraw(f, page.dict)) return null
        val content = contentOf(f, page.dict) ?: return null
        val placed = onlyOneImage(f, content, page.resources) ?: return null
        val (image, m) = placed
        // Upright, no skew, no flip, and the page's box filled, give or take a point.
        if (Math.abs(m[1]) > EPS || Math.abs(m[2]) > EPS || m[0] <= 0 || m[3] <= 0) return null
        if (Math.abs(m[4] - box[0]) > POINT || Math.abs(m[5] - box[1]) > POINT) return null
        if (Math.abs(m[0] - (box[2] - box[0])) > POINT || Math.abs(m[3] - (box[3] - box[1])) > POINT) return null
        return imageOf(f, image)
    }

    private fun annotationsDoNotDraw(f: PdfFile, page: PdfDict): Boolean {
        val annots = f.array(page["Annots"]) ?: return page["Annots"] == null || f.resolve(page["Annots"]) == null
        for (a in annots) {
            val d = f.dict(a) ?: continue
            if (f.name(d["Subtype"]) != "Link") return false
        }
        return true
    }

    /** The page's content, its streams joined; null when one of them uses a filter this does not follow. */
    private fun contentOf(f: PdfFile, page: PdfDict): ByteArray? {
        val c = f.resolve(page["Contents"]) ?: return ByteArray(0)
        val parts = when (c) {
            is PdfStream -> listOf(c)
            is List<*> -> c.map { f.stream(it) ?: return null }
            else -> return null
        }
        val out = ByteArrayOutputStream()
        for (s in parts) {
            out.write(f.decoded(s, MAX_CONTENT))
            out.write(' '.code)
            if (out.size() > MAX_CONTENT) return null
        }
        return out.toByteArray()
    }

    /** The one image the content draws, with its transform (a b c d e f), when nothing else marks the page; else null. */
    private fun onlyOneImage(f: PdfFile, content: ByteArray, resources: PdfDict?): Pair<PdfStream, DoubleArray>? {
        val xobjects = f.dict(resources?.get("XObject"))
        val lx = PdfLexer(ArrayBytes(content), 0)
        val operands = ArrayList<Any?>()
        var ctm = doubleArrayOf(1.0, 0.0, 0.0, 1.0, 0.0, 0.0)
        val saved = ArrayList<DoubleArray>()
        var mode = 0
        val savedModes = ArrayList<Int>()
        var inText = false
        var drawn: Pair<PdfStream, DoubleArray>? = null
        var steps = 0
        while (true) {
            if (++steps > MAX_OPERATORS) return null
            val t = lx.next()
            if (t === PdfLexer.END) break
            if (t !is PdfWord) { operands.add(t); if (operands.size > 64) return null; continue }
            when (t.word) {
                "q" -> { saved.add(ctm); savedModes.add(mode); if (saved.size > 32) return null }
                "Q" -> { if (saved.isEmpty()) return null; ctm = saved.removeAt(saved.size - 1); mode = savedModes.removeAt(savedModes.size - 1) }
                "cm" -> {
                    if (operands.size != 6) return null
                    val m = DoubleArray(6) { (operands[it] as? Number)?.toDouble() ?: return null }
                    ctm = multiply(m, ctm)
                }
                "Do" -> {
                    if (inText || drawn != null || operands.size != 1) return null
                    val name = (operands[0] as? PdfName)?.name ?: return null
                    val image = f.stream(xobjects?.get(name)) ?: return null
                    if (f.name(image.dict["Subtype"]) != "Image") return null
                    drawn = image to ctm
                }
                "BT" -> { if (inText) return null; inText = true }
                "ET" -> { if (!inText) return null; inText = false }
                "Tr" -> mode = (operands.firstOrNull() as? Number)?.toInt() ?: return null
                // Words shown: only when they draw nothing (render mode 3).
                "Tj", "TJ", "'", "\"" -> if (!inText || mode != 3) return null
                // The rest of a text object's state.
                "Tf", "Tm", "Td", "TD", "T*", "Tc", "Tw", "Tz", "TL", "Ts" -> if (!inText) return null
                // Color and line settings touch no image.
                "g", "G", "rg", "RG", "k", "K", "cs", "CS", "sc", "scn", "SC", "SCN", "w", "J", "j", "M", "d", "ri", "i" -> {}
                // Marked content, unless it is optional content.
                "BMC", "EMC", "MP" -> {}
                "BDC", "DP" -> if ((operands.firstOrNull() as? PdfName)?.name == "OC") return null
                else -> return null
            }
            operands.clear()
        }
        if (inText || saved.isNotEmpty()) return null
        return drawn
    }

    private fun imageOf(f: PdfFile, image: PdfStream): ScanPicture? {
        val d = image.dict
        if (f.filterNames(d["Filter"]) != listOf("DCTDecode")) return null
        if (d["DecodeParms"] != null && f.resolve(d["DecodeParms"]) != null) return null
        if (f.number(d["BitsPerComponent"])?.toInt() != 8) return null
        if (d["SMask"] != null || d["Mask"] != null || d["Decode"] != null || d["OC"] != null || d["Alternates"] != null) return null
        if (f.resolve(d["ImageMask"]) == true || f.resolve(d["Interpolate"]) == true) return null
        val parts = when (val cs = f.resolve(d["ColorSpace"])) {
            is PdfName -> when (cs.name) { "DeviceGray" -> 1; "DeviceRGB" -> 3; else -> return null }
            is List<*> -> {
                if (cs.size != 2 || f.name(cs[0]) != "ICCBased") return null
                when (f.number(f.dict(cs[1])?.get("N"))?.toInt()) { 1 -> 1; 3 -> 3; else -> return null }
            }
            else -> return null
        }
        val width = f.number(d["Width"])?.toInt() ?: return null
        val height = f.number(d["Height"])?.toInt() ?: return null
        if (width <= 0 || height <= 0 || image.length < 4) return null
        // Its markers are nearly always in its first few kilobytes; a large EXIF or ICC block needs more.
        fun head(most: Int) = f.raw(PdfStream(d, image.start, minOf(image.length, most.toLong())), most)
        val jpeg = Jpeg.read(head(JPEG_FIRST)) ?: (if (image.length > JPEG_FIRST) Jpeg.read(head(JPEG_HEAD)) else null) ?: return null
        if (jpeg.width != width || jpeg.height != height || jpeg.parts != parts) return null
        return ScanPicture(image.start, image.length, width, height)
    }

    /** What the start of a JPEG says, read up to its first scan: its size, its parts, and nothing that would turn or tint it. */
    internal class Jpeg(val width: Int, val height: Int, val parts: Int) {
        companion object {
            fun read(b: ByteArray): Jpeg? {
                fun u8(i: Int) = b[i].toInt() and 0xFF
                fun u16(i: Int) = (u8(i) shl 8) or u8(i + 1)
                if (b.size < 4 || u8(0) != 0xFF || u8(1) != 0xD8) return null
                var p = 2
                var found: Jpeg? = null
                while (p + 4 <= b.size) {
                    if (u8(p) != 0xFF) return null
                    val marker = u8(p + 1)
                    if (marker == 0xFF) { p++; continue }
                    if (marker == 0xD8 || marker in 0xD0..0xD7 || marker == 0x01) { p += 2; continue }
                    val length = u16(p + 2)
                    if (length < 2) return null
                    val body = p + 4
                    val end = p + 2 + length
                    when (marker) {
                        // Baseline, extended and progressive Huffman: the decoders agree on these.
                        0xC0, 0xC1, 0xC2 -> {
                            if (end > b.size || length < 8) return null
                            if (u8(body) != 8) return null
                            val h = u16(body + 1)
                            val w = u16(body + 3)
                            val parts = u8(body + 5)
                            if (parts != 1 && parts != 3) return null
                            found = Jpeg(w, h, parts)
                        }
                        // Lossless, hierarchical, arithmetic coding: not trusted to look the same.
                        0xC3, 0xC5, 0xC6, 0xC7, 0xC9, 0xCA, 0xCB, 0xCD, 0xCE, 0xCF -> return null
                        // EXIF: an orientation other than upright turns the picture in the platform's decoder only.
                        0xE1 -> {
                            if (end > b.size) return null
                            if (exifTurned(b, body, end)) return null
                        }
                        // An ICC profile of the JPEG's own: the platform's decoder converts by it, the PDF code does not.
                        0xE2 -> {
                            if (end > b.size) return null
                            if (startsWith(b, body, "ICC_PROFILE")) return null
                        }
                        // The first scan: everything that matters came before it.
                        0xDA -> return found
                        0xD9 -> return null
                    }
                    p = end
                }
                return null
            }

            private fun startsWith(b: ByteArray, at: Int, text: String): Boolean {
                if (at + text.length > b.size) return false
                for (i in text.indices) if (b[at + i].toInt() != text[i].code) return false
                return true
            }

            /** True when an EXIF block gives an orientation other than 1 (upright). Unreadable EXIF counts as turned. */
            private fun exifTurned(b: ByteArray, body: Int, end: Int): Boolean {
                if (!startsWith(b, body, "Exif")) return false
                val tiff = body + 6
                if (tiff + 8 > end) return true
                val little = b[tiff].toInt() == 'I'.code
                fun u16(i: Int): Int = if (little) (b[i].toInt() and 0xFF) or ((b[i + 1].toInt() and 0xFF) shl 8) else ((b[i].toInt() and 0xFF) shl 8) or (b[i + 1].toInt() and 0xFF)
                fun u32(i: Int): Long = if (little) (u16(i).toLong() or (u16(i + 2).toLong() shl 16)) else ((u16(i).toLong() shl 16) or u16(i + 2).toLong())
                val ifd = tiff + u32(tiff + 4).toInt()
                if (ifd < tiff || ifd + 2 > end) return true
                val count = u16(ifd)
                for (k in 0 until count) {
                    val e = ifd + 2 + k * 12
                    if (e + 12 > end) return true
                    if (u16(e) == 0x0112) return u16(e + 8) != 1
                }
                return false
            }
        }
    }

    private companion object {
        const val EPS = 1e-6
        /** Give or take a point (1/72 inch): what "fills the page" allows. */
        const val POINT = 1.0
        const val MAX_CONTENT = 4 * 1024 * 1024
        const val MAX_OPERATORS = 200_000
        /** How much of a JPEG is read to find its size and markers: first a little, then, when that ended early, more. */
        const val JPEG_FIRST = 16 * 1024
        const val JPEG_HEAD = 256 * 1024
    }
}
