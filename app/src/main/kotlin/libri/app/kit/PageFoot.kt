package libri.app.kit

import android.content.Context
import android.view.Gravity
import android.widget.FrameLayout

/**
 * A paged list's foot with E-ink on: a key back, the page ("2/7") and a key on, in one box as a boxed top row. The
 * list it serves sets the page with [at] and shows the foot only while it has more than one page.
 */
class PageFoot(context: Context, back: () -> Unit, on: () -> Unit) : FrameLayout(context) {
    private val row = TopRow(context)
    private val place = Label(context, Tokens.BODY).apply { gravity = Gravity.CENTER }
    private val backKey: Key
    private val onKey: Key
    private var shownPage = -1
    private var shownPages = -1

    init {
        row.boxed = true
        backKey = row.back(Strings.Common.PAGE_BACK, back)
        row.middle(place)
        onKey = row.action(Icon.ChevronRight, Strings.Common.PAGE_ON, on)
        addView(row, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    /** Page `page` (from 0) of `pages` is shown: its words change only when it does. */
    fun at(page: Int, pages: Int) {
        if (page == shownPage && pages == shownPages) return
        shownPage = page
        shownPages = pages
        place.text = Strings.Common.nOf(page + 1, pages)
        place.contentDescription = Strings.Common.pageNOf(page + 1, pages)
        backKey.isEnabled = page > 0
        onKey.isEnabled = page < pages - 1
    }
}
