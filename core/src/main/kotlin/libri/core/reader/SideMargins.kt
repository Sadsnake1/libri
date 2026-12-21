package libri.core.reader

/** The widest the text runs at the side margins Libri comes with, in ems of the reading size: 60 to 70 letters a line. */
private const val TEXT_EMS = 36.0

/** The room beside the text on each side of the page, in CSS px. */
class SideMargins(val left: Double, val right: Double)

/**
 * The side margins on a page `width` CSS px wide. On a wide one (a tablet, an e-reader, a phone on its side) the margins
 * Libri comes with leave more than themselves: what a column of [TEXT_EMS] has no use for, half on each side. That spare
 * room goes with the setting, all of it at Libri's own margin and none at 0, so every step of Sides moves the text and at
 * 0 it fills the screen. On a page with nothing to spare a margin is what the setting says.
 */
fun sideMargins(width: Double, s: AppSettings): SideMargins {
    val own = DEFAULT_SETTINGS
    val spare = maxOf(0.0, width - own.marginLeft - own.marginRight - TEXT_EMS * s.fontSize) / 2
    fun side(margin: Double, ownMargin: Double) = margin + spare * minOf(1.0, margin / ownMargin)
    return SideMargins(side(s.marginLeft, own.marginLeft), side(s.marginRight, own.marginRight))
}
