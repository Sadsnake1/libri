package libri.app.screens.player

import android.view.Choreographer
import android.view.HapticFeedbackConstants
import libri.app.kit.Tokens
import libri.core.audio.skipRoom
import libri.core.audio.skipTarget
import libri.core.audio.skipWords
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * The player's minus and plus: a tap skips 10 seconds; held, a count runs on, faster the longer it is held, and letting
 * go jumps there. While the game shows, they are its jump; held, one jump after another.
 */
internal class SkipKeys(private val screen: PlayerScreen) {
    private var holdCancel: (() -> Unit)? = null
    private var holding = false
    private var holdDir = 0
    private var countedMs = 0.0
    private var heldS = 0.0
    private var lastFrameNs = 0L
    private var countShownNs = 0L
    private val countFrame = Choreographer.FrameCallback { now -> countOn(now) }

    private fun lengthsNow(): List<Long>? {
        val s = screen.state ?: return null
        return screen.book?.let { screen.lengthsNow(s, it) }
    }

    /** How far the book can go this way across files of known length, so the count and the skip agree. */
    private fun roomMs(dir: Int): Double {
        val s = screen.state ?: return 0.0
        val lengths = lengthsNow() ?: return if (dir < 0) s.positionMs.toDouble() else Double.POSITIVE_INFINITY
        return skipRoom(lengths, s.index, s.positionMs, dir > 0)
    }

    fun skipDown(dir: Int) {
        if (screen.game.open) {
            screen.game.press()
            return
        }
        holding = false
        holdDir = dir
        holdCancel?.invoke()
        Choreographer.getInstance().removeFrameCallback(countFrame)
        holdCancel = screen.app.threads.later(HOLD_MS) {
            if (screen.destroyed) return@later
            // Held: the first second at once, then counting on.
            holding = true
            screen.scrubbing = true
            screen.times.holding = true
            countedMs = min(roomMs(dir), 1000.0)
            heldS = 0.0
            lastFrameNs = System.nanoTime()
            screen.transport.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            showCount()
            Choreographer.getInstance().postFrameCallback(countFrame)
        }
    }

    private fun countOn(now: Long) {
        if (screen.destroyed || !holding) return
        val dt = min(0.1, (now - lastFrameNs) / 1e9)
        lastFrameNs = now
        heldS += dt
        val minutesBefore = floor(countedMs / 60_000).toLong()
        countedMs = min(roomMs(holdDir), countedMs + countRate(heldS) * dt * 1000)
        if (floor(countedMs / 60_000).toLong() > minutesBefore) screen.transport.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        // E-ink: the count is shown once a second, not each frame.
        if (!Tokens.still || now - countShownNs >= 1_000_000_000L) { showCount(); countShownNs = now }
        Choreographer.getInstance().postFrameCallback(countFrame)
    }

    private fun showCount() {
        val seconds = floor(countedMs / 1000).toLong()
        screen.times.hint = skipWords(seconds.toDouble(), holdDir > 0)
        screen.state?.let { previewAt(it.positionMs + holdDir * seconds * 1000) }
    }

    /** The finger is off the button; `skips` false: it slid off, and nothing is skipped. */
    fun skipUp(dir: Int, skips: Boolean) {
        screen.game.release()
        if (screen.game.open) return
        holdCancel?.invoke()
        holdCancel = null
        Choreographer.getInstance().removeFrameCallback(countFrame)
        if (!holding) {
            if (skips) skip(dir * 10_000L)
            return
        }
        holding = false
        screen.scrubbing = false
        screen.times.holding = false
        val seconds = floor(countedMs / 1000).toLong()
        screen.times.hideHint(if (skips) 1200 else 0)
        if (skips && seconds > 0) skip(dir * seconds * 1000) else screen.render()
    }

    /**
     * Within this file by the player's own (freshest) place; into another file where the files' lengths say; with a
     * length not known, as far as the player goes by itself.
     */
    fun skip(ms: Long) {
        val s = screen.state ?: return
        val lengths = lengthsNow()
        val target = lengths?.let { skipTarget(it, s.index, s.positionMs, ms) }
        when {
            screen.standby -> screen.seek(target?.second ?: max(0L, s.positionMs + ms), target?.first ?: s.index)
            target != null && target.first != s.index -> screen.seek(target.second, target.first)
            else -> screen.takeState(screen.audio.skip(ms, screen.book?.tracks?.getOrNull(s.index - 1)?.durationMs ?: -1L))
        }
    }

    /** Where a held key would land, shown before the jump is made. */
    private fun previewAt(positionMs: Long) {
        val current = screen.chapterNow() ?: return
        screen.showPlace((positionMs - current.chapter.startMs).coerceIn(0L, current.lengthMs), current.lengthMs)
    }

    private companion object {
        /** A key held this long starts counting, in ms. */
        const val HOLD_MS = 350L

        /** Seconds of the book counted per second held: 3 at first, growing 1.8 times a second, up to 120. */
        fun countRate(heldS: Double): Double = min(120.0, 3.0 * 1.8.pow(heldS))
    }
}
