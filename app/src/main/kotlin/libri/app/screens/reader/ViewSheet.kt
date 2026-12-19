package libri.app.screens.reader

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import libri.app.kit.Icon
import libri.app.kit.Segments
import libri.app.kit.SheetPanel
import libri.app.kit.Strings
import libri.app.kit.Tokens
import libri.app.kit.cardTitle
import libri.app.shell.Sheet
import libri.core.reader.NAV_GROUPS
import libri.core.reader.NavGroup
import libri.core.reader.Navigation
import libri.core.reader.PageDirection
import libri.core.reader.PageFit
import libri.core.reader.fitInert
import libri.core.reader.pagesInert

/**
 * View, for a PDF or a comic: fit, pages, flow, reading direction, and a PDF's pages light or dark; each change shows on
 * the page behind at once. While pages are scrolled, Pages and Fit do nothing and their options are off.
 */
class ViewSheet(private val screen: PagedScreen) : Sheet() {
    override val clear: Boolean get() = true

    override fun create(context: Context): View {
        val panel = SheetPanel(context, null, host.bottomInset())
        var now: Navigation = screen.navigation()
        val tracks = HashMap<String, Segments>()
        fun cardsOf(id: String): List<Pair<String, String>> {
            val g = NAV_GROUPS.first { it.id == id }
            // Content, the third fit, is the app's word; the sheet's older cards keep theirs in core.
            return if (id == NavGroup.FIT) g.cards + (PageFit.CONTENT to Strings.Paged.FIT_CONTENT) else g.cards
        }
        val fits = cardsOf(NavGroup.FIT).map { it.first }
        fun paint() {
            tracks[NavGroup.PAGES]?.enabled(!pagesInert(now.move))
            tracks[NavGroup.FIT]?.enabled(!fitInert(now.move))
            tracks[NavGroup.FIT]?.selected = fits.indexOf(now.fit).coerceAtLeast(0)
        }
        fun group(id: String): LinearLayout {
            val g = NAV_GROUPS.first { it.id == id }
            val cards = cardsOf(id)
            val keys = cards.map { it.first }
            // The reading direction as arrows, said in words.
            val arrows = id == NavGroup.DIRECTION
            val labels = if (arrows) keys.map { if (it == PageDirection.RTL) "←" else "→" } else cards.map { it.second }
            val track = Segments(context, labels, if (arrows) cards.map { it.second } else null)
            track.selected = keys.indexOf(valueOf(now, id)).coerceAtLeast(0)
            track.onPick { i ->
                if ((id == NavGroup.PAGES && pagesInert(now.move)) || (id == NavGroup.FIT && fitInert(now.move))) {
                    track.selected = keys.indexOf(valueOf(now, id)).coerceAtLeast(0)
                    return@onPick
                }
                screen.pick(id, keys[i])
                now = screen.navigation()
                paint()
            }
            if (arrows) track.icons(keys.map { Icon.ArrowUp to (if (it == PageDirection.RTL) -90f else 90f) })
            tracks[id] = track
            return column(context, g.name, track)
        }
        panel.body.addView(row(context, group(NavGroup.FIT), group(NavGroup.PAGES)), wide())
        panel.body.addView(group(NavGroup.MOVE), wide())
        val direction = group(NavGroup.DIRECTION)
        if (screen.isPdf) {
            val pdf = Segments(context, listOf(Strings.Paged.LIGHT_PAGES, Strings.Paged.DARK_PAGES))
            pdf.selected = if (screen.pdfDark()) 1 else 0
            pdf.onPick { i -> screen.pdfDark(i == 1) }
            panel.body.addView(row(context, direction, column(context, Strings.Paged.PDF_PAGES, pdf)), wide())
        } else {
            panel.body.addView(row(context, direction, null), wide())
        }
        paint()
        return panel
    }

    private fun column(context: Context, name: String, track: View): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        clipChildren = false
        clipToPadding = false
        addView(cardTitle(context, name))
        addView(track, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    /** Two groups side by side, sharing the width (the second may be none: the first then keeps half). */
    private fun row(context: Context, first: View, second: View?): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        clipChildren = false
        clipToPadding = false
        addView(first, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val gap = Tokens.dp(context, 12f)
        if (second != null) addView(second, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = gap })
        else addView(View(context), LinearLayout.LayoutParams(0, 1, 1f).apply { leftMargin = gap })
    }

    private fun valueOf(n: Navigation, group: String): String = when (group) {
        NavGroup.FIT -> n.fit
        NavGroup.PAGES -> n.pages
        NavGroup.MOVE -> n.move
        else -> n.direction
    }

    private fun wide() = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
}

/** The sun's sheet for a PDF or a comic, as a book's Light sheet: brightness, then the night light. */
class PagedLightSheet(private val screen: PagedScreen) : Sheet() {
    override val clear: Boolean get() = true

    override fun create(context: Context): View {
        val panel = SheetPanel(context, null, host.bottomInset())
        val app = host.app
        val (brightness, warmth) = lightRows(host, context) { app.saveSettings(it); screen.applyControls() }
        panel.body.addView(brightness, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        panel.body.addView(warmth, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = Tokens.dp(context, 8f)
        })
        return panel
    }
}
