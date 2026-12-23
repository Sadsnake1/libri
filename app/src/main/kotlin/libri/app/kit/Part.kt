package libri.app.kit

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max

/**
 * The room a raised part keeps round its shape for its shadows, inside its own bounds, so its layer holds its shadow. A
 * screen places a part by its shape: the part grows a fixed size it is given by its room on every side and pulls its
 * margins in by the same.
 *
 * Place a part with leftMargin and rightMargin, never marginStart or marginEnd: those replace left and right at layout
 * and the pull is lost.
 */
class Room(val px: Int) {
    /** The values this room last wrote (width, height, then the four margins), so a second pass does not grow them twice. */
    private var wrote: IntArray? = null

    fun grow(lp: ViewGroup.LayoutParams) {
        val w = wrote
        if (lp.width > 0 && (w == null || lp.width != w[0])) lp.width += 2 * px
        if (lp.height > 0 && (w == null || lp.height != w[1])) lp.height += 2 * px
        if (lp is ViewGroup.MarginLayoutParams) {
            if (w == null || lp.leftMargin != w[2]) lp.leftMargin -= px
            if (w == null || lp.topMargin != w[3]) lp.topMargin -= px
            if (w == null || lp.rightMargin != w[4]) lp.rightMargin -= px
            if (w == null || lp.bottomMargin != w[5]) lp.bottomMargin -= px
            wrote = intArrayOf(lp.width, lp.height, lp.leftMargin, lp.topMargin, lp.rightMargin, lp.bottomMargin)
        } else {
            wrote = intArrayOf(lp.width, lp.height, 0, 0, 0, 0)
        }
    }
}

/** A frame that scrolls or pages its own children: it keeps its clip, so what scrolls out of it is not drawn over its neighbors. */
interface ClipFrame

/**
 * A holder that keeps room for its part's shadow past its own bounds and must not cut it (a card sheet's scroll): the
 * shadow is let draw there, and freeShadows stops at it without clipping it.
 */
interface ShadowHolder

/**
 * Lets a part's shadow draw past the holders it sits in: every holder up to the first frame that scrolls or pages stops
 * clipping; that frame keeps its clip, so rows never draw over a sheet's title or a screen's bars.
 */
fun freeShadows(view: View) {
    var p = view.parent
    var steps = 0
    while (p is ViewGroup && steps < 8) {
        if (p is ShadowHolder) break
        if (isScrollFrame(p)) { clipToOwnBounds(p); break }
        if (p.id == android.R.id.content) break
        if (p.clipChildren) p.clipChildren = false
        if (p.clipToPadding) p.clipToPadding = false
        // A scrolling frame beside the part, in the holder just freed, keeps its rows inside itself all the same.
        for (i in 0 until p.childCount) p.getChildAt(i).let { if (isScrollFrame(it)) clipToOwnBounds(it) }
        p = p.parent
        steps++
    }
}

private fun isScrollFrame(v: View): Boolean = v is ClipFrame || v is ScrollView || v is HorizontalScrollView

/**
 * A scrolling frame clips what it holds to its own bounds, whatever its holder allows: with no padding Android leaves
 * that to the holder, which freeShadows may have freed.
 */
fun clipToOwnBounds(view: View) {
    if (view.clipToOutline && view.outlineProvider === ViewOutlineProvider.BOUNDS) return
    view.outlineProvider = ViewOutlineProvider.BOUNDS
    view.clipToOutline = true
}

/**
 * What every raised or pressed kit control shares:
 * - its shape, painted by Surface inside its [room], raised, or pressed in ([sunk]) when it is on or current;
 * - the press: on finger-down it sinks within a frame, shrinks to Tokens.PRESS_SCALE and its content moves 1 dp
 *   ([push]); on finger-up the action runs at once and it springs back; a light haptic tick on every press;
 * - a layer of its own, so a press repaints this part alone;
 * - a tap only inside its shape (grown to the 44 dp touch size), so overlapping neighbors each get their own;
 * - to TalkBack, a button ([role]) whose double tap does what a tap does.
 */
abstract class Part(context: Context, liftDp: Float, private val raisable: Boolean = true) : View(context) {
    protected val density: Float = resources.displayMetrics.density
    /** How far the shape stands out when raised, in px. */
    var lift: Float = liftDp * density
        protected set
    /** The room round the shape, in px: the shadow's for a part that can be raised, the lip's for one always pressed in. */
    val room: Int = if (raisable) ceil(Surface.margin(liftDp * density)).toInt() else ceil(2 * density).toInt()
    private val rooms = Room(room)

    protected val shape = RectF()

    protected open val corner: Float get() = shape.height() / 2

    /** Whether the part paints its own shape (a bare icon, or a row inside a panel at rest, does not). */
    protected open val paintsShape: Boolean get() = true

    /** The depth it rests at when not [sunk]: raised, or level for a row inside a panel (it shows only when pressed). */
    protected open val restUp: Float get() = 1f

    /** In a bar or a box with Style.flatKeys: a flat cell washed while on, no shape of its own. Set by its holder. */
    var inBox: Boolean = false
        set(value) { if (field != value) { field = value; invalidate() } }

    /** A flat cell washes while [sunk] (a key that is on); a part always sunk (the count well) does not. */
    protected open val washWhenSunk: Boolean get() = true

    var sunk: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            if (touching) return
            if (isAttachedToWindow) settle(Tokens.RELEASE) else jump()
        }

    private var tap: (() -> Unit)? = null
    private var hold: (() -> Unit)? = null
    private var touching = false
    private var held = false
    private var downX = 0f
    private var downY = 0f
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private val longPress = Runnable {
        if (touching) {
            held = true
            release()
            performLongClick()
        }
    }

    // The motion: depth (+1 raised, -1 pressed in) and push (0 at rest, 1 under the finger) run together from a start to an
    // end over a time, eased in or springing back.
    private var depthFrom = 1f
    private var depthTo = 1f
    private var pushFrom = 0f
    private var pushTo = 0f
    private var start = 0L
    private var length = 0L
    private var springing = false
    protected var depth = 1f
        private set
    /** How far the finger pushes it now, 0 to 1 (a little below 0 as it springs back): content moves and the part shrinks by it. */
    protected var push = 0f
        private set

    init {
        setLayerType(LAYER_TYPE_HARDWARE, null)
    }

    override fun setLayoutParams(params: ViewGroup.LayoutParams) {
        rooms.grow(params)
        super.setLayoutParams(params)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        freeShadows(this)
    }

    /** What the control is to TalkBack. */
    protected open val role: String get() = ROLE_BUTTON

    override fun getAccessibilityClassName(): CharSequence = role

    fun onTap(action: () -> Unit) { tap = action; isClickable = true }
    fun onHold(action: () -> Unit) { hold = action; isLongClickable = true }

    protected val isPressedNow: Boolean get() = touching

    /** The part's size from its shape's: the room added on every side, then as the parent allows. */
    protected fun measureShape(shapeW: Int, shapeH: Int, widthSpec: Int, heightSpec: Int) {
        setMeasuredDimension(resolveSize(shapeW + 2 * room, widthSpec), resolveSize(shapeH + 2 * room, heightSpec))
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        shape.set(room.toFloat(), room.toFloat(), (w - room).toFloat(), (h - room).toFloat())
    }

    /** Whether a finger at x, y is on the shape, the shape grown to the touch size where it is smaller. */
    protected fun onShape(x: Float, y: Float): Boolean {
        val touch = Tokens.TOUCH * density
        val gx = max(0f, (touch - shape.width()) / 2)
        val gy = max(0f, (touch - shape.height()) / 2)
        return x >= shape.left - gx && x <= shape.right + gx && y >= shape.top - gy && y <= shape.bottom + gy
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isEnabled) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (!onShape(event.x, event.y)) return false
                touching = true
                held = false
                downX = event.x
                downY = event.y
                performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                down(event.eventTime)
                if (hold != null) postDelayed(longPress, Tokens.LONG_PRESS)
                pressStarted()
            }
            MotionEvent.ACTION_MOVE -> if (touching && (abs(event.x - downX) > slop || abs(event.y - downY) > slop)) {
                removeCallbacks(longPress)
                release()
                pressEnded(false)
            }
            MotionEvent.ACTION_UP -> {
                val was = touching && !held
                removeCallbacks(longPress)
                if (touching) release()
                pressEnded(was)
                if (was) performClick()
            }
            MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(longPress)
                if (touching) release()
                pressEnded(false)
            }
        }
        return true
    }

    /** For a part that does more while held (a stepper's key): the finger went down. */
    protected open fun pressStarted() {}
    /** The finger left; `tapped` when it lifted on the part without a long press. */
    protected open fun pressEnded(tapped: Boolean) {}

    /** Sinks: from where it is to pressed in, eased out, a third of the way shown in the first frame. */
    private fun down(at: Long) {
        depthFrom = depth; pushFrom = push
        depthTo = -1f; pushTo = 1f
        springing = false
        length = if (still()) 0L else Tokens.PRESS
        start = at - length / 3
        invalidate()
    }

    private fun release() {
        touching = false
        settle(Tokens.RELEASE)
    }

    private fun settle(ms: Long) {
        depthFrom = depth; pushFrom = push
        depthTo = if (sunk) -1f else restUp; pushTo = 0f
        springing = true
        length = if (still()) 0L else ms
        start = SystemClock.uptimeMillis()
        invalidate()
    }

    /** Sinks and comes back at once, no ease and no spring (a book's cover). */
    protected open val instant: Boolean get() = false

    private fun still(): Boolean = Tokens.calm || instant

    /** True while the motion still runs. */
    private fun step(): Boolean {
        val now = SystemClock.uptimeMillis()
        val t = if (length <= 0L) 1f else ((now - start).toFloat() / length).coerceIn(0f, 1f)
        val k = if (springing) SPRING.getInterpolation(t) else EASE.getInterpolation(t)
        depth = depthFrom + (depthTo - depthFrom) * k
        push = pushFrom + (pushTo - pushFrom) * k
        return t < 1f
    }

    /** Shows the rest state at once (a theme change, a part made already chosen). */
    protected fun jump() {
        depth = if (sunk) -1f else restUp
        push = 0f
        length = 0L
        depthFrom = depth; depthTo = depth; pushFrom = 0f; pushTo = 0f
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val moving = step()
        val p = context.libri.palette
        val scale = 1f - (1f - Tokens.PRESS_SCALE) * push
        canvas.save()
        if (scale != 1f) canvas.scale(scale, scale, shape.centerX(), shape.centerY())
        if (paintsShape) {
            if (inBox && Style.of(p.dark).flatKeys) {
                // Washed while on only: a press colors nothing, it shrinks and nudges as everywhere.
                if (sunk && washWhenSunk) Surface.shared.wash(canvas, shape.left, shape.top, shape.right, shape.bottom, corner, p.ink, 1f, p)
                if (sunk && washWhenSunk && Tokens.still) frame(canvas, p)
            } else drawShape(canvas, p)
        }
        val shift = density * push.coerceAtLeast(0f)
        canvas.translate(shift, shift)
        drawContent(canvas, p)
        canvas.restore()
        if (moving) postInvalidateOnAnimation()
    }

    /** Round a key that is on, with E-ink on: a panel's quick drawing drops a faint wash. */
    private fun frame(canvas: Canvas, p: Palette) {
        val half = FRAME * density / 2
        FRAME_PAINT.color = p.ink
        FRAME_PAINT.strokeWidth = 2 * half
        canvas.drawRoundRect(shape.left + half, shape.top + half, shape.right - half, shape.bottom - half, corner - half, corner - half, FRAME_PAINT)
    }

    /** Pressed in because it is on: it rests raised and sinks for its state (not always pressed in, not resting level). */
    private val sunkForState: Boolean get() = sunk && raisable && restUp > 0f && washWhenSunk

    /** The shape at its depth now; one on for its state also gets the inset box in a look of boxes (Chosen). */
    protected open fun drawShape(canvas: Canvas, p: Palette) {
        val d = if (isEnabled) depth else depth * 0.4f
        Surface.shared.draw(canvas, shape.left, shape.top, shape.width(), shape.height(), corner, lift, d, p, density)
        if (sunkForState && isEnabled) Chosen.box(canvas, shape.left, shape.top, shape.width(), shape.height(), corner, p, density)
    }

    /** What sits on the shape: an icon, words, a lamp. The canvas is already moved by the push. */
    protected abstract fun drawContent(canvas: Canvas, p: Palette)

    /** A finger's tap and TalkBack's double tap alike. */
    override fun performClick(): Boolean {
        val handled = super.performClick()
        val action = tap ?: return handled
        action()
        return true
    }

    /** A finger held and TalkBack's double tap held alike. */
    override fun performLongClick(): Boolean {
        val action = hold ?: return super.performLongClick()
        super.performLongClick()
        action()
        return true
    }

    override fun setEnabled(enabled: Boolean) {
        super.setEnabled(enabled)
        invalidate()
    }

    companion object {
        const val ROLE_BUTTON = "android.widget.Button"
        const val ROLE_CHECKBOX = "android.widget.CheckBox"
        const val ROLE_SWITCH = "android.widget.Switch"
        const val ROLE_RADIO = "android.widget.RadioButton"
        const val ROLE_TEXT = "android.widget.TextView"
        /** In dp. */
        private const val FRAME = 2f
        private val FRAME_PAINT = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val EASE = DecelerateInterpolator(1.5f)
        private val SPRING = OvershootInterpolator(Tokens.SPRING)
    }
}

/** A raised panel that holds other views (a card, a group of rows, a menu); its own padding is added inside its [room]. */
open class Panel(context: Context, liftDp: Float = Tokens.LIFT_CARD, cornerDp: Float = Tokens.CARD) : LinearLayout(context) {
    private val density = resources.displayMetrics.density
    private val lift = liftDp * density
    val room: Int = ceil(Surface.margin(lift)).toInt()
    private val rooms = Room(room)
    var corner: Float = cornerDp * density
        set(value) { field = value; invalidate() }
    /** +1 raised (a card), -1 pressed in (a well that holds things), 0 level. */
    var depth: Float = 1f
        set(value) { field = value; invalidate() }
    /** It stands over the book's page: no light shadow round it ([Palette.overPage]). */
    var overPage: Boolean = false
        set(value) { field = value; invalidate() }

    init {
        orientation = VERTICAL
        setWillNotDraw(false)
        setLayerType(LAYER_TYPE_HARDWARE, null)
        clipChildren = false
        clipToPadding = false
        super.setPadding(room, room, room, room)
    }

    override fun setPadding(left: Int, top: Int, right: Int, bottom: Int) {
        super.setPadding(left + room, top + room, right + room, bottom + room)
    }

    override fun setLayoutParams(params: ViewGroup.LayoutParams) {
        rooms.grow(params)
        super.setLayoutParams(params)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        freeShadows(this)
    }

    override fun onDraw(canvas: Canvas) {
        val r = room.toFloat()
        val p = context.libri.palette
        Surface.shared.draw(canvas, r, r, width - 2 * r, height - 2 * r, corner, lift, depth, if (overPage) p.overPage else p, density)
    }
}
