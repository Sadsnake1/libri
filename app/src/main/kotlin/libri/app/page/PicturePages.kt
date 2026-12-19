package libri.app.page

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.RectF
import android.widget.OverScroller
import libri.app.kit.Strings
import libri.app.kit.Tokens
import libri.app.page.PictureQueue.Job
import libri.app.platform.Pictures
import libri.app.shell.Threads
import libri.core.reader.ContentBox
import libri.core.reader.PageFit
import libri.core.reader.PageMove
import libri.core.reader.PictureLayout
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * What PDF and comic pages share: zoom and pan, fit to width or height, spreads, right-to-left (manga), and scrolling
 * down or across. Pages are laid out at zoom 1 in view px inside [frame] (the content); the screen shows
 * `(content - offset) * zoom` from the frame's corner. Turned, the content is the spread on screen; scrolled, every page.
 * Pictures are made off the main thread ([work]), the screen shown first, then the next two and the one before. Main
 * thread only, except the makers.
 */
abstract class PicturePages(protected val tiles: TileCache, protected val threads: Threads, context: Context) : PageSource {
    override var listener: PageSource.Listener? = null
    override val inked: Boolean get() = false
    abstract val pageCount: Int

    /** The page read: the first of the spread shown (turned), or the one across the middle of the screen (scrolled). */
    var page: Int = 0
        protected set

    /** A PageFit. */
    var fit: String = PageFit.WIDTH
    /** Two pages side by side (turned only); the first page and double pages stand alone. */
    var spread: Boolean = false
    var rightToLeft: Boolean = false
    /** A PageMove. */
    var move: String = PageMove.TURN

    /** White pages turned dark for night reading ([DARK_PAGES]). */
    var night: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            filter()
        }

    private fun filter() {
        paint.colorFilter = if (night) ColorMatrixColorFilter(DARK_PAGES) else null
        everyPageReady()
    }

    /** The color round the pages; a page still being made shows as a slightly different shade of it. */
    var ground: Int = 0xFFFFFFFF.toInt()
        set(value) { field = value; placeholder.color = shade(value) }

    var onPage: ((Int) -> Unit)? = null

    // ---- what each kind of page gives ----

    /** Page `i`'s own size in px (a PDF page at its full size), or 0 while not known. */
    protected abstract fun naturalWidth(i: Int): Int
    protected abstract fun naturalHeight(i: Int): Int

    /** Page `i` whole, fitted inside `w` x `h` pixels. Blocks; called by [work]. */
    protected abstract fun makeWhole(i: Int, w: Int, h: Int): Bitmap?

    /** The part of page `i` from (x0, y0) to (x1, y1) as page fractions, about `w` x `h` px. Blocks. */
    protected abstract fun makePart(i: Int, x0: Float, y0: Float, x1: Float, y1: Float, w: Int, h: Int): Bitmap?

    /** Runs a maker: on the background threads (comics) or the reading thread (PDF). */
    protected abstract fun work(task: Runnable)

    protected open val maxZoom: Float get() = 4f

    // ---- the layout ----

    private var viewW = 0
    private var viewH = 0
    internal val area = RectF()
    private var areaSet = false

    internal class Slot(@JvmField val page: Int, @JvmField val box: RectF)

    /** Turned: the spreads, each its pages in reading order; [current] is the one shown. */
    internal var spreads: List<IntArray> = emptyList()
    internal var current = 0
    internal var slots: List<Slot> = emptyList()
    /** The layout the slots were made from; null before the first. */
    internal var laid: PictureLayout.Laid? = null
    internal var contentW = 0f
    internal var contentH = 0f
    internal var zoom = 1f
    internal var offX = 0f
    internal var offY = 0f
    internal var laidOut = false
    /** The area size the layout was made for. */
    private var laidW = 0f
    private var laidH = 0f

    private val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val placeholder = Paint().apply { color = shade(0xFFFFFFFF.toInt()) }
    private val dst = RectF()
    internal val scroller = OverScroller(context)
    internal var animator: ValueAnimator? = null
    internal val density = context.resources.displayMetrics.density

    /** The rectangle pages are laid out in, inside the view (room for the status line and the cutout). */
    fun frame(left: Float, top: Float, right: Float, bottom: Float) {
        if (areaSet && area.left == left && area.top == top && area.right == right && area.bottom == bottom) return
        area.set(left, top, right, bottom)
        areaSet = true
        relayout()
    }

    override fun size(width: Int, height: Int) {
        viewW = width
        viewH = height
        if (!areaSet) area.set(0f, 0f, width.toFloat(), height.toFloat())
        relayout()
    }

    /** Lays out again at the page read, keeping the zoom and the page point at the screen's middle. */
    fun relayout() {
        if (viewW <= 0 || viewH <= 0 || pageCount <= 0 || area.width() <= 0 || area.height() <= 0) return
        stopMoving()
        val kept = keepPlace()
        details.clear()
        zoom = 1f
        laidOut = true
        if (move == PageMove.TURN) {
            spreads = makeSpreads()
            current = spreads.indexOfFirst { page in it }.coerceAtLeast(0)
            layoutSpread()
        } else {
            layoutRow()
            startAt(page)
        }
        kept?.let { restorePlace(it) }
        laidW = area.width()
        laidH = area.height()
        plan()
        everyPageReady()
    }

    /** The place to keep, or null when nothing is scrolled or zoomed. */
    private fun keepPlace(): PictureLayout.Kept? {
        // Against the old area: frame() and size() change it before laying out again.
        if (!laidOut) return null
        return PictureLayout.keep(laid ?: return null, offX, offY, laidW, laidH, zoom)
    }

    /** Puts the kept point back at the screen's middle at the kept zoom; nothing when its page is not laid out now. */
    private fun restorePlace(k: PictureLayout.Kept) {
        val back = PictureLayout.restore(k, laid ?: return, area.width(), area.height(), maxZoom) ?: return
        zoom = back[0]
        if (!back[1].isNaN()) offX = back[1]
        if (!back[2].isNaN()) offY = back[2]
        clamp()
    }

    /** Goes to a page (0 based). */
    fun goTo(target: Int) {
        val to = target.coerceIn(0, max(0, pageCount - 1))
        page = to
        marks.foundPage = -1
        if (!laidOut) return
        stopMoving()
        details.clear()
        zoom = 1f
        if (move == PageMove.TURN) {
            current = spreads.indexOfFirst { to in it }.coerceAtLeast(0)
            layoutSpread()
            page = spreads.getOrNull(current)?.minOrNull() ?: to
        } else {
            startAt(to)
        }
        plan()
        everyPageReady()
        onPage?.invoke(page)
    }

    protected fun sizesChanged() = relayout()

    internal fun aspect(i: Int): Float {
        val w = naturalWidth(i)
        val h = naturalHeight(i)
        if (w > 0 && h > 0) return h.toFloat() / w
        for (k in 0 until min(pageCount, 64)) {
            val kw = naturalWidth(k)
            val kh = naturalHeight(k)
            if (kw > 0 && kh > 0) return kh.toFloat() / kw
        }
        return 1.4142f
    }

    // ---- PageSource ----

    override fun has(offset: Int): Boolean = spreadAt(offset) != null && (offset == 0 || move == PageMove.TURN)

    /**
     * With E-ink on (one paint per page) a turn waits for every picture of its spread, and fitted to content for the
     * prints that size its pages, theirs and their neighbors' (ContentBox.settled), or the page would be shown again at
     * another size when one is measured; otherwise never.
     */
    override fun ready(offset: Int): Boolean {
        if (!Tokens.still) return true
        val k = spreadAt(offset) ?: return true
        if (byPrint && !ContentBox.settled(spreads[k], pageCount) { it in prints }) return false
        return spreads[k].all { i -> lastWidth[i]?.let { w -> tiles.get(i, w, 0) != null } == true }
    }

    override fun draw(canvas: Canvas, offset: Int, textColor: Int): Boolean {
        if (!laidOut) return false
        if (move != PageMove.TURN) {
            if (offset != 0) return false
            return drawSlots(canvas, slots, zoom, offX, offY, true)
        }
        val k = spreadAt(offset) ?: return false
        if (offset == 0) return drawSlots(canvas, slots, zoom, offX, offY, true)
        val (s, cw, ch) = spreadSlots(k)
        val ox = if (cw <= area.width()) (cw - area.width()) / 2 else startX(cw)
        val oy = if (ch <= area.height()) (ch - area.height()) / 2 else 0f
        return drawSlots(canvas, s, 1f, ox, oy, false)
    }

    override fun pageLabel(): String = Strings.Speak.picturePage(page, pageCount)

    /** One piece for TalkBack: the page's number and its words, if any ([pageWords]). */
    override fun speakable(width: Int, height: Int, done: (List<Spoken>) -> Unit) {
        val shown = page
        val label = pageLabel()
        pageWords(shown) { words ->
            if (page != shown) return@pageWords
            done(listOf(Spoken(if (words.isBlank()) label else "$label. ${words.trim()}", 0f, 0f, width.toFloat(), height.toFloat())))
        }
    }

    /** The words on page `i`, to `done` on the main thread; none for a comic. */
    protected open fun pageWords(i: Int, done: (String) -> Unit) = done("")

    override fun turn(offset: Int) {
        val k = spreadAt(offset) ?: return
        if (move != PageMove.TURN) return
        stopMoving()
        marks.foundPage = -1
        // The zoom and the side in view are kept from page to page, starting at the page's own top; with E-ink, by
        // parts, at the first part going on and the last going back.
        val forward = k > current
        val keptZoom = zoom
        val keptX = offX
        current = k
        details.clear()
        layoutSpread()
        if (keptZoom > 1.01f) { zoom = keptZoom; offX = keptX; offY = slots.minOfOrNull { it.box.top } ?: 0f; clamp() } else zoom = 1f
        landOnPart(forward)
        page = spreads[current].minOrNull() ?: 0
        plan()
        listener?.onReady(0)
        onPage?.invoke(page)
    }

    /** Draws slots at a zoom and offset; true when every page on screen had its picture. */
    private fun drawSlots(canvas: Canvas, list: List<Slot>, z: Float, ox: Float, oy: Float, shown: Boolean): Boolean {
        canvas.save()
        canvas.clipRect(area)
        try {
            return drawClipped(canvas, list, z, ox, oy, shown)
        } finally {
            canvas.restore()
        }
    }

    private fun drawClipped(canvas: Canvas, list: List<Slot>, z: Float, ox: Float, oy: Float, shown: Boolean): Boolean {
        var whole = true
        // Scrolled, only the pages on screen are visited (found by bisection).
        var from = 0
        var to = list.size - 1
        val l = laid
        if (move != PageMove.TURN && list === slots && l != null) {
            val v = PictureLayout.visibleInRow(l.boxes, move, ox, oy, ox + area.width() / z, oy + area.height() / z)
            if (v < 0) return true
            from = PictureLayout.first(v)
            to = PictureLayout.last(v)
        }
        for (k in from..to) {
            val s = list[k]
            dst.set(area.left + (s.box.left - ox) * z, area.top + (s.box.top - oy) * z, area.left + (s.box.right - ox) * z, area.top + (s.box.bottom - oy) * z)
            if (dst.right < area.left || dst.left > area.right || dst.bottom < area.top || dst.top > area.bottom) continue
            val size = PictureLayout.wholeSize(s.box.width(), s.box.height(), area.width(), area.height())
            val w = PictureLayout.first(size)
            val h = PictureLayout.last(size)
            val picture = tiles.get(s.page, w, 0) ?: lastWidth[s.page]?.let { tiles.get(s.page, it, 0) }
            if (picture == null) {
                canvas.drawRect(dst, placeholder)
                ask(s.page, w, h, if (shown) NOW else AHEAD)
                whole = false
                continue
            }
            canvas.drawBitmap(picture, null, dst, paint)
            if (shown && z > 1.01f) details[s.page]?.let { d ->
                val pw = dst.width()
                val ph = dst.height()
                detailRect.set(dst.left + d.x0 * pw, dst.top + d.y0 * ph, dst.left + d.x1 * pw, dst.top + d.y1 * ph)
                canvas.drawBitmap(d.bitmap, null, detailRect, paint)
            }
            marks.drawHighlights(canvas, s.page)
            if (shown && s.page == marks.foundPage) marks.drawFound(canvas)
            if (shown && s.page == marks.selectedPage) marks.drawSelected(canvas)
        }
        return whole
    }

    private val detailRect = RectF()

    private fun everyPageReady() {
        val l = listener ?: return
        for (o in -1..1) l.onReady(o)
    }

    // ---- making pictures ----

    private val jobs = PictureQueue(tiles, threads) { work(it) }
    /** The width each page's picture was last made at, shown while one at a new size is made. */
    private val lastWidth = HashMap<Int, Int>()
    /** Pictures that could not be made, by queue key: drawn as the placeholder. */
    private val failed = HashSet<Long>()

    /** A small picture of page `i`, `w` px wide, unless `wanted` says no by then; `done` on the main thread. */
    fun thumbnail(i: Int, w: Int, wanted: () -> Boolean, done: (Bitmap?) -> Unit) {
        work(Runnable {
            if (jobs.closed || !wanted()) { threads.main { done(null) }; return@Runnable }
            val nw = naturalWidth(i)
            val nh = naturalHeight(i)
            val h = if (nw > 0 && nh > 0) (w.toLong() * nh / nw).toInt().coerceAtLeast(1) else (w * 1.41f).toInt()
            val b = try { makeSmall(i, w, h) } catch (e: Exception) { null } catch (e: OutOfMemoryError) { null }
            b?.prepareToDraw()
            threads.main { done(b) }
        })
    }

    protected open fun makeSmall(i: Int, w: Int, h: Int): Bitmap? = makeWhole(i, w, h)

    /** Decodes (x0, y0)..(x1, y1) of a region, in page fractions, at the largest power-of-two sample above `w` x `h`. */
    protected fun Pictures.Region.part(x0: Float, y0: Float, x1: Float, y1: Float, w: Int, h: Int): Bitmap? {
        val left = (x0 * width).toInt()
        val top = (y0 * height).toInt()
        val right = ceil(x1 * width).toInt()
        val bottom = ceil(y1 * height).toInt()
        var sample = 1
        while ((right - left) / (sample * 2) >= w && (bottom - top) / (sample * 2) >= h) sample *= 2
        return decode(left, top, right, bottom, sample)
    }

    /** Page `i`'s height to its width, or `fallback` while not known. */
    fun aspectOf(i: Int, fallback: Float): Float {
        val nw = naturalWidth(i)
        val nh = naturalHeight(i)
        return if (nw > 0 && nh > 0) nh.toFloat() / nw else fallback
    }

    /** Asks for page `i` whole at w x h unless it is there, failed or already asked. */
    private fun ask(i: Int, w: Int, h: Int, priority: Int) {
        if (tiles.get(i, w, 0) != null) return
        val key = (i.toLong() shl 32) or (w.toLong() and 0xFFFFFFFFL)
        if (synchronized(failed) { key in failed }) return
        jobs.queue(Job(key, priority, {
            // A failure (not memory) is not asked again at this size, or scrolling would ask every frame.
            val memory = Pictures.shortOfMemory.get()
            val made = try { makeWhole(i, w, h) } catch (e: Exception) { null }
            if (made == null && Pictures.shortOfMemory.get() == memory) synchronized(failed) { failed += key }
            made
        }) { bitmap ->
            if (bitmap == null) return@Job
            tiles.put(i, w, 0, bitmap)
            lastWidth[i] = w
            for (o in -1..1) if (showsPage(o, i)) listener?.onReady(o)
        })
    }

    /**
     * Replans what is wanted: the screen shown, the next two, then the one before; other requests are dropped, so fast
     * turns only make the pictures where the reader stops.
     */
    internal fun plan() {
        jobs.clear()
        // The cleared queue held the sharp parts: ask again.
        if (zoomed) sharpenLater()
        // Look-ahead stops at the cache's size, or it would evict a page on screen; the screen is always asked for.
        var room = tiles.bytes
        fun askIf(slot: Slot, priority: Int, shown: Boolean) {
            val (w, h) = wholeSize(slot)
            val size = w.toLong() * h * 4
            if (!shown && size > room) return
            room -= size
            ask(slot.page, w, h, priority)
        }
        if (move == PageMove.TURN) {
            // Fitted to content, the prints first: each page's size on screen follows from them and its neighbors', so the
            // spread before the one behind is measured too.
            if (byPrint) for (step in intArrayOf(0, 1, 2, -1, -2)) spreads.getOrNull(current + step)?.forEach { measure(it) }
            for ((n, step) in intArrayOf(0, 1, 2, -1).withIndex()) {
                val k = current + step
                if (k !in spreads.indices) continue
                val s = if (step == 0) slots else spreadSlots(k).first
                for (slot in s) askIf(slot, if (n == 0) NOW else AHEAD + n, n == 0)
            }
        } else {
            val (first, last) = visibleRange()
            for (i in first..last) slots.getOrNull(i)?.let { askIf(it, NOW, true) }
            for ((n, i) in intArrayOf(last + 1, last + 2, first - 1).withIndex()) slots.getOrNull(i)?.let { askIf(it, AHEAD + n + 1, false) }
        }
    }

    /** Short of memory: the sharp parts go until the next rest. */
    open fun trimMemory() { details.clear() }

    // ---- fit to content: each page's print, measured once ----

    /** Turned pages fitted to their print (PageFit.CONTENT); scrolled, the fit is the height's. */
    internal val byPrint: Boolean get() = fit == PageFit.CONTENT && move == PageMove.TURN

    /** Each page's print as page fractions (ContentBox), kept while the book is open; a page not yet measured has none. */
    internal val prints = HashMap<Int, FloatArray>()
    private val measuring = HashSet<Int>()

    /**
     * Measures page `i`'s print on a picture of it [ContentBox.SIDE] px on its long side, made as the strip's are, unless
     * known or under way. A page whose picture cannot be made is shown whole.
     */
    private fun measure(i: Int) {
        if (i !in 0 until pageCount || i in prints || !measuring.add(i)) return
        val nw = naturalWidth(i)
        val nh = naturalHeight(i)
        val aspect = if (nw > 0 && nh > 0) nh.toFloat() / nw else aspect(i)
        val side = ContentBox.SIDE.toFloat()
        val w = max(1, (if (aspect >= 1f) side / aspect else side).roundToInt())
        val h = max(1, (if (aspect >= 1f) side else side * aspect).roundToInt())
        work(Runnable {
            var box: FloatArray? = null
            if (!jobs.closed) try {
                val small = makeSmall(i, w, h)
                if (small != null) {
                    box = ContentBox.measure(grays(small), small.width, small.height)
                    small.recycle()
                }
            } catch (e: Exception) {
                // Shown whole, as a page with nothing to leave off.
            } catch (e: OutOfMemoryError) {
                // The same, and the memory is let go with the picture.
            }
            val found = box ?: ContentBox.whole()
            threads.main {
                measuring.remove(i)
                if (!jobs.closed) printCame(i, found)
            }
        })
    }

    /**
     * A print measured: it sizes its page and the pages beside it. The screen is laid out again if what it shows
     * changed, else the pictures ahead are asked for at their sizes now; with E-ink on, a turn waiting for it goes on.
     */
    private fun printCame(i: Int, box: FloatArray) {
        prints[i] = box
        if (!byPrint || !laidOut) return
        val shown = laid?.boxes ?: return
        if (!spreadLaid(current).boxes.contentEquals(shown)) { relayout(); return }
        plan()
        if (Tokens.still) for (o in intArrayOf(-1, 1)) if (showsPage(o, i)) listener?.onReady(o)
    }

    // ---- the sharp part, after zooming in ----

    internal class Detail(@JvmField val x0: Float, @JvmField val y0: Float, @JvmField val x1: Float, @JvmField val y1: Float, @JvmField val bitmap: Bitmap,
        @JvmField val zoom: Float)

    internal val details = HashMap<Int, Detail>()
    private var detailRun = 0
    private var restLater: (() -> Unit)? = null

    /** The fingers rested: soon after, each page zoomed past its picture gets a sharp part of the view laid over it. */
    fun rest() {
        sharpenLater()
        if (move != PageMove.TURN) updatePage()
    }

    /** Debounced: each call puts it off again. */
    private fun sharpenLater() {
        restLater?.invoke()
        restLater = threads.later(REST_MS) { restLater = null; sharpen() }
    }

    /**
     * Asks for the sharp part of each page in view past its picture; how many were asked for. A move waiting for its sharp
     * parts (paintMoved) waits for these instead: the queue they were in was cleared.
     */
    private fun sharpen(): Int {
        if (!zoomed) { details.clear(); if (sharpLeft > 0) sharpDone(); return 0 }
        val run = ++detailRun
        var asked = 0
        val list = if (move == PageMove.TURN) slots else visibleRange().let { (a, b) -> slots.subList(a, b + 1) }
        // Scrolled, only the pages in view keep their sharp parts (up to 24 MB each).
        if (move != PageMove.TURN) { val shown = list.mapTo(HashSet()) { it.page }; details.keys.retainAll(shown) }
        for (s in list) {
            dst.set(area.left + (s.box.left - offX) * zoom, area.top + (s.box.top - offY) * zoom, area.left + (s.box.right - offX) * zoom, area.top + (s.box.bottom - offY) * zoom)
            val pw = dst.width()
            val ph = dst.height()
            val (ww, _) = wholeSize(s)
            if (pw <= ww * SHARP_PAST) continue
            // The part on screen as page fractions, with a margin so a short pan stays sharp; near a screen's size to be fast.
            val mx = area.width() / 8f
            val my = area.height() / 8f
            val x0 = ((max(area.left, dst.left) - mx - dst.left) / pw).coerceIn(0f, 1f)
            val y0 = ((max(area.top, dst.top) - my - dst.top) / ph).coerceIn(0f, 1f)
            val x1 = ((min(area.right, dst.right) + mx - dst.left) / pw).coerceIn(0f, 1f)
            val y1 = ((min(area.bottom, dst.bottom) + my - dst.top) / ph).coerceIn(0f, 1f)
            if (x1 - x0 < 0.001f || y1 - y0 < 0.001f) continue
            val held = details[s.page]
            if (held != null && held.zoom >= zoom * 0.95f && held.x0 <= x0 + 0.002f && held.y0 <= y0 + 0.002f && held.x1 >= x1 - 0.002f && held.y1 >= y1 - 0.002f) continue
            var w = (x1 - x0) * pw
            var h = (y1 - y0) * ph
            val most = MAX_DETAIL_PIXELS
            if (w * h > most) { val k = sqrt(most / (w * h)); w *= k; h *= k }
            val page = s.page
            val z = zoom
            val key = (page.toLong() shl 32) or 0x80000000L or (run.toLong() and 0x7FFFFFFF)
            asked++
            jobs.queue(Job(key, PART, { makePart(page, x0, y0, x1, y1, max(1, w.roundToInt()), max(1, h.roundToInt())) }) { bitmap ->
                val fresh = run == detailRun && zoomed
                if (fresh && bitmap != null) details[page] = Detail(x0, y0, x1, y1, bitmap, z)
                if (!sharpCame(run) && fresh && bitmap != null) listener?.onReady(0)
            })
        }
        if (sharpLeft > 0) { sharpRun = run; sharpLeft = asked; if (asked == 0) sharpDone() }
        return asked
    }

    // ---- E-ink: a move by parts or a zoom, painted once (PictureParts) ----

    /** Called as a move by parts or a zoom is painted, so the page count's "Part 2 of 4" changes in the same paint. */
    var onPart: (() -> Unit)? = null
    /** Sharp parts a move still waits for, of detail run [sharpRun]; 0 when none waits. */
    private var sharpLeft = 0
    private var sharpRun = 0
    private var sharpGiveUp: (() -> Unit)? = null

    /**
     * Paints what moved once, with its sharp parts: the paint waits for them, [SHARP_WAIT_MS] at most, and is made at once
     * when none is needed.
     */
    internal fun paintMoved() {
        restLater?.invoke()
        restLater = null
        sharpGiveUp?.invoke()
        sharpGiveUp = null
        sharpLeft = 0
        val asked = sharpen()
        if (asked == 0) { moved(); return }
        sharpLeft = asked
        sharpRun = detailRun
        sharpGiveUp = threads.later(SHARP_WAIT_MS) { sharpGiveUp = null; if (sharpLeft > 0) sharpDone() }
    }

    /** A sharp part came (or failed) for detail run `run`: true when a move was waiting for it, painted with the last. */
    private fun sharpCame(run: Int): Boolean {
        if (sharpLeft == 0 || run != sharpRun) return false
        if (--sharpLeft == 0) sharpDone()
        return true
    }

    private fun sharpDone() {
        sharpLeft = 0
        sharpGiveUp?.invoke()
        sharpGiveUp = null
        moved()
    }

    private fun moved() {
        onPart?.invoke()
        listener?.onReady(0)
    }

    /** E-ink: the zoom set at once about a point (a double tap, a pinch as the fingers lift), on its nearest part. */
    fun zoomStill(next: Float, focusX: Float, focusY: Float) {
        if (!laidOut) return
        stopMoving()
        zoomAt(next.coerceIn(1f, maxZoom), focusX, focusY)
        toNearestPart()
        if (move != PageMove.TURN) updatePage()
        paintMoved()
    }

    // ---- touches, as the screen passes them on ----

    val zoomed: Boolean get() = zoom > 1.01f

    /** Whether a drag this way pans rather than turns: scrolled always; turned, when zoomed or the page overflows that way. */
    fun pans(dx: Float, dy: Float): Boolean {
        if (!laidOut) return false
        if (move != PageMove.TURN || zoomed) return true
        return if (abs(dx) >= abs(dy)) contentW > area.width() + 1 else contentH > area.height() + 1
    }

    /** Moves the page with the finger; returns how far it could not go sideways, in px. */
    fun panBy(dx: Float, dy: Float): Float {
        stopMoving()
        val beforeX = offX
        offX -= dx / zoom
        offY -= dy / zoom
        clamp()
        listener?.onReady(0)
        if (move != PageMove.TURN) updatePage()
        val moved = (beforeX - offX) * zoom
        return dx - moved
    }

    /** Whether the page is at its left (`way` -1) or right (+1) edge, so a push further turns it. */
    fun atEdge(way: Int): Boolean {
        val vw = area.width() / zoom
        if (contentW <= vw + 0.5f) return true
        return if (way < 0) offX <= 0.5f else offX >= contentW - vw - 0.5f
    }

    fun zoomBy(factor: Float, focusX: Float, focusY: Float) {
        if (!laidOut) return
        stopMoving()
        zoomAbout((zoom * factor).coerceIn(1f, maxZoom), focusX, focusY)
    }

    /** A double tap: eased in to [DOUBLE_TAP_ZOOM] about the tap, or back out about the middle; with E-ink, at once. */
    fun toggleZoom(x: Float, y: Float) {
        if (!laidOut) return
        val from = zoom
        val to = if (zoomed) 1f else min(DOUBLE_TAP_ZOOM, maxZoom)
        val fx = if (to < from) area.centerX() else x
        val fy = if (to < from) area.centerY() else y
        if (Tokens.still) { zoomStill(to, fx, fy); return }
        animate(ZOOM_MS) { t -> zoomAbout(from + (to - from) * t, fx, fy) }
    }

    fun unzoom() {
        if (!zoomed) return
        if (Tokens.still) { zoomStill(1f, area.centerX(), area.centerY()); return }
        val from = zoom
        animate(ZOOM_MS) { t -> zoomAbout(from + (1f - from) * t, area.centerX(), area.centerY()) }
    }

    fun fling(vx: Float, vy: Float) {
        stopMoving()
        val maxX = max(0f, contentW * zoom - area.width()).roundToInt()
        val maxY = max(0f, contentH * zoom - area.height()).roundToInt()
        if (maxX == 0 && maxY == 0) { rest(); return }
        scroller.fling((offX * zoom).roundToInt(), (offY * zoom).roundToInt(), -vx.roundToInt(), -vy.roundToInt(), 0, maxX, 0, maxY)
        glide()
    }

    /** Scrolled: a screen on or back, as a tap or key turns a page. */
    fun step(forward: Boolean) {
        if (move == PageMove.TURN) return
        stopMoving()
        val sign = if (forward) 1 else -1
        val sx = (offX * zoom).roundToInt()
        val sy = (offY * zoom).roundToInt()
        if (move == PageMove.DOWN) scroller.startScroll(sx, sy, 0, (sign * area.height() * STEP).roundToInt(), STEP_MS)
        else scroller.startScroll(sx, sy, (sign * area.width() * STEP * (if (rightToLeft) -1 else 1)).roundToInt(), 0, STEP_MS)
        glide()
    }

    /** Scrolled: the page across the middle of the screen becomes the page read. */
    internal fun updatePage() {
        if (move == PageMove.TURN || slots.isEmpty()) return
        val c = if (move == PageMove.DOWN) offY + area.height() / zoom / 2 else offX + area.width() / zoom / 2
        // By bisection, allocation-free: this runs every frame of a scroll.
        val l = laid ?: return
        val i = PictureLayout.nearestInRow(l.boxes, move, c)
        val best = if (i >= 0) l.pages[i] else page
        if (best != page) {
            page = best
            plan()
            onPage?.invoke(page)
        }
    }

    /** The page under a view point and where on it, as page fractions: (page, x, y); null off the pages. */
    fun pointOnPage(x: Float, y: Float): Triple<Int, Float, Float>? {
        for (s in slots) {
            dst.set(area.left + (s.box.left - offX) * zoom, area.top + (s.box.top - offY) * zoom, area.left + (s.box.right - offX) * zoom, area.top + (s.box.bottom - offY) * zoom)
            if (dst.contains(x, y)) return Triple(s.page, (x - dst.left) / dst.width(), (y - dst.top) / dst.height())
        }
        return null
    }

    /** The pages on screen: the spread shown (turned), or the page read (scrolled). */
    fun pagesShown(): IntArray = if (move == PageMove.TURN && laidOut) spreads.getOrNull(current) ?: intArrayOf(page) else intArrayOf(page)

    // ---- a search's find, the highlights and the selection (PictureMarks) ----

    private val marks = PictureMarks(this, dst, density)

    fun outlineFound(i: Int, boxes: FloatArray, color: Int) = marks.outlineFound(i, boxes, color)

    fun clearFound() = marks.clearFound()

    /** `ink`: the color of the highlights' lines, E-ink by day (PageLight.line). */
    fun highlights(byPage: Map<Int, List<PageLight>>, ink: Int) = marks.highlights(byPage, ink)

    fun highlightAt(x: Float, y: Float): Pair<Int, Int>? = marks.highlightAt(x, y)

    /** The union of `boxes` (page fractions) in the view now; null when the page is off screen. */
    fun boxInView(page: Int, boxes: FloatArray): FloatArray? {
        val v = boxesInView(page, boxes) ?: return null
        var x0 = Float.MAX_VALUE; var y0 = Float.MAX_VALUE; var x1 = -Float.MAX_VALUE; var y1 = -Float.MAX_VALUE
        for (k in 0 until v.size / 4) {
            x0 = minOf(x0, v[k * 4]); y0 = minOf(y0, v[k * 4 + 1])
            x1 = maxOf(x1, v[k * 4 + 2]); y1 = maxOf(y1, v[k * 4 + 3])
        }
        return floatArrayOf(x0, y0, x1, y1)
    }

    /** Each of `boxes` (page fractions) in the view now; null when the page is off screen. */
    fun boxesInView(page: Int, boxes: FloatArray): FloatArray? {
        val s = slots.firstOrNull { it.page == page } ?: return null
        if (boxes.size < 4) return null
        val l = area.left + (s.box.left - offX) * zoom
        val t = area.top + (s.box.top - offY) * zoom
        val w = s.box.width() * zoom
        val h = s.box.height() * zoom
        return FloatArray(boxes.size / 4 * 4) { k -> if (k % 2 == 0) l + boxes[k] * w else t + boxes[k] * h }
    }

    /** Called after the selection is drawn, so the handles follow it. */
    var onSelectionDrawn: (() -> Unit)? = null

    fun select(i: Int, boxes: FloatArray, color: Int) = marks.select(i, boxes, color)

    fun clearSelection() = marks.clearSelection()

    fun selectedBox(): FloatArray? = marks.selectedBox()

    fun selection(): Pair<Int, FloatArray>? = marks.selection()

    open fun close() {
        jobs.close()
        stopMoving()
        restLater?.invoke()
        sharpGiveUp?.invoke()
        details.clear()
        tiles.clear()
    }

    private fun shade(c: Int): Int {
        val r = (c shr 16) and 0xFF
        val g = (c shr 8) and 0xFF
        val b = c and 0xFF
        val dark = (r * 299 + g * 587 + b * 114) / 1000 < 128
        fun f(v: Int) = if (dark) min(255, v + 18) else (v * 0.94f).toInt()
        return (0xFF shl 24) or (f(r) shl 16) or (f(g) shl 8) or f(b)
    }

    companion object {
        /** A picture's pixels as grays, 0 black to 255 white, over white paper (a transparent pixel is paper). */
        private fun grays(picture: Bitmap): IntArray {
            val soft = if (picture.config == Bitmap.Config.HARDWARE) picture.copy(Bitmap.Config.ARGB_8888, false) ?: return IntArray(0) else picture
            val w = soft.width
            val h = soft.height
            val px = IntArray(w * h)
            soft.getPixels(px, 0, w, 0, 0, w, h)
            if (soft !== picture) soft.recycle()
            for (k in px.indices) {
                val c = px[k]
                val lum = (((c shr 16) and 0xFF) * 299 + ((c shr 8) and 0xFF) * 587 + (c and 0xFF) * 114) / 1000
                px[k] = 255 - (255 - lum) * (c ushr 24) / 255
            }
            return px
        }

        /** Priorities, lower first: the screen shown, its sharp part, the screens ahead. */
        private const val NOW = 0
        private const val PART = 1
        private const val AHEAD = 2

        private const val REST_MS = 40L
        /** With E-ink, how long a move waits for its sharp parts before it is painted without them. */
        private const val SHARP_WAIT_MS = 2000L
        private const val ZOOM_MS = 220L
        private const val STEP_MS = 260
        /** A scrolled step's share of a screen. */
        private const val STEP = 0.9f
        private const val DOUBLE_TAP_ZOOM = 2.5f
        /** Most pixels in a sharp part's picture. */
        private const val MAX_DETAIL_PIXELS = 6_000_000f
        /** A page shown wider than its picture by more than this gets a sharp part. */
        private const val SHARP_PAST = 1.01f

        /**
         * CSS `invert(1) hue-rotate(180deg) brightness(0.9)` as one matrix: light and dark trade places, hues kept. The hue
         * matrix is the filter-effects specification's at cos -1, sin 0.
         */
        val DARK_PAGES: ColorMatrix = ColorMatrix(floatArrayOf(-1f, 0f, 0f, 0f, 255f, 0f, -1f, 0f, 0f, 255f, 0f, 0f, -1f, 0f, 255f, 0f, 0f, 0f, 1f, 0f)).apply {
            postConcat(ColorMatrix(floatArrayOf(
                0.213f - 0.787f, 0.715f + 0.715f, 0.072f + 0.072f, 0f, 0f,
                0.213f + 0.213f, 0.715f - 0.285f, 0.072f + 0.072f, 0f, 0f,
                0.213f + 0.213f, 0.715f + 0.715f, 0.072f - 0.928f, 0f, 0f,
                0f, 0f, 0f, 1f, 0f,
            )))
            postConcat(ColorMatrix().apply { setScale(0.9f, 0.9f, 0.9f, 1f) })
        }
    }
}
