package libri.app.page

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round
import libri.engine.layout.HitTest

/**
 * What the page shows of a voice reading it (PageView.voice). While it plays ([inks]) all it has read stands in full ink and
 * what is to come is faint, the rest of its sentence as well: the page fills word by word. Paused, and on E-ink, the text is
 * whole and the lines stand under the sentence. A sentence across two pages has a part on each.
 */
class Voice(val parts: List<Part>, val inks: Boolean, val cameOn: Boolean) {
    /**
     * Rectangles as left, top, right, bottom: px across the view, and down from the page's top, which [top] gives as it stands now
     * (NaN: not shown). They and `edge` are Reader.SpokenOn's. `cameOn` above: the voice came here from the word or the
     * sentence before, so the change is eased; sent elsewhere, the page stands so at once.
     */
    class Part(val lines: FloatArray, val word: FloatArray, val fresh: FloatArray, val edge: HitTest.Edge?, val top: () -> Float)
}

/** The ink of a [Voice] over time: how far the word and the whole of it have come. [calm]: no motion. */
internal class VoiceInk(private val calm: () -> Boolean) {
    /** From 0 to 1 or back, quick first and slower to its end. */
    private class Ease(val from: Float, val to: Float, val since: Long, val ms: Long) {
        fun at(now: Long): Float {
            if (ms <= 0 || now - since >= ms) return to
            val left = 1 - max(0L, now - since).toFloat() / ms
            return to + (from - to) * left * left
        }
        fun runs(now: Long) = ms > 0 && now - since < ms
    }

    var voice: Voice? = null
        private set
    /** Its marks are taken away, and fade. */
    var going = false
        private set
    private var level = STILL
    private var word = STILL

    /** Another state of the voice, or none; `slow`: the ink goes at a gap in the book, not at a key. */
    fun show(v: Voice?, now: Long, slow: Boolean) {
        val still = calm()
        val to = if (v?.inks == true) 1f else 0f
        if (level.to != to) level = Ease(level.at(now), to, now, if (still) 0 else if (slow) GAP_MS else LEVEL_MS)
        if (v == null) { going = true; settle(now); return }
        word = Ease(0f, 1f, now, if (still || !v.cameOn) 0 else WORD_MS)
        going = false
        voice = v
    }

    /** The page is drawn without it (a leaf that curls): it comes in anew after. */
    fun hidden(now: Long) { if (level.to == 1f && !calm()) level = Ease(0f, 1f, now, LEVEL_MS) }

    /** After a frame: whether another is needed. */
    fun settle(now: Long): Boolean {
        val runs = level.runs(now) || voice?.inks == true && word.runs(now)
        if (going && !level.runs(now)) voice = null
        return runs
    }

    /** How much of the paper lies over what is to come and over the words that come in, 0 to 1. */
    fun ahead(now: Long): Float = level.at(now) * AHEAD
    fun fresh(now: Long): Float = level.at(now) * AHEAD * (1 - word.at(now))

    companion object {
        private val STILL = Ease(0f, 0f, 0, 0)
        /** What is to come keeps 30% of its strength. */
        const val AHEAD = 0.70f
        const val WORD_MS = 140L
        const val LEVEL_MS = 300L
        const val GAP_MS = 450L
    }
}

/** Draws a [Voice] over the page. */
internal class VoicePainter(density: Float) {
    private val air = WORD_AIR * density
    private val thick = max(1f, round(LINE_DP * density))
    private val line = Paint()
    private val cover = Paint()
    private val thin = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_OUT) }

    /**
     * The paper again over all that is not read yet, partly through, on a view of `w` by `h`: a flat one in `color`, else by
     * `paper`. The part the voice is in tells where; with none of them shown the page is still to be read.
     */
    fun ink(canvas: Canvas, v: Voice, ink: VoiceInk, now: Long, w: Float, h: Float, flat: Boolean, color: Int, paper: (Canvas) -> Unit) {
        val far = ink.ahead(now)
        if (far <= 0f) return
        val tops = v.parts.map { it.top() }
        var from = 0f
        var foot = 0f
        var left = 0f
        var right = 0f
        if (tops.any { !it.isNaN() }) {
            val k = v.parts.indices.firstOrNull { !tops[it].isNaN() && v.parts[it].edge != null } ?: return
            val e = v.parts[k].edge!!
            from = tops[k] + e.top
            foot = tops[k] + e.foot
            // Beside the word, to the row's end.
            left = if (e.left) 0f else e.x + air
            right = if (e.left) e.x - air else w
        }
        fun each(boxes: (Voice.Part) -> FloatArray, draw: (Float, Float, Float, Float) -> Unit) {
            for ((k, p) in v.parts.withIndex()) if (!tops[k].isNaN()) boxes(p).let { b -> for (i in b.indices step 4) draw(b[i] - air, tops[k] + b[i + 1], b[i + 2] + air, tops[k] + b[i + 3]) }
        }
        val fresh = ink.fresh(now)
        canvas.save()
        if (flat) {
            fun fill(a: Float) { cover.color = color; cover.alpha = (a * 255).toInt() }
            fill(far)
            if (foot > from) canvas.drawRect(left, from, right, foot, cover)
            canvas.drawRect(0f, foot, w, h, cover)
            if (fresh > 0f) { fill(fresh); each({ it.fresh }) { a, b, c, d -> canvas.drawRect(a, b, c, d, cover) } }
        } else {
            var top = from
            if (fresh > 0f) each({ it.fresh }) { _, b, _, _ -> top = min(top, b) }
            val layer = canvas.saveLayerAlpha(0f, top, w, h, (far * 255).toInt())
            paper(canvas)
            // What is read is cut out of it whole, but for the words that come in; those partly.
            canvas.save()
            if (fresh > 0f) each({ it.fresh }) { a, b, c, d -> canvas.clipOutRect(a, b, c, d) }
            thin.alpha = 255
            canvas.drawRect(0f, top, w, from, thin)
            if (foot > from) { if (left > 0f) canvas.drawRect(0f, from, left, foot, thin); if (right < w) canvas.drawRect(right, from, w, foot, thin) }
            canvas.restore()
            if (fresh > 0f) { thin.alpha = ((1 - fresh / far).coerceIn(0f, 1f) * 255).toInt(); each({ it.fresh }) { a, b, c, d -> canvas.drawRect(a, b, c, d, thin) } }
            canvas.restoreToCount(layer)
        }
        canvas.restore()
    }

    /** The lines under the sentence, in whole px of one color: an E-ink panel would show an edge half drawn as gray. */
    fun underline(canvas: Canvas, v: Voice, color: Int) {
        line.color = color
        for (p in v.parts) {
            val top = p.top()
            if (top.isNaN()) continue
            for (i in p.lines.indices step 4) {
                val y = round(top + p.lines[i + 3])
                canvas.drawRect(round(p.lines[i]), y, round(p.lines[i + 2]), y + thick, line)
            }
        }
    }

    private companion object {
        /** The air left round the word, and the line's height. */
        const val WORD_AIR = 1f
        const val LINE_DP = 1.5f
    }
}
