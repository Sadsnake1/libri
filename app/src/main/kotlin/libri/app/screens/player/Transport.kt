package libri.app.screens.player

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeProvider
import android.widget.Button
import libri.app.kit.Icon
import libri.app.kit.Strings
import libri.app.kit.Style
import libri.app.kit.Surface
import libri.app.kit.Tokens
import libri.app.kit.libri
import kotlin.math.ceil

/**
 * The player's last row: a round play key in the middle, filled with the ink, over the inner ends of minus and plus
 * either side. A key under the finger sinks. While the game shows, minus and plus carry the jump mark.
 */
internal class Transport(context: Context) : View(context) {
    var onPlay: () -> Unit = {}
    var onSkipDown: (dir: Int) -> Unit = {}
    var onSkipUp: (dir: Int, skips: Boolean) -> Unit = { _, _ -> }
    /** Minus or plus pressed by TalkBack (or a switch). */
    var onSkip: (dir: Int) -> Unit = {}
    var playing = false
        set(value) { if (field != value) { field = value; invalidate(); spoken(KEY_PLAY) } }
    var game = false
        set(value) { if (field != value) { field = value; invalidate(); spoken(KEY_BACK); spoken(KEY_AHEAD) } }
    /** What the finger is on: -1 minus, 1 plus, 2 the play key, 0 nothing. */
    private var down = 0
    private val density = resources.displayMetrics.density
    private val minus = Icon.Minus.drawable(context, 0, 32f)
    private val plus = Icon.Plus.drawable(context, 0, 32f)
    private val jump = Icon.ArrowUp.drawable(context, 0, 34f)
    private val play = Icon.Play.drawable(context, 0, 52f, solid = true)
    private val pause = Icon.Pause.drawable(context, 0, 52f, solid = true)
    private val shade = Paint()

    init {
        isClickable = true
    }

    // Raised as the chapter line's box is, in from the sides as far as that box stands.
    private val lift = Tokens.LIFT_CARD * density
    /** Room at the ends for the keys' shadows, in px. */
    private val edge = ceil(Surface.margin(Tokens.LIFT_KEY_WIDE * density)).toFloat()
    private val playSide get() = minOf(height - 2 * PAD_DP * density, PLAY_DP * density)
    /** Minus's and plus's width, reaching a quarter of the play key's width in under it, in px. */
    private val sideWide get() = width / 2f - edge - playSide / 4

    /** The play key's sides, where the touch cells of minus and plus end, in px. */
    private val playFrom get() = (width - playSide) / 2
    private val playTo get() = (width + playSide) / 2

    private fun keyAt(x: Float, y: Float): Int {
        if (y < 0f || y > height || x < 0f || x > width) return 0
        return when {
            x < playFrom -> -1
            x < playTo -> 2
            else -> 1
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                down = keyAt(event.x, event.y)
                if (down == 0) return false
                performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                if (down == -1 || down == 1) onSkipDown(down)
                invalidate()
            }
            MotionEvent.ACTION_MOVE -> {
                // A finger that slides off lets go of the count and skips nowhere.
                if ((down == -1 || down == 1) && keyAt(event.x, event.y) != down) {
                    val dir = down
                    down = 0
                    invalidate()
                    onSkipUp(dir, false)
                } else if (down == 2 && keyAt(event.x, event.y) != 2) {
                    down = 0
                    invalidate()
                }
            }
            MotionEvent.ACTION_UP -> {
                val was = down
                down = 0
                invalidate()
                when (was) {
                    2 -> { performClick(); onPlay() }
                    -1, 1 -> onSkipUp(was, true)
                }
            }
            MotionEvent.ACTION_CANCEL -> {
                val was = down
                down = 0
                invalidate()
                if (was == -1 || was == 1) onSkipUp(was, false)
            }
        }
        return true
    }

    override fun performClick(): Boolean = super.performClick()

    // ---------- TalkBack: the three keys as buttons of their own ----------

    /** The key TalkBack's focus is on, and the one a finger exploring the screen is over (KEY_*, or NO_KEY). */
    private var spokenFocus = NO_KEY
    private var hovered = NO_KEY
    private val keyBox = Rect()
    private val onScreen = IntArray(2)
    private val access get() = context.getSystemService(AccessibilityManager::class.java)

    private fun keyOf(at: Int): Int = when (at) {
        -1 -> KEY_BACK
        1 -> KEY_AHEAD
        2 -> KEY_PLAY
        else -> NO_KEY
    }

    private fun labelOf(key: Int): String = when (key) {
        KEY_PLAY -> if (playing) Strings.Player.PAUSE else Strings.Player.PLAY
        KEY_BACK -> if (game) Strings.Game.JUMP else Strings.Player.BACK_10_SPOKEN
        else -> if (game) Strings.Game.JUMP else Strings.Player.AHEAD_10_SPOKEN
    }

    private fun boxOf(key: Int, out: Rect) {
        when (key) {
            KEY_BACK -> out.set(0, 0, playFrom.toInt(), height)
            KEY_PLAY -> out.set(playFrom.toInt(), 0, playTo.toInt(), height)
            else -> out.set(playTo.toInt(), 0, width, height)
        }
    }

    private fun press(key: Int) {
        when (key) {
            KEY_PLAY -> onPlay()
            KEY_BACK -> onSkip(-1)
            KEY_AHEAD -> onSkip(1)
        }
        tell(key, AccessibilityEvent.TYPE_VIEW_CLICKED)
    }

    /** A key's name changed (play and pause, the game's jump): TalkBack reads it again. */
    private fun spoken(key: Int) {
        tell(key, AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED, AccessibilityEvent.CONTENT_CHANGE_TYPE_CONTENT_DESCRIPTION)
    }

    private fun tell(key: Int, type: Int, change: Int = 0) {
        val p = parent ?: return
        if (!isAttachedToWindow || access?.isEnabled != true) return
        val e = AccessibilityEvent(type)
        e.packageName = context.packageName
        e.className = Button::class.java.name
        e.contentDescription = labelOf(key)
        e.isEnabled = true
        if (change != 0) e.contentChangeTypes = change
        e.setSource(this, key)
        p.requestSendAccessibilityEvent(this, e)
    }

    private val provider = object : AccessibilityNodeProvider() {
        override fun createAccessibilityNodeInfo(virtualViewId: Int): AccessibilityNodeInfo? {
            val view = this@Transport
            if (virtualViewId == AccessibilityNodeProvider.HOST_VIEW_ID) {
                // The transport itself is not a button: its keys are.
                val info = AccessibilityNodeInfo(view)
                onInitializeAccessibilityNodeInfo(info)
                info.isClickable = false
                info.isFocusable = false
                info.removeAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK)
                info.contentDescription = null
                for (key in KEYS) info.addChild(view, key)
                return info
            }
            if (virtualViewId !in KEYS) return null
            val info = AccessibilityNodeInfo(view, virtualViewId)
            info.setParent(view)
            info.packageName = context.packageName
            info.className = Button::class.java.name
            info.contentDescription = labelOf(virtualViewId)
            info.isEnabled = true
            info.isFocusable = true
            info.isClickable = true
            info.isVisibleToUser = isShown
            info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK)
            if (spokenFocus == virtualViewId) {
                info.isAccessibilityFocused = true
                info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_CLEAR_ACCESSIBILITY_FOCUS)
            } else {
                info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_ACCESSIBILITY_FOCUS)
            }
            boxOf(virtualViewId, keyBox)
            getLocationOnScreen(onScreen)
            keyBox.offset(onScreen[0], onScreen[1])
            info.setBoundsInScreen(keyBox)
            return info
        }

        override fun performAction(virtualViewId: Int, action: Int, arguments: Bundle?): Boolean {
            if (virtualViewId == AccessibilityNodeProvider.HOST_VIEW_ID) return performAccessibilityAction(action, arguments)
            if (virtualViewId !in KEYS) return false
            return when (action) {
                AccessibilityNodeInfo.ACTION_CLICK -> {
                    press(virtualViewId)
                    true
                }
                AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS -> {
                    if (spokenFocus == virtualViewId) return false
                    spokenFocus = virtualViewId
                    invalidate()
                    tell(virtualViewId, AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED)
                    true
                }
                AccessibilityNodeInfo.ACTION_CLEAR_ACCESSIBILITY_FOCUS -> {
                    if (spokenFocus != virtualViewId) return false
                    spokenFocus = NO_KEY
                    invalidate()
                    tell(virtualViewId, AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUS_CLEARED)
                    true
                }
                else -> false
            }
        }
    }

    override fun getAccessibilityNodeProvider(): AccessibilityNodeProvider = provider

    override fun dispatchHoverEvent(event: MotionEvent): Boolean {
        val a = access
        if (a == null || !a.isEnabled || !a.isTouchExplorationEnabled) return super.dispatchHoverEvent(event)
        return when (event.actionMasked) {
            MotionEvent.ACTION_HOVER_ENTER, MotionEvent.ACTION_HOVER_MOVE -> {
                val key = keyOf(keyAt(event.x, event.y))
                hover(key)
                key != NO_KEY || super.dispatchHoverEvent(event)
            }
            MotionEvent.ACTION_HOVER_EXIT -> {
                val was = hovered
                hover(NO_KEY)
                was != NO_KEY || super.dispatchHoverEvent(event)
            }
            else -> super.dispatchHoverEvent(event)
        }
    }

    private fun hover(key: Int) {
        if (hovered == key) return
        val was = hovered
        hovered = key
        if (key != NO_KEY) tell(key, AccessibilityEvent.TYPE_VIEW_HOVER_ENTER)
        if (was != NO_KEY) tell(was, AccessibilityEvent.TYPE_VIEW_HOVER_EXIT)
    }

    internal companion object {
        const val NO_KEY = Int.MIN_VALUE
        const val KEY_BACK = 1
        const val KEY_PLAY = 2
        const val KEY_AHEAD = 3
        val KEYS = intArrayOf(KEY_BACK, KEY_PLAY, KEY_AHEAD)
        /** The play key's side at most, the air over and under it, and the corners, in dp. */
        const val PLAY_DP = 108f
        const val PAD_DP = 10f
        const val CORNER_DP = 8f
        /** Minus's and plus's height, a share of play's side. */
        const val SIDE_TALL = 0.72f
    }

    override fun onDraw(canvas: Canvas) {
        val p = context.libri.palette
        val cy = height / 2f
        val w = width.toFloat()
        val side = playSide
        val sideH = side * SIDE_TALL
        val sideW = sideWide
        val r = CORNER_DP * density * Style.of(p.dark).corners
        val surface = Surface.shared
        surface.draw(canvas, edge, cy - sideH / 2, sideW, sideH, r, lift, if (down == -1) 0f else 1f, p, density)
        surface.draw(canvas, w - edge - sideW, cy - sideH / 2, sideW, sideH, r, lift, if (down == 1) 0f else 1f, p, density)
        val px = (w - side) / 2
        surface.drawRound(canvas, px, cy - side / 2, side, lift, if (down == 2) 0f else 1f, p, density)
        // A press colors nothing: the key sinks under it.
        shade.color = p.ink
        canvas.drawCircle(w / 2f, cy, side / 2, shade)
        // Each sign in the middle of what shows of its key.
        drawSign(canvas, if (game) jump else minus, (edge + playFrom) / 2, cy, p.ink)
        drawSign(canvas, if (game) jump else plus, (playTo + w - edge) / 2, cy, p.ink)
        // The play triangle a little right of the middle, where it looks centered.
        drawSign(canvas, if (playing) pause else play, w / 2f + if (playing) 0f else Tokens.dpf(context, 3f), cy, p.surface)
    }

    private fun drawSign(canvas: Canvas, d: Drawable, x: Float, y: Float, color: Int) {
        d.setTint(color)
        val s = d.bounds.width()
        canvas.save()
        canvas.translate(x - s / 2f, y - s / 2f)
        d.draw(canvas)
        canvas.restore()
    }
}
