package libri.app.page

import android.graphics.Canvas
import android.graphics.Paint
import android.os.SystemClock
import android.text.TextPaint
import android.text.TextUtils
import android.view.animation.DecelerateInterpolator
import android.widget.OverScroller
import libri.app.kit.Tokens
import libri.app.kit.textPaint
import libri.app.page.PageView.Companion.TURN_MS
import libri.core.reader.ScrolledPages

/**
 * A PageView's scrolled text: drags, flings, turns, the pull past a chapter's end, and drawing through the text area.
 * The text stays where the finger leaves it; nothing eases by itself after, which would make it twitch under the eye.
 * The arithmetic is [ScrolledPages]' (core, tested there). Main thread.
 */
internal class ScrolledText(private val view: PageView) {
    private val pages = object : ScrolledPages.Pages {
        override fun has(offset: Int): Boolean = view.source?.has(offset) == true
        override fun ready(offset: Int): Boolean = view.source?.let { it.has(offset) && it.ready(offset) } == true
        override fun height(offset: Int): Float = view.source?.scrolledHeight(offset) ?: 0f
        override fun rowTops(offset: Int): FloatArray? = view.source?.rowTops(offset)
        override fun rowBottoms(offset: Int): FloatArray? = view.source?.rowBottoms(offset)
        override fun endsChapter(offset: Int): Boolean = view.source?.endsChapter(offset) == true
        override fun opensEntry(offset: Int): Boolean = view.source?.opensEntry(offset) == true
        override fun chapterAfter(offset: Int): Boolean = view.source?.nextChapter(offset) != null
        override val turning: Boolean get() = view.animator != null
        override fun turn(direction: Int) = view.done(direction)
    }

    private val model = ScrolledPages(pages)

    private var scrollTop = 0f

    /** How far the shown page is moved up, in px: 0 to its height. */
    val scrollY: Float get() = model.y

    /** Whether the finger has moved the text since the last turn or jump ([ScrolledPages.free]). */
    val free: Boolean get() = model.free

    val scrolling: Boolean get() = model.scrolling
    val scroller = OverScroller(view.context, DecelerateInterpolator(1.6f))
    private var scrollerY = 0

    /** The text scrolled through the area `band` high from `top`; a band of 0 turns the pages again. */
    fun scrollText(top: Float, band: Float) {
        if (top == scrollTop && band == model.band) { view.invalidate(); return }
        scrollTop = top
        scroller.forceFinished(true)
        model.area(band)
        moved()
    }

    fun landing(): Float = model.landing()

    /** Clips to the window the text is seen through. */
    fun clipWindow(c: Canvas, w: Float) { c.clipRect(0f, scrollTop, w, scrollTop + model.seenFoot()) }

    /** Clips the next page coming in with a turn that lands it [landing] px up. */
    fun clipLanding(c: Canvas, landing: Float, w: Float) {
        c.clipRect(-w, scrollTop, 2 * w, scrollTop + model.pageHeight(1) - landing)
    }

    /** The finger moved the text `dy` px, or pulled past a chapter's end; false when nothing moved or pulled. */
    fun drag(dy: Float): Boolean {
        val wasPulled = model.pull > 0f
        if (!model.drag(dy)) return false
        if (model.pull > 0f && !wasPulled) startPull()
        if (model.pull > 0f) { view.removeCallbacks(springStep); spring = 0f }
        moved()
        return true
    }

    /** The text moved `dy` px by the voice it follows, never pulled past a chapter's end; false when it did not move. */
    fun follow(dy: Float): Boolean {
        if (!model.scrollBy(dy)) return false
        moved()
        return true
    }

    /** The finger lifted from a pull: far enough, the next chapter opens, else the text springs back. False when no pull. */
    private fun letGo(): Boolean {
        if (model.pull <= 0f) return false
        val from = model.pullShift()
        val open = model.release()
        if (open >= 0) {
            spring = 0f
            view.invalidate()
            view.openChapterAfter(open)
            return true
        }
        if (Tokens.calm) { spring = 0f; view.invalidate(); return true }
        spring = from
        springFrom = from
        springAt = SystemClock.uptimeMillis()
        view.postOnAnimation(springStep)
        return true
    }

    /** The pull begins: the next chapter's name, fitted to the width. */
    private fun startPull() {
        val title = view.source?.nextChapter(model.endSeen()) ?: ""
        val paint = hintPaint()
        // Only its name, no "Next:" before it.
        hint = TextUtils.ellipsize(title, TextPaint(paint), view.width * HINT_WIDE, TextUtils.TruncateAt.END).toString()
    }

    /** The next chapter's name, under the chapter's last line while the finger pulls. */
    private var hint = ""
    private var hintPaint: Paint? = null
    private val hintMetrics = Paint.FontMetrics()

    private fun hintPaint(): Paint =
        hintPaint ?: textPaint(view.context, Tokens.KEY_TEXT, 500)
            .apply { textAlign = Paint.Align.CENTER }
            .also { hintPaint = it }

    /** How far up the text still stands, springing back after a short pull. */
    private var spring = 0f
    private var springFrom = 0f
    private var springAt = 0L

    private val springStep = object : Runnable {
        override fun run() {
            val k = ((SystemClock.uptimeMillis() - springAt).toFloat() / SPRING_MS).coerceIn(0f, 1f)
            spring = springFrom * (1f - k) * (1f - k)
            view.invalidate()
            if (k < 1f) view.postOnAnimation(this)
        }
    }

    /** How far up the text stands for a pull, in px, pulled or springing back. */
    private fun pullShift(): Float = if (model.pull > 0f) model.pullShift() else spring

    /** The kept page (0 or 1) that is the chapter's last when the chapter's end is seen; -1 when not. */
    fun endSeen(): Int = if (scrolling) model.endSeen() else -1

    /** A gesture begun at a chapter's end or start may go on past it. */
    fun touchDown() = model.touchDown()

    fun pagesChanged() = model.pagesChanged()

    /** The kept page drawn at view y: 1 under the shown one, else 0. */
    fun scrolledPageAt(y: Float): Int = model.pageAt(y - scrollTop)

    /** Kept page `offset`'s top below the shown page's, in px. */
    fun scrolledOffset(offset: Int): Float = model.offsetOf(offset)

    /**
     * The finger lifted at `vy` px/s: the text glides to a stop, aimed at the nearest line (or a chapter's wall) when the
     * stop falls among the kept pages.
     */
    fun fling(vy: Float) {
        if (!scrolling) return
        if (letGo()) return
        scroller.forceFinished(true)
        if (Math.abs(vy) < MIN_FLING) return
        // Animations off: a screenful on or back at once.
        if (Tokens.calm) { scrollPage(if (vy < 0f) 1 else -1); return }
        startMotion()
        scroller.fling(0, 0, 0, vy.toInt(), 0, 0, Int.MIN_VALUE / 2, Int.MAX_VALUE / 2)
        model.aim(vy, model.y + scroller.finalY)?.let { target ->
            // Starting at the finger's speed: the easing's first slope is 3.2 times distance over time.
            val distance = Math.round(target - model.y)
            val time = (3200f * Math.abs(distance) / Math.abs(vy)).toInt().coerceIn(GLIDE_MS, MOST_GLIDE_MS)
            scroller.forceFinished(true)
            scroller.startScroll(0, 0, 0, distance, time)
        }
        view.postOnAnimation(scrollStep)
    }

    fun stop() {
        scroller.forceFinished(true)
        view.removeCallbacks(scrollStep)
        model.stopMotion()
    }

    /** After a turn from scrolled text, the shown page stands `landing` px up from its top. */
    fun toTop(landing: Float = 0f) {
        stop()
        view.removeCallbacks(springStep)
        spring = 0f
        model.toTop(landing)
        moved()
    }

    /** A turn with no style to play (a fling with animations off): the text scrolls a page. */
    fun scrollPage(direction: Int) {
        scroller.forceFinished(true)
        startMotion()
        val distance = model.pageDistance(direction)
        scroller.startScroll(0, 0, 0, -direction * distance.toInt().coerceAtLeast(1), Tokens.ms(TURN_MS).toInt())
        view.postOnAnimation(scrollStep)
    }

    private fun startMotion() {
        scrollerY = 0
        model.stopMotion()
    }

    private val scrollStep = object : Runnable {
        override fun run() {
            val running = scroller.computeScrollOffset()
            val y = scroller.currY
            val dy = (y - scrollerY).toFloat()
            scrollerY = y
            when (model.step(dy)) {
                ScrolledPages.MOVED -> moved()
                // The next page is not laid out yet: wait a few frames rather than stop half way.
                ScrolledPages.WAITING -> { view.postOnAnimation(this); return }
                ScrolledPages.STOPPED -> { scroller.forceFinished(true); return }
            }
            if (running) view.postOnAnimation(this)
        }
    }

    private fun moved() {
        view.onScrolled?.invoke(model.y)
        view.invalidate()
    }

    /** What scrolled text shows now, into `c`; `page` draws one page's content at its place. */
    fun drawShown(c: Canvas, w: Float, page: (Canvas, Int) -> Unit) {
        c.save()
        c.clipRect(0f, scrollTop, w, scrollTop + model.seenFoot())
        pageAt(c, 0, model.y, page)
        if (model.runsOn() && pages.ready(1)) pageAt(c, 1, model.y + model.pageHeight(0), page)
        c.restore()
    }

    private fun pageAt(c: Canvas, offset: Int, y: Float, page: (Canvas, Int) -> Unit) {
        c.save()
        c.translate(0f, y)
        page(c, offset)
        c.restore()
    }

    /** Draws the shown page and the next one under its last line, clipped to the text area. */
    fun draw(canvas: Canvas, w: Float) {
        val up = pullShift()
        canvas.save()
        canvas.clipRect(0f, scrollTop, w, scrollTop + model.seenFoot())
        drawPages(canvas, up)
        canvas.restore()
        if (up > 0f) drawHint(canvas, w, up)
    }

    private fun drawPages(canvas: Canvas, up: Float) {
        view.drawPage(canvas, 0, 0f, 1f, model.y - up)
        if (model.runsOn()) view.drawPage(canvas, 1, 0f, 1f, model.y - up + model.pageHeight(0))
    }

    /** The next chapter's name under the last line while pulling: faint until letting go would open it. */
    private fun drawHint(canvas: Canvas, w: Float, up: Float) {
        val foot = model.chapterFoot()
        if (foot.isNaN() || hint.isEmpty()) return
        val paint = hintPaint()
        val below = scrollTop + foot - up
        val bottom = scrollTop + model.band
        val room = minOf(bottom - below, paint.textSize * HINT_ROOM)
        if (room <= 0f) return
        val ready = model.pulledEnough()
        val shown = (up / (model.band * ScrolledPages.PULL_OPENS)).coerceIn(0f, 1f)
        paint.color = view.textColor
        paint.alpha = ((if (ready) 1f else HINT_FAINT) * shown * 255).toInt()
        val fm = hintMetrics.also { paint.getFontMetrics(it) }
        canvas.save()
        canvas.clipRect(0f, scrollTop, w, bottom)
        canvas.drawText(hint, w / 2, below + room / 2 - (fm.ascent + fm.descent) / 2, paint)
        canvas.restore()
    }

    private companion object {
        /** Bounds of an aimed glide's duration, ms. */
        const val GLIDE_MS = 220
        const val MOST_GLIDE_MS = 2500
        /** Px/s. */
        const val MIN_FLING = 300f
        const val SPRING_MS = 200f
        /** The hint: its widest share of the view, its room in text heights, its alpha before the pull is enough. */
        const val HINT_WIDE = 0.8f
        const val HINT_ROOM = 4f
        const val HINT_FAINT = 0.55f
    }
}
