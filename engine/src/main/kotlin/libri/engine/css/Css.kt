package libri.engine.css

/** The properties the engine reads, by number. A property not listed here is dropped when a sheet is parsed. */
object Prop {
    const val DISPLAY = 0
    const val MARGIN_TOP = 1
    const val MARGIN_RIGHT = 2
    const val MARGIN_BOTTOM = 3
    const val MARGIN_LEFT = 4
    const val PADDING_TOP = 5
    const val PADDING_RIGHT = 6
    const val PADDING_BOTTOM = 7
    const val PADDING_LEFT = 8
    const val FONT_SIZE = 9
    const val FONT_STYLE = 10
    const val FONT_WEIGHT = 11
    const val FONT_FAMILY = 12
    const val LINE_HEIGHT = 13
    const val TEXT_ALIGN = 14
    const val TEXT_INDENT = 15
    const val COLOR = 16
    const val BREAK_BEFORE = 17
    const val BREAK_AFTER = 18
    const val BREAK_INSIDE = 19
    const val TEXT_TRANSFORM = 20
    const val LETTER_SPACING = 21
    const val WORD_SPACING = 22
    const val WHITE_SPACE = 23
    const val FONT_VARIANT = 24
    const val VERTICAL_ALIGN = 25
    const val TEXT_DECORATION = 26
    const val BACKGROUND_COLOR = 27
    const val WIDTH = 28
    const val HEIGHT = 29
    const val MAX_WIDTH = 30
    const val FLOAT = 31
    const val CLEAR = 32
    const val LIST_STYLE_TYPE = 33
    const val HYPHENS = 34
    const val DIRECTION = 35
    const val WRITING_MODE = 36
    const val ORPHANS = 37
    const val WIDOWS = 38
    const val POSITION = 39
    const val TOP = 40
    const val BOTTOM = 41
    const val BORDER_TOP_WIDTH = 42
    const val BORDER_RIGHT_WIDTH = 43
    const val BORDER_BOTTOM_WIDTH = 44
    const val BORDER_LEFT_WIDTH = 45
    const val BORDER_TOP_COLOR = 46
    const val BORDER_RIGHT_COLOR = 47
    const val BORDER_BOTTOM_COLOR = 48
    const val BORDER_LEFT_COLOR = 49
    const val LIST_STYLE_POSITION = 50
    /** A border's style above and below a block: only `double` is drawn otherwise than as one line. */
    const val BORDER_TOP_STYLE = 51
    const val BORDER_BOTTOM_STYLE = 52
    const val BORDER_RIGHT_STYLE = 53
    const val BORDER_LEFT_STYLE = 54
    const val LEFT = 55
    const val COUNT = 56

    /** The number for a property's name as written in a sheet (already lower case), or -1. */
    fun of(name: String): Int = BY_NAME[name] ?: -1

    private val BY_NAME = hashMapOf(
        "display" to DISPLAY, "margin-top" to MARGIN_TOP, "margin-right" to MARGIN_RIGHT, "margin-bottom" to MARGIN_BOTTOM,
        "margin-left" to MARGIN_LEFT, "padding-top" to PADDING_TOP, "padding-right" to PADDING_RIGHT, "padding-bottom" to PADDING_BOTTOM,
        "padding-left" to PADDING_LEFT, "font-size" to FONT_SIZE, "font-style" to FONT_STYLE, "font-weight" to FONT_WEIGHT,
        "font-family" to FONT_FAMILY, "line-height" to LINE_HEIGHT, "text-align" to TEXT_ALIGN, "text-indent" to TEXT_INDENT,
        "color" to COLOR, "break-before" to BREAK_BEFORE, "page-break-before" to BREAK_BEFORE, "break-after" to BREAK_AFTER,
        "page-break-after" to BREAK_AFTER, "break-inside" to BREAK_INSIDE, "page-break-inside" to BREAK_INSIDE,
        "text-transform" to TEXT_TRANSFORM, "letter-spacing" to LETTER_SPACING, "word-spacing" to WORD_SPACING,
        "white-space" to WHITE_SPACE, "font-variant" to FONT_VARIANT, "font-variant-caps" to FONT_VARIANT, "vertical-align" to VERTICAL_ALIGN,
        "text-decoration" to TEXT_DECORATION, "text-decoration-line" to TEXT_DECORATION, "background-color" to BACKGROUND_COLOR,
        "width" to WIDTH, "height" to HEIGHT, "max-width" to MAX_WIDTH, "float" to FLOAT, "clear" to CLEAR,
        "list-style-type" to LIST_STYLE_TYPE, "hyphens" to HYPHENS, "-webkit-hyphens" to HYPHENS, "-epub-hyphens" to HYPHENS,
        "direction" to DIRECTION, "writing-mode" to WRITING_MODE, "-epub-writing-mode" to WRITING_MODE,
        "-webkit-writing-mode" to WRITING_MODE, "orphans" to ORPHANS, "widows" to WIDOWS,
        "position" to POSITION, "top" to TOP, "bottom" to BOTTOM, "left" to LEFT,
        "border-top-width" to BORDER_TOP_WIDTH, "border-right-width" to BORDER_RIGHT_WIDTH, "border-bottom-width" to BORDER_BOTTOM_WIDTH,
        "border-left-width" to BORDER_LEFT_WIDTH, "border-top-color" to BORDER_TOP_COLOR, "border-right-color" to BORDER_RIGHT_COLOR,
        "border-bottom-color" to BORDER_BOTTOM_COLOR, "border-left-color" to BORDER_LEFT_COLOR, "list-style-position" to LIST_STYLE_POSITION,
        "border-top-style" to BORDER_TOP_STYLE, "border-bottom-style" to BORDER_BOTTOM_STYLE,
        "border-right-style" to BORDER_RIGHT_STYLE, "border-left-style" to BORDER_LEFT_STYLE,
    )
}

/** Keyword values, by number. One list for every property keeps a declaration to a few plain fields. */
object Key {
    const val NONE = 0
    const val BLOCK = 1
    const val INLINE = 2
    const val INLINE_BLOCK = 3
    const val LIST_ITEM = 4
    const val TABLE = 5
    const val TABLE_ROW = 6
    const val TABLE_CELL = 7
    const val NORMAL = 8
    const val ITALIC = 9
    const val BOLD = 10
    const val LEFT = 11
    const val RIGHT = 12
    const val CENTER = 13
    const val JUSTIFY = 14
    const val AUTO = 15
    const val ALWAYS = 16
    const val AVOID = 17
    const val UPPERCASE = 18
    const val LOWERCASE = 19
    const val CAPITALIZE = 20
    const val SMALL_CAPS = 21
    const val PRE = 22
    const val NOWRAP = 23
    const val PRE_WRAP = 24
    const val SUB = 25
    const val SUPER = 26
    const val UNDERLINE = 27
    const val LINE_THROUGH = 28
    const val BOTH = 29
    const val RTL = 30
    const val LTR = 31
    const val VERTICAL_RL = 32
    const val HORIZONTAL_TB = 33
    const val MANUAL = 34
    const val BASELINE = 35
    const val RELATIVE = 36
    const val ALL_SMALL_CAPS = 37
    const val DISC = 38
    const val CIRCLE = 39
    const val SQUARE = 40
    const val DECIMAL = 41
    const val LOWER_ALPHA = 42
    const val UPPER_ALPHA = 43
    const val LOWER_ROMAN = 44
    const val UPPER_ROMAN = 45
    const val START = 46
    const val END = 47
    const val TOP = 48
    const val MIDDLE = 49
    const val BOTTOM = 50
    const val INSIDE = 51
    const val OUTSIDE = 52
    const val LOWER_GREEK = 53
    const val LEADING_ZERO = 54
    const val THIN = 55
    const val MEDIUM = 56
    const val THICK = 57
    const val HIDDEN = 58
    const val DOUBLE = 59
    const val SOLID = 60
    const val ABSOLUTE = 61
    const val FIXED = 62
    const val UNKNOWN = -1

    fun of(word: String): Int = BY_NAME[word] ?: UNKNOWN

    /** Whether a keyword names a list marker (or `none`), as `list-style-type` takes it. */
    fun isListType(key: Int): Boolean = key == NONE || key in DISC..UPPER_ROMAN || key == LOWER_GREEK || key == LEADING_ZERO

    private val BY_NAME = hashMapOf(
        "none" to NONE, "block" to BLOCK, "inline" to INLINE, "inline-block" to INLINE_BLOCK, "list-item" to LIST_ITEM,
        "table" to TABLE, "table-row" to TABLE_ROW, "table-cell" to TABLE_CELL, "normal" to NORMAL, "italic" to ITALIC,
        "oblique" to ITALIC, "bold" to BOLD, "bolder" to BOLD, "left" to LEFT, "start" to START, "right" to RIGHT, "end" to END,
        "center" to CENTER, "justify" to JUSTIFY, "auto" to AUTO, "always" to ALWAYS, "page" to ALWAYS, "column" to ALWAYS,
        "avoid" to AVOID, "avoid-page" to AVOID, "uppercase" to UPPERCASE, "lowercase" to LOWERCASE, "capitalize" to CAPITALIZE,
        "small-caps" to SMALL_CAPS, "pre" to PRE, "nowrap" to NOWRAP, "pre-wrap" to PRE_WRAP, "sub" to SUB, "super" to SUPER,
        "underline" to UNDERLINE, "line-through" to LINE_THROUGH, "both" to BOTH, "rtl" to RTL, "ltr" to LTR,
        "vertical-rl" to VERTICAL_RL, "horizontal-tb" to HORIZONTAL_TB, "manual" to MANUAL,
        "flex" to BLOCK, "grid" to BLOCK, "table-row-group" to BLOCK, "table-header-group" to BLOCK, "table-footer-group" to BLOCK,
        "table-caption" to BLOCK, "flow-root" to BLOCK,
        "baseline" to BASELINE, "relative" to RELATIVE, "absolute" to ABSOLUTE, "fixed" to FIXED, "all-small-caps" to ALL_SMALL_CAPS,
        "disc" to DISC, "circle" to CIRCLE, "square" to SQUARE, "decimal" to DECIMAL, "decimal-leading-zero" to LEADING_ZERO,
        "lower-alpha" to LOWER_ALPHA, "lower-latin" to LOWER_ALPHA, "upper-alpha" to UPPER_ALPHA, "upper-latin" to UPPER_ALPHA,
        "lower-roman" to LOWER_ROMAN, "upper-roman" to UPPER_ROMAN, "lower-greek" to LOWER_GREEK,
        "top" to TOP, "middle" to MIDDLE, "bottom" to BOTTOM, "text-top" to TOP, "text-bottom" to BOTTOM, "inside" to INSIDE, "outside" to OUTSIDE,
        "thin" to THIN, "medium" to MEDIUM, "thick" to THICK, "hidden" to HIDDEN, "double" to DOUBLE,
        "solid" to SOLID, "dotted" to SOLID, "dashed" to SOLID, "groove" to SOLID, "ridge" to SOLID, "inset" to SOLID, "outset" to SOLID, "table-column" to NONE, "table-column-group" to NONE,
    )
}

/**
 * One declaration, parsed once. `kind` says which field holds the value: a length or a bare number ([num]), a keyword
 * ([key]), a color ([key] as ARGB), text ([text], a font family list) or `inherit`.
 */
class Decl(
    @JvmField val prop: Int,
    @JvmField val kind: Int,
    @JvmField val num: Float,
    @JvmField val key: Int,
    @JvmField val text: String?,
    @JvmField val important: Boolean,
) {
    companion object {
        const val PX = 0
        const val EM = 1
        const val REM = 2
        const val PERCENT = 3
        const val NUMBER = 4
        const val KEYWORD = 5
        const val COLOR = 6
        const val TEXT = 7
        const val INHERIT = 8
    }
}

/** A font a book brings with it: `@font-face`. The file is read only when a page needs the face. */
class FontFaceRule(
    @JvmField val family: String,
    @JvmField val weight: Int,
    @JvmField val italic: Boolean,
    /** The font file's path inside the book. */
    @JvmField val path: String,
)
