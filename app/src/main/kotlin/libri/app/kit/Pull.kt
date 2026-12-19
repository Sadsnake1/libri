package libri.app.kit

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator

/**
 * Pull to refresh. A list pulled down past its top makes room over its first row, where [mark] shows the refresh arrows.
 * Let go past [READY] dp, the arrows spin while [refresh] works, one whole turn at least however quick it is (so a
 * refresh is seen turning), then a line says how it went and the room closes; let go sooner, it closes at once. The list
 * feeds it [drag] (px pulled) and [release]; [shift] moves its rows by the room.
 */
class Pull(
    context: Context,
    private val shift: (Int) -> Unit,
    /** Said under the spinning arrows while the refresh works, or nothing. */
    private val working: String? = null,
    private val refresh: (done: (words: String) -> Unit) -> Unit,
) {
    val mark = PullMark(context)
    private val ready = Tokens.dp(context, READY)
    private val most = Tokens.dp(context, MOST)
    private val hold = Tokens.dp(context, HOLD)
    private var room = 0
    private var busy = false
    private var closing: ValueAnimator? = null
    /** The room's closing after the words say how a refresh went; put off by a new pull begun meanwhile. */
    private var sayingDone: Runnable? = null
    /** When the arrows began to spin, uptime ms. */
    private var spunFrom = 0L

    /** Whether a refresh is under way (the list should not start another). */
    val refreshing: Boolean get() = busy

    /** The finger has pulled `pulled` px down from the top: the room follows it, a little slower, up to [MOST] dp. */
    fun drag(pulled: Float) {
        if (busy) return
        stopSaying()
        closing?.cancel()
        set((pulled * RESIST).toInt().coerceIn(0, most))
        mark.turn = room.toFloat() / ready
    }

    fun release() {
        if (busy) return
        stopSaying()
        if (room < ready) {
            settle(0) {}
            return
        }
        busy = true
        settle(hold) {}
        mark.words = working
        mark.spinning = true
        spunFrom = SystemClock.uptimeMillis()
        // The words come once the arrows have made a whole turn; the room closes SAY_MS after they show.
        refresh { words ->
            val turned = Runnable {
                mark.spinning = false
                mark.words = words
                busy = false
                val close = Runnable { sayingDone = null; settle(0) { mark.words = null } }
                sayingDone = close
                mark.postDelayed(close, Tokens.ms(SAY_MS))
            }
            val left = if (Tokens.calm) 0L else PullMark.SPIN_MS - (SystemClock.uptimeMillis() - spunFrom)
            if (left > 0) mark.postDelayed(turned, left) else turned.run()
        }
    }

    /** A new pull while the words of the last one show: they go, and the room is the finger's again. */
    private fun stopSaying() {
        val close = sayingDone ?: return
        mark.removeCallbacks(close)
        sayingDone = null
        mark.words = null
    }

    private fun set(px: Int) {
        room = px
        mark.room = px
        shift(px)
    }

    private fun settle(to: Int, then: () -> Unit) {
        closing?.cancel()
        if (room == to || Tokens.calm) {
            set(to)
            then()
            return
        }
        val start = room
        closing = ValueAnimator.ofInt(room, to).apply {
            duration = Tokens.ms(Tokens.MOVE)
            interpolator = DecelerateInterpolator()
            // The fraction, a plain float: the animated value would be a boxed number made on every frame.
            addUpdateListener { set(start + Math.round((to - start) * it.animatedFraction)) }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) { if (room == to) then() }
            })
            start()
        }
    }

    private companion object {
        /** Pulled this far (dp of room), a release refreshes. */
        const val READY = 56f
        /** The room grows no further than this. */
        const val MOST = 96f
        /** The room kept open while refreshing and saying how it went. */
        const val HOLD = 64f
        /** The room grows at this share of the finger's travel. */
        const val RESIST = 0.5f
        /** How long the line saying how it went stays before the room closes. */
        const val SAY_MS = 800L
    }
}

/** A scroll view whose pull down at its top goes to [pull]; a drag is taken from a card as soon as it heads down from the top. */
class PullScrollView(context: Context) : PageScrollView(context) {
    var pull: Pull? = null
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var downY = 0f
    private var lastY = 0f
    private var pulled = 0f

    /** With E-ink on, a swipe down on the first page: the refresh, at once, as a pull let go past its mark. */
    override fun swipedDownAtTop(): Boolean {
        val refresh = pull ?: return false
        if (refresh.refreshing) return false
        refresh.drag(Float.MAX_VALUE)
        refresh.release()
        return true
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        if (Tokens.still) return super.onInterceptTouchEvent(ev)
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> { downY = ev.y; lastY = ev.y; pulled = 0f }
            MotionEvent.ACTION_MOVE -> if (pull?.refreshing == false && scrollY == 0 && ev.y - downY > slop) {
                lastY = ev.y
                return true
            }
        }
        return super.onInterceptTouchEvent(ev)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(ev: MotionEvent): Boolean {
        if (Tokens.still) return super.onTouchEvent(ev)
        val refresh = pull ?: return super.onTouchEvent(ev)
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> { downY = ev.y; lastY = ev.y; pulled = 0f }
            MotionEvent.ACTION_MOVE -> {
                val dy = ev.y - lastY
                lastY = ev.y
                if (!refresh.refreshing && (pulled > 0f || (scrollY == 0 && dy > 0f))) {
                    pulled = maxOf(0f, pulled + dy)
                    refresh.drag(pulled)
                    return true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (pulled > 0f) {
                pulled = 0f
                refresh.release()
                return true
            }
        }
        return super.onTouchEvent(ev)
    }
}

/**
 * The refresh arrows and the line under them, drawn in the top [room] px of the view: faint and turning while pulled,
 * spinning while refreshing, then the line alone under the still arrows.
 */
class PullMark(context: Context) : View(context) {
    private val arrows = Icon.Refresh.drawable(context, 0, ICON_DP)
    private val linePaint = textPaint(context, Tokens.SMALL, 500)
    private var angle = 0f
    private var spin: ValueAnimator? = null

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    /** The room the list made, in px: the arrows sit in its middle. */
    var room = 0
        set(value) { field = value; invalidate() }

    /** How far toward a refresh the pull is: 1 at the point a release refreshes. */
    var turn = 0f
        set(value) { field = value; if (spin == null) angle = value.coerceAtMost(1.2f) * 300f; invalidate() }

    var spinning: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            spin?.cancel()
            spin = null
            if (Tokens.calm) { invalidate(); return }
            val from = angle
            val turn = if (value) 360f else 360f * REST_MS / (2f * SPIN_MS)
            spin = if (value) {
                ValueAnimator.ofFloat(0f, 360f).apply {
                    duration = SPIN_MS
                    repeatCount = ValueAnimator.INFINITE
                    interpolator = LinearInterpolator()
                }
            } else {
                // Coming to rest, slowing from the spin's speed: an ease-out starts at twice its average speed, so it
                // turns half the spin's way over its time.
                ValueAnimator.ofFloat(0f, turn).apply {
                    duration = REST_MS
                    interpolator = DecelerateInterpolator()
                }
            }
            spin?.apply {
                addUpdateListener { angle = from + turn * it.animatedFraction; invalidate() }
                start()
            }
            invalidate()
        }

    /** The line saying how the refresh went, or null; it fades in. */
    var words: String? = null
        set(value) {
            if (value != field && value != null) wordsFrom = SystemClock.uptimeMillis()
            field = value
            if (value != null) announceForAccessibility(value)
            invalidate()
        }
    /** Uptime ms. */
    private var wordsFrom = 0L

    override fun onDetachedFromWindow() {
        spin?.cancel()
        spin = null
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        if (room <= 0) return
        val p = context.libri.palette
        val line = words
        val size = Tokens.dp(context, ICON_DP)
        val gap = Tokens.dpf(context, 4f)
        val lineH = if (line != null) linePaint.fontMetrics.let { it.descent - it.ascent } + gap else 0f
        val top = (room - size - lineH) / 2f
        if (top + size < 0) return
        val reached = (if (spinning || line != null) 1f else turn).coerceIn(0f, 1f)
        // Everything fades with the room as it closes, rather than being cut off by it.
        val shown = (room / (size + lineH + 2 * gap)).coerceIn(0f, 1f)
        val cx = width / 2f
        canvas.save()
        canvas.clipRect(0, 0, width, room)
        arrows.setTint(if (reached >= 1f) p.ink else p.muted)
        arrows.alpha = (255 * (0.35f + 0.65f * reached) * shown).toInt()
        canvas.save()
        canvas.rotate(angle, cx, top + size / 2f)
        arrows.setBounds((cx - size / 2f).toInt(), top.toInt(), (cx + size / 2f).toInt(), (top + size).toInt())
        arrows.draw(canvas)
        canvas.restore()
        if (line != null) {
            val fade = if (Tokens.calm) 1f else ((SystemClock.uptimeMillis() - wordsFrom) / WORDS_FADE_MS).coerceIn(0f, 1f)
            linePaint.color = p.muted
            linePaint.alpha = (Color.alpha(p.muted) * fade * shown).toInt()
            if (fade < 1f) postInvalidateOnAnimation()
            canvas.drawText(line, cx - linePaint.measureText(line) / 2f, top + size + gap - linePaint.fontMetrics.ascent, linePaint)
        }
        canvas.restore()
    }

    companion object {
        private const val ICON_DP = 22f
        /** One whole turn of the spinning arrows: the least a refresh shows them turning. */
        const val SPIN_MS = 900L
        /** How long the arrows take to come to rest, and the line to fade in. */
        private const val REST_MS = 450L
        private const val WORDS_FADE_MS = 160f
    }
}
