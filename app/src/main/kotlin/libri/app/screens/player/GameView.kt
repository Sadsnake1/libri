package libri.app.screens.player

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.os.Bundle
import android.provider.Settings
import android.view.Choreographer
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import libri.app.kit.Strings
import libri.app.kit.Style
import libri.app.kit.Tokens
import libri.app.kit.libri
import libri.app.screens.library.CoverFrame
import libri.core.game.FIELD_H
import libri.core.game.Game
import libri.core.game.GamePhase
import libri.core.game.fitField
import libri.core.game.hold as keepJumping
import libri.core.game.newGame
import libri.core.game.scoreOf
import libri.core.game.step
import libri.core.game.tap
import kotlin.math.min
import kotlin.math.roundToInt

/** The game's spoken label: the score, for who cannot see it. */
fun gameLabel(game: Game): String = when (game.phase) {
    GamePhase.READY -> Strings.Game.ready(game.best)
    GamePhase.OVER -> Strings.Game.over(scoreOf(game), game.best)
    else -> Strings.Game.running(scoreOf(game), game.best)
}

/**
 * Run Libri Run over the player's cover, with a small copy of the cover in its top left corner that goes back. The rules
 * are core's, the picture GamePaint's; this runs a frame loop while the game shows and the window is on screen. A run ends
 * on going back or leaving; in the background the picture holds still and the next tap carries on. TalkBack hears the
 * score and has one action, back to the cover. After [hide] it still draws its last picture, so a fade out shows it.
 */
class GameView(context: Context, private val best: () -> Int, private val saveBest: (Int) -> Unit) : View(context) {
    /** The small cover in the top left corner: the book's picture, or the cover made for a book without one. */
    var miniCover: Bitmap? = null
        set(value) {
            field = value
            if (value != null) {
                val side = min(value.width, value.height)
                coverSrc.set((value.width - side) / 2, (value.height - side) / 2, (value.width + side) / 2, (value.height + side) / 2)
            }
            invalidate()
        }
    var onBack: () -> Unit = {}

    val open: Boolean get() = showing

    /** Open with no run begun since. */
    val idle: Boolean get() = game?.phase == GamePhase.READY

    private var showing = false
    private var game: Game? = null

    /** The last picture drawn, kept after hide. */
    private var last: Game? = null

    /** The app went to the background mid-run: the picture holds until the next tap. */
    private var held = false
    /** When the finger that jumps went down, in the frame clock's time; 0 with none down. */
    private var pressedAt = 0L
    private var unit = 1
    private var look = RunLook(ink = Color.BLACK, paper = Color.WHITE, gray = Color.LTGRAY, line = Color.GRAY)
    private var calm = false
    private val painter = GamePaint()

    private val choreographer = Choreographer.getInstance()
    private var looping = false
    private var lastFrameAt = 0L
    private val frame = Choreographer.FrameCallback { now -> onFrame(now) }

    // The small cover: a square ([COVER]) 9 dp in, its touch area 44 dp from 4 dp in.
    private val coverSrc = Rect()
    private val coverBox = RectF()
    private val coverRing = RectF()
    private val coverClip = Path()
    private val coverFill = Paint()
    private val coverPicture = Paint(Paint.FILTER_BITMAP_FLAG)
    private val coverStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val backIn = Tokens.dpf(context, 4f)
    private val backSize = Tokens.dpf(context, Tokens.TOUCH)
    private var backDown = false
    private val backAction = View.generateViewId()

    init {
        contentDescription = Strings.Game.NAME
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
    }

    fun show() {
        if (showing) return
        showing = true
        held = false
        game = newGame(best(), FIELD_H, System.currentTimeMillis().toInt())
        readLook()
        fitCanvas()
        setLabel()
        invalidate()
        startLoop()
    }

    fun hide() {
        if (!showing) return
        showing = false
        val g = game
        if (g != null && g.phase == GamePhase.RUNNING) keepBest(g)
        last = g
        game = null
        held = false
        backDown = false
        release()
        stopLoop()
    }

    /** A finger went down to jump: a tap, and held, he goes on jumping until [release]. */
    fun press() {
        pressedAt = System.nanoTime()
        jump()
    }

    fun release() { pressedAt = 0L }

    /** A tap: starts a run, jumps, starts the next after a hit, or carries on after the app was away. */
    fun jump() {
        val g = game
        if (!showing || g == null) return
        if (held) {
            held = false
            startLoop()
            return
        }
        val next = tap(g)
        game = next
        if (g.phase != GamePhase.RUNNING && next.phase == GamePhase.RUNNING) setLabel()
        startLoop()
    }

    /**
     * The player is covered or the app left: mid-run the picture holds still until the next tap; on the start or game-over
     * panel the loop simply stops, so it does not draw unseen.
     */
    fun hold() {
        if (!showing) return
        if (game?.phase == GamePhase.RUNNING) held = true
        release()
        stopLoop()
    }

    fun destroy() {
        hide()
        last = null
        miniCover = null
    }

    fun repaint() {
        readLook()
        invalidate()
    }

    private fun readLook() {
        val p = context.libri.palette
        val paper = if (p.dark) mix(p.surface, Color.BLACK, 0.82) else mix(p.surface, Color.WHITE, 0.60)
        // The books' gray and their page lines: the paper 17% and 29% of the way to the ink, by day and by night alike.
        look = RunLook(ink = p.ink, paper = paper, gray = mix(p.ink, paper, GRAY_SHARE), line = mix(p.ink, paper, LINE_SHARE))
        // The phone's "remove animations".
        calm = Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
    }

    /** The field as big as the view, a whole number of device pixels to a unit. */
    private fun fitCanvas() {
        if (width == 0 || height == 0) return
        val field = fitField(width, height)
        unit = field.unit
        val g = game
        if (g != null && g.fieldW != field.fieldW) game = g.copy(fieldW = field.fieldW)
    }

    private fun setLabel() {
        val g = game ?: return
        contentDescription = gameLabel(g)
    }

    private fun keepBest(ended: Game) {
        val top = maxOf(ended.best, scoreOf(ended))
        if (top > best()) saveBest(top)
    }

    private fun startLoop() {
        if (looping || !showing || held || !isAttachedToWindow || windowVisibility != VISIBLE) return
        looping = true
        lastFrameAt = 0L
        choreographer.postFrameCallback(frame)
    }

    private fun stopLoop() {
        if (!looping) return
        looping = false
        choreographer.removeFrameCallback(frame)
    }

    private fun onFrame(now: Long) {
        if (!looping) return
        val g = game
        if (!showing || g == null) {
            looping = false
            return
        }
        val dt = if (lastFrameAt != 0L) min(0.05, (now - lastFrameAt) / 1e9) else 0.0
        lastFrameAt = now
        val next = step(if (pressedAt != 0L && now - pressedAt > HOLD_NS) keepJumping(g) else g, dt)
        game = next
        if (g.phase == GamePhase.RUNNING && next.phase == GamePhase.OVER) {
            keepBest(next)
            setLabel()
        }
        invalidate()
        choreographer.postFrameCallback(frame)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        fitCanvas()
        invalidate()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        startLoop()
    }

    override fun onDetachedFromWindow() {
        stopLoop()
        super.onDetachedFromWindow()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility != VISIBLE) {
            hold()
            stopLoop()
        } else if (showing) {
            readLook()
            startLoop()
            invalidate()
        }
    }

    override fun onDraw(canvas: Canvas) {
        val g = game ?: last ?: return
        if (width == 0 || height == 0) return
        painter.paintRunLibriRun(canvas, g, look, unit, width, height, calm)
        drawMiniCover(canvas)
        val p = context.libri.palette
        val d = resources.displayMetrics.density
        frameBox.set(0f, 0f, width.toFloat(), height.toFloat())
        CoverFrame.outline(canvas, frameBox, CoverFrame.cornerOf(width.toFloat(), d) * Style.of(p.dark).corners, p, d, framePaint)
    }
    private val frameBox = RectF()
    private val framePaint = Paint(Paint.ANTI_ALIAS_FLAG)

    /** The way back: a small copy of the cover in a thin ink outline (by night a faint white one). */
    private fun drawMiniCover(canvas: Canvas) {
        val p = context.libri.palette
        val side = Tokens.dpf(context, COVER)
        val at = backIn + (backSize - side) / 2
        val radius = Tokens.dpf(context, Tokens.COVER) * Style.of(p.dark).corners
        coverBox.set(at, at, at + side, at + side)
        coverClip.reset()
        coverClip.addRoundRect(coverBox, radius, radius, Path.Direction.CW)
        canvas.save()
        canvas.clipPath(coverClip)
        coverFill.color = p.surface
        canvas.drawRect(coverBox, coverFill)
        val bitmap = miniCover
        if (bitmap != null && !bitmap.isRecycled) canvas.drawBitmap(bitmap, coverSrc, coverBox, coverPicture)
        canvas.restore()
        // Inside the edge: 1.5 dp of ink; by night 1 dp of white at 14%.
        val ring = Tokens.dpf(context, if (p.dark) 1f else 1.5f)
        coverStroke.strokeWidth = ring
        coverStroke.color = if (p.dark) NIGHT_RING else p.ink
        coverRing.set(coverBox.left + ring / 2, coverBox.top + ring / 2, coverBox.right - ring / 2, coverBox.bottom - ring / 2)
        val ringRadius = maxOf(0f, radius - ring / 2)
        canvas.drawRoundRect(coverRing, ringRadius, ringRadius, coverStroke)
    }

    private fun inBack(x: Float, y: Float): Boolean = x >= backIn && x < backIn + backSize && y >= backIn && y < backIn + backSize

    // A jump on the first finger's way down; the small cover acts on the way up, as a button. While the game is not open,
    // touches go through to the cover under it.
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!showing) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                // A mouse: its main button only.
                if (event.getToolType(0) == MotionEvent.TOOL_TYPE_MOUSE && (event.buttonState and MotionEvent.BUTTON_PRIMARY) == 0) return false
                // Nothing scrolls or zooms under the game.
                parent?.requestDisallowInterceptTouchEvent(true)
                backDown = inBack(event.x, event.y)
                if (!backDown) press()
            }
            MotionEvent.ACTION_UP -> {
                val back = backDown && inBack(event.x, event.y)
                backDown = false
                release()
                if (back) onBack()
            }
            MotionEvent.ACTION_CANCEL -> { backDown = false; release() }
        }
        return true
    }

    override fun getAccessibilityClassName(): CharSequence = "android.widget.ImageView"

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        if (showing) info.addAction(AccessibilityNodeInfo.AccessibilityAction(backAction, Strings.Game.BACK))
    }

    override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean {
        if (action == backAction && showing) {
            onBack()
            return true
        }
        return super.performAccessibilityAction(action, arguments)
    }

    companion object {
        /** The small cover's side, dp. */
        const val COVER = 34f

        /** The small cover's outline by night: white at 14%. */
        private val NIGHT_RING = Color.argb(36, 255, 255, 255)

        /** From here a press is held, not a tap: less than a jump takes, so the next follows the first. */
        private const val HOLD_NS = 250_000_000L

        /** The ink's share in the books' gray and in their faint page lines. */
        private const val GRAY_SHARE = 0.17
        private const val LINE_SHARE = 0.29

        /** `share` of `a`, the rest `b`, each channel rounded. */
        private fun mix(a: Int, b: Int, share: Double): Int = Color.rgb(
            (Color.red(a) * share + Color.red(b) * (1 - share)).roundToInt(),
            (Color.green(a) * share + Color.green(b) * (1 - share)).roundToInt(),
            (Color.blue(a) * share + Color.blue(b) * (1 - share)).roundToInt(),
        )
    }
}
