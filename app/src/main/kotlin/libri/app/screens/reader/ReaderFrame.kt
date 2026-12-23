package libri.app.screens.reader

import libri.app.kit.Tokens
import libri.core.reader.BookFont
import libri.core.reader.BookFonts
import libri.core.reader.BuiltInFont
import libri.core.reader.EndMargins
import libri.core.reader.StatusItem
import libri.core.reader.bookCss
import libri.core.reader.builtInFont
import libri.core.reader.customFaceName
import libri.core.reader.customFamily
import libri.core.reader.endMargins
import libri.core.reader.sideMargins
import libri.engine.layout.LayoutSpec

/*
 * Where the text stands on the screen: the text area inside the margins and status bands, the window scrolled text is
 * seen through, and the layout spec the engine lays the pages out with.
 */

/**
 * The family the engine sets unstyled text in. A fonts-folder font counts once declared; until then Literata stands in,
 * and the book is laid out again when it is.
 */
internal fun ReaderScreen.readingFamily(): String {
    val folderFont = customFamily(app.settings.font)
    if (folderFont != null) {
        if (app.fonts.isDeclared(folderFont)) return customFaceName(folderFont)
        app.fonts.declareSoon(folderFont) { ok -> if (ok && !closed && reader != null) applySettings() }
    }
    return builtInFont(app.settings.font) ?: BuiltInFont.LITERATA
}

private fun ReaderScreen.folderBookFont(): BookFont? =
    customFamily(app.settings.font)?.takeIf { app.fonts.isDeclared(it) }?.let { BookFont(customFaceName(it)) }

/** A status line's height in px, with room for the progress bar or not. */
internal fun ReaderScreen.band(bar: Boolean): Int = StatusLine.band(root.context, Tokens.sp(root.context, app.settings.statusSize.toFloat()), bar)

/** The foot line's height in px: always with the progress bar's room, so toggling the bar does not re-lay the pages. */
internal fun ReaderScreen.footBand(): Int = band(true)

/** Whether the status line under the text has anything to show. */
internal fun ReaderScreen.statusShown(): Boolean {
    val s = app.settings
    return s.progressBar || listOf(s.statusLeft, s.statusMiddle, s.statusRight).any { it != StatusItem.NONE }
}

/** Whether the status line over the text has anything to show. */
internal fun ReaderScreen.statusAboveShown(): Boolean {
    val s = app.settings
    return listOf(s.statusTopLeft, s.statusTopMiddle, s.statusTopRight).any { it != StatusItem.NONE }
}

/** Whether the top line stands in the phone's status-bar band, with the phone's own bar hidden while reading. */
internal fun ReaderScreen.topStrip(): Boolean = statusAboveShown() && !app.settings.statusBarWhileReading && insets[0] > 0

/** The top line's height in the phone's band: what its words need, or down past the camera cutout, at most the band. */
internal fun ReaderScreen.stripHeight(): Int {
    val camera = root.rootWindowInsets?.displayCutout?.boundingRects?.filter { it.top <= 0 }?.maxOfOrNull { it.bottom } ?: 0
    return minOf(insets[0], maxOf(band(false), camera))
}

/** What a card over the page keeps clear of at the top and foot, in px: the phone's bars and the page's status lines. */
internal fun ReaderScreen.cardSafe(): IntArray {
    val above = if (statusAboveShown() && !topStrip()) band(false) else 0
    val below = if (statusShown()) footBand() else 0
    return intArrayOf(insets[0] + above, insets[1] + below)
}

/** What the top margin begins at: under the phone's bar and the status line over the text, in px. */
private fun ReaderScreen.head(): Int =
    if (topStrip()) stripHeight() else insets[0] + if (statusAboveShown()) band(false) else 0

/** What the bottom margin ends at: over the status line under the text, in px. */
private fun ReaderScreen.foot(): Int = viewH - if (statusShown()) footBand() else 0

/** The top and bottom margins this page has the room for. */
internal fun ReaderScreen.endMarginsNow(): EndMargins = endMargins(((foot() - head()) / density).toDouble(), app.settings)

/** The text area in pixels: left, top, right, bottom. */
internal fun ReaderScreen.area(): FloatArray {
    val s = app.settings
    val d = density
    val sides = sideMargins(((viewW - insets[2] - insets[3]) / d).toDouble(), s)
    val left = insets[2] + sides.left.toFloat() * d
    val right = viewW - insets[3] - sides.right.toFloat() * d
    val ends = endMarginsNow()
    val top = head() + ends.top.toFloat() * d
    val bottom = foot() - ends.bottom.toFloat() * d
    return floatArrayOf(left, top, right, bottom)
}

internal fun ReaderScreen.specNow(): LayoutSpec {
    val s = app.settings
    val a = area()
    val d = density
    pages?.let { it.left = a[0]; it.top = a[1]; it.right = a[2]; it.scale = d }
    selection.reframe(a[0], a[1] + (pages?.scrolled ?: 0f), d)
    // Scrolled text: the text area is the window the pages scroll through.
    if (s.scrollText) page.scrollText(a[1], a[3] - a[1]) else page.scrollText(0f, 0f)
    val width = ((a[2] - a[0]) / d).coerceAtLeast(100f)
    val height = ((a[3] - a[1]) / d).coerceAtLeast(100f)
    return LayoutSpec(width, height, s.fontSize.toFloat(), readingFamily(), readerCss(), if (text != null) bookLanguage else "", dropCaps = s.dropCaps, libriSetting = true)
}

/** The reader's style sheet; the shipped fonts are declared to the shaper under their settings ids. */
private fun ReaderScreen.readerCss(): String = bookCss(app.settings, SHIPPED_FONTS, folderBookFont())

private val SHIPPED_FONTS: BookFonts =
    listOf(BuiltInFont.LITERATA, BuiltInFont.SANS, BuiltInFont.BASKERVILLE, BuiltInFont.MERRIWEATHER, BuiltInFont.READERLY, BuiltInFont.LEXEND)
    .associateWith { BookFont(it) }
