package libri.core.reader

import libri.core.sync.beads.Spoken
import libri.engine.place.Place
import kotlin.math.abs

/**
 * Scrolled text under a voice that reads it: how far the text moves so the row read stays where the eye is. It drifts up as
 * the voice goes along the row ([ahead], [Drift]), or with no motion moves seldom ([by]). All in px from the text area's top.
 */
object VoiceScroll {
    /** The row read is kept no lower than this share of the area's height: a page begun at its top is read down to there first. */
    const val ROW = 0.38f
    /** With nothing moving on the screen (E-ink, animations off) the text moves seldom: once the row comes this low, up to [STILL_ROW]. */
    const val STILL_FOOT = 0.88f
    const val STILL_ROW = 0.12f

    /** Whether the row from `top` to `foot` is in the area `high`, whole. */
    fun seen(top: Float, foot: Float, high: Float): Boolean = top >= -1f && foot <= high + 1f

    /**
     * Scrolled by hand with the row read still in view, the text stays where it was put, and follows again once that moves nothing
     * under the reader's eyes: the voice is higher than [ROW] and comes down to it, or it is about to go out of view.
     */
    fun rejoins(top: Float, foot: Float, high: Float): Boolean = seen(top, foot, high) && (top <= high * ROW || foot > high * STILL_FOOT)

    /**
     * Whether the text comes to `at` by moving up: it is on the page under the shown one, from `next` until `end`, and the text
     * runs on into it. Else it is to be gone to, or it would stand still while the voice reads on.
     */
    fun comesTo(next: Place?, end: Place?, endsChapter: Boolean, at: Place): Boolean =
        next != null && !endsChapter && Spoken.onPage(next, end, at)

    /** With no motion: how far up the text goes (below 0: down) for the row from `top` to `foot`, in an area `high`; 0: it stays. */
    fun by(top: Float, foot: Float, high: Float): Float {
        if (high <= 0f) return 0f
        // Above what is seen: a sentence back, or the text scrolled on by hand.
        return if (top < -1f || foot > high * STILL_FOOT) top - high * STILL_ROW else 0f
    }

    /**
     * How far the text is behind the voice (below 0: too far up), which has come `along` the row from `top` to `foot`, 0 to 1. As
     * it nears the row's end the next one is due where this one stood, so the text is never behind by a row at once.
     */
    fun ahead(top: Float, foot: Float, along: Float, high: Float): Float {
        if (high <= 0f) return 0f
        val by = top + (foot - top) * along.coerceIn(0f, 1f) - high * ROW
        return if (by > 0f || top < -1f) by else 0f
    }

    /** The text's own pace while it follows: it gathers and loses speed softly, so words read by fits and starts do not show in it. */
    class Drift {
        private var speed = 0f
        private var rest = 0f
        /** Far off: it hurries, till it is slow again near its place. */
        private var hurries = false

        /** Whether it still moves of itself. */
        val moves: Boolean get() = abs(speed) >= SLOWEST

        fun stop() { speed = 0f; rest = 0f; hurries = false }

        /** Whole px to move in the next `s` seconds, the text being `behind` px behind, its rows `row` high. */
        fun step(behind: Float, row: Float, s: Float): Int {
            // Far off (another sentence, or put elsewhere by hand) it is there within a second or so.
            hurries = abs(behind) > 2 * row || hurries && abs(speed) > row / 2
            val w = 2f / if (hurries) SOON_S else SOFT_S
            // A spring that never swings past its place, in steps small enough for it.
            var left = behind
            var t = s.coerceIn(0f, 0.1f)
            while (t > 0f) {
                val dt = minOf(t, 0.008f)
                speed += (w * w * left - 2 * w * speed) * dt
                left -= speed * dt
                rest += speed * dt
                t -= dt
            }
            val px = rest.toInt()
            rest -= px
            return px
        }

        private companion object {
            const val SOFT_S = 1.1f
            const val SOON_S = 0.45f
            /** Px a second: slower is standing still. */
            const val SLOWEST = 2f
        }
    }
}
