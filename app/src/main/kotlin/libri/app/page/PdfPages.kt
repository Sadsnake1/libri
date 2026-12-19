package libri.app.page

import android.content.Context
import android.graphics.Bitmap
import libri.app.platform.PdfDoc
import libri.app.platform.PdfLink
import libri.app.platform.Pictures
import libri.app.shell.Threads
import libri.engine.cache.MadeStore
import libri.engine.io.ByteSource
import libri.engine.io.bytes
import libri.engine.pages.PdfLinks
import libri.engine.pages.PdfScans
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

/**
 * A PDF's pages, rendered by the platform's PdfRenderer at the size shown, the part in view sharp once the fingers rest.
 * The renderer runs only on the reading thread (it opens one page at a time). A page that is a single photo
 * ([PdfScans]) skips the renderer: its JPEG is decoded straight to size, like a comic page. A page's full size is its
 * size in points at [SCALE] px a point. Page sizes are read once from the file's page tree and kept (MadeStore); a file
 * that cannot be read that way, or whose sizes the renderer contradicts, is measured through the renderer.
 */
class PdfPages(
    private val doc: PdfDoc,
    private val scans: PdfScans?,
    private val source: ByteSource,
    private val pictures: Pictures,
    tiles: TileCache,
    threads: Threads,
    context: Context,
    private val made: MadeStore,
    private val sizesKey: String,
    override val pageCount: Int,
) : PicturePages(tiles, threads, context) {
    /** Points: width and height of each page; 0 while not read. */
    @Volatile private var sizes = FloatArray(pageCount * 2)
    /** Each page's links, read with its picture. Main thread. */
    private val links = HashMap<Int, List<PdfLink>>()
    /** The links as the file writes them, read on the reading thread (the renderer misses most). */
    private val fileLinks = PdfLinks(source)
    private val regions = LinkedHashMap<Int, Pictures.Region>()

    override val maxZoom: Float get() = 6f

    override fun naturalWidth(i: Int): Int = (sizes.getOrElse(i * 2) { 0f } * SCALE).toInt()
    override fun naturalHeight(i: Int): Int = (sizes.getOrElse(i * 2 + 1) { 0f } * SCALE).toInt()

    /**
     * Called on the reading thread at opening: the kept sizes, else the first pages' now. After the first pictures, on one
     * background thread, reads the rest from the page tree (or the renderer) and then the scans; the book is relaid if a
     * size differs.
     */
    fun readSizes(near: Int) {
        val kept = made.get(KIND, sizesKey)
        var walk: (() -> Unit)? = null
        if (kept != null && kept.size == pageCount * 8) {
            val b = ByteBuffer.wrap(kept).order(ByteOrder.LITTLE_ENDIAN)
            sizes = FloatArray(pageCount * 2) { b.float }
        } else {
            val next = FloatArray(pageCount * 2)
            val opened = listOf(0, near).distinct()
            for (i in opened) read(i, next)
            sizes = next.copyOf()
            walk = {
                val fromFile = scans?.pageSizes(pageCount)
                if (fromFile == null) {
                    // Through the renderer, between pictures.
                    readOn(next, 0)
                } else {
                    // The renderer's sizes win for the pages it opened.
                    for (i in opened) if (i in 0 until pageCount && next[i * 2] > 0f) { fromFile[i * 2] = next[i * 2]; fromFile[i * 2 + 1] = next[i * 2 + 1] }
                    settle(fromFile)
                }
            }
        }
        val keptScans = made.get(SCANS, sizesKey)?.singleOrNull()?.let { it.toInt() == 1 }
        threads.later(SIZES_AFTER_MS) {
            threads.background {
                if (closedNow) return@background
                walk?.invoke()
                val s = scans ?: return@background
                if (closedNow) return@background
                val some = s.prepare(pageCount, keptScans)
                if (keptScans == null && some != null && !closedNow) made.put(SCANS, sizesKey, byteArrayOf(if (some) 1 else 0))
            }
        }
    }

    /** Keeps every page's size, relaying the book if any differs. */
    private fun settle(all: FloatArray) {
        if (closedNow) return
        val out = ByteBuffer.allocate(pageCount * 8).order(ByteOrder.LITTLE_ENDIAN)
        for (v in all) out.putFloat(v)
        made.put(KIND, sizesKey, out.array())
        threads.main {
            val changed = !all.contentEquals(sizes)
            sizes = all
            if (changed && !closedNow) sizesChanged()
        }
    }

    /** The renderer contradicted the file's sizes: all are read through it again, once. */
    @Volatile private var mending = false

    /** A rendered page's size off by more than a point distrusts the file's sizes for this book (reading thread). */
    private fun check(i: Int, s: FloatArray) {
        val w = sizes.getOrElse(i * 2) { 0f }
        val h = sizes.getOrElse(i * 2 + 1) { 0f }
        if (mending || w <= 0f || (abs(s[0] - w) <= 1f && abs(s[1] - h) <= 1f)) return
        mending = true
        val next = FloatArray(pageCount * 2)
        next[i * 2] = s[0]
        next[i * 2 + 1] = s[1]
        readOn(next, 0)
    }

    private fun read(i: Int, into: FloatArray) {
        if (i !in 0 until pageCount) return
        try {
            val s = doc.size(i)
            into[i * 2] = s[0]
            into[i * 2 + 1] = s[1]
        } catch (e: Exception) {
            // A page that will not open takes the first page's shape.
        }
    }

    /** Ten pages at a time, letting the reading thread's other work in between. */
    private fun readOn(next: FloatArray, from: Int) {
        threads.reading {
            if (closedNow) return@reading
            val to = minOf(pageCount, from + 10)
            for (i in from until to) if (next[i * 2] == 0f) read(i, next)
            if (to < pageCount) { readOn(next, to); return@reading }
            settle(next)
        }
    }

    @Volatile private var closedNow = false

    override fun makeWhole(i: Int, w: Int, h: Int): Bitmap? {
        val scan = scans?.pictureIfRead(i)
        if (scan != null) {
            readLinks(i, opened = false)
            return pictures.decode(source.bytes(scan.position, scan.length.toInt()), w, h)
        }
        val s = doc.size(i)
        check(i, s)
        val picture = render(i, 0f, 0f, s[0], s[1], w, h, kept = true)
        readLinks(i, opened = true)
        return picture
    }

    /**
     * The page's links: the renderer's while the page is `opened`, then the file's, read after the picture and put first
     * so a link both give is the file's.
     */
    private fun readLinks(i: Int, opened: Boolean) {
        val found = if (opened) try { doc.links(i) } catch (e: Exception) { emptyList() } else emptyList()
        threads.reading {
            val written = if (closedNow) emptyList() else fileLinks.on(i).map { PdfLink.of(it) }
            threads.main { links[i] = written + found }
        }
    }

    /** For the strip and the contents: a picture of its own (not the kept scratch), no links read. */
    override fun makeSmall(i: Int, w: Int, h: Int): Bitmap? {
        val scan = scans?.pictureIfRead(i)
        if (scan != null) return pictures.decode(source.bytes(scan.position, scan.length.toInt()), w, h)
        val s = doc.size(i)
        return render(i, 0f, 0f, s[0], s[1], w, h)
    }

    /** The kept scratch picture goes too. */
    override fun trimMemory() {
        super.trimMemory()
        threads.reading { scratch?.recycle(); scratch = null }
    }

    override fun makePart(i: Int, x0: Float, y0: Float, x1: Float, y1: Float, w: Int, h: Int): Bitmap? {
        val scan = scans?.pictureIfRead(i)
        if (scan != null) return region(i, scan.position, scan.length)?.part(x0, y0, x1, y1, w, h)
        val s = doc.size(i)
        return render(i, x0 * s[0], y0 * s[1], x1 * s[0], y1 * s[1], w, h)
    }

    /**
     * A rectangle of a page (points) rendered into a w x h picture, then copied to a hardware bitmap. A whole page
     * (`kept`) reuses one scratch bitmap, so a turn allocates no new megabytes.
     */
    private fun render(i: Int, left: Float, top: Float, right: Float, bottom: Float, w: Int, h: Int, kept: Boolean = false): Bitmap? {
        val bitmap = if (!kept) Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        else scratch?.takeIf { it.width == w && it.height == h } ?: Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { scratch?.recycle(); scratch = it }
        doc.render(i, left, top, right, bottom, bitmap)
        val shown = bitmap.copy(Bitmap.Config.HARDWARE, false)
        if (shown == null) { if (kept) scratch = null; return bitmap }
        if (!kept) bitmap.recycle()
        return shown
    }

    /** Reading thread only. */
    private var scratch: Bitmap? = null

    private fun region(i: Int, position: Long, length: Long): Pictures.Region? {
        synchronized(regions) { regions[i]?.let { return it } }
        val r = pictures.region(source.bytes(position, length.toInt())) ?: return null
        synchronized(regions) {
            regions[i] = r
            while (regions.size > 2) regions.remove(regions.keys.first())?.close()
        }
        return r
    }

    /** The link under a view point; null for none. */
    fun linkAt(x: Float, y: Float): PdfLink? {
        val (p, fx, fy) = pointOnPage(x, y) ?: return null
        val list = links[p] ?: return null
        val px = fx * sizes[p * 2]
        val py = fy * sizes[p * 2 + 1]
        return list.firstOrNull { l -> l.bounds.any { it.contains(px, py) } }
    }

    override fun work(task: Runnable) = threads.reading(task)

    /** The last page's words, so a pan or zoom does not read them again. Reading thread. */
    private var wordsPage = -1
    private var wordsKept = ""

    override fun pageWords(i: Int, done: (String) -> Unit) {
        threads.reading {
            val words = when {
                closedNow -> ""
                i == wordsPage -> wordsKept
                // Unreadable, like a scanned page: none.
                else -> runCatching { doc.text(i) }.getOrDefault("").also { wordsPage = i; wordsKept = it }
            }
            threads.main { done(words) }
        }
    }

    override fun close() {
        closedNow = true
        super.close()
        threads.reading { scratch?.recycle(); scratch = null }
        // Off the main thread: a region's close waits for a decode under way in it.
        threads.background { synchronized(regions) { regions.values.forEach { it.close() }; regions.clear() } }
    }

    companion object {
        /** Px a point at a page's full size (288 dpi). */
        const val SCALE = 4f
        private const val KIND = "pdf-sizes"
        /** Whether a book has scanned pages (one byte); the suffix versions the scan rule. */
        private const val SCANS = "pdf-scans-1"
        private const val SIZES_AFTER_MS = 400L
    }
}
