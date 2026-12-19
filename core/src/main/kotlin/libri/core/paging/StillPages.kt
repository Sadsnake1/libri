package libri.core.paging

/**
 * Where the pages of a list begin when it turns a page at a time (E-ink), so that no row is cut at a page's head or
 * foot. Rows are given by their tops and bottoms in px from the list's top, in order; `room` is the height a page shows
 * of the list. A page begins at the first row the page before could not show whole. A row taller than a page gets
 * pages of its own, a page's height each with `overlap` px seen again; its last shows its foot, and the rows after it
 * that fit whole.
 * The last page begins on a row too: the list may show room below its end.
 */
class StillPages private constructor(private val tops: IntArray) {
    /** How many pages there are: one at least. */
    val count: Int get() = tops.size

    /** The list's position at the top of page `page`, from 0. */
    fun top(page: Int): Int = tops[page.coerceIn(0, tops.size - 1)]

    /** The page shown at scroll position `at`: the last whose top is at or above it. */
    fun pageAt(at: Int): Int {
        var lo = 0
        var hi = tops.size - 1
        while (lo < hi) {
            val mid = (lo + hi + 1) ushr 1
            if (tops[mid] <= at) lo = mid else hi = mid - 1
        }
        return lo
    }

    /** The top of the page after the one at `at`; the last page's own top on the last page. */
    fun next(at: Int): Int = top(pageAt(at) + 1)

    /** The top of the page before the one at `at`; a position partway down a page goes to that page's top first. */
    fun back(at: Int): Int {
        val page = pageAt(at)
        return if (at > tops[page]) tops[page] else top(page - 1)
    }

    companion object {
        /** The pages of rows standing at `tops[i]` to `bottoms[i]` (`count` of them), `room` px to a page. */
        fun of(tops: IntArray, bottoms: IntArray, count: Int, room: Int, overlap: Int): StillPages {
            if (count <= 0 || room <= 0) return StillPages(intArrayOf(0))
            val pages = ArrayList<Int>()
            var page = 0
            var row = 0
            while (true) {
                pages += page
                // The first row this page cannot show whole.
                while (row < count && bottoms[row] <= page + room) row++
                if (row >= count) break
                // A row that begins below this page's top begins the next; one that does not is taller than a page,
                // and goes on a page further down, a little of it seen again.
                page = if (tops[row] > page) tops[row] else page + maxOf(1, room - overlap)
            }
            return StillPages(pages.toIntArray())
        }

        /** The pages of `rows` rows each `height` px high, `gap` px apart, the first at `first`: a shelf's grid. */
        fun even(first: Int, height: Int, gap: Int, rows: Int, room: Int, overlap: Int): StillPages {
            val tops = IntArray(rows) { first + it * (height + gap) }
            val bottoms = IntArray(rows) { tops[it] + height }
            return of(tops, bottoms, rows, room, overlap)
        }
    }
}
