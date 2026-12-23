package libri.app.screens.reader

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import libri.app.kit.Segments
import libri.app.kit.Tokens
import libri.app.kit.cardTitle
import kotlin.math.ceil

/** A toggle bar under its small gray heading, as the Navigation sheets show each of their settings. */
internal class TrackGroup(context: Context, name: String, private val track: Segments) : LinearLayout(context) {
    private val title = cardTitle(context, name)

    init {
        orientation = VERTICAL
        clipChildren = false
        clipToPadding = false
        addView(title)
        addView(track, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    /** The least width, in px, that holds its heading and each of its options on one line at full size. */
    fun needs(): Int {
        val free = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        title.measure(free, free)
        return maxOf(title.measuredWidth, track.needs())
    }
}

/** Two groups in one row, the first the narrower ([firstOfTwo]), or one above the other where the words do not fit so. */
internal class TwoGroups(context: Context, private val first: TrackGroup, private val second: TrackGroup) : LinearLayout(context) {
    private val gap = Tokens.dp(context, 12f)
    private val under = Tokens.dp(context, Tokens.S2)

    init {
        clipChildren = false
        clipToPadding = false
        addView(first, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        addView(second, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val room = MeasureSpec.getSize(widthMeasureSpec) - gap
        val wide = firstOfTwo(room, first.needs(), second.needs())
        orientation = if (wide == null) VERTICAL else HORIZONTAL
        (first.layoutParams as LayoutParams).width = wide ?: ViewGroup.LayoutParams.MATCH_PARENT
        (second.layoutParams as LayoutParams).apply {
            width = if (wide == null) ViewGroup.LayoutParams.MATCH_PARENT else room - wide
            leftMargin = if (wide == null) 0 else gap
            topMargin = if (wide == null) under else 0
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }
}

/**
 * The first group's width of the `room` two share, all in px: five parts of thirteen, two options beside three, more
 * where its own words need it and less where the second's do. None when the two do not fit in one row.
 */
internal fun firstOfTwo(room: Int, firstNeeds: Int, secondNeeds: Int): Int? =
    if (firstNeeds + secondNeeds > room) null else maxOf(firstNeeds, minOf(ceil(room * 5 / 13f).toInt(), room - secondNeeds))
