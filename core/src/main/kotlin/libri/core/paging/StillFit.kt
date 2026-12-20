package libri.core.paging

import kotlin.math.max
import kotlin.math.min

/**
 * E-ink: a page's rows sized to the room, so no band is left between the last row and the pager. Plain numbers, in px;
 * the views ask it only with E-ink on.
 */
object StillFit {
    /** A grid's rows on one page: how many, how tall each, and the gap between them. */
    class Rows(@JvmField val count: Int, @JvmField val height: Int, @JvmField val gap: Int) {
        /** What the rows take of the page. */
        val used: Int get() = count * height + (count - 1) * gap
    }

    /**
     * `room` px of a page for rows `height` tall with `gap` between them. The rows that fit keep their size and share
     * what is left between them. When what is left is at least [NEAR] of another row, the rows shrink until one more
     * fits, never under [SMALLEST] of their height. A gap never grows past [MOST_GAP] times itself: the rest stays at the foot.
     */
    fun grid(room: Int, height: Int, gap: Int): Rows {
        if (room <= 0 || height <= 0) return Rows(1, max(1, height), max(0, gap))
        val fit = max(1, (room + gap) / (height + gap))
        val left = room - (fit * height + (fit - 1) * gap)
        val more = fit + 1
        val shrunk = (room - (more - 1) * gap) / more
        if (height <= room && left >= NEAR * (height + gap) && shrunk >= SMALLEST * height) return Rows(more, shrunk, spread(room, more, shrunk, gap))
        return Rows(fit, min(height, room), spread(room, fit, min(height, room), gap))
    }

    private fun spread(room: Int, n: Int, h: Int, gap: Int): Int =
        if (n <= 1) gap else max(gap, min((room - n * h) / (n - 1), (gap * MOST_GAP).toInt()))

    /**
     * What each of a page's `count` rows of a list grows by so that the page is full. Nothing for a page under [FULL] of
     * the room: a list's short last page keeps its rows at the top.
     */
    fun grow(room: Int, used: Int, count: Int): Int = if (count <= 0 || used >= room || used < FULL * room) 0 else (room - used) / count

    /**
     * How far each of a page's `count` rows moves down when what the room leaves (`room` less `used`) is shared between
     * them, the first staying, the last ending at the room's foot; then, at [count], how far the first row after the
     * page moves: the whole of what was left, so it starts past the foot and is never drawn over the page's last row.
     * Empty when [grow] gives nothing or there is one row.
     */
    fun shifts(room: Int, used: Int, count: Int): IntArray {
        val grow = grow(room, used, count)
        if (grow <= 0 || count < 2) return IntArray(0)
        val left = grow * count
        val gap = left / (count - 1)
        return IntArray(count + 1) { k -> if (k < count) k * gap else left }
    }

    /** What is left counts as "nearly another row" from this share of a row and its gap. */
    const val NEAR = 0.4f
    /** Rows shrink to this share of their height at most. */
    const val SMALLEST = 0.85f
    /** A gap grows to this many times itself at most. */
    const val MOST_GAP = 3f
    /** A list's page is filled out only when its rows take this share of the room. */
    const val FULL = 0.6f
}
