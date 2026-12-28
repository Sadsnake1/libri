package libri.app.page

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.TimeInterpolator
import android.animation.ValueAnimator
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.RenderNode
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.animation.DecelerateInterpolator
import libri.app.ink.PaperPainter
import libri.app.ink.neverDarkened
import libri.app.kit.Tokens
import libri.app.page.PageView.Companion.AHEAD
import kotlin.math.abs
import kotlin.math.sin

/* How a PageView turns its page: slide and Curl animations, the Curl's stills made at rest, the kept pages moving on. */

// ---- the Curl ----

private fun PageView.pageColor(): Int = if (flat) flatColor else paper.page
/** A dark page's Curl shadows are a faint light. */
private fun PageView.darkPage(): Boolean = PaperPainter.darkColor(pageColor(), false)

/**
 * A Curl under way: the page beneath live, the turning page's flat part from its still, then the bend. Without a still
 * yet, both pages are drawn live, clipped along the fold.
 */
internal fun PageView.drawCurl(canvas: Canvas, c: PageCurl) {
    val turning = if (c.way > 0) 0 else -1
    c.layout(width, height)
    val s = slots[turning + 1]
    // From scrolled text, the page curling away is what the text showed (curlFromScrolled).
    val scrolled = scrollTurn > 0 && turning == 0
    val content = if (scrolled) turns.shownContent else s.content
    // The flat part from the still only when it is current; the bend may use an older one.
    val stamp = if (scrolled) content else stillStamp(turning, s, inkedOf(turning), inking)
    // While a voice reads, what is not read yet stays faint on both pages.
    val faint = faintLeaf(turning)
    // Read right to left, the Curl's geometry is drawn mirrored (its stills are mirrored as made); live pages are not.
    if (c.hasPicture(s, content, stamp, width, height)) {
        drawPage(canvas, turning + 1, 0f, 1f)
        drawVoiceInk(canvas, turning + 1, 0f)
        canvas.save()
        mirrorCurl(canvas)
        c.drawFlat(canvas, s, content, stamp, width, height, faint)
        canvas.restore()
    } else {
        canvas.save()
        mirrorCurl(canvas)
        c.clip(canvas, false, width, height)
        mirrorCurl(canvas)
        drawPage(canvas, turning + 1, 0f, 1f)
        drawVoiceInk(canvas, turning + 1, 0f)
        canvas.restore()
        canvas.save()
        mirrorCurl(canvas)
        c.clip(canvas, true, width, height)
        mirrorCurl(canvas)
        drawPage(canvas, turning, 0f, 1f)
        drawVoiceInk(canvas, turning, 0f)
        canvas.restore()
    }
    canvas.save()
    mirrorCurl(canvas)
    c.draw(canvas, s, content, width, height, pageColor(), if (flat) null else paper.mesh, darkPage(), faint)
    canvas.restore()
}

/** Read right to left, turns `canvas` over left for right about the page's middle (twice is as before); else nothing. */
internal fun PageView.mirrorCurl(canvas: Canvas) {
    if (rightToLeft) canvas.scale(-1f, 1f, width / 2f, 0f)
}

/** Makes the Curl's stills of the kept pages that changed; with `waitInk`, a page to be inked waits for its ink. */
internal fun PageView.stills(waitInk: Boolean = true, only: Int? = null) {
    val src = source ?: return
    if (width == 0) return
    // Not mid paper fade: the still would keep half-faded paper, and its stamp would not change when the fade ends.
    if (!flat && paper.fading) return
    val c = curl()
    for (offset in AHEAD) {
        if (only != null && offset != only) continue
        val s = slots[offset + 1]
        if (!src.has(offset)) { c.drop(s); continue }
        val inked = inking
        val picture = inkedOf(offset)
        if (inked && picture == null && !s.failed && waitInk) continue
        val stamp = stillStamp(offset, s, picture, inked)
        if (c.wants(s, stamp, width, height)) c.make(s, stamp, s.content, pageColor(), width, height) { pc -> mirrorCurl(pc); drawStill(pc, offset, picture) }
    }
}

/** A hash of everything a kept page shows; a Curl still is valid only for the stamp the page has now. */
internal fun PageView.stillStamp(offset: Int, s: KeptPage, picture: Bitmap?, inked: Boolean): Int {
    var stamp = lookGen
    stamp = stamp * 31 + s.content
    stamp = stamp * 31 + s.pictures
    stamp = stamp * 31 + System.identityHashCode(picture)
    stamp = stamp * 31 + System.identityHashCode(s.rects)
    stamp = stamp * 31 + System.identityHashCode(s.colors)
    // The outline only where drawn: the empty array's identity would remake stills needlessly during a turn.
    stamp = stamp * 31 + (if (offset == 0 && outlineRects.size >= 4) System.identityHashCode(outlineRects) else 0)
    stamp = stamp * 31 + (previewText ?: textColor)
    stamp = stamp * 31 + pageColor()
    stamp = stamp * 31 + (if (flat) 0 else System.identityHashCode(paper.drawn))
    stamp = stamp * 31 + (if (inked) 1 else 0)
    stamp = stamp * 31 + (if (rightToLeft) 1 else 0)
    return stamp
}

/** A page as one still for the Curl, drawing none of the page's own layers; false when the page is not ready. */
private fun PageView.drawStill(c: Canvas, offset: Int, picture: Bitmap?): Boolean {
    if (flat) c.drawColor(flatColor) else paper.draw(c)
    return drawContent(c, offset, picture)
}

/** A page's marks, pictures and text, inked (`picture`) or clean, without paper; false when not ready. */
private fun PageView.drawContent(c: Canvas, offset: Int, picture: Bitmap?): Boolean {
    drawMarks(c, offset)
    val src = source ?: return false
    if (!inking) return src.draw(c, offset, previewText ?: textColor)
    src.drawPictures(c, offset, withAlpha(textColor, ink.params?.opacity ?: 1f))
    if (picture != null) { c.drawBitmap(picture, 0f, 0f, null); return true }
    return src.drawText(c, offset, withAlpha(textColor, ink.params?.opacity ?: 1f))
}

/** Finishes a Curl from where the finger left it, or (`auto`: a tap, a key) from rest with the corner lifting a little. */
internal fun PageView.curlTo(direction: Int, auto: Boolean) {
    val c = curl()
    val h = height.toFloat()
    val grab = if (auto) h * CURL_GRAB else c.grabY
    val fromX = if (auto) 0f else c.dx
    val fromY = if (auto) 0f else c.dy
    val toX = c.endDx(direction, width)
    val left = (abs(toX - fromX) / abs(toX)).coerceIn(0f, 1f)
    val lift = h * CURL_LIFT * direction
    val ease = if (auto) AccelerateDecelerateInterpolator() else DecelerateInterpolator()
    c.move(direction, fromX, fromY, grab)
    animate(0f, 1f, (CURL_MS * left * turns.hurry).toLong().coerceAtLeast(90), { k ->
        val y = if (auto) -lift * sin(Math.PI.toFloat() * k) else fromY * (1f - k)
        c.move(direction, fromX + (toX - fromX) * k, y, grab)
    }, ease) {
        c.stop()
        done(direction)
        stills(false, 0)
    }
}

/** A Curl let go: it finishes when the turn goes its way, else falls back. */
internal fun PageView.releaseCurl(s: PageSource, turn: Int) {
    val c = curl()
    if (turn != 0 && s.has(turn) && !s.ready(turn)) {
        // Its page is not ready: the corner falls back, and the turn is made on arrival.
        waitFor(turn, true)
    } else if (turn != 0 && s.has(turn) && (c.way == turn || c.way == 0)) {
        curlTo(turn, c.way == 0)
        return
    }
    if (c.way == 0) return
    val way = c.way
    val fromX = c.dx
    val fromY = c.dy
    val grab = c.grabY
    val share = (abs(fromX) / abs(c.endDx(way, width))).coerceIn(0.3f, 1f)
    animate(0f, 1f, (CURL_BACK_MS * share).toLong(), { k -> c.move(way, fromX * (1f - k), fromY * (1f - k), grab) }) { c.stop() }
}

// ---- turns from scrolled text ----

/** The page's inked picture when current, or standing in. */
private fun PageView.inkedOf(offset: Int): Bitmap? = slots[offset + 1].let { s -> s.inked?.takeIf { s.inkedFor == inkKey(s) || s.standIn } }

/** Records what scrolled text shows now into [shownNow], which a turn from it moves. */
internal fun PageView.recordShown() {
    val n = shownNow ?: RenderNode("scrolled").neverDarkened().also { shownNow = it }
    n.setPosition(0, 0, width, height)
    val c = n.beginRecording(width, height)
    try {
        scroll.drawShown(c, width.toFloat()) { cc, offset -> drawContent(cc, offset, inkedOf(offset)) }
    } finally {
        n.endRecording()
    }
}

/** A Curl forward from scrolled text: starts once a still of what the text showed comes, or after a few frames. */
internal fun PageView.curlFromScrolled(direction: Int) {
    val c = curl()
    val s = slots[1]
    val content = turns.newShownContent()
    c.make(s, content, content, pageColor(), width, height) { pc ->
        mirrorCurl(pc)
        if (flat) pc.drawColor(flatColor) else paper.draw(pc)
        scroll.drawShown(pc, width.toFloat()) { cc, offset -> drawContent(cc, offset, inkedOf(offset)) }
        true
    }
    var frames = 0
    val start = object : Runnable {
        override fun run() {
            if (scrollTurn != direction || animator != null) return
            if (c.hasPicture(s, content, content, width, height) || frames++ >= SHOWN_WAIT_FRAMES || Tokens.calm) curlTo(direction, true)
            else postOnAnimation(this)
        }
    }
    start.run()
}

// ---- turns ----

/** The turn is over: the kept pages rotate with their marks and ink, so nothing is drawn twice; the far one is emptied. */
internal fun PageView.done(direction: Int) {
    shift = 0f
    if (direction > 0) {
        val first = slots[0]
        slots[0] = slots[1]; slots[1] = slots[2]; slots[2] = first
    } else {
        val last = slots[2]
        slots[2] = slots[1]; slots[1] = slots[0]; slots[0] = last
    }
    val far = slots[if (direction > 0) 2 else 0]
    far.changed()
    far.dropInk()
    far.drawnAt = -1L
    far.rects = FloatArray(0)
    far.colors = IntArray(0)
    for (s in slots) { s.node.translationX = 0f; s.node.translationY = 0f; s.node.alpha = 1f }
    // A search's outline goes with the turn; the page it was recorded into is re-recorded.
    if (outlineRects.isNotEmpty()) {
        outlineRects = FloatArray(0)
        slots[if (direction > 0) 0 else 2].recorded = false
    }
    source?.turn(direction)
    if (scrollTurn != 0) {
        scrollTurn = 0
        shownNow?.discardDisplayList()
        val landing = if (direction > 0) scrollLanding else 0f
        scrollLanding = 0f
        scroll.toTop(landing)
    }
    access.pageChanged(true)
    invalidate()
    // A queued turn runs next, quicker.
    val way = turns.nextQueued()
    if (way != 0) post {
        val s = source
        if (s != null && s.has(way) && s.ready(way) && animator == null) { turns.quicker(HURRY); turnNow(way, true) } else turns.dropQueued()
    }
}

internal fun PageView.slideTo(direction: Int, from: Float) {
    // Forward the page leaves to the left; read right to left, to the right.
    val to = (if (rightToLeft) direction else -direction) * width.toFloat()
    val left = abs(to - from) / width.coerceAtLeast(1)
    animate(from, to, (SLIDE_MS * left * turns.hurry).toLong().coerceAtLeast(60), { v -> shift = v }) { done(direction) }
}

/** Runs `step` from `from` to `to` over `ms`, then `end`; `end` also runs at once if another turn starts first. */
internal fun PageView.animate(from: Float, to: Float, ms: Long, step: (Float) -> Unit, ease: TimeInterpolator = DecelerateInterpolator(), end: () -> Unit) {
    if (Tokens.calm) {
        step(to)
        end()
        return
    }
    val a = ValueAnimator.ofFloat(from, to)
    var ended = false
    val finish = {
        if (!ended) {
            ended = true
            if (animator === a) { animator = null; turns.finishing = null }
            a.removeAllUpdateListeners()
            a.removeAllListeners()
            a.cancel()
            end()
        }
    }
    a.duration = ms
    a.interpolator = ease
    // The eased fraction is a plain float; the animated value would be boxed each frame.
    a.addUpdateListener { step(from + (to - from) * it.animatedFraction); invalidate() }
    a.addListener(object : AnimatorListenerAdapter() {
        override fun onAnimationEnd(animation: Animator) = finish()
    })
    animator = a
    turns.finishing = finish
    a.start()
}

/** A whole sheet slid across, from rest. */
private const val SLIDE_MS = 240L
private const val CURL_MS = 250L
private const val CURL_BACK_MS = 190L
/** Where a tap's Curl holds the page and how far its corner lifts, as shares of the height. */
private const val CURL_GRAB = 0.82f
private const val CURL_LIFT = 0.06f
/** Frames a Curl from scrolled text waits for its still. */
private const val SHOWN_WAIT_FRAMES = 12
/** A queued turn's share of a turn's time. */
private const val HURRY = 0.55f
