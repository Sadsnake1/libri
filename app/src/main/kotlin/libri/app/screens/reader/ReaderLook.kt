package libri.app.screens.reader

import android.content.Context
import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import libri.app.ink.InkLayer
import libri.app.ink.InkParams
import libri.app.ink.PaperPainter
import libri.app.ink.PaperParams
import libri.app.kit.Palette
import libri.app.kit.Tokens
import libri.core.reader.HIGHLIGHT_CSS
import libri.core.reader.PageDirection
import libri.core.reader.TurnAnimation
import libri.core.reader.isNightHalf
import libri.core.reader.nightLightLevel
import libri.core.reader.nightLightOf
import libri.core.reader.themeOf

/**
 * The paper and the ink made ready while the book's file opens, at the window's size (the page fills it): a book opened
 * straight into on a cold start (no shelf before it) waited 123 ms for its ink, 429 ms on an image paper (2026-12-20),
 * begun only once the page had its size. Nothing is made twice: the page's own bake takes the one under way.
 */
internal fun ReaderScreen.readyLook(context: Context) {
    val s = app.settings
    val now = themeOf(s)
    val bounds = context.getSystemService(WindowManager::class.java)?.currentWindowMetrics?.bounds ?: return
    val density = context.resources.displayMetrics.density
    PaperPainter.ahead(app.threads, context.assets, PaperParams.of(now.theme, now.dark, colorOf(now.theme.bg, Color.WHITE)), bounds.width(), bounds.height(), density)
    InkParams.of(now.theme, now.dark, s.fontSize, density)?.let { InkLayer.warm(app.threads, it, bounds.width(), bounds.height()) }
}

/** The reading theme's colors on the page, its status lines and everything over it; the bars take the app's palette. */
internal fun ReaderScreen.paint() {
    val s = app.settings
    val now = themeOf(s)
    pen?.pageDark = now.dark
    val bg = colorOf(now.theme.bg, Color.WHITE)
    pen?.paperColor = bg
    val fg = colorOf(now.theme.fg, Color.BLACK)
    root.setBackgroundColor(bg)
    page.look(PaperParams.of(now.theme, now.dark, bg), InkParams.of(now.theme, now.dark, s.fontSize, density), fg)
    selection.layer.pageDark(now.dark)
    marks.look(now.dark, fg)
    statusLines.statusColor = mix(fg, bg, 0.8)
    val strip = topStrip()
    for ((line, over) in listOf(status to false, statusAbove to true)) {
        line.font(s.statusFont, s.statusSize, s.statusWeight, statusLines.statusFace(s.statusFont))
        line.setPadding(insets[2], 0, insets[3], 0)
        line.phoneStrip = over && strip
        line.barRoom = !over
        (line.layoutParams as? FrameLayout.LayoutParams)?.let { lp ->
            lp.gravity = if (over) Gravity.TOP else Gravity.BOTTOM
            lp.topMargin = if (over && !strip) insets[0] else 0
            lp.bottomMargin = 0
            lp.height = if (over && strip) stripHeight() else if (over) band(false) else footBand()
            line.layoutParams = lp
        }
    }
    status.visibility = if (statusShown()) View.VISIBLE else View.GONE
    statusAbove.visibility = if (statusAboveShown()) View.VISIBLE else View.GONE
    bars.night(isNightHalf(s))
    bars.nightLight(nightLightLevel(nightLightOf(s.nightLights, app.palette.dark)) > 0)
    // Everything over the page (bars, drawer, menus, cards, sheets) takes the page's colors while the book is in front.
    pageColors = pagePalette(now.dark, bg, fg)
    if (host.screens.all().lastOrNull() === this) host.pageColors(pageColors)
    bars.repaint()
    // A still (e-ink) screen gets no turn animation, whatever is chosen.
    page.turnStyle = if (s.stillScreen) TurnAnimation.NONE else s.turnAnimation
    // Page direction: right to left turns forward with a swipe to the right, slides and curls from the left, and swaps the sides' taps.
    val rtl = s.pageDirection == PageDirection.RTL
    page.rightToLeft = rtl
    page.gestures?.rightToLeft = rtl
    bars.still(s.stillScreen)
    // No brightness slide along the edges on a still screen, for the Light key's reason: an e-reader has its own light,
    // and a thumb resting on a small reader's edge would set it off.
    page.gestures?.edgeSlide = !s.stillScreen
    // Scrolled text pans with a vertical drag; no sideways swipe turns a page.
    page.gestures?.swipe = s.swipeToTurn && !s.scrollText
    if (s.scrollText) area().let { a -> page.scrollText(a[1], a[3] - a[1]) } else page.scrollText(0f, 0f)
    phoneBars()
    statusLines.refreshStatus()
}

/** A theme's CSS color as an Int; `fallback` for one Android does not read. */
internal fun colorOf(hex: String, fallback: Int): Int = try { Color.parseColor(hex) } catch (e: IllegalArgumentException) { fallback }

/** A highlight's color (its name, as stored) as an Int; yellow for a name or a color not known. */
internal fun highlightColor(name: String): Int = colorOf(HIGHLIGHT_CSS[name] ?: "#FFE04A", Color.YELLOW)

/** The page's palette for everything over it: its paper and text colors; accent and dim stay the theme's. */
private fun ReaderScreen.pagePalette(dark: Boolean, paper: Int, ink: Int): Palette {
    val p = app.themePalette(app.lookOf(app.settings))
    // What is off: by day with E-ink on past the middle, toward the ink, so a panel's black-and-white modes keep it, as
    // they keep the app's (Palette.STILL_SECOND).
    val off = if (Tokens.still && !dark) 0.54 else 0.45
    return Palette(
        id = "page-${Integer.toHexString(paper)}-${Integer.toHexString(ink)}-$dark-${p.id}", dark = dark, surface = paper, ink = ink,
        muted = mix(ink, paper, 0.62), accent = p.accent,
        second = mix(ink, paper, off), shadowDark = (p.shadowDark and 0xFF000000.toInt()) or (ink and 0xFFFFFF), shadowLight = 0,
        edgeLight = p.edgeLight, edgeShade = p.edgeShade, dim = p.dim, paper = paper, text = ink, wash = p.wash,
    )
}

/** `a` at `share` over `b`. */
private fun mix(a: Int, b: Int, share: Double): Int {
    val t = share.coerceIn(0.0, 1.0)
    fun ch(x: Int, y: Int) = (x * t + y * (1 - t)).toInt().coerceIn(0, 255)
    return Color.rgb(ch(Color.red(a), Color.red(b)), ch(Color.green(a), Color.green(b)), ch(Color.blue(a), Color.blue(b)))
}

/**
 * The phone's bars hide while reading and come back with the reader's bars (the status bar may stay). Their icons
 * follow the paper, or the app's palette while the bars are up.
 */
internal fun ReaderScreen.phoneBars() {
    val s = app.settings
    val pageDark = themeOf(s).dark
    val onFrames = if (bars.shown) !app.palette.dark else !pageDark
    app.platform.system.setBars(darkIcons = onFrames, hideNavigation = !bars.shown,
        hideStatus = !s.statusBarWhileReading && !bars.shown, darkNavIcons = onFrames)
}
