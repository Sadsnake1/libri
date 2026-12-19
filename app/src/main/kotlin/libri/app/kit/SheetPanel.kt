package libri.app.kit

import android.content.Context
import android.graphics.Canvas
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.LinearLayout
import kotlin.math.ceil

/**
 * A sheet's panel: raised over the dimmed screen, a grabber at the top, an optional title row, its content scrolling
 * when taller than 85% of the screen, room under it for Android's strip. The shadow's room above the panel takes no
 * taps: a tap there is a tap on the veil.
 */
class SheetPanel(context: Context, title: String?, bottomInset: Int) : LinearLayout(context) {
    /** Where a sheet puts its rows. */
    val body: LinearLayout = LinearLayout(context).apply {
        orientation = VERTICAL
        clipChildren = false
        clipToPadding = false
    }
    private var headRow: LinearLayout? = null

    private val density = resources.displayMetrics.density
    private val lift = Tokens.LIFT_CARD_OVER * density
    /** The shadow's room above the panel, in px. */
    private val top = ceil(Surface.margin(lift) * 0.6f).toInt()
    /** Where the panel's shape begins, in px from the view's top: what hangs from the sheet's edge hangs from here. */
    val edge: Int get() = top

    init {
        orientation = VERTICAL
        setWillNotDraw(false)
        setLayerType(LAYER_TYPE_HARDWARE, null)
        clipChildren = false
        clipToPadding = false
        isClickable = true // a tap inside the panel is not a tap on the veil
        // Not a button to TalkBack, though it takes taps; a sheet with a title is a pane, said by name as it opens.
        accessibilityPaneTitle = title
        accessibilityDelegate = object : AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.isClickable = false
                info.removeAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK)
            }
        }
        // Android's strip is the panel's own room at its foot: the rows scroll above it, the paper runs on under it.
        setPadding(0, top, 0, bottomInset)
        val side = Tokens.dp(context, Tokens.SHEET_SIDE)
        // The grabber's place: 10 above it, 6 high, 12 under it (drawn in onDraw).
        addView(View(context), LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Tokens.dp(context, 10f + 6f + 12f)))
        if (title != null) {
            val head = Label(context, Tokens.TITLE, 600).apply {
                text = title
                gravity = Gravity.CENTER_VERTICAL
                minHeight = Tokens.dp(context, Tokens.TOUCH)
            }
            headRow = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                clipChildren = false
                clipToPadding = false
                setPadding(side, 0, side, 0)
                addView(head, LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            }
            addView(headRow, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        body.setPadding(side, Tokens.dp(context, Tokens.S4), side, Tokens.dp(context, Tokens.S5))
        val scroll = object : PageScrollView(context) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                var most = (resources.displayMetrics.heightPixels * 0.85f).toInt()
                // Never more than the room given (less while the keyboard is up), so the rows scroll rather than push
                // the sheet's top off the screen.
                if (MeasureSpec.getMode(heightMeasureSpec) != MeasureSpec.UNSPECIFIED) most = minOf(most, MeasureSpec.getSize(heightMeasureSpec))
                super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(most, MeasureSpec.AT_MOST))
            }
        }
        showScrollBar(scroll)
        // The rows clip to the scrolling frame; the body's padding keeps room for the shadows of the parts at its edges.
        scroll.addView(body)
        addView(scroll, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        // With E-ink on, a sheet taller than the screen turns by the page, its foot under it.
        addView(scroll.foot(), LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    /** Something at the title row's end (the shelf's covers or list), `width` dp wide. */
    fun titleEnd(view: View, width: Float) {
        headRow?.addView(view, LayoutParams(Tokens.dp(context, width), ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    fun heading(words: String) {
        body.addView(cardTitle(context, words))
    }

    /** A book's facts under the sheet's title: who wrote it, its facts on one line, then each of `notes` on its own line. */
    fun facts(who: String, facts: List<String>, notes: List<String> = emptyList()) {
        if (who.isNotEmpty()) body.addView(Label(context, Tokens.BODY, muted = true).apply { text = who })
        body.addView(Label(context, Tokens.SMALL, muted = true).apply {
            text = facts.let(Strings.Common::apart)
            setPadding(0, Tokens.dp(context, Tokens.S3), 0, Tokens.dp(context, Tokens.S4))
        })
        for (note in notes) body.addView(Label(context, Tokens.SMALL, muted = true).apply {
            text = note
            setPadding(0, 0, 0, Tokens.dp(context, Tokens.S4))
        })
    }

    fun action(words: String, icon: Icon?, act: () -> Unit) {
        body.addView(ActionRow(context, words, icon, act), LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    /**
     * Wide keys with their icons, framed and raised with their shadow as Settings' keys are, side by side in one row of
     * equal shares (the + sheets: two a row).
     */
    fun keys(vararg keys: WideKey) {
        if (keys.isEmpty()) return
        val gap = if (body.childCount > 0) Tokens.dp(context, Tokens.S3) else 0
        val row = if (keys.size == 1) keys[0] else equalRow(context, keys.toList())
        body.addView(row, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = gap })
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN && event.y < top) return false
        return super.dispatchTouchEvent(event)
    }

    override fun onDraw(canvas: Canvas) {
        val p = context.libri.palette
        val r = Tokens.SHEET * density
        // The panel's shape runs on below its foot, so only its top corners show.
        Surface.shared.draw(canvas, 0f, top.toFloat(), width.toFloat(), height - top + r * 2, r, lift, 1f, p, density)
        Grain.draw(canvas, 0f, top.toFloat(), width.toFloat(), height + r * 2, r * Style.of(p.dark).corners, p)
        val gw = 44 * density
        val gh = 6 * density
        Surface.shared.draw(canvas, (width - gw) / 2f, top + 10 * density, gw, gh, gh / 2, Tokens.LIFT_GRABBER * density, -1f, p, density)
    }
}

/** One row of a sheet or menu that does something: its icon in a dish, its words; it sinks under the finger. */
class ActionRow(context: Context, words: String, icon: Icon?, act: () -> Unit) : Row(context, words, icon = icon, chevron = false) {
    init {
        onTap(act)
    }
}
