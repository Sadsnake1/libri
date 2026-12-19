package libri.app.screens.library

import android.content.Context
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import kotlin.math.max
import libri.app.kit.EmptyPlace
import libri.app.kit.Strings
import libri.app.kit.Tokens
import libri.app.kit.emptyLine
import libri.app.screens.player.AudiobookFacts
import libri.core.library.ShelfView
import libri.core.model.AudiobookRecord
import libri.core.model.BookRecord

/**
 * The search's page: while the top row's search holds words, the books and the audiobooks whose title or author hold
 * them, in one grid in place of the tabs' pages, the books first, each kind in its own shelf's order, whatever the
 * shelves' filters show. No tab is marked while it is up (LibraryScreen.searching). A tap opens one, a hold shows its
 * details; nothing is selected here. The grid or the list as the Read shelf shows its books.
 */
class SearchPage(context: Context, private val screen: LibraryScreen) : FrameLayout(context) {
    private val grid = ShelfGrid(context)
    private val none = emptyLine(context, EmptyPlace.SCREEN)
    /** BookRecord and AudiobookRecord, books first. */
    private var found: List<Any> = emptyList()
    private var words = ""

    private val list: Boolean get() = screen.shelf.view == ShelfView.LIST

    init {
        grid.gapX = Tokens.dp(context, ShelfPage.GRID_GAP)
        // As on the shelves: the outer covers' edges fall on the bars' frame lines.
        grid.side = Tokens.dp(context, Tokens.SIDE - CoverFrame.SIDE)
        grid.padTop = Tokens.dp(context, Tokens.S4)
        grid.columnsFor = { inner -> if (list) 1 else max(1, (inner + grid.gapX) / (ShelfPage.leastCover(context) + grid.gapX)) }
        // A book's height: an audiobook's square cover stands at the foot of the same place, on the books' line.
        grid.heightFor = { w, _ -> if (list) ShelfRow.height(context, BookCell.LIST_COVER_W * BookCell.RATIO) else BookCell.cardHeight(context, w) }
        addView(grid, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        none.text = Strings.Library.NOTHING_FOUND
        none.visibility = GONE
        addView(none, LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
    }

    /** Shows what these words find; again with the same words when a shelf changed under it. Main thread. */
    fun show(words: String) {
        val fresh = words != this.words
        this.words = words
        found = screen.shelf.matching(words) + screen.audio.matching(words)
        none.visibility = if (found.isEmpty()) VISIBLE else GONE
        grid.gapY = if (list) 0 else Tokens.dp(context, BookCell.ROW_GAP)
        grid.requestLayout()
        grid.show(found.size, ::makeCell) { v, i -> (v as FoundCell).bind(found[i]) }
        if (fresh) grid.scrollToTop()
    }

    fun topRoom(px: Int) = grid.roomAbove(px)

    fun bottomRoom(px: Int) = grid.roomBelow(px)

    private fun makeCell(): View = FoundCell(context)

    /** One place of the grid: a book's cell or an audiobook's, whichever it holds. */
    private inner class FoundCell(context: Context) : ViewGroup(context) {
        private val book = screen.shelf.bareCell()
        private val audio = screen.audio.bareCell()

        init {
            for (cell in listOf<View>(book, audio)) {
                cell.isClickable = true
                cell.setOnClickListener { item()?.let(::open) }
                cell.setOnLongClickListener { item()?.let(::details); true }
                addView(cell)
            }
        }

        private fun item(): Any? = grid.indexOf(this).takeIf { it >= 0 }?.let { found.getOrNull(it) }

        fun bind(item: Any) {
            val isBook = item is BookRecord
            book.visibility = if (isBook) VISIBLE else GONE
            audio.visibility = if (isBook) GONE else VISIBLE
            when (item) {
                is BookRecord -> book.also { it.list = list; it.picking = false }.bind(item, screen.shelf.sort)
                is AudiobookRecord -> audio.also { it.list = list; it.picking = false }.bind(item, screen.audio.sort, screen.audio.isPaired(item.id))
            }
            requestLayout()
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val w = MeasureSpec.getSize(widthMeasureSpec)
            val h = MeasureSpec.getSize(heightMeasureSpec)
            val exactly = { size: Int -> MeasureSpec.makeMeasureSpec(size, MeasureSpec.EXACTLY) }
            book.measure(exactly(w), exactly(h))
            audio.measure(exactly(w), exactly(minOf(h, audioHeight(w))))
            setMeasuredDimension(w, h)
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            val w = r - l
            val h = b - t
            book.layout(0, 0, w, h)
            // In the list in the middle of the row; in the grid at the foot, so its cover stands on the books' line.
            val ah = audio.measuredHeight
            val top = if (list) (h - ah) / 2 else h - ah
            audio.layout(0, top, w, top + ah)
        }

        private fun audioHeight(w: Int): Int =
            if (list) ShelfRow.height(context, AudioCell.LIST_COVER) else BookCell.cardHeight(context, w, 1f)
    }

    private fun open(item: Any) = when (item) {
        is BookRecord -> screen.open(item)
        is AudiobookRecord -> screen.open(item)
        else -> {}
    }

    private fun details(item: Any) = when (item) {
        is BookRecord -> screen.host.sheets.show(BookSheet(screen, item))
        is AudiobookRecord -> screen.host.sheets.show(AudiobookFacts(item, null))
        else -> {}
    }
}
