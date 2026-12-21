package libri.app.page

import android.graphics.RenderNode
import android.os.SystemClock
import libri.app.ink.neverDarkened
import libri.app.kit.Tokens
import libri.app.page.PageView.Companion.AHEAD
import libri.app.shell.CrashLog

/* How a PageView's text is inked off the main thread, the shown page first, and faded in over clean text when late. */

internal val PageView.inking: Boolean get() = !flat && previewText == null && ink.params != null && source?.inked == true

/** A kept page's ink key (look, content, view size); asked several times a frame, so cached on the slot. */
internal fun PageView.inkKey(s: KeptPage): String {
    if (s.keyLook != lookGen || s.keyContent != s.content || s.keyWidth != width || s.keyHeight != height) {
        s.keyLook = lookGen
        s.keyContent = s.content
        s.keyWidth = width
        s.keyHeight = height
        s.key = "$lookGen/${s.content}/$width/$height"
    }
    return s.key
}

/**
 * With E-ink on (one paint per page), whether the page can be shown complete: inked, or never to be (no text, ink
 * failed). A turn waits for it as for a page not laid out. Always true otherwise.
 */
internal fun PageView.whole(offset: Int): Boolean {
    if (!Tokens.still || flat || !inking) return true
    val s = slots[offset + 1]
    return s.failed || source?.hasText(offset) == false || (s.inked != null && s.inkedFor == inkKey(s))
}

/**
 * The shown page came or changed. The same page again keeps its inked or clean (`clean`) text: text already seen must
 * not vanish for the hold. A page new on screen holds its text a moment for its ink.
 */
internal fun PageView.arrived(clean: Boolean) {
    val s = slots[1]
    val src = source ?: return
    if (!src.has(0)) { s.dropInk(); return }
    val again = relaid
    relaid = false
    // Relaid, or turned quickly: no hold (bare paper would show); clean text shows at once and the ink fades in.
    val quick = inkHold.arrivedQuickly(QUICK_MS)
    if (s.inked != null && src.seed(0) == s.inkedSeed) s.standIn = true
    else if (!clean && !again) {
        if (quick) inkHold.cancel() else hold()
    }
}

/** The shown page's text waits for its ink (up to HOLD_MS, tuned by InkHold.ms), then shows clean with the ink fading in. */
internal fun PageView.hold() {
    if (!inking || !ink.usable) return
    inkHold.start(inkHold.ms(lookGen, HOLD_MS))
}

internal fun PageView.held(): Boolean = ink.usable && inkHold.running

/** Steps the clean-to-inked fades; true while one runs. */
internal fun PageView.stepFades(): Boolean {
    var running = false
    val now = SystemClock.uptimeMillis()
    for (s in slots) {
        if (s.fadeFrom == 0L) continue
        val t = ((now - s.fadeFrom).toFloat() / INK_FADE_MS).coerceIn(0f, 1f)
        // Ink in under the clean text first, then the clean text out: the letters never pale.
        s.ink.alpha = minOf(1f, t * 2f)
        s.clean.alpha = minOf(1f, 2f - t * 2f)
        if (t < 1f) running = true else { s.fadeFrom = 0L; s.showedClean = false; s.ink.alpha = 1f; s.recorded = false }
    }
    return running
}

/**
 * Inks the kept pages, the shown one first and its neighbors ahead. Neighbors wait until the shown page is inked and
 * faded in, as a bake takes the GPU thread that draws the screen.
 */
internal fun PageView.inkAhead() {
    val src = source ?: return
    // Read on the ink thread, so bakes queued before a change can be skipped.
    for (s in slots) s.wanted = inkKey(s)
    // Not while a page moves: turn frames only draw.
    if (!inking || inkWaits || animator != null || shift != 0f) return
    for (offset in AHEAD) {
        val s = slots[offset + 1]
        val key = inkKey(s)
        if (offset == 0) {
            if (s.inkedFor != key && s.asked != key && !s.failed && src.has(0)) inkPage(0, s, key)
            if (src.has(0) && !s.failed && (s.inkedFor != key || s.fadeFrom != 0L)) return
        } else if ((!s.standIn || scrolling) && s.inkedFor != key && s.asked != key && !s.failed && src.has(offset)) {
            // A neighbor standing in with an older look's picture waits for a turn, except in scrolled text (on screen).
            inkPage(offset, s, key)
        }
    }
}

/** The page's text alone in its own layer, to be inked; null when not ready. */
private fun PageView.textNode(offset: Int): RenderNode? {
    val src = source ?: return null
    val text = RenderNode("ink").neverDarkened()
    text.setPosition(0, 0, width, height)
    val c = text.beginRecording(width, height)
    val drawn = try { src.drawText(c, offset, textColor) } finally { text.endRecording() }
    return if (drawn) text else null
}

/** Bakes a page's text through the ink off the main thread; the page is re-recorded when it comes. */
internal fun PageView.inkPage(offset: Int, s: KeptPage, key: String) {
    // A page with no text is never sent: the ink reads letters from a shared picture and would ink the last page's.
    if (source?.hasText(offset) == false) { s.failed = true; s.recorded = false; invalidate(); return }
    val text = textNode(offset) ?: return
    s.asked = key
    s.wanted = key
    val seed = source?.seed(offset) ?: offset
    val askedAt = SystemClock.uptimeMillis()
    // Every ink reads the page's drop caps; the lab inks its lines too.
    val marks = if (ink.usable) source?.letters(offset) else null
    // Skipped when the slot wants another key by then: it asks again.
    val skipped = {
        if (s.asked == key) s.asked = ""
        invalidate()
    }
    ink.bake(text, width, height, seed, marks, wanted = { s.wanted == key }, skipped = skipped) { picture ->
        if (s.asked == key) s.asked = ""
        // Turned away or changed meanwhile: dropped.
        if (inkKey(s) != key) return@bake
        s.swapUntil = 0L
        if (picture == null) {
            s.failed = true
            // A stand-in from the previous look would otherwise stay for good: show clean text instead.
            if (s.standIn) { s.standIn = false; s.inked = null; s.inkedFor = ""; s.inkOf = null }
            CrashLog.step("ink failed")
        } else {
            if (s === slots[1]) inkHold.noteInkTime(lookGen, SystemClock.uptimeMillis() - askedAt)
            s.inked = picture; s.inkedFor = key; s.inkedSeed = seed; s.standIn = false
            // Its clean text was on screen: the ink fades in over it, unless animations are off.
            if (s.showedClean && !Tokens.calm && (s === slots[1] || shift != 0f)) s.fadeFrom = SystemClock.uptimeMillis() else s.showedClean = false
        }
        s.recorded = false
        invalidate()
        // A turn waiting for this page's ink (E-ink, whole) is made now.
        val w = waitingTurn
        if (w != 0 && s === slots[w + 1] && source?.ready(w) == true && whole(w)) {
            waitingTurn = 0
            removeCallbacks(giveUp)
            post { turnNow(w, waitingAnimated) }
        }
    }
}

private const val HOLD_MS = 150L
private const val INK_FADE_MS = 120f
/** Ms: a page arriving this soon after the last is a quick turn, with no hold. */
private const val QUICK_MS = 700L
