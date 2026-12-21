package libri.app.screens.settings

import android.content.Context
import android.view.View
import libri.app.kit.Icon
import libri.app.kit.Label
import libri.app.kit.Segments
import libri.app.kit.Strings
import libri.app.kit.TickChip
import libri.app.kit.Tokens
import libri.app.kit.equalRow
import libri.app.kit.quietLine
import libri.core.reader.AppSettings
import libri.core.reader.Orientation
import libri.core.reader.PageDirection
import libri.core.reader.TapZones
import libri.core.reader.TurnAnimation
import libri.core.reader.withStillScreen

/**
 * Navigation: what turns the pages, where a tap turns them, how a page moves, the turn animation and the pages'
 * direction. No change here adds or takes away a row: each shows in its own control.
 */
class NavigationPage : SettingsPage(Strings.Settings.NAVIGATION) {
    override fun fill(context: Context) {
        val w = Strings.Settings
        heading(w.TURN_WITH)
        // Tap and Swipe are never both off: turning off the last turns the other on.
        fun turns(byTap: Boolean, on: Boolean) {
            var tap = if (byTap) on else app.settings.tapToTurn
            var swipe = if (byTap) app.settings.swipeToTurn else on
            if (!tap && !swipe) if (byTap) swipe = true else tap = true
            update(app.settings.copy(tapToTurn = tap, swipeToTurn = swipe), inPlace = true)
        }
        add(equalRow(context, listOf(
            TickChip(context, w.TAP, fill = true).follow { on = app.settings.tapToTurn }.apply { onTap { turns(true, !app.settings.tapToTurn) } },
            TickChip(context, w.SWIPE, fill = true).follow { on = app.settings.swipeToTurn }.apply { onTap { turns(false, !app.settings.swipeToTurn) } },
        )))
        // Which volume key goes forward, beside them; dimmed while the keys do not turn.
        add(equalRow(context, listOf(
            TickChip(context, w.VOLUME_KEYS, fill = true).follow { on = app.settings.volumeKeys }.apply {
                onTap { update(app.settings.copy(volumeKeys = !app.settings.volumeKeys), inPlace = true) }
            },
            TickChip(context, w.UP_FORWARD, fill = true).follow {
                on = app.settings.volumeUpForward
                isEnabled = app.settings.volumeKeys
            }.apply {
                contentDescription = w.VOLUME_UP
                onTap { if (app.settings.volumeKeys) update(app.settings.copy(volumeUpForward = !app.settings.volumeUpForward), inPlace = true) }
            },
        )), topDp = 10f)

        heading(w.TAP_ON)
        val zones = listOf(TapZones.SIDES, TapZones.BOTH, TapZones.TOPBOTTOM)
        add(Segments(context, listOf(w.SIDES, w.BOTH_FORWARD, w.TOP_BOTTOM)).follow {
            selected = zones.indexOf(app.settings.tapZones).coerceAtLeast(0)
        }.apply {
            onPick { i -> val z = zones[i]; if (app.settings.tapZones != z) update(app.settings.copy(tapZones = z), inPlace = true) }
        })

        // Turned (Tap), the text scrolled (Scroll), or scrolled and turned a screen at a time by taps too.
        heading(w.PAGE_TURN)
        fun turnOf(s: AppSettings): Int = if (!s.scrollText) 0 else if (!s.scrollTaps) 1 else 2
        add(Segments(context, listOf(w.TAP, w.SCROLL, w.TAP_AND_SCROLL)).follow { selected = turnOf(app.settings) }.apply {
            onPick { i ->
                if (turnOf(app.settings) != i) update(app.settings.copy(scrollText = i > 0, scrollTaps = i != 1), inPlace = true)
            }
        })

        // With E-ink on no page turn is animated, whatever is chosen: None shows, dimmed, and the choice is kept.
        heading(w.TURN_ANIMATION)
        add(Segments(context, listOf(w.TURN_SLIDE, w.TURN_CURL, w.TURN_NONE)).follow {
            val s = app.settings
            selected = TurnAnimation.VALUES.indexOf(if (s.stillScreen) TurnAnimation.NONE else s.turnAnimation).coerceAtLeast(0)
            enabled(!s.stillScreen)
        }.apply {
            onPick { i ->
                val a = TurnAnimation.VALUES[i]
                if (!app.settings.stillScreen && app.settings.turnAnimation != a) update(app.settings.copy(turnAnimation = a), inPlace = true)
            }
        })

        heading(w.DIRECTION)
        // Arrows, said in words to TalkBack.
        val directions = listOf(PageDirection.LTR, PageDirection.RTL)
        add(Segments(context, listOf("→", "←"), listOf(w.LTR, w.RTL)).follow {
            selected = directions.indexOf(app.settings.pageDirection).coerceAtLeast(0)
        }.apply {
            icons(directions.map { Icon.ArrowUp to (if (it == PageDirection.RTL) -90f else 90f) })
            onPick { i -> val d = directions[i]; if (app.settings.pageDirection != d) update(app.settings.copy(pageDirection = d), inPlace = true) }
        })
    }
}

/**
 * Screen: keeping it on, E-ink, and how it turns. On a screen 600 dp wide or more Android 16 ignores an app's
 * orientation lock, so that row only says so.
 */
class ScreenPage : SettingsPage(Strings.Settings.SCREEN) {
    override fun fill(context: Context) {
        val w = Strings.Settings
        heading(w.WHILE_READING)
        // E-ink: no motion anywhere; turned on, the day page plain white with Clean ink and the screen not kept on, so Keep
        // screen on is dimmed while it is, as the reader set it.
        add(equalRow(context, listOf(
            TickChip(context, w.KEEP_ON, fill = true).follow {
                on = app.settings.keepScreenOn
                isEnabled = !app.settings.stillScreen
            }.apply {
                onTap { if (!app.settings.stillScreen) update(app.settings.copy(keepScreenOn = !app.settings.keepScreenOn), inPlace = true) }
            },
            TickChip(context, w.STILL, fill = true).follow { on = app.settings.stillScreen }.apply {
                onTap { update(withStillScreen(app.settings, !app.settings.stillScreen), inPlace = true) }
            },
        )))
        add(quietLine(context, w.STILL_SAYS).follow { visibility = if (app.settings.stillScreen) View.VISIBLE else View.GONE })
        heading(w.ORIENTATION)
        if (context.resources.configuration.smallestScreenWidthDp >= 600) {
            add(Label(context, Tokens.BODY, muted = true).apply { text = w.BY_SYSTEM })
            return
        }
        val ways = listOf(Orientation.SYSTEM, Orientation.AUTO, Orientation.PORTRAIT, Orientation.LANDSCAPE)
        add(Segments(context, listOf(w.SYSTEM, w.AUTO, w.PORTRAIT, w.LANDSCAPE)).follow {
            selected = ways.indexOf(app.settings.orientation).coerceAtLeast(0)
        }.apply {
            onPick { i -> val o = ways[i]; if (app.settings.orientation != o) update(app.settings.copy(orientation = o), inPlace = true) }
        })
    }
}
