package libri.app.kit

import android.content.Context
import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.ColorDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.PopupWindow
import libri.app.shell.MainActivity

/**
 * A small raised menu by the control that asked for it: rows on a raised panel, the choice in force checked. It hangs
 * under what opened it (the whole box, for a key in a boxed row), its right edge on that one's.
 */
class Menu(private val context: Context, private val overPage: Boolean = false) {
    private class Item(val text: String, val icon: Icon?, val checked: Boolean, val sub: String?, val action: () -> Unit)
    private val items = ArrayList<Item>()

    /** A row: its words on one line, and `sub` as a smaller gray line under them when given. */
    fun item(text: String, icon: Icon? = null, checked: Boolean = false, sub: String? = null, action: () -> Unit): Menu {
        items += Item(text, icon, checked, sub, action)
        return this
    }

    fun show(anchor: View) {
        val panel = Panel(context, Tokens.LIFT_CARD, Tokens.POPUP)
        panel.overPage = overPage
        val lined = Style.of(context.libri.palette.dark).separators
        // Lined, the rows run to the box's edges, as a bar's cells do; else a little room round them.
        val pad = if (lined) 0 else Tokens.dp(context, 6f)
        panel.setPadding(pad, pad, pad, pad)
        // The rows scroll inside the panel when they are more than the screen holds.
        val rows = object : LinearLayout(context) {
            override fun dispatchDraw(canvas: Canvas) {
                super.dispatchDraw(canvas)
                if (!lined) return
                val p = context.libri.palette
                val d = resources.displayMetrics.density
                for (i in 1 until childCount) Surface.shared.separator(canvas, 0f, getChildAt(i).top.toFloat(), 0f, p, d, across = true, toX = width.toFloat())
            }
        }.apply { orientation = LinearLayout.VERTICAL; clipChildren = false; clipToPadding = false }
        val scroll = PageScrollView(context).apply {
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            clipChildren = false
            addView(rows)
        }
        panel.addView(scroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        // With E-ink on, a menu longer than the screen turns by the page, its foot under it.
        panel.addView(scroll.foot(), LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        val holder = popupHolder(context, panel)
        val popup = PopupWindow(holder, ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, true)
        if (Tokens.calm) popup.animationStyle = 0
        popup.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        var chosen: View? = null
        for (item in items) {
            val row = Row(context, item.text, item.sub, icon = item.icon, chevron = false, dish = false)
            row.checked = item.checked
            if (item.checked) chosen = row
            row.onTap {
                popup.dismiss()
                item.action()
            }
            if (item.checked) row.stateDescription = Strings.Settings.CHOSEN
            rows.addView(row, LinearLayout.LayoutParams(Tokens.dp(context, 264f), LinearLayout.LayoutParams.WRAP_CONTENT))
        }
        popup.elevation = 0f
        // Its shadow room may run past the screen's edge: the window is not pushed in to fit, which would move it off its box.
        popup.isClippingEnabled = false
        val from = opener(anchor)
        // Under it when it fits, else over it, else moved up to stand whole on the screen (as tall as it at most, its rows
        // scrolling), clear of the system bars.
        val frame = Rect()
        anchor.getWindowVisibleDisplayFrame(frame)
        panel.measure(View.MeasureSpec.makeMeasureSpec(frame.width(), View.MeasureSpec.AT_MOST), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        val room = panel.room
        val shape = panel.measuredHeight - 2 * room
        val gap = Tokens.dp(context, GAP)
        val x = (from.right - panel.measuredWidth + room).coerceAtLeast(frame.left - room)
        val y = when {
            from.bottom + gap + shape <= frame.bottom -> from.bottom + gap - room
            from.top - gap - shape >= frame.top -> from.top - gap - shape - room
            else -> {
                val h = minOf(panel.measuredHeight, frame.height())
                if (h < panel.measuredHeight) popup.height = h
                (from.bottom - room).coerceAtMost(frame.bottom - h).coerceAtLeast(frame.top)
            }
        }
        popup.showAtLocation(anchor, Gravity.NO_GRAVITY, x, y)
        // The choice in force in sight, when the rows scroll.
        chosen?.let { row -> scroll.post { scroll.scrollTo(0, (row.top - scroll.height / 2 + row.height / 2).coerceAtLeast(0)) } }
    }

    /** What a menu hangs from, on the screen: the box `anchor` stands in when a boxed row holds it, else its own shape. */
    private fun opener(anchor: View): Rect {
        val at = IntArray(2)
        var holder = anchor.parent
        while (holder is View) {
            if (holder is TopRow) {
                val box = RectF()
                if (holder.boxAround(childOf(holder, anchor), box)) {
                    holder.getLocationOnScreen(at)
                    return Rect(at[0] + box.left.toInt(), at[1] + box.top.toInt(), at[0] + box.right.toInt(), at[1] + box.bottom.toInt())
                }
                break
            }
            holder = holder.parent
        }
        anchor.getLocationOnScreen(at)
        val r = (anchor as? Part)?.room ?: 0
        return Rect(at[0] + r, at[1] + r, at[0] + anchor.width - r, at[1] + anchor.height - r)
    }

    /** The child of `row` that holds `view` (the view itself when it is one). */
    private fun childOf(row: View, view: View): View {
        var v = view
        while (v.parent !== row) v = v.parent as? View ?: return view
        return v
    }

    private companion object {
        /** Between the menu and what it hangs from, in dp: past the box's hard shadow. */
        const val GAP = 6f
    }
}

/**
 * A popup's card in a holder padded by the card's shadow room, which its margins take back (Room), so the window holds
 * the whole card and its shadow. A popup is a window above the night light's multiply layer (WarmLayer), so the same
 * warmth is laid over the card here, or it would stand out cold.
 */
fun popupHolder(context: Context, panel: Panel): FrameLayout {
    val holder = FrameLayout(context).apply {
        setPadding(panel.room, panel.room, panel.room, panel.room)
        clipChildren = false
        clipToPadding = false
        addView(panel)
    }
    val warm = (context as? MainActivity)?.warmColor() ?: return holder
    holder.addView(object : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = warm; blendMode = BlendMode.MULTIPLY }
        // The card's own size: matching its parent, a plain view would grow the popup to the screen's foot.
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) = setMeasuredDimension(panel.measuredWidth, panel.measuredHeight)
        override fun onDraw(canvas: Canvas) {
            val r = panel.room.toFloat()
            val corner = Tokens.dp(context, Tokens.POPUP) * Style.of(context.libri.palette.dark).corners
            canvas.drawRoundRect(r, r, width - r, height - r, corner, corner, paint)
        }
    }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT).apply {
        // Over the card exactly: out through the holder's padding.
        setMargins(-panel.room, -panel.room, -panel.room, -panel.room)
    })
    return holder
}
