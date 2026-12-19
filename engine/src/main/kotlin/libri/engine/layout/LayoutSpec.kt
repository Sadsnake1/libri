package libri.engine.layout

/**
 * Everything about the page that changes how a chapter is laid out. Two specs with the same [key] give the same pages,
 * so the key names a saved page index. Colors are not here: a new theme redraws, it does not lay out.
 */
class LayoutSpec(
    /** The text area of a page, in CSS px. */
    @JvmField val width: Float,
    @JvmField val height: Float,
    /** The reader's type size: the px that `1rem` and an unstyled paragraph get. */
    @JvmField val fontSize: Float,
    /** The reader's reading font, by family name; used wherever a book names no font the app has. */
    @JvmField val family: String,
    /** The reader's settings as a style sheet, see core `ReaderCss`. Empty for none. */
    @JvmField val readerCss: String = "",
    /** The book's language tag, for hyphenation and line breaking; empty when unknown. */
    @JvmField val language: String = "",
    /** A chapter's opening paragraph begins with a large first letter, the words after it in small capitals. */
    @JvmField val dropCaps: Boolean = false,
    /**
     * Libri's way of setting a book: chapter openings a sixth of the page down, headings sized for a small screen with balanced
     * lines, indents held to the page's width, one scene-break mark. False: the book's own.
     */
    @JvmField val libriSetting: Boolean = false,
) {
    companion object {
        /** Raise with every engine change that could move a line or a page break: every saved page index is made again. */
        const val LAYOUT_VERSION = 42

        /** In Libri's way ([libriSetting]): the largest an h1, an h2 and every smaller heading may be, in the reader's text size. */
        @JvmField val HEADING_SIZES = floatArrayOf(1.6f, 1.35f, 1.15f)
    }

    /** Names this spec in file names and maps. Changes when, and only when, pages could change. */
    val key: String by lazy {
        val text = "$LAYOUT_VERSION|$width|$height|$fontSize|$family|$language|$readerCss" + (if (dropCaps) "|caps" else "") + (if (libriSetting) "|set" else "")
        var h = -0x340d631b7bdddcdbL // FNV-1a, 64 bit
        for (c in text) h = (h xor c.code.toLong()) * 0x100000001b3L
        java.lang.Long.toHexString(h)
    }
}
