package libri.core.reader

/** What a tap on a page does: a side turns it (the left back, the right forward), the middle opens the menus. */
object TapAction {
    const val PREV = "prev"
    const val NEXT = "next"
    const val MENU = "menu"
}

/** The share of the width each side takes. */
private const val SIDE_SHARE = 0.3

/** What a tap at `x` on a page `w` wide does (a TapAction); with `tapToTurn` off it opens the menus everywhere. */
fun tapAction(tapToTurn: Boolean, x: Double, w: Double): String = when {
    !tapToTurn || w <= 0 -> TapAction.MENU
    x < w * SIDE_SHARE -> TapAction.PREV
    x > w * (1 - SIDE_SHARE) -> TapAction.NEXT
    else -> TapAction.MENU
}
