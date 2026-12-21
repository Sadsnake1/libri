package libri.app.kit

import android.content.Context
import android.view.View
import android.view.ViewGroup
import kotlin.math.min

/**
 * A page's column kept at most [mostDp] wide and centered: lines across a 10-inch tablet (about 990 dp) are hard to
 * follow. One child; its height is the child's, or its own least height where that is more (the room a paged list asks for
 * under its last page, PageScrollView), unless the frame sets it exactly.
 */
class Widest(context: Context, child: View, private val mostDp: Float = Tokens.WIDEST) : ViewGroup(context) {
    init {
        clipChildren = false
        clipToPadding = false
        addView(child)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val inner = min(w, Tokens.dp(context, mostDp))
        val child = getChildAt(0)
        child.measure(MeasureSpec.makeMeasureSpec(inner, MeasureSpec.EXACTLY), heightMeasureSpec)
        val h = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY) MeasureSpec.getSize(heightMeasureSpec) else maxOf(child.measuredHeight, suggestedMinimumHeight)
        setMeasuredDimension(w, h)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val child = getChildAt(0)
        val left = (width - child.measuredWidth) / 2
        child.layout(left, 0, left + child.measuredWidth, child.measuredHeight)
    }
}
