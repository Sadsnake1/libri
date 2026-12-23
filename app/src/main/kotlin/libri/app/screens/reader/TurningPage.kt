package libri.app.screens.reader

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import libri.app.kit.Icon
import libri.app.kit.Segments
import libri.app.kit.Strings
import libri.app.kit.Tokens
import libri.core.reader.AppSettings
import libri.core.reader.PageDirection
import libri.core.reader.TurnAnimation

/**
 * Aa › Navigation: how a book's pages move (turned, scrolled, or both), then in one row the way it is read and the turn's
 * animation, each showing on the page behind at once. `now` reads the settings as they are, `change` keeps new ones. What
 * turns the pages (taps, swipes, keys) is in Settings › General.
 */
internal fun turningPage(context: Context, now: () -> AppSettings, change: (AppSettings) -> Unit): LinearLayout {
    val w = Strings.Reader
    val page = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; clipChildren = false; clipToPadding = false }
    fun add(group: View) {
        page.addView(group, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = Tokens.dp(context, Tokens.S2)
        })
    }

    // Turned (Tap), the text scrolled (Scroll), or scrolled and turned a screen at a time by taps too.
    fun turnOf(s: AppSettings): Int = if (!s.scrollText) 0 else if (!s.scrollTaps) 1 else 2
    add(TrackGroup(context, w.PAGE_TURN, Segments(context, listOf(w.TURN_TAP, w.TURN_SCROLL, w.TURN_BOTH)).apply {
        selected = turnOf(now())
        onPick { i -> if (turnOf(now()) != i) change(now().copy(scrollText = i > 0, scrollTaps = i != 1)) }
    }))

    // With E-ink on no page turn is animated, whatever is chosen: None shows, dimmed, and the choice is kept.
    val animation = TrackGroup(context, w.TURN_ANIMATION, Segments(context, listOf(w.TURN_SLIDE, w.TURN_CURL, w.TURN_NONE)).apply {
        val s = now()
        selected = TurnAnimation.VALUES.indexOf(if (s.stillScreen) TurnAnimation.NONE else s.turnAnimation).coerceAtLeast(0)
        enabled(!s.stillScreen)
        onPick { i ->
            val a = TurnAnimation.VALUES[i]
            if (!now().stillScreen && now().turnAnimation != a) change(now().copy(turnAnimation = a))
        }
    })

    // Arrows, said in words to TalkBack.
    val directions = listOf(PageDirection.LTR, PageDirection.RTL)
    val direction = TrackGroup(context, w.DIRECTION, Segments(context, listOf("→", "←"), listOf(w.LTR, w.RTL)).apply {
        icons(directions.map { Icon.ArrowUp to (if (it == PageDirection.RTL) -90f else 90f) })
        selected = directions.indexOf(now().pageDirection).coerceAtLeast(0)
        onPick { i -> if (now().pageDirection != directions[i]) change(now().copy(pageDirection = directions[i])) }
    })
    add(TwoGroups(context, direction, animation))
    return page
}
