package libri.engine.pages

import libri.engine.io.ByteSource

/** A link on a PDF page: its box in points from the shown page's top left, and its page from 0, or `url` (page -1). */
class PdfPageLink(val box: FloatArray, val page: Int, val url: String?)

/**
 * A PDF's links, page by page, read from the file itself (the platform's PDF code gives none for many files). A broken
 * part gives none of its own, never an error. From ISO 32000-1, 7.7.3.3, 8.3.2.3, 12.5.6.5 and 12.6.4.7. One thread at a time.
 */
class PdfLinks(private val source: ByteSource) {
    private var file: PdfFile? = null
    private var destinations: PdfDestinations? = null
    private var shut = false

    fun on(page: Int): List<PdfPageLink> {
        val f = open() ?: return emptyList()
        val d = destinations ?: return emptyList()
        return try {
            read(f, d, page)
        } catch (e: Exception) {
            // A broken part, or the file gone from under it (closed, unreadable).
            emptyList()
        } catch (e: StackOverflowError) {
            emptyList()
        }
    }

    /** The file, opened once; null when it cannot be read or is protected, and then never tried again. */
    private fun open(): PdfFile? {
        file?.let { return it }
        if (shut) return null
        val f = try { PdfFile(source).takeIf { !it.encrypted } } catch (e: Exception) { null } catch (e: StackOverflowError) { null }
        if (f == null) { shut = true; return null }
        file = f
        destinations = PdfDestinations(f)
        return f
    }

    private fun read(f: PdfFile, d: PdfDestinations, index: Int): List<PdfPageLink> {
        val page = f.page(index)
        val annots = guarded { f.array(page.dict["Annots"]) } ?: return emptyList()
        val box = corners(f, page.cropBox) ?: corners(f, page.mediaBox) ?: return emptyList()
        val turn = page.turn
        val out = ArrayList<PdfPageLink>()
        for (a in annots) {
            if (out.size >= MAX_LINKS) break
            val link = guarded { f.dict(a) } ?: continue
            if (guarded { f.name(link["Subtype"]) } != "Link") continue
            val rect = corners(f, guarded { f.array(link["Rect"]) }) ?: continue
            val url = guarded { webAddress(f, link) }
            val to = if (url != null) -1 else guarded { d.target(link) } ?: -1
            if (url == null && to < 0) continue
            out += PdfPageLink(shown(rect, box, turn), to, url)
        }
        return out
    }

    /** A URI action's address, when the link has no /Dest of its own (which comes first). */
    private fun webAddress(f: PdfFile, link: PdfDict): String? {
        if (link["Dest"] != null) return null
        val action = f.dict(link["A"]) ?: return null
        if (f.name(action["S"]) != "URI") return null
        val uri = f.resolve(action["URI"]) as? PdfString ?: return null
        return String(uri.bytes, Charsets.ISO_8859_1).trim().ifEmpty { null }
    }

    /** A rectangle's four numbers, in order (left, bottom, right, top); null unless there are four. */
    private fun corners(f: PdfFile, a: List<Any?>?): FloatArray? {
        if (a == null || a.size != 4) return null
        val n = FloatArray(4)
        for (i in 0 until 4) n[i] = (guarded { f.number(a[i]) } ?: return null).toFloat()
        return floatArrayOf(minOf(n[0], n[2]), minOf(n[1], n[3]), maxOf(n[0], n[2]), maxOf(n[1], n[3]))
    }

    /** A rectangle of the page's space (y up from its foot) as the page is shown, turned by `turn`, y down from its top. */
    private fun shown(r: FloatArray, box: FloatArray, turn: Int): FloatArray {
        val (x0, y0, x1, y1) = box.toList()
        return when (turn) {
            90 -> floatArrayOf(r[1] - y0, r[0] - x0, r[3] - y0, r[2] - x0)
            180 -> floatArrayOf(x1 - r[2], r[1] - y0, x1 - r[0], r[3] - y0)
            270 -> floatArrayOf(y1 - r[3], x1 - r[2], y1 - r[1], x1 - r[0])
            else -> floatArrayOf(r[0] - x0, y1 - r[3], r[2] - x0, y1 - r[1])
        }
    }

    private companion object {
        /** Links kept on one page at most: an index page has a few hundred. */
        const val MAX_LINKS = 5_000
    }
}
