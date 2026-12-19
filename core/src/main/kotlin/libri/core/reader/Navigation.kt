package libri.core.reader

/* How pages of pictures (PDFs, comics) are shown and moved through: the Navigation sheet's four groups. */

object PageFit {
    const val WIDTH = "width"
    const val HEIGHT = "height"
    /**
     * Turned pages: the print fitted whole to the screen, the white round it left off (ContentBox). Scrolled across, the
     * pages are fitted to the height.
     */
    const val CONTENT = "content"
}

object PageSpread {
    const val AUTO = "auto"
    const val ONE = "one"
    const val TWO = "two"
    val VALUES = listOf(AUTO, ONE, TWO)
}

/** Turned a page at a time, scrolled one under another, or scrolled sideways in one row without stops. */
object PageMove {
    const val TURN = "turn"
    const val DOWN = "down"
    const val ACROSS = "across"
    val VALUES = listOf(TURN, DOWN, ACROSS)
}

object PageDirection {
    const val LTR = "ltr"
    const val RTL = "rtl"
}

/** The choice in use of each group: a PageFit, "one" or "two", a PageMove and a PageDirection. */
data class Navigation(val fit: String, val pages: String, val move: String, val direction: String)

object NavGroup {
    const val FIT = "fit"
    const val PAGES = "pages"
    const val MOVE = "move"
    const val DIRECTION = "direction"
}

/** One group of the sheet: its id (a NavGroup), its name, and its cards as (choice, name). */
data class NavigationGroup(val id: String, val name: String, val cards: List<Pair<String, String>>)

val NAV_GROUPS: List<NavigationGroup> = listOf(
    NavigationGroup(NavGroup.FIT, "Fit page to", listOf(PageFit.WIDTH to "Width", PageFit.HEIGHT to "Height")),
    NavigationGroup(NavGroup.PAGES, "Pages on screen", listOf(PageSpread.ONE to "One", PageSpread.TWO to "Two")),
    NavigationGroup(NavGroup.MOVE, "Page flow", listOf(PageMove.TURN to "Turn", PageMove.DOWN to "Down", PageMove.ACROSS to "Across")),
    NavigationGroup(NavGroup.DIRECTION, "Reading direction", listOf(PageDirection.LTR to "Left to right", PageDirection.RTL to "Right to left")),
)

/** The way a book's pages go: the one chosen for it, else right to left when set for every book, else the book's own. */
fun directionOf(own: String?, chosen: String?, everyBook: String): String =
    chosen ?: if (everyBook == PageDirection.RTL || own == PageDirection.RTL) PageDirection.RTL else PageDirection.LTR

/** What the sheet shows chosen. `wide`: a screen across, where the book's own way shows two pages side by side. */
fun navigationOf(settings: AppSettings, direction: String, wide: Boolean): Navigation {
    val move = settings.pageMove
    return Navigation(
        fit = if (fitInert(move)) PageFit.WIDTH else settings.pageFit,
        pages = if (settings.pageSpread == PageSpread.AUTO) (if (wide) PageSpread.TWO else PageSpread.ONE) else settings.pageSpread,
        move = move,
        direction = direction,
    )
}

/** Two pages side by side are for turned pages: scrolled, the Pages cards do nothing. */
fun pagesInert(move: String): Boolean = move != PageMove.TURN

/** Pages scrolled down are as wide as the screen: the Fit cards do nothing, the choice kept for turned pages. */
fun fitInert(move: String): Boolean = move == PageMove.DOWN

/** The move as stored; older settings keep only `scroll`, which is down. */
fun parsePageMove(move: Any?, scroll: Any?, fallback: String): String {
    if (move is String && move in PageMove.VALUES) return move
    return if (scroll == true) PageMove.DOWN else if (scroll == false) PageMove.TURN else fallback
}

/**
 * The fit as stored ("page" is the old height); settings with no stored move scrolled at the width, and keep it. Content
 * came after the move was stored, so only settings with a move hold it.
 */
fun parsePageFit(fit: Any?, move: Any?, scroll: Any?): String {
    val height = fit == PageFit.HEIGHT || fit == "page"
    if (move is String && move in PageMove.VALUES) return if (fit == PageFit.CONTENT) PageFit.CONTENT else if (height) PageFit.HEIGHT else PageFit.WIDTH
    return if (scroll == false && fit != PageFit.WIDTH) PageFit.HEIGHT else PageFit.WIDTH
}
