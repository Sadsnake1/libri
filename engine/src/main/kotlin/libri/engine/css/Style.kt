package libri.engine.css

/**
 * What the cascade worked out for one element, lengths in CSS px, already resolved. The first group is handed down to
 * children; the second starts fresh on every element.
 */
class Style {
    // Handed down.
    @JvmField var family = 0
    @JvmField var size = 16f
    @JvmField var weight = 400
    @JvmField var italic = false

    /** A line's height: `lineHeightPx` when it is 0 or more, else `lineHeightTimes` × the font size, else the font's own. */
    @JvmField var lineHeightTimes = -1f
    @JvmField var lineHeightPx = -1f
    @JvmField var align = Key.START
    @JvmField var indent = 0f
    @JvmField var color = 0
    @JvmField var colorSet = false
    @JvmField var letterSpacing = 0f
    @JvmField var wordSpacing = 0f
    @JvmField var transform = Key.NONE
    @JvmField var whiteSpace = Key.NORMAL
    @JvmField var hyphens = Key.MANUAL

    /** The book itself centers or right-aligns this element or one around it: the reader's alignment leaves it alone. */
    @JvmField var keepAlign = false
    @JvmField var orphans = 2
    @JvmField var widows = 2

    /** NORMAL, SMALL_CAPS or ALL_SMALL_CAPS. */
    @JvmField var variant = Key.NORMAL

    /** The marker a list item of this element gets: a [Key] list type, or NONE. */
    @JvmField var listType = Key.DISC

    /** Whether a list item's marker stands inside its first line (`list-style-position: inside`). */
    @JvmField var listInside = false

    /** RTL or LTR, from `direction` and the `dir` attribute. */
    @JvmField var direction = Key.LTR

    /**
     * How far the text's baseline sits below the line's, in px (negative is up): sub, super and `position: relative`. Not
     * inherited in CSS, but what is inside a raised element is raised with it, so it adds up from parent to child.
     */
    @JvmField var shift = 0f

    /** The lines drawn with the text, [UNDERLINE] and [LINE_THROUGH]; a parent's are drawn through its children's text too. */
    @JvmField var decoration = 0

    // Fresh on every element.
    @JvmField var display = Key.INLINE
    @JvmField var marginTop = 0f
    @JvmField var marginRight = 0f
    @JvmField var marginBottom = 0f
    @JvmField var marginLeft = 0f
    @JvmField var paddingTop = 0f
    @JvmField var paddingRight = 0f
    @JvmField var paddingBottom = 0f
    @JvmField var paddingLeft = 0f
    @JvmField var breakBefore = Key.AUTO
    @JvmField var breakAfter = Key.AUTO
    @JvmField var breakInside = Key.AUTO
    @JvmField var background = 0

    /** Border widths in px and their colors (0 for the text's): lines round table cells, and above and below a block. */
    @JvmField var borderTop = 0f
    @JvmField var borderRight = 0f
    @JvmField var borderBottom = 0f
    @JvmField var borderLeft = 0f
    @JvmField var borderTopColor = 0
    @JvmField var borderRightColor = 0
    @JvmField var borderBottomColor = 0
    @JvmField var borderLeftColor = 0
    /** The border above or below a block is `double`: two lines, a third of its width each, a third apart. */
    @JvmField var borderTopDouble = false
    @JvmField var borderBottomDouble = false

    /** Each side's border style (NONE, SOLID or DOUBLE): a side's width counts only where its style is not none, as in CSS. */
    @JvmField var borderTopStyle = Key.NONE
    @JvmField var borderRightStyle = Key.NONE
    @JvmField var borderBottomStyle = Key.NONE
    @JvmField var borderLeftStyle = Key.NONE

    /** A table cell's vertical place in its row: TOP, MIDDLE or BOTTOM (`vertical-align`, `valign`). */
    @JvmField var cellAlign = Key.MIDDLE

    /** LEFT, RIGHT or NONE (`float`), and what `clear` asks for: LEFT, RIGHT, BOTH or NONE. */
    @JvmField var float = Key.NONE
    @JvmField var clear = Key.NONE

    /** The height a book asks for, in px, or -1 for auto (pictures read it). */
    @JvmField var height = -1f

    /** The width a book asks for, in px, or -1 for auto. */
    @JvmField var width = -1f

    /** The left and right margins are `auto`: a block with a width stands in the middle (both) or to the right (left only). */
    @JvmField var autoLeft = false
    @JvmField var autoRight = false

    /** The platform's face for this family, weight and slant; found on first use (see FontBook.face). */
    @JvmField var face = -1

    /** The style every child with no rule of its own shares; made on first need. */
    @JvmField var plainChild: Style? = null

    /** The largest this text may be, in px ([Styler.headingCaps]). Inherited. */
    @JvmField var sizeCap = Float.MAX_VALUE

    /** The nearest lang (or xml:lang) of the element and those round it; null, the book's own. Inherited. */
    @JvmField var lang: String? = null

    /** A new style holding what this one hands down. */
    fun child(): Style {
        val c = Style()
        c.family = family; c.size = size; c.weight = weight; c.italic = italic
        c.lineHeightTimes = lineHeightTimes; c.lineHeightPx = lineHeightPx; c.align = align; c.indent = indent
        c.color = color; c.colorSet = colorSet; c.letterSpacing = letterSpacing; c.wordSpacing = wordSpacing
        c.transform = transform; c.whiteSpace = whiteSpace; c.hyphens = hyphens; c.orphans = orphans; c.widows = widows
        c.keepAlign = keepAlign
        c.variant = variant; c.listType = listType; c.shift = shift; c.decoration = decoration; c.listInside = listInside; c.direction = direction
        c.face = face
        c.lang = lang
        c.sizeCap = sizeCap
        return c
    }

    /**
     * The height of a line of this element's text, in px, given its font's ascent and descent in em. A fixed one (px, pt,
     * em, %) is never under [LEAST_FIXED_LINE] times the text: lower, lines overlap. A multiple is 1 at least (a book's
     * large heading at 0.8 would set its lines over each other); the reader's Line, from 1.0, stays as set.
     */
    fun lineHeight(ascent: Float, descent: Float, lineGap: Float): Float = when {
        lineHeightPx >= 0f -> maxOf(lineHeightPx, LEAST_FIXED_LINE * size)
        lineHeightTimes >= 0f -> maxOf(lineHeightTimes, 1f) * size
        else -> (ascent + descent + lineGap) * size
    }

    companion object {
        /** The least a fixed line height is, as times its text's size. */
        const val LEAST_FIXED_LINE = 1.15f

        /** [decoration] bits. */
        const val UNDERLINE = 1
        const val LINE_THROUGH = 2
    }
}
