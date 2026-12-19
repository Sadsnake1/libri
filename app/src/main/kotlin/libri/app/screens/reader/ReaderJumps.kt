package libri.app.screens.reader

import android.content.Context
import android.view.View
import android.widget.FrameLayout
import libri.app.kit.BackPill
import libri.app.kit.Strings
import libri.engine.place.Place

/** Jumps about a book of text and the way back: the Back to reading pill and the slider's tick. */
internal class ReaderJumps(private val screen: ReaderScreen) {
    /** Where the reader was before the last jump (the slider's tick), as a share of the book; null for none. */
    var wasAt: Double? = null
    /** Where the last jump left from: the pill goes there. */
    private var backPlace: Place? = null
    /** Pages turned since the jump (-1 until it lands): after a few the pill goes. */
    private var turnsAway = 0
    private lateinit var backPill: BackPill
    /** Calls off the pill's put-away still waiting from the last jump; null for none. */
    private var cancelPutAway: (() -> Unit)? = null

    /** The pill, hidden until a jump; closing it also takes the tick off the slider. */
    fun makePill(context: Context): BackPill {
        backPill = BackPill(context, Strings.Reader.BACK_CLOSE, { goBack() }, { backPlace = null; wasAt = null; showBack() }).apply {
            text = Strings.Reader.BACK_TO_READING
            visibility = View.GONE
        }
        return backPill
    }

    fun turned() {
        if (backPlace != null && ++turnsAway > BACK_TURNS) { backPlace = null; showBack() }
    }

    fun noteJump() {
        screen.shownPage?.let { wasAt = it.fraction; leftFrom(it.place, it.number) }
        screen.page.dropWaitingTurn()
    }

    /** A jump away from `place`, the book's page `number` (-1 when not known): the pill offers the way back. */
    fun leftFrom(place: Place, number: Int) {
        backPlace = place
        turnsAway = -1
        backPill.text = if (number >= 0) Strings.Reader.backToPage(number + 1) else Strings.Reader.BACK_TO_READING
        showBack()
        cancelPutAway?.invoke()
        cancelPutAway = screen.app.threads.later(BACK_MS) { if (!screen.closed && backPlace === place) { backPlace = null; showBack() } }
    }

    private fun goBack() {
        val to = backPlace ?: return
        backPlace = null
        wasAt = null
        showBack()
        screen.hideBars()
        screen.page.dropWaitingTurn()
        screen.reader?.goTo(to)
    }

    /** The pill while there is a way back and the bars are down, just above the status line. */
    fun showBack() {
        if (!::backPill.isInitialized) return
        val on = backPlace != null && !screen.bars.shown
        backPill.visibility = if (on) View.VISIBLE else View.GONE
        if (!on) return
        val band = if (screen.statusShown()) screen.footBand().toFloat() else 0f
        (backPill.layoutParams as? FrameLayout.LayoutParams)?.let { lp ->
            lp.bottomMargin = (band + 4f * screen.density).toInt()
            backPill.layoutParams = lp
        }
    }

    private companion object {
        /** Pages turned after a jump before the pill goes, and the most time it stays. */
        const val BACK_TURNS = 2
        const val BACK_MS = 10_000L
    }
}
