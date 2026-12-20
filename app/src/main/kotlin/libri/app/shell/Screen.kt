package libri.app.shell

import android.annotation.SuppressLint
import android.content.Context
import android.view.Gravity
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import kotlin.math.abs
import libri.app.kit.Grain
import libri.app.kit.PageScrollView
import libri.app.kit.ShadowHolder
import libri.app.kit.Strings
import libri.app.kit.Tokens
import libri.app.kit.Widest

/**
 * One full screen of the app: a plain object that makes its view once and is told when it is shown and hidden. No
 * fragments and no XML layouts: views are built in Kotlin from the kit.
 */
abstract class Screen {
    lateinit var host: MainActivity

    /** Null before it is first shown. */
    var view: View? = null
        internal set

    /** A book's screen: its page has its own paper, so no grain over it, and the night light warms it as nothing else. */
    open val ownPaper: Boolean get() = false

    /**
     * A book's screen comes on with no fade: it covers its page in the paper's color until inked, which a fade would delay.
     * The player opens the same way, so a book and an audiobook open alike.
     */
    open val arrivesAtOnce: Boolean get() = false

    /** Builds the screen's view. Called once, just before it is first shown. */
    abstract fun create(context: Context): View

    /** It is now the screen on top and visible. Start what only a visible screen needs (listeners, a timer). */
    open fun onShow() {}

    /** It is covered or leaving. Stop what [onShow] started and save what must not be lost. */
    open fun onHide() {}

    /** The app left the foreground: the last moment to save the reading position. */
    open fun onPause() {}

    /** The window's safe area changed (status bar, cutout, navigation strip, a keyboard). In px. */
    open fun onInsets(top: Int, bottom: Int, left: Int, right: Int) {}

    /** A theme or the phone's dark setting changed: repaint from the palette. */
    open fun onPalette() {}

    /** The settings changed under it (the colors put back by the reset key): a screen that shows them takes them again. */
    open fun onSettingsChanged() {}

    /** Where a docked card (MainActivity.dock) stands on this screen; null for the middle of the screen. */
    open fun dockArea(): View? = null

    /** Whether the docked card stands at [area]'s foot, inside it, rather than across its middle (the player's cover). */
    open fun dockAtFoot(area: View): Boolean = false

    /** The window has the focus again: Android showed its bars meanwhile, and a screen that hides them hides them again. */
    open fun onFocusBack() {}

    /** Back was pressed or swiped. True when the screen used it (closed a bar, left selection). */
    open fun onBack(): Boolean = false

    /** Removed for good: let go of bitmaps, close files. */
    open fun onDestroy() {}

    /**
     * Gives back, when the screen is removed for good, what it took from something that outlives it (a listener given to
     * App). An undo given after the screen has gone (an opening that ended late) is run at once. Main thread.
     */
    fun untilDestroyed(undo: () -> Unit) {
        if (undone) undo() else undos += undo
    }

    private val undos = ArrayList<() -> Unit>()
    private var undone = false

    /** The screen is removed for good: its own [onDestroy], then every undo it left with [untilDestroyed], the last first. */
    internal fun destroy() {
        try {
            onDestroy()
        } finally {
            undone = true
            for (undo in undos.asReversed()) undo()
            undos.clear()
        }
    }
}

/** The stack of screens. The one on top is shown; the others keep their views and state. */
class Screens(private val host: MainActivity, private val frame: FrameLayout) {
    private val stack = ArrayList<Screen>()

    val top: Screen get() = stack.last()
    val depth: Int get() = stack.size

    /** Shows a screen over the current one, with the app's one transition. */
    fun push(screen: Screen) {
        finishMoving()
        val below = stack.lastOrNull()
        val view = place(screen)
        Timings.onScreen(screen)
        if (below == null) {
            screen.onShow()
            return
        }
        below.onHide()
        if (screen.arrivesAtOnce) {
            below.view?.visibility = View.INVISIBLE
            screen.onShow()
            return
        }
        // The new screen comes in from a little to the right and fades in over the one below, which stays put.
        view.alpha = 0f
        view.translationX = Tokens.dpf(host, 24f)
        // A layer for the fade: the screen drawn once into it, then only the picture faded, not every view of it each frame.
        view.animate().alpha(1f).translationX(0f).setDuration(Tokens.ms(Tokens.MOVE)).setInterpolator(DecelerateInterpolator()).withLayer()
            .withEndAction { if (stack.lastOrNull() === screen) below.view?.visibility = View.INVISIBLE }
        screen.onShow()
    }

    /** Leaves the top screen. False when it is the last one (the activity then goes to the background). */
    fun pop(): Boolean {
        if (stack.size <= 1) return false
        finishMoving()
        val leaving = stack.removeAt(stack.size - 1)
        val shown = stack.last()
        Timings.onScreen(shown)
        leaving.onHide()
        shown.view?.visibility = View.VISIBLE
        host.sendInsets(shown)
        host.paintNightLight()
        shown.onShow()
        val view = leaving.view
        if (view == null) {
            leaving.destroy()
            return true
        }
        view.animate().alpha(0f).translationX(Tokens.dpf(host, 24f)).setDuration(Tokens.ms(Tokens.MOVE)).setInterpolator(DecelerateInterpolator()).withLayer()
            .withEndAction {
                frame.removeView(view)
                leaving.destroy()
            }
        return true
    }

    /** Back: first an open sheet, then the top screen's own [Screen.onBack], then [pop]. */
    fun back(): Boolean {
        val sheet = host.sheets.open
        if (sheet != null) {
            if (!sheet.onBack()) host.sheets.close()
            return true
        }
        if (stack.isEmpty()) return false
        if (top.onBack()) return true
        return pop()
    }

    /** Every screen, bottom to top (a theme change repaints them all). */
    fun all(): List<Screen> = stack.toList()

    /** Makes the screen's view and puts it on top of the stack and the frame. */
    private fun place(screen: Screen): View {
        screen.host = host
        val view = screen.create(host)
        screen.view = view
        Grain.over(view, host.app.palette, screen.ownPaper)
        stack += screen
        frame.addView(view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        host.sendInsets(screen)
        host.paintNightLight()
        return view
    }

    /** A change while one is still moving jumps it to its end first: transitions never pile up. */
    private fun finishMoving() {
        for (s in stack) s.view?.animate()?.cancel()
        for (s in stack) s.view?.let { it.alpha = 1f; it.translationX = 0f }
        for (i in 0 until stack.size - 1) stack[i].view?.visibility = View.INVISIBLE
    }
}

/** A panel that rises from the bottom edge (or with [drawer], comes in from the left); one is open at a time. */
abstract class Sheet {
    lateinit var host: MainActivity
    abstract fun create(context: Context): View

    /** True for sheets that leave the page behind them readable (reading settings): no veil, so the reader sees the change. */
    open val clear: Boolean get() = false
    /** True for the drawer: from the left edge, the screen's whole height. */
    open val drawer: Boolean get() = false
    /** True for a small card in the middle of the screen, over the page (the margins): it fades in, and is not slid away. */
    open val card: Boolean get() = false
    open fun onShow() {}
    open fun onClose() {}
    /** Libri leaves the screen with this sheet open: what closing would save is saved now (the app may not come back). */
    open fun onPause() {}
    /** Back while the sheet is open: true when the sheet took it itself (a page of it back to its first); else it closes. */
    open fun onBack(): Boolean = false
    /** The settings changed while it is open, from outside it (the key that puts unreadable colors back): shown afresh. */
    open fun onSettingsChanged() {}
}

/** The open sheet, over a flat dim; it leaves on back, a tap on the dim, or slid away (SlideAway). */
class Sheets(private val host: MainActivity, private val layer: FrameLayout) {
    private var current: Sheet? = null
    private var veil: View? = null
    private var panel: View? = null
    /** What holds the panel and lets it be slid away; it is what the layer holds. */
    private var holder: View? = null

    val open: Sheet? get() = current

    /** The open sheet's view, or null: what a page key turns first with E-ink on. */
    val openView: View? get() = holder

    /** The open sheet's own panel, or null: where it stands on the screen. */
    val openPanel: View? get() = panel

    /** The keyboard's height over Android's strip, in px (0 when down): sheets stand on it, the screens never move. */
    fun keyboard(px: Int) {
        if (layer.paddingBottom != px) layer.setPadding(0, 0, 0, px)
    }

    fun show(sheet: Sheet) {
        if (current != null) closeNow()
        sheet.host = host
        val palette = host.app.palette
        val v = object : View(host) {
            override fun onTouchEvent(event: MotionEvent): Boolean {
                if (event.actionMasked == MotionEvent.ACTION_UP) performClick()
                return true
            }

            // A lift closes the sheet as TalkBack's double tap does: both through the click below.
            override fun performClick(): Boolean = super.performClick()
        }
        v.setBackgroundColor(if (sheet.clear) 0 else palette.dim)
        // To TalkBack the dim is a key that closes the sheet, and the covered screen is out of reach while it is open.
        v.contentDescription = Strings.Reader.CLOSE_SHEET
        v.setOnClickListener { close() }
        host.screenFrame.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        layer.addView(v, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        val p = sheet.create(host)
        // A drawer runs the screen's whole height, under Android's keys too; its panel keeps its own parts clear of them.
        val params = if (sheet.drawer) FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.START)
        else if (sheet.card) FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER).apply {
            topMargin = host.topInset(); bottomMargin = host.bottomInset()
        }
        // A sheet rises no higher than the status bar's foot, however little room the keyboard leaves it.
        else FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM).apply { topMargin = host.topInset() }
        // In landscape Android's buttons and a cutout stand at a side: nothing runs under them.
        params.leftMargin += host.leftInset()
        params.rightMargin += host.rightInset()
        // E-ink draws no dim; a tap on it still closes the sheet.
        val slide = SlideAway(host, sheet.drawer, moved = { gone -> v.alpha = if (Tokens.still) 0f else 1f - gone }, away = { if (current === sheet) close() })
        slide.slides = !sheet.card
        // A card's shadow lies in its room past the scroll that holds it: neither the holder nor the layer cuts it off.
        if (sheet.card) { slide.clipChildren = false; layer.clipChildren = false }
        // A sheet keeps to its widest, centered; a card taller than the screen scrolls; a drawer is its own width.
        // The card's scroll is a ShadowHolder: the card's shadow, in its room past the scroll's bounds, is not cut there.
        val shown = if (sheet.drawer) p else if (!sheet.card) Widest(host, p, Tokens.SHEET_WIDEST) else object : PageScrollView(host), ShadowHolder {}.apply {
            // With E-ink on, a card taller than the screen turns by the page, its place in its corner.
            cornerMark = true
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            clipChildren = false
            clipToPadding = false
            // Through a plain frame: the card pulls its margins in by its shadow room, and straight in the scroll it would
            // be counted whole, so a card that fits would still scroll by that room and hide its head.
            addView(FrameLayout(host).apply {
                clipChildren = false
                clipToPadding = false
                addView(p, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        slide.addView(shown, if (sheet.drawer) FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT)
            else FrameLayout.LayoutParams(if (sheet.card) ViewGroup.LayoutParams.WRAP_CONTENT else ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        layer.addView(slide, params)
        current = sheet
        veil = v
        panel = p
        holder = slide
        v.alpha = 0f
        v.animate().alpha(if (Tokens.still) 0f else 1f).setDuration(Tokens.ms(Tokens.MOVE))
        if (sheet.card) {
            p.alpha = 0f
            p.scaleX = 0.96f
            p.scaleY = 0.96f
            p.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(Tokens.ms(Tokens.MOVE)).setInterpolator(DecelerateInterpolator()).withLayer()
        } else if (sheet.drawer) {
            // Parked out of sight until it is measured: the layer's width is more than any drawer's.
            p.translationX = -maxOf(layer.width.toFloat(), Tokens.dpf(host, 400f))
            p.post {
                p.translationX = -p.width.toFloat()
                p.animate().translationX(0f).setDuration(Tokens.ms(Tokens.MOVE)).setInterpolator(DecelerateInterpolator())
            }
        } else {
            // Parked out of sight until measured, by the layer's height: a sheet taller than 400 dp would show for a frame.
            p.translationY = maxOf(layer.height.toFloat(), Tokens.dpf(host, 400f))
            p.post {
                p.translationY = p.height.toFloat()
                p.animate().translationY(0f).setDuration(Tokens.ms(Tokens.MOVE)).setInterpolator(DecelerateInterpolator())
            }
        }
        sheet.onShow()
    }

    fun close() {
        val sheet = current ?: return
        val v = veil
        val p = panel
        val h = holder
        current = null
        veil = null
        panel = null
        holder = null
        host.screenFrame.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
        sheet.onClose()
        (h as? SlideAway)?.slides = false
        v?.animate()?.alpha(0f)?.setDuration(Tokens.ms(Tokens.MOVE))?.withEndAction { layer.removeView(v) }
        if (sheet.card) p?.animate()?.alpha(0f)?.setDuration(Tokens.ms(Tokens.MOVE))?.withLayer()?.withEndAction { layer.removeView(h) }
        else if (sheet.drawer) p?.animate()?.translationX(-p.width.toFloat())?.setDuration(Tokens.ms(Tokens.MOVE))?.withEndAction { layer.removeView(h) }
        else p?.animate()?.translationY(p.height.toFloat())?.setDuration(Tokens.ms(Tokens.MOVE))?.withEndAction { layer.removeView(h) }
    }

    /** Closes with no transition (another sheet takes its place). */
    private fun closeNow() {
        val sheet = current ?: return
        current = null
        host.screenFrame.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
        sheet.onClose()
        veil?.let { layer.removeView(it) }
        holder?.let { layer.removeView(it) }
        veil = null
        panel = null
        holder = null
    }
}

/**
 * Holds an open sheet and lets it be slid away (a drawer to the left): a drag carries it unless what is under the finger
 * can still scroll back; let go past a quarter of the way, or flung, it closes, else it springs back. A part that takes
 * its own drags (a wheel, a slider) claims them first. With E-ink on the drag moves nothing: the lift alone decides, by
 * the same distance and speed, and the sheet either closes or was never moved.
 */
private class SlideAway(context: Context, private val sideways: Boolean, private val moved: (gone: Float) -> Unit, private val away: () -> Unit) : FrameLayout(context) {
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private val fling = ViewConfiguration.get(context).scaledMinimumFlingVelocity * 4
    private var downX = 0f
    private var downY = 0f
    private var startAlong = 0f
    private var dragging = false
    private var blocked = false
    private var tracker: VelocityTracker? = null
    private val panel: View? get() = if (childCount > 0) getChildAt(0) else null
    /** False for a card in the middle, which is not slid away. */
    var slides = true

    /** How far along the way out the finger is, in px (down for a sheet, left for a drawer). */
    private fun along(e: MotionEvent): Float = if (sideways) downX - e.x else e.y - downY

    override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.x
                downY = e.y
                dragging = false
                blocked = !slides || scrollsBack(this, e.x, e.y)
                tracker?.recycle()
                tracker = VelocityTracker.obtain().also { it.addMovement(e) }
            }
            MotionEvent.ACTION_MOVE -> {
                tracker?.addMovement(e)
                val a = along(e)
                val across = if (sideways) abs(e.y - downY) else abs(e.x - downX)
                if (!blocked && a > slop && a > across * 1.5f) {
                    dragging = true
                    startAlong = a
                    panel?.animate()?.cancel()
                    return true
                }
            }
        }
        return false
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (!dragging) return false
        val p = panel ?: return false
        tracker?.addMovement(e)
        val size = (if (sideways) p.width else p.height).coerceAtLeast(1).toFloat()
        val shift = (along(e) - startAlong).coerceAtLeast(0f)
        when (e.actionMasked) {
            MotionEvent.ACTION_MOVE -> if (!Tokens.still) {
                if (sideways) p.translationX = -shift else p.translationY = shift
                moved((shift / size).coerceIn(0f, 1f))
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                dragging = false
                val t = tracker
                t?.computeCurrentVelocity(1000)
                val speed = if (t == null) 0f else if (sideways) -t.xVelocity else t.yVelocity
                t?.recycle()
                tracker = null
                if (e.actionMasked == MotionEvent.ACTION_UP && (shift > size / 4 || speed > fling)) away()
                else if (!Tokens.still) {
                    moved(0f)
                    if (sideways) p.animate().translationX(0f).setDuration(Tokens.ms(Tokens.MOVE)).setInterpolator(DecelerateInterpolator())
                    else p.animate().translationY(0f).setDuration(Tokens.ms(Tokens.MOVE)).setInterpolator(DecelerateInterpolator())
                }
            }
        }
        return true
    }

    /** Whether something under (x, y) in `v` can still scroll back (up, or for a drawer on to the right). */
    private fun scrollsBack(v: View, x: Float, y: Float): Boolean {
        if (v !== this && (if (sideways) v.canScrollHorizontally(1) else v.canScrollVertically(-1))) return true
        if (v !is ViewGroup) return false
        for (i in v.childCount - 1 downTo 0) {
            val c = v.getChildAt(i)
            if (c.visibility != View.VISIBLE) continue
            val cx = x + v.scrollX - c.left - c.translationX
            val cy = y + v.scrollY - c.top - c.translationY
            if (cx >= 0 && cy >= 0 && cx < c.width && cy < c.height && scrollsBack(c, cx, cy)) return true
        }
        return false
    }
}
