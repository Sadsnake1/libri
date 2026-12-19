package libri.app.platform

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Point
import android.graphics.RectF
import android.graphics.pdf.PdfRenderer
import android.graphics.pdf.PdfRendererPreV
import android.graphics.pdf.RenderParams
import android.graphics.pdf.models.selection.SelectionBoundary
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.ext.SdkExtensions
import androidx.annotation.RequiresApi
import androidx.annotation.RequiresExtension
import libri.engine.book.ContentsEntry
import libri.engine.io.ByteSource
import libri.engine.pages.PdfOutline
import libri.engine.pages.PdfPageHit
import libri.engine.pages.PdfPageLink
import libri.engine.pages.PdfText
import java.io.IOException

/**
 * A PDF through Android's own PDF code (PDFium). From Android 15 its PdfRenderer gives the pictures, the page text,
 * search, selection and some links. On Android 13 and 14 the phone's PDF module, once updated (SDK extension 13), gives
 * the same through PdfRendererPreV; without that update PdfRenderer gives the pictures alone, and the page text, search,
 * selection and web addresses are read from the file by the engine ([PdfText]). The contents list and most links come
 * from the engine's own readers (PdfOutline, PdfLinks), as the platform gives none for many files. The renderer opens
 * one page at a time, so every call is made on the reading thread and holds this object's lock; the page last opened
 * stays open for the next call, so what it decoded is kept. `descriptor` is owned from here on; `source` reads the same
 * file. A file that asks for a password opens with [locked] true.
 */
class PdfDoc(private val descriptor: ParcelFileDescriptor, source: ByteSource) {
    private var renderer: PdfRenderer? = null
    private var shown: PdfRenderer.Page? = null
    /** Android 13 and 14 with the PDF module updated: the renderer, in place of [renderer]. */
    private var preV: PdfRendererPreV? = null
    private var shownPreV: PdfRendererPreV.Page? = null
    /** Android 13 and 14 without that update: the page text, read by the engine. */
    private val engineText: PdfText?
    private val sizes = HashMap<Int, FloatArray>()

    /** True when the file asks for a password: then nothing else is asked of it. */
    var locked: Boolean = false
        private set

    init {
        var openedPreV = false
        if (Build.VERSION.SDK_INT < 35 && hasS13()) {
            // A descriptor of its own: a renderer takes the one it is given as its own, and one that refuses the file may
            // have closed it, so PdfRenderer's try after it gets the first, untouched. Kept, PdfRendererPreV closes its own.
            val own = descriptor.dup()
            openedPreV = try {
                preV = ApiS13.create(own)
                true
            } catch (_: SecurityException) {
                runCatching { own.close() }
                locked = true
                true
            } catch (_: Throwable) {
                // Whatever else keeps PdfRendererPreV from the file (a class missing too): PdfRenderer opens it, the engine
                // reading its text.
                runCatching { own.close() }
                false
            }
        }
        if (!openedPreV) {
            try {
                renderer = PdfRenderer(descriptor)
            } catch (_: SecurityException) {
                locked = true
            }
        }
        engineText = if (Build.VERSION.SDK_INT < 35 && !openedPreV) PdfText(source) else null
    }

    val pageCount: Int
        @Synchronized get() {
            val p = preV
            return if (p != null && hasS13()) ApiS13.pageCount(p) else renderer?.pageCount ?: 0
        }

    /** A page's size in points (1/72 inch): width, height, as the renderer shows it (its crop box, turned by its rotation). */
    @Synchronized
    fun size(page: Int): FloatArray = sizes.getOrPut(page) {
        if (preV != null && hasS13()) ApiS13.size(openPreV(page))
        else open(page).let { floatArrayOf(it.width.toFloat(), it.height.toFloat()) }
    }

    /**
     * Renders a rectangle of a page (page points, from its top left) into `into`, white under it as on paper. A night look
     * is a color filter applied when the picture is drawn (PicturePages), so switching it renders nothing again.
     */
    @Synchronized
    fun render(page: Int, left: Float, top: Float, right: Float, bottom: Float, into: Bitmap) {
        into.eraseColor(Color.WHITE)
        val m = Matrix()
        m.setTranslate(-left, -top)
        m.postScale(into.width / (right - left), into.height / (bottom - top))
        if (preV != null && hasS13()) ApiS13.render(openPreV(page), into, m)
        else open(page).render(into, null, m, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
    }

    /** The page's words, as the renderer (or the engine) reads them. */
    @Synchronized
    fun text(page: Int): String = when {
        Build.VERSION.SDK_INT >= 35 -> Api35.text(open(page))
        preV != null && hasS13() -> ApiS13.text(openPreV(page))
        else -> engineText?.text(page) ?: ""
    }

    /**
     * Every match of `query` on a page, in the page's order, case ignored: where each starts in the page's text ([text])
     * and its rectangles, four numbers each, in page points.
     */
    @Synchronized
    fun matches(page: Int, query: String): List<PdfMatch> = when {
        Build.VERSION.SDK_INT >= 35 -> Api35.matches(open(page), query)
        preV != null && hasS13() -> ApiS13.matches(openPreV(page), query)
        else -> engineText?.matches(page, query)?.map(::matchOf) ?: emptyList()
    }

    /**
     * The words between two points of a page (page points), or the word at a point when both are the same: their text
     * and rectangles. Null where there is no text (a scanned page) or nothing under the points.
     */
    @Synchronized
    fun select(page: Int, x0: Float, y0: Float, x1: Float, y1: Float): PdfMatch? = when {
        Build.VERSION.SDK_INT >= 35 -> Api35.select(open(page), x0, y0, x1, y1)
        preV != null && hasS13() -> ApiS13.select(openPreV(page), x0, y0, x1, y1)
        else -> engineText?.select(page, x0, y0, x1, y1)?.let(::matchOf)
    }

    /** Whether the engine, reading the page's text itself, found glyphs that give no words (Android 13 and 14's way). */
    @Synchronized
    fun unread(page: Int): Boolean = engineText?.unread(page) ?: false

    /** The page's links: where each lies (rectangles in page points) and where it goes. */
    @Synchronized
    fun links(page: Int): List<PdfLink> = when {
        Build.VERSION.SDK_INT >= 35 -> Api35.links(open(page))
        preV != null && hasS13() -> ApiS13.links(openPreV(page))
        else -> engineText?.links(page)?.map(PdfLink::of) ?: emptyList()
    }

    /** The contents list, read from the file by the engine (it does not pass through the renderer). */
    fun contents(source: ByteSource): List<ContentsEntry> = PdfOutline.read(source)

    @Synchronized
    fun close() {
        shown?.close()
        shown = null
        renderer?.close()
        renderer = null
        if (hasS13()) {
            shownPreV?.let { ApiS13.closePage(it) }
            shownPreV = null
            preV?.let { ApiS13.closeRenderer(it) }
            preV = null
        }
        try { descriptor.close() } catch (_: IOException) { /* let go either way */ }
    }

    private fun open(page: Int): PdfRenderer.Page {
        val r = renderer ?: throw IOException("the PDF is not open")
        shown?.let { if (it.index == page) return it else it.close() }
        shown = null
        return r.openPage(page).also { shown = it }
    }

    @RequiresExtension(extension = Build.VERSION_CODES.S, version = 13)
    private fun openPreV(page: Int): PdfRendererPreV.Page {
        val r = preV ?: throw IOException("the PDF is not open")
        shownPreV?.let { if (ApiS13.pageIndex(it) == page) return it else ApiS13.closePage(it) }
        shownPreV = null
        return ApiS13.openPage(r, page).also { shownPreV = it }
    }

    // Written out as lint knows it, so lint sees the calls under it checked.
    private fun hasS13(): Boolean = SdkExtensions.getExtensionVersion(Build.VERSION_CODES.S) >= 13

    companion object {
        /** The phone's PDF module's update (SDK extension S), 0 when it has none. */
        fun sExtension(): Int = SdkExtensions.getExtensionVersion(Build.VERSION_CODES.S)

        /** Which way this phone draws and reads a PDF, for Report a problem: PdfDoc's three. */
        fun way(): Int = when {
            Build.VERSION.SDK_INT >= 35 -> WAY_PLATFORM
            sExtension() >= 13 -> WAY_UPDATED
            else -> WAY_ENGINE_TEXT
        }

        /** Android 15 and up: PdfRenderer, its text too. */
        const val WAY_PLATFORM = 0
        /** Android 13 and 14 with the PDF module updated: PdfRendererPreV, its text too. */
        const val WAY_UPDATED = 1
        /** Android 13 and 14 without it: PdfRenderer's pictures, the text read by the engine. */
        const val WAY_ENGINE_TEXT = 2
    }

    /** PdfRenderer's text, search, selection and links, from Android 15. */
    @RequiresApi(35)
    private object Api35 {
        fun text(page: PdfRenderer.Page): String = page.textContents.joinToString("") { it.text }

        fun matches(page: PdfRenderer.Page, query: String): List<PdfMatch> =
            page.searchText(query).map { m -> PdfMatch(m.textStartIndex, boxesOf(m.bounds)) }

        fun select(page: PdfRenderer.Page, x0: Float, y0: Float, x1: Float, y1: Float): PdfMatch? {
            val s = page.selectContent(
                SelectionBoundary(Point(x0.toInt(), y0.toInt())),
                SelectionBoundary(Point(x1.toInt(), y1.toInt())),
            ) ?: return null
            val parts = s.selectedTextContents
            val text = parts.joinToString("") { it.text }
            if (text.isBlank()) return null
            return PdfMatch(0, boxesOf(parts.flatMap { it.bounds }), text)
        }

        fun links(page: PdfRenderer.Page): List<PdfLink> {
            val out = ArrayList<PdfLink>()
            for (l in page.gotoLinks) out += PdfLink(l.destination.pageNumber, null, l.bounds.map { RectF(it) })
            for (l in page.linkContents) out += PdfLink(-1, l.uri.toString(), l.bounds.map { RectF(it) })
            return out
        }
    }

    /**
     * PdfRendererPreV, the updated PDF module's renderer on Android 13 and 14. Its text, search, selection and links are
     * [Api35]'s, made the same way: its page shares no class with PdfRenderer's, and each is held to its own version check.
     */
    @RequiresExtension(extension = Build.VERSION_CODES.S, version = 13)
    private object ApiS13 {
        /** PdfRenderer's RENDER_MODE_FOR_DISPLAY, with the text and highlight annotations drawn. */
        private val displayParams: RenderParams by lazy {
            RenderParams.Builder(RenderParams.RENDER_MODE_FOR_DISPLAY)
                .setRenderFlags(RenderParams.FLAG_RENDER_TEXT_ANNOTATIONS or RenderParams.FLAG_RENDER_HIGHLIGHT_ANNOTATIONS)
                .build()
        }

        fun create(descriptor: ParcelFileDescriptor): PdfRendererPreV = PdfRendererPreV(descriptor)

        fun pageCount(r: PdfRendererPreV): Int = r.pageCount

        fun openPage(r: PdfRendererPreV, page: Int): PdfRendererPreV.Page = r.openPage(page)

        fun pageIndex(page: PdfRendererPreV.Page): Int = page.index

        fun closePage(page: PdfRendererPreV.Page) = page.close()

        fun closeRenderer(r: PdfRendererPreV) = r.close()

        fun size(page: PdfRendererPreV.Page): FloatArray = floatArrayOf(page.width.toFloat(), page.height.toFloat())

        fun render(page: PdfRendererPreV.Page, into: Bitmap, matrix: Matrix) = page.render(into, null, matrix, displayParams)

        fun text(page: PdfRendererPreV.Page): String = page.textContents.joinToString("") { it.text }

        fun matches(page: PdfRendererPreV.Page, query: String): List<PdfMatch> =
            page.searchText(query).map { m -> PdfMatch(m.textStartIndex, boxesOf(m.bounds)) }

        fun select(page: PdfRendererPreV.Page, x0: Float, y0: Float, x1: Float, y1: Float): PdfMatch? {
            val s = page.selectContent(
                SelectionBoundary(Point(x0.toInt(), y0.toInt())),
                SelectionBoundary(Point(x1.toInt(), y1.toInt())),
            ) ?: return null
            val parts = s.selectedTextContents
            val text = parts.joinToString("") { it.text }
            if (text.isBlank()) return null
            return PdfMatch(0, boxesOf(parts.flatMap { it.bounds }), text)
        }

        fun links(page: PdfRendererPreV.Page): List<PdfLink> {
            val out = ArrayList<PdfLink>()
            for (l in page.gotoLinks) out += PdfLink(l.destination.pageNumber, null, l.bounds.map { RectF(it) })
            for (l in page.linkContents) out += PdfLink(-1, l.uri.toString(), l.bounds.map { RectF(it) })
            return out
        }
    }
}

/** Rectangles as four numbers each: left, top, right, bottom. */
private fun boxesOf(rects: List<RectF>): FloatArray {
    val boxes = FloatArray(rects.size * 4)
    rects.forEachIndexed { i, r -> boxes[i * 4] = r.left; boxes[i * 4 + 1] = r.top; boxes[i * 4 + 2] = r.right; boxes[i * 4 + 3] = r.bottom }
    return boxes
}

private fun matchOf(hit: PdfPageHit) = PdfMatch(hit.start, hit.boxes, hit.text)

/**
 * A search's match on a PDF page, or a selection's words: where it starts in the page's text, its rectangles (left, top,
 * right, bottom in page points), and for a selection its words.
 */
class PdfMatch(val start: Int, val boxes: FloatArray, val text: String = "")

/** A link on a PDF page: to page `page` of the book (0 or more), or out to `url` (page -1); `bounds` in page points. */
class PdfLink(val page: Int, val url: String?, val bounds: List<RectF> = emptyList()) {
    companion object {
        /** A link the engine read from the file itself. */
        fun of(link: PdfPageLink) = PdfLink(link.page, link.url, listOf(RectF(link.box[0], link.box[1], link.box[2], link.box[3])))
    }
}
