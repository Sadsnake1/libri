package libri.app.screens.settings

import android.content.Context
import android.view.View
import libri.app.kit.Label
import libri.app.kit.Segments
import libri.app.kit.Strings
import libri.app.kit.TickChip
import libri.app.kit.Tokens
import libri.app.kit.equalRow
import libri.app.kit.quietLine
import libri.core.reader.Orientation
import libri.core.reader.withStillScreen

/**
 * General: keeping the screen on, E-ink and how it turns, then what turns a book's pages and what listening in one marks. How the pages move is in Aa ›
 * Navigation. On a screen 600 dp wide or more Android 16 ignores an app's orientation lock, so that row only says so.
 */
class GeneralPage : SettingsPage(Strings.Settings.GENERAL) {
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
        } else {
            val ways = listOf(Orientation.SYSTEM, Orientation.AUTO, Orientation.PORTRAIT, Orientation.LANDSCAPE)
            add(Segments(context, listOf(w.SYSTEM, w.AUTO, w.PORTRAIT, w.LANDSCAPE)).follow {
                selected = ways.indexOf(app.settings.orientation).coerceAtLeast(0)
            }.apply {
                onPick { i -> val o = ways[i]; if (app.settings.orientation != o) update(app.settings.copy(orientation = o), inPlace = true) }
            })
        }
        turning(context)
    }

    /** What turns the pages, then what listening in a book marks. */
    private fun turning(context: Context) {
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
    }
}
