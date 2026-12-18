package libri.app.platform

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Point
import android.graphics.RectF
import android.graphics.pdf.LoadParams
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
import libri.engine.pages.PdfText
import java.io.IOException

/**
 * A PDF through Android's own PdfRenderer (or PdfRendererPreV on Android 13–14 with Mainline S-Extension 13+), falling
 * back on un-updated or non-GMS Android 13–14 devices (such as e-ink readers) to the engine's own content-stream reader
 * ([PdfText]) so page text, search, selection and links work everywhere. The contents list and annotation links come from
 * the engine's own readers ([PdfOutline], `PdfLinks`). The renderer opens one page at a time, so every call is made on
 * the reading thread and holds this object's lock; the page last opened stays open for the next call. `descriptor` is
 * owned from here on. A file that asks for a password opens with [locked] true; [unlock] opens it with one.
 */
class PdfDoc(private val descriptor: ParcelFileDescriptor, source: ByteSource? = null) {
    private var renderer: PdfRenderer? = null
    private var shown: PdfRenderer.Page? = null
    private var preV: PdfRendererPreV? = null
    private var shownPreV: PdfRendererPreV.Page? = null
    private val fallbackText: PdfText?
    private val sizes = HashMap<Int, FloatArray>()

    /** True when the file asks for a password; [unlock] must then succeed before anything else. */
    var locked: Boolean = false
        private set

    init {
        val wantPreV = Build.VERSION.SDK_INT < 35 && hasS13()
        var openedPreV = false
        if (wantPreV) {
            try {
                preV = ApiS13.create(descriptor)
                openedPreV = true
            } catch (_: SecurityException) {
                locked = true
                openedPreV = true
            } catch (_: Throwable) {
                openedPreV = false
            }
        }
        if (!openedPreV) {
            try {
                renderer = PdfRenderer(descriptor)
            } catch (_: SecurityException) {
                locked = true
            }
        }
        fallbackText = if (Build.VERSION.SDK_INT < 35 && !openedPreV && source != null) PdfText(source) else null
    }

    val pageCount: Int
        @Synchronized get() = if (preV != null && hasS13()) ApiS13.pageCount(preV!!) else renderer?.pageCount ?: 0

    @Synchronized
    fun unlock(password: String): Boolean {
        if (!locked) return true
        return try {
            when {
                Build.VERSION.SDK_INT >= 35 -> {
                    renderer = Api35.unlock(descriptor, password)
                    locked = false
                    true
                }
                hasS13() -> {
                    preV = ApiS13.unlock(descriptor, password)
                    locked = false
                    true
                }
                else -> false
            }
        } catch (_: SecurityException) {
            false
        }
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

    /** The page's words, as the renderer (or the engine's reader) reads them. */
    @Synchronized
    fun text(page: Int): String = when {
        Build.VERSION.SDK_INT >= 35 -> Api35.text(open(page))
        preV != null && hasS13() -> ApiS13.text(openPreV(page))
        else -> fallbackText?.text(page) ?: ""
    }

    /**
     * Every match of `query` on a page, in the page's order (case-insensitive): where each starts in the page's text
     * ([text]) and its rectangles, four numbers each, in page points.
     */
    @Synchronized
    fun matches(page: Int, query: String): List<PdfMatch> = when {
        Build.VERSION.SDK_INT >= 35 -> Api35.matches(open(page), query, ::boxesOf)
        preV != null && hasS13() -> ApiS13.matches(openPreV(page), query, ::boxesOf)
        else -> fallbackText?.matches(page, query)?.map { PdfMatch(it.start, it.boxes, it.text) } ?: emptyList()
    }

    /**
     * The words between two points of a page (page points), or the word at a point when both are the same: their text
     * and rectangles. Null where there is no text (a scanned page) or nothing under the points.
     */
    @Synchronized
    fun select(page: Int, x0: Float, y0: Float, x1: Float, y1: Float): PdfMatch? = when {
        Build.VERSION.SDK_INT >= 35 -> Api35.select(open(page), x0, y0, x1, y1, ::boxesOf)
        preV != null && hasS13() -> ApiS13.select(openPreV(page), x0, y0, x1, y1, ::boxesOf)
        else -> fallbackText?.select(page, x0, y0, x1, y1)?.let { PdfMatch(it.start, it.boxes, it.text) }
    }

    /** Rectangles as four numbers each: left, top, right, bottom. */
    private fun boxesOf(rects: List<RectF>): FloatArray {
        val boxes = FloatArray(rects.size * 4)
        rects.forEachIndexed { i, r -> boxes[i * 4] = r.left; boxes[i * 4 + 1] = r.top; boxes[i * 4 + 2] = r.right; boxes[i * 4 + 3] = r.bottom }
        return boxes
    }

    /** The page's links: where each lies (rectangles in page points) and where it goes. */
    @Synchronized
    fun links(page: Int): List<PdfLink> = when {
        Build.VERSION.SDK_INT >= 35 -> Api35.links(open(page))
        preV != null && hasS13() -> ApiS13.links(openPreV(page))
        else -> fallbackText?.links(page)?.map { PdfLink(it.page, it.url, listOf(RectF(it.box[0], it.box[1], it.box[2], it.box[3]))) } ?: emptyList()
    }

    private fun hasS13(): Boolean = SdkExtensions.getExtensionVersion(Build.VERSION_CODES.S) >= 13

    @RequiresApi(35)
    private object Api35 {
        fun unlock(descriptor: ParcelFileDescriptor, password: String): PdfRenderer =
            PdfRenderer(descriptor, LoadParams.Builder().setPassword(password).build())

        fun text(page: PdfRenderer.Page): String =
            page.textContents.joinToString("") { it.text }

        fun matches(page: PdfRenderer.Page, query: String, boxesOf: (List<RectF>) -> FloatArray): List<PdfMatch> =
            page.searchText(query).map { m -> PdfMatch(m.textStartIndex, boxesOf(m.bounds)) }

        fun select(page: PdfRenderer.Page, x0: Float, y0: Float, x1: Float, y1: Float, boxesOf: (List<RectF>) -> FloatArray): PdfMatch? {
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

    @RequiresExtension(extension = Build.VERSION_CODES.S, version = 13)
    private object ApiS13 {
        private val displayParams: RenderParams by lazy {
            RenderParams.Builder(RenderParams.RENDER_MODE_FOR_DISPLAY)
                .setRenderFlags(RenderParams.FLAG_RENDER_TEXT_ANNOTATIONS or RenderParams.FLAG_RENDER_HIGHLIGHT_ANNOTATIONS)
                .build()
        }

        fun create(descriptor: ParcelFileDescriptor): PdfRendererPreV = PdfRendererPreV(descriptor)

        fun unlock(descriptor: ParcelFileDescriptor, password: String): PdfRendererPreV =
            PdfRendererPreV(descriptor, LoadParams.Builder().setPassword(password).build())

        fun pageCount(r: PdfRendererPreV): Int = r.pageCount

        fun openPage(r: PdfRendererPreV, page: Int): PdfRendererPreV.Page = r.openPage(page)

        fun pageIndex(page: PdfRendererPreV.Page): Int = page.index

        fun closePage(page: PdfRendererPreV.Page) = page.close()

        fun closeRenderer(r: PdfRendererPreV) = r.close()

        fun size(page: PdfRendererPreV.Page): FloatArray = floatArrayOf(page.width.toFloat(), page.height.toFloat())

        fun render(page: PdfRendererPreV.Page, into: Bitmap, matrix: Matrix) =
            page.render(into, null, matrix, displayParams)

        fun text(page: PdfRendererPreV.Page): String =
            page.textContents.joinToString("") { it.text }

        fun matches(page: PdfRendererPreV.Page, query: String, boxesOf: (List<RectF>) -> FloatArray): List<PdfMatch> =
            page.searchText(query).map { m -> PdfMatch(m.textStartIndex, boxesOf(m.bounds)) }

        fun select(page: PdfRendererPreV.Page, x0: Float, y0: Float, x1: Float, y1: Float, boxesOf: (List<RectF>) -> FloatArray): PdfMatch? {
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
}

/**
 * A search's match on a PDF page, or a selection's words: where it starts in the page's text, its rectangles (left, top,
 * right, bottom in page points), and for a selection its words.
 */
class PdfMatch(val start: Int, val boxes: FloatArray, val text: String = "")

/** A link on a PDF page: to page `page` of the book (0 or more), or out to `url` (page -1); `bounds` in page points. */
class PdfLink(val page: Int, val url: String?, val bounds: List<RectF> = emptyList())
