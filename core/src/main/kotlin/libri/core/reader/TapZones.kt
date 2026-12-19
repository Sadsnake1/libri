package libri.core.reader

/*
 * How taps turn the page: the sides (left back, right forward), both sides forward, or the top back and the bottom
 * forward. The middle always opens the menus.
 */

object TapAction {
    const val PREV = "prev"
    const val NEXT = "next"
    const val MENU = "menu"
}

/** Where taps turn pages, as stored. */
object TapZones {
    const val SIDES = "sides"
    const val BOTH = "both"
    const val TOPBOTTOM = "topbottom"
}

val TAP_ZONES: List<String> = listOf(TapZones.SIDES, TapZones.BOTH, TapZones.TOPBOTTOM)

/** The share of the width each side zone takes, and of the height the top and the bottom. */
private const val ZONE_SHARE = 0.3

/** What a tap at (x, y) on a page of size (w, h) does (a TapAction). */
fun tapAction(tapToTurn: Boolean, x: Double, w: Double, h: Double, zones: String = TapZones.SIDES, y: Double = h / 2): String {
    if (!tapToTurn || w <= 0 || h <= 0) return TapAction.MENU
    if (zones == TapZones.TOPBOTTOM) {
        if (y < h * ZONE_SHARE) return TapAction.PREV
        if (y > h * (1 - ZONE_SHARE)) return TapAction.NEXT
        return TapAction.MENU
    }
    if (x < w * ZONE_SHARE) return if (zones == TapZones.BOTH) TapAction.NEXT else TapAction.PREV
    if (x > w * (1 - ZONE_SHARE)) return TapAction.NEXT
    return TapAction.MENU
}
