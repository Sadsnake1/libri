package libri.app.page

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RenderNode
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeProvider
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round
import libri.app.ink.InkLayer
import libri.app.ink.InkParams
import libri.app.ink.PaperPainter
import libri.app.ink.PaperParams
import libri.app.kit.Tokens
import libri.app.kit.libri
import libri.app.shell.CrashLog
import libri.core.reader.HighlightLine
import libri.core.reader.TurnAnimation
import libri.engine.layout.HitTest

/**
 * The page on screen, for every kind of book. From the back: the paper (PaperPainter), baked once and still; the pages,
 * each a RenderNode recorded once and then only moved by the compositor (marks under the text, text baked through the
 * ink (InkLayer) into a picture once, pictures beside it, never inked); the veil (light, vignette) over all. A turn moves
 * finished layers and runs no shader, keeping the screen's full rate. Neighbors are inked ahead. A page new on screen
 * holds its text a moment for its ink; if the ink is slower, the text shows clean and the ink fades in. Turn styles:
 * slide, curl (PageCurl) and none. The view never waits for the engine: a page not ready shows bare paper until it is.
 */
// Touches are its own turns, drags and taps; TalkBack reaches the page through PageAccess's virtual views.
@SuppressLint("ClickableViewAccessibility")
class PageView(context: Context) : View(context), PageSource.Listener {
    var source: PageSource? = null
        set(value) {
            field?.listener = null
            field = value
            value?.listener = this
            if (width > 0) value?.size(width, height)
            for (s in slots) s.changed()
            access.pageChanged(false)
            invalidate()
        }

    internal val access = PageAccess(this)

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
    }

    override fun getAccessibilityNodeProvider(): AccessibilityNodeProvider = access

    override fun dispatchHoverEvent(event: MotionEvent): Boolean = access.hover(event) || super.dispatchHoverEvent(event)
    var gestures: Gestures? = null

    /** "slide", "curl" or "none". */
    var turnStyle: String = TurnAnimation.SLIDE

    private var curlState: PageCurl? = null
    internal fun curl(): PageCurl = curlState ?: PageCurl(context.libri.threads) { if (curlState?.way != 0) invalidate() }.also { curlState = it }
    /** The finger's down and current y (a Curl follows it both ways). */
    private var touchDownY = 0f
    private var touchY = 0f

    /** Made on the first look; their pictures go when the view leaves the window. */
    val paper: PaperPainter by lazy { PaperPainter(context.libri.threads) }
    internal val ink: InkLayer by lazy { InkLayer(context.libri.threads) }
    /** A flat paper (colors()), or the reading theme's (look()). */
    internal var flat = true
    internal var flatColor = Color.WHITE
    internal var textColor = Color.BLACK
    /** A text color being slid in the Aa sheet: pages show clean text in it until the look is set. */
    internal var previewText: Int? = null
    /** Bumped with the look, so a page inked with an older one is inked again. */
    internal var lookGen = 0
    /** The paper is baking for a new look: pages wait to be inked, as the ink follows the paper. */
    internal var inkWaits = false
    internal val inkHold = InkHold(this)
    /** The book is being relaid for a setting: the next shown page replaces the current one with no hold. */
    internal var relaid = false

    /** Called once on the main thread when the shown page has its look in full, or after [LOOK_WAIT_MS]. */
    fun whenLookReady(done: () -> Unit) {
        lookWaiters += done
        removeCallbacks(lookTimeout)
        postDelayed(lookTimeout, LOOK_WAIT_MS)
        invalidate()
    }
    private val lookWaiters = ArrayList<() -> Unit>()

    /**
     * Like [whenLookReady], but also waits for the book's first page to exist, or [OPEN_WAIT_MS]. The reader covers the
     * page till then, so it opens inked, never clean first.
     */
    fun whenOpened(done: () -> Unit) {
        openWaiters += done
        removeCallbacks(openTimeout)
        postDelayed(openTimeout, OPEN_WAIT_MS)
        invalidate()
    }
    private val openWaiters = ArrayList<() -> Unit>()
    private val openTimeout: Runnable = Runnable { runAll(openWaiters, openTimeout) }
    private val lookTimeout: Runnable = Runnable { runAll(lookWaiters, lookTimeout) }

    /** Runs and forgets every one of `waiters`, its `timeout` called off; nothing when there are none. */
    private fun runAll(waiters: ArrayList<() -> Unit>, timeout: Runnable) {
        if (waiters.isEmpty()) return
        removeCallbacks(timeout)
        val all = ArrayList(waiters)
        waiters.clear()
        for (d in all) d()
    }
    private fun lookWhole(): Boolean {
        if (flat) return true
        if (inkWaits) return false
        if (!paper.ready) return false
        if (!inking) return true
        val s = slots[1]
        return s.failed || source?.has(0) != true || (s.inked != null && s.inkedFor == inkKey(s))
    }

    // ---- scrolled text ----

    internal val scroll = ScrolledText(this)
    /** Gets the shown page's offset each time it moves (the screen hit-tests with it). */
    var onScrolled: ((Float) -> Unit)? = null
    val scrolling: Boolean get() = scroll.scrolling
    /** The new page's ink was late: show it clean, the ink fading in when it comes. */
    private val swapOver = Runnable { if (slots[1].swapUntil != 0L) { slots[1].swapUntil = 0L; slots[1].recorded = false; invalidate() } }

    /** Offsets -1, 0, +1. */
    internal val slots = arrayOf(KeptPage("page0"), KeptPage("page1"), KeptPage("page2"))

    /** Counts onDraw frames, so a kept page can tell whether it was in the last one. */
    internal var frame = 0L

    /** The shown page's sideways shift in px (a drag, or a slide in progress). */
    internal var shift = 0f

    /**
     * A book read right to left (its Reading direction): forward is a drag to the right, the next page
     * slides in from the left and the Curl lifts the left edge (drawn mirrored, its stills too, so the words read right).
     */
    var rightToLeft = false
        set(value) { if (field != value) { field = value; invalidate() } }
    internal var animator: ValueAnimator? = null
    internal val turns = TurnState()
    /** The way of a turn begun in scrolled text (0 for none); [shownNow] records what the scrolled text showed then. */
    internal var scrollTurn = 0
    internal var shownNow: RenderNode? = null
    /** How far up the next page lands after a turn from scrolled text (ScrolledText.landing). */
    internal var scrollLanding = 0f

    /** The reading theme's look (`ink` null for Clean): pages are re-recorded and re-inked, not laid out. */
    fun look(paper: PaperParams, ink: InkParams?, textColor: Int) {
        val wasFlat = flat
        flat = false
        previewText = null
        this.paper.set(paper)
        val before = this.ink.version
        this.ink.set(ink, if (ink != null) this.paper.sheet else null)
        if (wasFlat || this.ink.version != before || textColor != this.textColor) {
            lookGen++
            if (wasFlat) {
                for (s in slots) s.dropInk()
                hold()
            } else {
                // The old inked picture stands in until the new ink comes, so nothing flashes.
                for (s in slots) s.standIn = s.inked != null
            }
        }
        this.textColor = textColor
        for (s in slots) s.recorded = false
        inkWaits = ink != null
        bakePaper()
        invalidate()
    }

    /** The page color alone, no texture, for parts drawn over the page (bars, popups). The caller clips. */
    fun colorUnder(canvas: Canvas) {
        canvas.drawColor(if (flat) flatColor else paper.page)
    }

    /** Px from the foot where paper shows alone (under the bars' foot and Android's strip while the bars are up). */
    var paperBelow = 0
        set(value) { if (field != value) { field = value; invalidate() } }

    /** Px from the top where paper shows alone (under the bars' top bar). */
    var paperAbove = 0
        set(value) { if (field != value) { field = value; invalidate() } }

    /** Called on the main thread when the paper drawn changes, so parts colored from it redraw. */
    var onPaper: (() -> Unit)? = null
    private var paperStamp = 0

    /** A color being slid in the Aa sheet: the page color shows at once; a new text color shows clean until the look is set. */
    fun preview(page: Int, text: Int) {
        if (flat) { colors(page, text); return }
        paper.preview(page)
        if (text != textColor || previewText != null) {
            previewText = text
            for (s in slots) s.recorded = false
        }
        invalidate()
    }

    /** A flat page color, no texture or ink (PDF, comics). Pages are re-recorded, not laid out. */
    fun colors(paper: Int, text: Int) {
        if (flat && paper == flatColor && text == textColor) return
        flat = true
        flatColor = paper
        textColor = text
        previewText = null
        lookGen++
        for (s in slots) s.recorded = false
        invalidate()
    }

    private fun bakePaper() {
        if (width == 0 || flat) return
        paper.bake(width, height, resources.displayMetrics.density) {
            // The ink follows the paper's texture: pages are re-inked, their old pictures standing in meanwhile.
            inkWaits = false
            val p = ink.params
            if (p != null) {
                val before = ink.version
                ink.set(p, paper.sheet)
                if (ink.version != before) {
                    for (s in slots) { s.standIn = s.inked != null && (s.standIn || s.inkedFor == inkKey(s)); s.recorded = false }
                    lookGen++
                }
            }
            invalidate()
        }
    }

    /** A turn asked for before its page was ready: made when it arrives (onReady), or anyway after [WAIT_MS]. */
    internal var waitingTurn = 0
    internal var waitingAnimated = true
    internal val giveUp = Runnable {
        val d = waitingTurn
        waitingTurn = 0
        if (d != 0) {
            CrashLog.step("turn gave up waiting for its page")
            turnNow(d, waitingAnimated)
        }
    }

    /** Turns one page forward (+1) or back (-1) with the turn style. False at the book's end. */
    fun turn(direction: Int, animated: Boolean = true): Boolean {
        val s = source ?: return false
        // Tapped again the same way while a page turns: the next queues and follows, quicker. Another way ends the running turn.
        if (animated && animator != null && turns.waits(direction)) {
            if (!s.has(direction)) return false
            turns.queue(direction, MOST_QUEUED)
            return true
        }
        turns.reset()
        turns.finishing?.invoke() // a turn already running ends where it was going
        if (!s.has(direction)) return false
        if (!s.ready(direction) || !whole(direction)) {
            CrashLog.step("turn ${if (direction > 0) "on" else "back"} waits for its page")
            if (waitingTurn == 0) postDelayed(giveUp, WAIT_MS)
            waitingTurn = direction
            waitingAnimated = animated
            return true
        }
        dropWaitingTurn()
        return turnNow(direction, animated)
    }

    fun scrollText(top: Float, band: Float) = scroll.scrollText(top, band)

    /** Scrolled text: the shown page moved up `y` px, so a line further down it stands at the top. */
    fun scrollToLine(y: Float) {
        scroll.toTop(y)
        invalidate()
    }

    /** The finger moved scrolled text `dy` px; false when nothing moved (ScrolledText.drag). */
    fun pan(dy: Float): Boolean = scroll.drag(dy)

    /** The scrolled text moved `dy` px under a voice (ScrolledText.follow). */
    fun follow(dy: Float): Boolean = scroll.follow(dy)

    /** Whether scrolled text still glides from the finger. */
    val gliding: Boolean get() = !scroll.scroller.isFinished

    /** Whether the shown page is its chapter's last: scrolled text does not run on under it. */
    val endsChapter: Boolean get() = source?.endsChapter(0) == true

    /** Opens the chapter after kept page `offset` (its last): a turn when its first page is kept next, else via the source. */
    internal fun openChapterAfter(offset: Int) {
        val s = source ?: return
        if (offset == 0 && s.has(1) && s.ready(1)) { turnNow(1, animated = false); return }
        s.openNextChapter(offset)
    }

    /** With the text scrolled, the kept page drawn at view y: -1, 0 or 1. */
    fun scrolledPageAt(y: Float): Int = scroll.scrolledPageAt(y)

    /** With scrolled text and the chapter's end in view, how many pages after the shown one its last is (0 or 1). */
    fun scrolledToEnd(): Int = maxOf(0, scroll.endSeen())

    /** With the text scrolled, kept page `offset`'s top below the shown page's, in px. */
    fun scrolledOffset(offset: Int): Float = scroll.scrolledOffset(offset)

    fun fling(vy: Float) = scroll.fling(vy)

    fun dropWaitingTurn() {
        if (waitingTurn == 0) return
        waitingTurn = 0
        removeCallbacks(giveUp)
    }

    /** A turn `direction` waits for its page, made when the page comes ([giveUp] after [WAIT_MS]). */
    internal fun waitFor(direction: Int, animated: Boolean) {
        if (waitingTurn == 0) postDelayed(giveUp, WAIT_MS)
        waitingTurn = direction
        waitingAnimated = animated
    }

    internal fun turnNow(direction: Int, animated: Boolean): Boolean {
        val s = source ?: return false
        if (!s.has(direction)) return false
        if (scrolling && width > 0) {
            // A tap or key turns scrolled text with the turn style, landing on the next page's first line not wholly seen.
            if (scrollTurn != 0) return true
            // With the chapter's end seen, forward opens the next chapter at its top.
            if (direction > 0 && scroll.endSeen() == 1 && s.nextChapter(1) != null) {
                scroll.stop()
                s.openNextChapter(1)
                return true
            }
            scrollTurn = direction
            scroll.stop()
            scrollLanding = if (direction > 0) scroll.landing() else 0f
            if (!animated || turnStyle == TurnAnimation.NONE) {
                done(direction)
                return true
            }
            recordShown()
            if (turnStyle == TurnAnimation.CURL) { if (direction > 0) curlFromScrolled(direction) else curlTo(direction, true) }
            else slideTo(direction, 0f)
            return true
        }
        if (!animated || turnStyle == TurnAnimation.NONE || width == 0) {
            done(direction)
            return true
        }
        if (turnStyle == TurnAnimation.CURL) curlTo(direction, true) else slideTo(direction, 0f)
        return true
    }

    /** A drag in progress, `dx` px from where it began. */
    fun drag(dx: Float) {
        val s = source ?: return
        if (animator != null) return
        val way = if ((dx < 0) != rightToLeft) 1 else -1
        if (turnStyle == TurnAnimation.CURL) {
            // A curl keeps the way it began until the finger lifts: a finger drifting back past its down point must not
            // flip the curl or flatten it; past that point it only tilts.
            val c = curl()
            val held = if (c.way != 0) c.way else if (dx == 0f) 0 else way
            if (held == 0 || !s.has(held)) c.stop()
            else {
                // The Curl's own geometry lifts the right edge; read right to left it is drawn mirrored, so the finger's way is too.
                val cx = if (rightToLeft) -dx else dx
                c.move(held, if (held > 0) min(cx, 0f) else max(cx, 0f), touchY - touchDownY, touchDownY)
            }
            invalidate()
            return
        }
        if (turnStyle != TurnAnimation.SLIDE) return
        // Past the book's end the page gives a little, then comes back.
        shift = if (s.has(way)) dx else dx * 0.2f
        invalidate()
    }

    /** `turn` is -1, 0 (snap back) or +1. A drag let go while a turn moves did nothing ([drag]), so neither does this. */
    fun release(turn: Int) {
        val s = source ?: return
        if (animator != null) return
        val c = curlState
        if (turnStyle == TurnAnimation.CURL || (c != null && c.way != 0)) {
            releaseCurl(s, turn)
            return
        }
        if (turn != 0 && s.has(turn) && !s.ready(turn)) {
            // Its page is not ready: snap back at once (easing would fight the turn made on arrival) and wait.
            shift = 0f
            invalidate()
            waitFor(turn, true)
            return
        }
        if (turn != 0 && s.has(turn)) {
            dropWaitingTurn()
            if (turnStyle == TurnAnimation.SLIDE) slideTo(turn, shift) else done(turn)
        } else if (shift != 0f) {
            animate(shift, 0f, SNAP_MS, { v -> shift = v }) { shift = 0f }
        }
    }

    internal val markPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    /** Highlights on a dark page: bands stop short of the next line, as light bands meeting would show a bright stripe. */
    var marksOnDark = false
        set(value) {
            if (field == value) return
            field = value
            for (s in slots) s.recorded = false
            invalidate()
        }
    internal val band = Path()
    internal val pools = Path()
    internal val markLines by lazy { MarkerLines(resources.displayMetrics.density) }
    internal var outlineRects = FloatArray(0)
    internal var outlineColor = 0
    /** A line under each rectangle, in place of a box round it. */
    internal var outlineUnder = false
    internal val outlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }

    /**
     * Rectangles under a kept page's text (-1, 0, +1), in view px: four numbers and an ARGB color each, so a page shows
     * its highlights as it slides in; re-recorded only on change. `lines` (E-ink by day): each one's line, drawn in the
     * text color under a flat band ([MarkerLines]).
     */
    fun marks(offset: Int, rects: FloatArray, colors: IntArray, lines: Array<HighlightLine>? = null) {
        val i = offset + 1
        if (i !in 0..2) return
        val s = slots[i]
        if (s.rects.contentEquals(rects) && s.colors.contentEquals(colors) && s.lines.contentEquals(lines)) return
        s.rects = rects
        s.colors = colors
        s.lines = lines
        s.recorded = false
        invalidate()
    }

    /** A search's find outlined on the shown page, or a sentence gone to underlined (`under`), in view px; gone at the next turn or with an empty array. */
    fun outline(rects: FloatArray, color: Int, under: Boolean = false) {
        if (outlineRects.contentEquals(rects) && color == outlineColor && under == outlineUnder) return
        outlineUnder = under
        outlineRects = rects
        outlineColor = color
        slots[1].recorded = false
        invalidate()
    }

    override fun onPicture(offset: Int) {
        // Pictures are drawn apart from the ink: re-record and remake the Curl still, keep the ink.
        if (offset !in -1..1) return
        val s = slots[offset + 1]
        s.recorded = false
        s.pictures++
        invalidate()
    }

    override fun onReady(offset: Int) {
        // The same page whose text is on screen clean (a picture of it was decoded): its text stays.
        val clean = offset == 0 && slots[1].showedClean && source?.seed(0) == slots[1].cleanSeed
        // A relaid shown page: the old drawing stays while the new one is inked (KeptPage.swapUntil).
        val shownSlot = slots[1]
        scroll.pagesChanged()
        val swap = offset == 0 && relaid && inking && ink.usable && !inkWaits && width > 0 &&
            shownSlot.node.hasDisplayList() && source?.has(0) == true
        if (offset in -1..1) slots[offset + 1].changed()
        if (swap) {
            shownSlot.swapUntil = SystemClock.uptimeMillis() + SWAP_MS
            removeCallbacks(swapOver)
            postDelayed(swapOver, SWAP_MS)
            inkPage(0, shownSlot, inkKey(shownSlot))
        }
        // A new shown page no scroll made (a jump, a new layout) starts at its top.
        if (offset == 0 && scrollTurn == 0 && (scroll.scrollY != 0f || scroll.free)) scroll.toTop()
        if (offset == 0) { arrived(clean); access.pageChanged(false) }
        invalidate()
        val w = waitingTurn
        if (w != 0 && offset == w && source?.ready(w) == true && whole(w)) {
            waitingTurn = 0
            removeCallbacks(giveUp)
            post { turnNow(w, waitingAnimated) }
        }
    }

    /** The book is being relaid for a setting: current pages stay until the new ones come, the first shown with no hold. */
    fun relaying() {
        relaid = true
        scroll.scroller.forceFinished(true)
        inkHold.cancel()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        source?.size(w, h)
        for (s in slots) s.changed()
        // Wait for the paper at the new size, or pages would be inked twice.
        if (!flat) inkWaits = ink.params != null
        bakePaper()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        dropWaitingTurn()
        // A running turn stops unfinished (its end would call into a closed screen); queued taps go too.
        animator?.let { a -> a.removeAllUpdateListeners(); a.removeAllListeners(); a.cancel() }
        animator = null
        turns.finishing = null
        turns.dropQueued()
        scroll.scroller.forceFinished(true)
        shift = 0f
        curlState?.stop()
        for (s in slots) { s.dropInk(); s.node.discardDisplayList() }
        curlState?.release()
        inkHold.cancel()
        paper.release()
        ink.release()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        // The paper is baked again (ink.release() dropped the ink; look() sets it).
        bakePaper()
    }

    override fun onDraw(canvas: Canvas) {
        if (!canvas.isHardwareAccelerated) {
            drawSoftware(canvas)
            return
        }
        frame++
        val fading = stepFades()
        if (flat) canvas.drawColor(flatColor) else paper.draw(canvas)
        val w = width.toFloat()
        val bending = curlState?.takeIf { it.way != 0 }
        if (bending != null) {
            drawCurl(canvas, bending)
        } else if (scrolling && scrollTurn == 0) {
            scroll.draw(canvas, w)
        } else if (shift == 0f) {
            drawPage(canvas, 0, 0f, 1f)
            // At rest the Curl's stills are made, ready for a turn; another turn style lets them go.
            if (turnStyle == TurnAnimation.CURL) { if (scrollTurn == 0) stills() } else if (curlState?.holding == true) curlState?.release()
        } else {
            val x = round(shift)
            drawSheet(canvas, 0, x)
            // The page beside it on the side it moves away from: the next at the right, the left read right to left.
            if (x < 0f) drawSheet(canvas, if (rightToLeft) -1 else 1, x + w) else if (x > 0f) drawSheet(canvas, if (rightToLeft) 1 else -1, x - w)
        }
        val inking = drawVoice(canvas, w, round(shift), bending != null)
        // Paper again over the bands, its grain unbroken.
        if (paperAbove > 0) paperBand(canvas, 0f, paperAbove.toFloat())
        if (paperBelow > 0) paperBand(canvas, (height - paperBelow).toFloat(), height.toFloat())
        if (!flat) paper.drawVeil(canvas)
        if (lookWaiters.isNotEmpty() && lookWhole()) post(lookTimeout)
        if (openWaiters.isNotEmpty() && source?.has(0) == true && lookWhole()) post(openTimeout)
        inkAhead()
        if (fading || inking || (!flat && paper.fading)) postInvalidateOnAnimation()
        if (!flat) {
            // The bars take the page color: tell them when the paper or the color changes, not every frame of a fade.
            val stamp = System.identityHashCode(paper.drawn) * 31 + paper.page
            if (stamp != paperStamp) { paperStamp = stamp; onPaper?.invoke() }
        }
    }

    /** A page that slides, with its own paper: whole sheets side by side, touching, so `x` is in whole px. */
    private fun drawSheet(canvas: Canvas, offset: Int, x: Float) {
        if (!flat) {
            canvas.save()
            canvas.clipRect(x, 0f, x + width, height.toFloat())
            canvas.translate(x, 0f)
            paper.draw(canvas)
            canvas.restore()
        }
        drawPage(canvas, offset, x, 1f)
    }

    private val voiceInk = VoiceInk { Tokens.calm }
    private val voicePainter = VoicePainter(resources.displayMetrics.density)

    /** What a voice reading the page marks on it; null for none ([VoiceInk.show]). */
    fun voice(v: Voice?, slow: Boolean = false) {
        if (v == null && (voiceInk.voice == null || voiceInk.going)) return
        voiceInk.show(v, SystemClock.uptimeMillis(), slow)
        invalidate()
    }
    val voiced: Boolean get() = voiceInk.voice != null && !voiceInk.going

    /** The voice's marks over the drawn page; true while they change. A leaf that curls has had them already ([drawCurl]). */
    private fun drawVoice(canvas: Canvas, w: Float, shift: Float, bending: Boolean): Boolean {
        val v = voiceInk.voice ?: return false
        if (!bending) {
            drawVoiceInk(canvas, 0, shift)
            // The page beside it, on the side onDraw draws it.
            if (shift < 0f) drawVoiceInk(canvas, if (rightToLeft) -1 else 1, shift + w) else if (shift > 0f) drawVoiceInk(canvas, if (rightToLeft) 1 else -1, shift - w)
        }
        if (!bending && !v.inks && !voiceInk.going) {
            canvas.save()
            canvas.translate(shift, 0f)
            // In scrolled text the lines stay in the window the text is seen through, clear of the status lines.
            if (scrolling) scroll.clipWindow(canvas, w)
            voicePainter.underline(canvas, v, previewText ?: textColor)
            canvas.restore()
        }
        return voiceInk.settle(SystemClock.uptimeMillis())
    }

    /** What is not read yet of kept page `offset`, drawn `x` across, made faint: its own paper over it. */
    internal fun drawVoiceInk(canvas: Canvas, offset: Int, x: Float) {
        val v = voiceInk.voice ?: return
        val w = width.toFloat()
        val h = height.toFloat()
        canvas.save()
        if (x != 0f) { canvas.clipRect(x, 0f, x + w, h); canvas.translate(x, 0f) }
        voicePainter.ink(canvas, v, voiceInk, SystemClock.uptimeMillis(), w, h, flat, flatColor, voiceEdge(v, offset), offset == 0) { c -> paper.draw(c) }
        canvas.restore()
    }

    /** Where in the view what is not read yet begins on kept page `offset` as it is drawn now; null for nowhere. */
    private fun voiceEdge(v: Voice, offset: Int): HitTest.Edge? {
        if (offset != 0) return v.stands(offset)?.down(if (offset == 1 && scrollTurn > 0) -scrollLanding else 0f)
        if (!scrolling) return v.stands(0)
        // Scrolled text shows the next page under the shown one.
        return (v.stands(0) ?: v.stands(1)?.down(scroll.scrolledOffset(1)))?.down(scroll.scrollY)
    }

    private fun HitTest.Edge.down(by: Float) = if (by == 0f) this else HitTest.Edge(x, top + by, foot + by, left)

    /** What a leaf that curls shows of the voice (page `offset`): drawn into its picture's bend; null when all of it is in ink. */
    internal fun faintLeaf(offset: Int): FaintLeaf? {
        val v = voiceInk.voice ?: return null
        val far = voiceInk.ahead(SystemClock.uptimeMillis())
        if (far <= 0f) return null
        val edge = voiceEdge(v, offset) ?: return null
        return faint.also { it.set(edge, voicePainter.air, far, width, rightToLeft, if (flat) flatColor else paper.page, if (flat) null else paper.front) }
    }
    private val faint by lazy(LazyThreadSafetyMode.NONE) { FaintLeaf() }

    /** Scrolled text: whether the chapter's end is in view. */
    fun chapterEndSeen(): Boolean = scroll.endSeen() >= 0

    private fun paperBand(canvas: Canvas, top: Float, bottom: Float) {
        canvas.save()
        canvas.clipRect(0f, top, width.toFloat(), bottom)
        if (flat) canvas.drawColor(flatColor) else paper.draw(canvas)
        canvas.restore()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            touchDownY = event.y
            if (!scroll.scroller.isFinished) scroll.stop()
            scroll.touchDown()
        }
        touchY = event.y
        return gestures?.onTouch(event, width) ?: false
    }

    /** Android drops a backgrounded window's display lists: every kept page is re-recorded when next drawn. */
    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        forgetDrawn(isVisible)
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        forgetDrawn(visibility == VISIBLE)
    }

    private fun forgetDrawn(redraw: Boolean) {
        for (s in slots) s.drawnAt = -1L
        if (redraw) invalidate()
    }

    internal companion object {
        /** The height of a line drawn under text, in dp. */
        internal const val LINE_THICK = 1.4f
        /** Turns that may queue while one runs. */
        private const val MOST_QUEUED = 3
        const val TURN_MS = 180L
        /** Ms a turn waits for its page: a chapter's first page can take over a second while the page index fills the cores. */
        const val WAIT_MS = 4000L
        private const val SNAP_MS = 140L
        private const val LOOK_WAIT_MS = 1200L
        private const val OPEN_WAIT_MS = 2000L
        /** Ms a setting's new page may take to be inked while the old one stays (KeptPage.swapUntil). */
        private const val SWAP_MS = 700L
        val AHEAD = intArrayOf(0, 1, -1)
    }
}
