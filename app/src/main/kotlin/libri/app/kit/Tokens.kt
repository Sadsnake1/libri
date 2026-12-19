package libri.app.kit

import android.animation.ValueAnimator
import android.content.Context
import android.util.TypedValue
import android.view.accessibility.AccessibilityManager

/**
 * The app's sizes in one place, so every screen looks like the same app. All in dp unless said otherwise; type sizes in
 * sp (they follow the phone's font size).
 */
object Tokens {
    /** Spacing steps: 4, 8, 12, 16, 24, 32. */
    const val S2 = 4f; const val S3 = 8f; const val S4 = 12f; const val S5 = 16f; const val S6 = 24f; const val S7 = 32f

    /**
     * The side margin of a screen's rows, cards and shelf, the reader's and the player's bars' too, so every bar in the app
     * stands in the same place; a sheet's side pad.
     */
    const val SIDE = 10f; const val SHEET_SIDE = 18f
    /** The widest a page's column or a settings page runs, in dp, centered on a wider screen (Widest). */
    const val WIDEST = 600f
    /** The widest a sheet runs, in dp, centered over a wider screen; cards and menus are narrower of themselves. */
    const val SHEET_WIDEST = 480f

    /** The smallest touch target, and the height of every key, option, switch and number well. */
    const val TOUCH = 44f

    /** A row in a list or a group of settings rows. */
    const val ROW = 52f

    /** Round keys: in a top row, in the long pill, the player's minus and plus, the player's play. */
    const val KEY = 44f; const val KEY_PILL = 46f; const val KEY_SKIP = 96f; const val KEY_PLAY = 132f

    /** A boxed top row's box, and with Style.boxedTop the foot pill too, so the two bars match. */
    const val BOX_ROW = 56f
    /** The foot's long pill: height, side gap, air above Android's strip, inner pad, and how much higher it sits in the player. */
    const val PILL = 66f; const val PILL_SIDE = SIDE; const val PILL_GAP = 8f; const val PILL_PAD = 10f; const val PILL_RAISE = 40f

    /** The count well in the long pill. */
    const val WELL_W = 68f; const val WELL_H = 42f

    /** Every screen's top row, the shelf's, the reader's and the player's alike. */
    const val TOP_ROW = 68f

    /** Corners. Keys, wells and pills are fully round: half their height. Two are not: the page count's well in a foot pill, and the pill's end that holds it. */
    const val COUNT_WELL = 12f; const val PILL_END_BY_WELL = 22f
    /** A popup's corners (a menu, the period's picker), a short message's (a toast, Undo). */
    const val POPUP = 18f; const val NOTE = 22f
    const val CARD = 24f; const val SHEET = 30f; const val COVER = 10f
    /** A row's or a dock key's corners where it is pressed in (a list's row, a drawer's, a sheet's, a month's head). */
    const val ROW_CORNER = 16f

    /** How far a part stands out of the surface (the lift given to `Surface.draw`). */
    const val LIFT_GRABBER = 1f; const val LIFT_WELL = 2f; const val LIFT_KEY_WIDE = 3f; const val LIFT_KEY = 4f; const val LIFT_CARD = 5f; const val LIFT_CARD_OVER = 7f

    /** Type sizes in sp. */
    const val TINY = 11f; const val SMALL = 12.5f; const val KEY_TEXT = 13.5f; const val BODY = 15f; const val TITLE = 18f; const val FIGURE = 22f; const val LARGE = 30f
    /** A big figure on its own (a rating's number, a page number being typed); the reader's page count at the page's foot. */
    const val FIGURE_BIG = 26f; const val MICRO = 9.5f
    /** A chevron at a row's or a key's end, or after a heading; and one after small words (a link, a box, a pill). In dp. */
    const val CHEVRON = 18f; const val CHEVRON_SMALL = 16f
    /** The air between two groups of a page: two cards, two settings groups. In dp. */
    const val GROUP_GAP = 16f
    /** The gap between two controls side by side (keys of a row, ticks, choices, pictures in a grid), in dp. */
    const val GAP = 10f

    /** Motion, in ms: a key going down, coming back, the dent sliding between tabs, a sheet or screen change, a lamp filling. */
    const val PRESS = 90L; const val RELEASE = 180L; const val SLIDE = 200L; const val MOVE = 160L
    const val LAMP = 160L

    /** The E-ink switch (AppSettings.stillScreen), as App last set it. */
    @Volatile var still = false

    /** No motion (E-ink on, or the phone's animations off): every animation asks this and is done at once when true. */
    val calm: Boolean get() = still || !ValueAnimator.areAnimatorsEnabled()

    /** How long a message stays: `ms`, or longer where Android's "Time to take action" asks (with controls when `act`). */
    fun readingTime(context: Context, ms: Long, act: Boolean = false): Long {
        val am = context.getSystemService(AccessibilityManager::class.java) ?: return ms
        val flags = AccessibilityManager.FLAG_CONTENT_TEXT or (if (act) AccessibilityManager.FLAG_CONTENT_CONTROLS else 0)
        return am.getRecommendedTimeoutMillis(ms.toInt(), flags).toLong().coerceAtLeast(ms)
    }

    /** A duration as it runs: `duration`, or 0 when calm. */
    fun ms(duration: Long): Long = if (calm) 0L else duration

    /** How much a pressed key shrinks, and the overshoot of its way back. */
    const val PRESS_SCALE = 0.965f; const val SPRING = 1.3f

    /** A long press, near Android's own. */
    const val LONG_PRESS = 400L

    fun dp(context: Context, value: Float): Int = (value * context.resources.displayMetrics.density + 0.5f).toInt()
    fun dpf(context: Context, value: Float): Float = value * context.resources.displayMetrics.density

    /** A type size in pixels, as the phone's font size scales it. */
    fun sp(context: Context, value: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, value, context.resources.displayMetrics)
}
