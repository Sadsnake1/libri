package libri.app.screens.library

import android.content.Context
import libri.app.kit.ChoiceBoxes
import libri.app.kit.Icon
import libri.app.kit.Segments
import libri.app.kit.SheetPanel
import libri.app.kit.Strings
import libri.core.library.ShelfView
import libri.core.library.SortChoice
import libri.core.library.tapSort

// The parts every Sort and filter sheet is made of, so the Read shelf's, the Listen shelf's and Reviews' read alike.

/** Covers or list, a small track at the sheet's title's end. */
fun SheetPanel.viewSwitch(context: Context, now: String, pick: (String) -> Unit) {
    val view = Segments(context, listOf("", ""), listOf(Strings.Sort.COVERS, Strings.Sort.LIST))
    view.icons(listOf(Icon.Grid to 0f, Icon.Lines to 0f))
    view.selected = if (now == ShelfView.LIST) 1 else 0
    view.onPick { pick(if (it == 1) ShelfView.LIST else ShelfView.GRID) }
    titleEnd(view, VIEW_SWITCH_DP)
}

/** The order: a box for each way, the chosen one with its arrow; a tap on it again turns it (tapSort). */
fun SheetPanel.sortBoxes(
    context: Context, columns: Int, ways: List<String>, label: (String) -> String,
    now: () -> SortChoice, choose: (SortChoice) -> Unit, after: () -> Unit = {},
): ChoiceBoxes {
    heading(Strings.Sort.SORT)
    val sorts = ChoiceBoxes(context, columns)
    sorts.show(ways.map(label))
    fun shown() {
        val n = now()
        sorts.selected = ways.indexOf(n.by)
        sorts.arrowUp = n.reversed
    }
    shown()
    sorts.onPick { i ->
        choose(tapSort(now(), ways[i]))
        shown()
        after()
    }
    body.addView(sorts)
    return sorts
}

/** What shows: one track of the kinds, each with its count under it when `counts` are given. */
fun SheetPanel.showTrack(context: Context, labels: List<String>, counts: List<Int>?, selected: Int, pick: (Int) -> Unit): Segments {
    heading(Strings.Sort.SHOW)
    val track = Segments(context, labels)
    if (counts != null) track.notes(counts.map { it.toString() })
    track.selected = selected
    track.onPick(pick)
    body.addView(track)
    return track
}

/** In dp. */
private const val VIEW_SWITCH_DP = 112f
