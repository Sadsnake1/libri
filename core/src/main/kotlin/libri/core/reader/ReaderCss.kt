package libri.core.reader

/*
 * The reader's CSS for the book's pages (LayoutSpec.readerCss): the READER origin, above the engine's sheet and under
 * the book's, but for its !important declarations. Written for the engine's CSS (docs/ENGINE.md): selectors are cut at
 * every comma and :is(), :not(), :has() and pseudo-elements never match, so lists are written out; values are plain (no
 * var() or calc()); `epub:type` as the book writes it, no @namespace.
 *
 * Colors, fonts' @font-face and the page margins are not here: the page view draws paper and ink (a theme change lays
 * nothing out), the app declares the fonts, and the margins inset the whole page (LayoutSpec's width and height).
 */

/** A font the book pages may use: the family name the app declared it under. */
data class BookFont(val family: String)

/** The bundled fonts by their BuiltInFont choice; every BuiltInFont is in it. */
typealias BookFonts = Map<String, BookFont>

/** A bundled font's family, then the system's serif or sans for a letter it lacks. */
private fun fontStack(fonts: BookFonts, font: String): String {
    val name = "\"${fonts.getValue(font).family}\""
    return if (font == BuiltInFont.SANS || font == BuiltInFont.LEXEND) "$name, system-ui, sans-serif" else "$name, Georgia, serif"
}

/** Links in titles, one selector each (no :is()). */
private val HEADING_LINKS = (1..6).flatMap { n -> listOf("h$n a", "h$n a:link", "h$n a:visited") }.joinToString(", ")

/** What the book aligns by an attribute keeps its alignment: more specific than the justify rule, so it wins. */
private val KEPT_ALIGN = listOf("left", "right", "center", "justify").joinToString("\n") { a ->
    listOf("p", "li", "blockquote", "dd").joinToString(", ") { "$it[align=\"$a\"]" } + " { text-align: $a !important; }"
}

/**
 * The reader's sheet: font, size, weight, spacing, indent and alignment. `custom` is the loaded fonts-folder family when
 * one is chosen; Literata stands under it, and in its place until it loads. The same by day and by night.
 */
fun bookCss(s: AppSettings, fonts: BookFonts, custom: BookFont? = null): String {
    val chosen = builtInFont(s.font)
    val shipped = chosen ?: BuiltInFont.LITERATA
    val family = if (custom != null && chosen == null) "\"${custom.family}\", ${fontStack(fonts, BuiltInFont.LITERATA)}" else fontStack(fonts, shipped)
    val hyphens = if (s.hyphenate) "auto" else "manual"
    val weight = jsNumber(s.fontWeight)
    val letter = "${jsNumber(s.letterSpacing / 100)}em"
    val word = "${jsNumber(s.wordSpacing / 100)}em"
    return """html { font-size: ${jsNumber(s.fontSize)}px !important; }
/* The page's margins are the reader's: a book's own on its body (Blood Meridian's 1em left, 2em right, 1em above)
   made its pages narrower than others and lopsided, and the margin setting seemed to do nothing in it. */
html, body { margin-top: 0 !important; margin-right: 0 !important; margin-bottom: 0 !important; margin-left: 0 !important; padding-top: 0 !important; padding-right: 0 !important; padding-bottom: 0 !important; padding-left: 0 !important; }
/* The text in the page's own ink, whatever color the book gives it: the engine's color 0, which the page view draws. */
html, body { color: inherit !important; }
body { font-weight: $weight; }
body * { color: inherit !important; background-color: transparent !important; }
a, a:link, a:visited { text-decoration: underline !important; }
h1, h2, h3 { text-align: center !important; padding-left: 0 !important; padding-right: 0 !important; }
/* Titles sit in the middle of the page: nothing the book sets on one side only
   (an indent, a margin, a float) pulls them off center. */
h1, h2, h3 { text-indent: 0 !important; margin-left: auto !important; margin-right: auto !important; float: none !important; }
$HEADING_LINKS { color: inherit !important; text-decoration: none !important; }
/* The reader's font on every element (a family the book set on em, i, b, a, cite or sup would stay the book's); code
   keeps monospace. */
body, body * { font-family: $family !important; }
pre, code, kbd, samp, tt, pre *, code *, kbd *, samp *, tt * { font-family: monospace !important; }
p, li, blockquote, dd {
  line-height: ${jsNumber(s.lineHeight)} !important;
  letter-spacing: $letter;
  word-spacing: $word;
  font-weight: $weight;
  -webkit-hyphens: $hyphens !important; hyphens: $hyphens !important;
  widows: 2; orphans: 2;
}
p, li, blockquote, dd { text-align: ${if (s.justify) "justify" else "start"} !important; }
$KEPT_ALIGN
p {
  margin-top: 0 !important;
  margin-bottom: ${jsNumber(s.paragraphSpacing)}px !important;
  text-indent: ${jsNumber(s.paragraphIndent)}em !important;
}
p[align="center"], p[style*="center"], blockquote p { text-indent: 0 !important; }
h1 + p, h2 + p, h3 + p, h4 + p, h5 + p, h6 + p, hr + p { text-indent: 0 !important; }
h1, h2, h3, h4, h5, h6 { letter-spacing: $letter; word-spacing: $word; line-height: 1.25 !important; }
[align="left"] { text-align: left; } [align="right"] { text-align: right; }
[align="center"] { text-align: center; } [align="justify"] { text-align: justify; }
img, svg, video { max-width: 100% !important; height: auto; }
figure, picture { max-width: 100% !important; }
pre { white-space: pre-wrap !important; }
aside[epub:type~="footnote"], aside[epub:type~="endnote"], aside[epub:type~="note"], aside[epub:type~="rearnote"] { display: none; }
"""
}
