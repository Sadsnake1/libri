package libri.engine.css

import libri.engine.text.FontBook
import libri.engine.util.IntList
import libri.engine.xml.Dom
import libri.engine.xml.Name

/** The cascade, one per chapter laid out. Elements no rule touches share their parent's "plain child" style. */
class Styler(private val set: StyleSet, private val fonts: FontBook, private val parser: CssParser, private val rootSize: Float) {
    /** The largest each heading, h1 to h6, may be, in px (LayoutSpec.libriSetting); null, as the book has them. */
    var headingCaps: FloatArray? = null
    /** The page's height, in px: how far up an element must be moved to be off the page. */
    var pageHeight = Float.MAX_VALUE

    private val candidates = IntList(32)
    private val inlineStyles = HashMap<String, Array<Decl>>()

    /** What a rem is: the reader's size, scaled as the book scales its root (`html { font-size: 62.5% }`). */
    private var remSize = rootSize

    /** The style of the document itself: the reader's font and size, everything else at its start value. */
    fun root(defaultFamily: Int): Style {
        val s = Style()
        s.family = defaultFamily
        s.size = rootSize
        s.display = Key.BLOCK
        return s
    }

    /** The style of element `node`, a child of an element styled `parent`; `width` is what a percent is taken of. */
    fun style(dom: Dom, node: Int, parent: Style, width: Float): Style {
        if (dom.tag[node] == Name.HTML) pageWidth = width
        candidates.clear()
        set.candidates(dom.tag[node], dom.idOf[node], dom.classes, dom.c0[node], dom.c1[node], candidates)
        var n = 0
        val list = candidates.data
        for (i in 0 until candidates.size) if (set.rules[list[i]].selector.matches(dom, node)) list[n++] = list[i]
        val styleAttr = dom.attr(node, Name.STYLE)
        val hinted = hasHints(dom, node)
        val langAttr = dom.attr(node, Name.LANG).let { if (it >= 0) it else dom.attr(node, Name.XML_LANG) }
        if (n == 0 && styleAttr < 0 && !hinted && langAttr < 0) {
            return parent.plainChild ?: parent.child().also { parent.plainChild = it }
        }
        sort(list, n)
        if (dom.tag[node] == Name.HTML) remSize = rootSize * bookRoot(list, n, styleAttr, dom) / DEFAULT_SIZE
        val s = parent.child()
        s.face = -1
        // A passage's own language, for its hyphenation.
        if (langAttr >= 0) s.lang = String(dom.chars, dom.attrV0[langAttr], dom.attrV1[langAttr] - dom.attrV0[langAttr]).trim()
        relative = false; outOfFlow = false; top = Float.NaN; placedTop = Float.NaN; bottom = Float.NaN; left = Float.NaN; hintAlign = -1
        if (hinted) hints(dom, node, s, parent, width, true)
        val inline = if (styleAttr < 0) null else inlineDecls(String(dom.chars, dom.attrV0[styleAttr], dom.attrV1[styleAttr] - dom.attrV0[styleAttr]))
        // Font size first: every em below is measured in it.
        for (pass in 0..1) {
            for (i in 0 until n) {
                val r = set.rules[list[i]]
                for (d in r.decls) if (d.prop == Prop.FONT_SIZE && d.important == (pass == 1)) fontSize(s, d, parent, r.origin == StyleSheet.BOOK)
            }
            if (inline != null) for (d in inline) if (d.prop == Prop.FONT_SIZE && d.important == (pass == 1)) fontSize(s, d, parent, true)
        }
        // Libri's way: a heading, and anything in it, no larger than suits a small screen; a book's own smaller size is kept.
        val caps = headingCaps
        if (caps != null) {
            val tag = dom.tag[node]
            if (tag in Name.H1..Name.H6) s.sizeCap = minOf(s.sizeCap, caps[tag - Name.H1])
            if (s.size > s.sizeCap) s.size = s.sizeCap
        }
        // Then the rest in cascade order, important ones last, noting the book's own alignment, indent and top margin.
        var bookAlign = hintAlign
        var ownAlign = false
        bookIndent = Float.NaN
        bookTop = Float.NaN
        // HTML's hints stand where a browser puts them: after the engine's and the reader's rules, before the book's.
        var hintsDone = !hinted
        for (i in 0 until n) {
            val r = set.rules[list[i]]
            if (!hintsDone && r.origin == StyleSheet.BOOK) { hints(dom, node, s, parent, width, false); hintsDone = true }
            for (d in r.decls) if (!d.important) { apply(s, d, parent, width); if (r.origin == StyleSheet.BOOK) { bookAlign = alignOf(d, bookAlign); bookShape(s, d) } }
        }
        if (!hintsDone) hints(dom, node, s, parent, width, false)
        if (inline != null) for (d in inline) if (!d.important) { apply(s, d, parent, width); bookAlign = alignOf(d, bookAlign); ownAlign = ownAlign || d.prop == Prop.TEXT_ALIGN; bookShape(s, d) }
        for (i in 0 until n) { val r = set.rules[list[i]]; if (r.origin == StyleSheet.BOOK) for (d in r.decls) if (d.important) { apply(s, d, parent, width); bookAlign = alignOf(d, bookAlign); bookShape(s, d) } }
        if (inline != null) for (d in inline) if (d.important) { apply(s, d, parent, width); bookAlign = alignOf(d, bookAlign); ownAlign = ownAlign || d.prop == Prop.TEXT_ALIGN; bookShape(s, d) }
        // What the book centers, right-aligns or aligns in its style attribute keeps that against the reader's justification.
        if (bookAlign == Key.CENTER || bookAlign == Key.RIGHT || bookAlign == Key.END) s.keepAlign = true
        val keep = s.keepAlign || ownAlign
        for (i in 0 until n) {
            val r = set.rules[list[i]]
            if (r.origin == StyleSheet.BOOK) continue
            for (d in r.decls) {
                if (!d.important) continue
                if (keep && r.origin == StyleSheet.READER && d.prop == Prop.TEXT_ALIGN && (d.key == Key.JUSTIFY || d.key == Key.LEFT || d.key == Key.START)) continue
                // A line the book centers or aligns takes no reader's indent, or it would stand an indent right of center.
                if (keep && r.origin == StyleSheet.READER && d.prop == Prop.TEXT_INDENT) continue
                apply(s, d, parent, width)
            }
        }
        // The reader's sheet may not flatten the book's top margin of an em or so (a scene break) or its zero or negative indent.
        val page = dom.tag[node] == Name.HTML || dom.tag[node] == Name.BODY
        if (!page && !bookTop.isNaN() && bookTop >= s.size * SCENE_BREAK_EM) s.marginTop = bookTop
        if (!page && !bookIndent.isNaN() && bookIndent <= 0f) s.indent = bookIndent
        // `position: relative` with `top` moves the text by that much (how many books set their superscripts).
        if (relative) { if (!top.isNaN()) s.shift += top else if (!bottom.isNaN()) s.shift -= bottom }
        // Taken out of the flow and moved a page or more off it (words kept for screen readers, a title set as a
        // picture): not set at all. Its ems measured at 16 px, so the words do not come and go with the reader's size.
        if (outOfFlow && (left <= -pageWidth || placedTop <= -pageHeight)) s.display = Key.NONE
        bordersByStyle(s)
        return s
    }

    private var bookIndent = Float.NaN
    private var bookTop = Float.NaN

    private fun bookShape(s: Style, d: Decl) {
        if (d.prop == Prop.TEXT_INDENT) bookIndent = s.indent
        if (d.prop == Prop.MARGIN_TOP) bookTop = s.marginTop
        // A book's line height in px or pt grows with the reader's size, as its font sizes in px or pt do ([fontSize]):
        // kept as written, lines overlap once the text grows past it.
        if (d.prop == Prop.LINE_HEIGHT && d.kind == Decl.PX) s.lineHeightPx = d.num * rootSize / DEFAULT_SIZE
    }

    /** A side's width drawn only where its style is not none, after every rule, so their order does not matter. */
    private fun bordersByStyle(s: Style) {
        if (s.borderTopStyle == Key.NONE) s.borderTop = 0f
        if (s.borderRightStyle == Key.NONE) s.borderRight = 0f
        if (s.borderBottomStyle == Key.NONE) s.borderBottom = 0f
        if (s.borderLeftStyle == Key.NONE) s.borderLeft = 0f
        s.borderTopDouble = s.borderTopStyle == Key.DOUBLE
        s.borderBottomDouble = s.borderBottomStyle == Key.DOUBLE
    }

    /** A border style keyword as drawn: none (or hidden), double, or any other as one line. */
    private fun borderStyle(key: Int): Int = when (key) { Key.NONE, Key.HIDDEN -> Key.NONE; Key.DOUBLE -> Key.DOUBLE; else -> Key.SOLID }

    // What `position`, `top`, `bottom` and `left` came to for the element being styled; read once the cascade is done.
    private var relative = false
    /** `position: absolute` or `fixed`. */
    private var outOfFlow = false
    private var top = Float.NaN
    /** [top] with its ems at 16 px ([placed]), as [left] is: for the rule that leaves out what is moved off the page. */
    private var placedTop = Float.NaN
    private var bottom = Float.NaN
    private var left = Float.NaN
    /** The page's width, as `<html>` was styled: how far off an element must be moved to be off the page. */
    private var pageWidth = Float.MAX_VALUE

    private fun alignOf(d: Decl, was: Int): Int = if (d.prop == Prop.TEXT_ALIGN && d.kind == Decl.KEYWORD) d.key else was

    private fun inlineDecls(text: String): Array<Decl> = inlineStyles.getOrPut(text) {
        val out = ArrayList<Decl>()
        parser.declarations(text, out)
        out.toTypedArray()
    }

    // The attributes HTML turns into style (its "presentational hints"), by number; found in the book's names on first use.
    private var dirName = -1
    private var valignName = -1
    private var bgcolorName = -1
    private var sizeName = -1
    private var colorName = -1
    private var fontName = -1
    private var alignName = -1
    /** What an `align` attribute set on the element being styled, or -1. */
    private var hintAlign = -1

    /** Whether an element has an attribute that styles it ([hints]). */
    private fun hasHints(dom: Dom, node: Int): Boolean {
        if (dom.a0[node] == dom.a1[node]) return false
        if (fontName < 0) {
            dirName = dom.names.intern("dir"); valignName = dom.names.intern("valign"); bgcolorName = dom.names.intern("bgcolor")
            sizeName = dom.names.intern("size"); colorName = dom.names.intern("color"); fontName = dom.names.intern("font")
            alignName = dom.names.intern("align")
        }
        val font = dom.tag[node] == fontName
        val aligns = alignsText(dom.tag[node])
        for (i in dom.a0[node] until dom.a1[node]) {
            val a = dom.attrName[i]
            if (a == dirName || a == Name.WIDTH || a == Name.HEIGHT || a == valignName || a == bgcolorName || (font && (a == sizeName || a == colorName)) || (aligns && a == alignName)) return true
            if (a == Name.TYPE && (dom.tag[node] == Name.OL || dom.tag[node] == Name.UL || dom.tag[node] == Name.LI)) return true
        }
        return false
    }

    /** HTML's styling attributes as style (any rule of the book's wins over them, as in a browser). */
    private fun hints(dom: Dom, node: Int, s: Style, parent: Style, width: Float, sizes: Boolean) {
        val tag = dom.tag[node]
        for (i in dom.a0[node] until dom.a1[node]) {
            val a = dom.attrName[i]
            val raw = String(dom.chars, dom.attrV0[i], dom.attrV1[i] - dom.attrV0[i]).trim()
            val v = raw.lowercase()
            when {
                // A list's `type`: 1, a, A, i, I (case counts), or a bullet's name.
                a == Name.TYPE -> when (raw) {
                    "1" -> s.listType = Key.DECIMAL; "a" -> s.listType = Key.LOWER_ALPHA; "A" -> s.listType = Key.UPPER_ALPHA
                    "i" -> s.listType = Key.LOWER_ROMAN; "I" -> s.listType = Key.UPPER_ROMAN
                    else -> Key.of(v).let { if (it == Key.DISC || it == Key.CIRCLE || it == Key.SQUARE || it == Key.NONE) s.listType = it }
                }
                a == dirName -> if (v == "rtl") s.direction = Key.RTL else if (v == "ltr") s.direction = Key.LTR
                // Only what HTML sizes by them: a `<p width>` is Mobipocket's first-line indent ([MobiMarkup]), not a width.
                a == Name.WIDTH && sized(tag) -> htmlLength(v, width).let { if (it >= 0f) s.width = it }
                a == Name.HEIGHT && sized(tag) -> htmlLength(v, -1f).let { if (it >= 0f) s.height = it }
                a == alignName && alignsText(tag) -> when (v) {
                    "left" -> Key.LEFT; "right" -> Key.RIGHT; "center", "middle" -> Key.CENTER; "justify" -> Key.JUSTIFY; else -> -1
                }.let { if (it >= 0) { s.align = it; hintAlign = it } }
                a == valignName -> when (v) { "top" -> s.cellAlign = Key.TOP; "bottom" -> s.cellAlign = Key.BOTTOM; "middle", "center" -> s.cellAlign = Key.MIDDLE }
                a == bgcolorName -> CssParser.color(v)?.let { s.background = it }
                a == sizeName && tag == fontName && sizes -> fontSizeHint(v, parent)?.let { s.size = it }
                a == colorName && tag == fontName -> CssParser.color(v)?.let { s.color = it; s.colorSet = true }
            }
        }
    }

    /** The elements HTML gives a width and a height to (a rule's width is its own: [Layouter]'s `rule`). */
    private fun sized(tag: Int): Boolean = tag == Name.IMG || tag == Name.IMAGE || tag == Name.SVG || tag == Name.TABLE ||
        tag == Name.TD || tag == Name.TH || tag == Name.COL || tag == Name.COLGROUP || tag == Name.VIDEO || tag == Name.OBJECT || tag == Name.IFRAME

    /** The blocks whose `align` aligns their text (a table and its cells read theirs in [TableLayout]). */
    private fun alignsText(tag: Int): Boolean = tag == Name.P || tag == Name.DIV || tag == Name.CAPTION || tag in Name.H1..Name.H6

    /** An HTML length: a number of px, or a percent of `of` (none when that is below 0). -1 when it is neither. */
    private fun htmlLength(v: String, of: Float): Float {
        if (v.endsWith("%")) return if (of < 0f) -1f else (v.dropLast(1).toFloatOrNull() ?: return -1f) * of / 100f
        return v.removeSuffix("px").toFloatOrNull() ?: -1f
    }

    /** `<font size>`: 1 to 7 on HTML's scale (3 is the text's own size), or a step up or down from 3. */
    private fun fontSizeHint(v: String, parent: Style): Float? {
        val n = when {
            v.startsWith("+") -> 3 + (v.substring(1).toIntOrNull() ?: return null)
            v.startsWith("-") -> 3 - (v.substring(1).toIntOrNull() ?: return null)
            else -> v.toIntOrNull() ?: return null
        }.coerceIn(1, 7)
        return rootSize * FONT_SIZES[n - 1] / 16f
    }

    /** The size the book's own rules and style attribute give its root, in px, on a page whose text is the browser's 16. */
    private fun bookRoot(list: IntArray, n: Int, styleAttr: Int, dom: Dom): Float {
        var size = DEFAULT_SIZE
        val inline = if (styleAttr < 0) null else inlineDecls(String(dom.chars, dom.attrV0[styleAttr], dom.attrV1[styleAttr] - dom.attrV0[styleAttr]))
        fun take(d: Decl) {
            if (d.prop != Prop.FONT_SIZE) return
            size = when (d.kind) { Decl.PX -> d.num; Decl.EM, Decl.REM -> DEFAULT_SIZE * d.num; else -> size }
        }
        for (pass in 0..1) {
            for (i in 0 until n) { val r = set.rules[list[i]]; if (r.origin == StyleSheet.BOOK) for (d in r.decls) if (d.important == (pass == 1)) take(d) }
            if (inline != null) for (d in inline) if (d.important == (pass == 1)) take(d)
        }
        return size.coerceIn(DEFAULT_SIZE / 4f, DEFAULT_SIZE * 4f)
    }

    /** Orders rule numbers by where they come from, then how specific they are, then where they stand. */
    private fun sort(list: IntArray, n: Int) {
        for (i in 1 until n) {
            val r = list[i]
            val key = keyOf(r)
            var j = i - 1
            while (j >= 0 && keyOf(list[j]) > key) { list[j + 1] = list[j]; j-- }
            list[j + 1] = r
        }
    }

    /** A rule's place in the cascade; where it stands is its number in this chapter's set (other sets share the rule). */
    private fun keyOf(rule: Int): Long {
        val r = set.rules[rule]
        return (r.origin.toLong() shl 56) or (r.selector.specificity.toLong() shl 24) or rule.toLong()
    }

    /** A font size. The book's fixed ones (px, pt, keywords) are taken as rem, so they grow and shrink with the reader's size. */
    private fun fontSize(s: Style, d: Decl, parent: Style, book: Boolean) {
        s.size = when (d.kind) {
            Decl.PX -> if (book) d.num * rootSize / DEFAULT_SIZE else d.num
            Decl.EM -> parent.size * d.num
            Decl.REM -> remSize * d.num
            Decl.INHERIT -> parent.size
            else -> s.size
        }
    }

    /** `top`, `bottom` or `left` in px; NaN for any value but a length (a percent among them). */
    private fun offset(s: Style, d: Decl, width: Float): Float =
        if (d.kind == Decl.PX || d.kind == Decl.EM || d.kind == Decl.REM) px(s, d, width) else Float.NaN

    /** An offset as the book was made for it: an em of its text at the reader's 16 px, not at the reader's own size. */
    private fun placed(s: Style, d: Decl, width: Float): Float =
        if (d.kind == Decl.EM) d.num * s.size * DEFAULT_SIZE / rootSize else offset(s, d, width)

    private fun px(s: Style, d: Decl, width: Float): Float = when (d.kind) {
        Decl.PX -> d.num
        Decl.EM -> d.num * s.size
        Decl.REM -> d.num * remSize
        Decl.PERCENT -> d.num * width / 100f
        else -> 0f
    }

    private fun apply(s: Style, d: Decl, parent: Style, width: Float) {
        val inherit = d.kind == Decl.INHERIT
        when (d.prop) {
            Prop.DISPLAY -> if (d.kind == Decl.KEYWORD) s.display = when (d.key) {
                Key.NONE -> Key.NONE
                Key.INLINE, Key.INLINE_BLOCK -> Key.INLINE
                Key.LIST_ITEM -> Key.LIST_ITEM
                Key.TABLE, Key.TABLE_ROW, Key.TABLE_CELL -> d.key
                else -> Key.BLOCK
            }
            Prop.MARGIN_TOP -> s.marginTop = if (inherit) parent.marginTop else px(s, d, width)
            Prop.MARGIN_RIGHT -> {
                s.marginRight = if (inherit) parent.marginRight else px(s, d, width)
                s.autoRight = if (inherit) parent.autoRight else d.kind == Decl.KEYWORD && d.key == Key.AUTO
            }
            Prop.MARGIN_BOTTOM -> s.marginBottom = if (inherit) parent.marginBottom else px(s, d, width)
            Prop.MARGIN_LEFT -> {
                s.marginLeft = if (inherit) parent.marginLeft else px(s, d, width)
                s.autoLeft = if (inherit) parent.autoLeft else d.kind == Decl.KEYWORD && d.key == Key.AUTO
            }
            Prop.PADDING_TOP -> s.paddingTop = if (inherit) parent.paddingTop else px(s, d, width)
            Prop.PADDING_RIGHT -> s.paddingRight = if (inherit) parent.paddingRight else px(s, d, width)
            Prop.PADDING_BOTTOM -> s.paddingBottom = if (inherit) parent.paddingBottom else px(s, d, width)
            Prop.PADDING_LEFT -> s.paddingLeft = if (inherit) parent.paddingLeft else px(s, d, width)
            Prop.FONT_STYLE -> if (inherit) s.italic = parent.italic else if (d.kind == Decl.KEYWORD) s.italic = d.key == Key.ITALIC
            Prop.FONT_WEIGHT -> s.weight = when {
                inherit -> parent.weight
                d.kind == Decl.NUMBER -> d.num.toInt().coerceIn(1, 1000)
                d.key == Key.BOLD -> 700
                d.key == Key.NORMAL -> 400
                else -> s.weight
            }
            Prop.FONT_FAMILY -> if (inherit) s.family = parent.family else if (d.text != null) s.family = fonts.family(d.text)
            Prop.LINE_HEIGHT -> when (d.kind) {
                Decl.NUMBER -> { s.lineHeightTimes = d.num; s.lineHeightPx = -1f }
                Decl.PERCENT -> { s.lineHeightPx = d.num * s.size / 100f; s.lineHeightTimes = -1f }
                Decl.PX, Decl.EM, Decl.REM -> { s.lineHeightPx = px(s, d, width); s.lineHeightTimes = -1f }
                Decl.KEYWORD -> if (d.key == Key.NORMAL) { s.lineHeightPx = -1f; s.lineHeightTimes = -1f }
                Decl.INHERIT -> { s.lineHeightPx = parent.lineHeightPx; s.lineHeightTimes = parent.lineHeightTimes }
            }
            Prop.TEXT_ALIGN -> if (inherit) s.align = parent.align else if (d.kind == Decl.KEYWORD) s.align = d.key
            Prop.TEXT_INDENT -> s.indent = if (inherit) parent.indent else px(s, d, width)
            Prop.COLOR -> if (inherit) { s.color = parent.color; s.colorSet = parent.colorSet } else if (d.kind == Decl.COLOR) { s.color = d.key; s.colorSet = true }
            Prop.BACKGROUND_COLOR -> if (d.kind == Decl.COLOR) s.background = d.key
            Prop.BREAK_BEFORE -> if (d.kind == Decl.KEYWORD) s.breakBefore = if (d.key == Key.LEFT || d.key == Key.RIGHT) Key.ALWAYS else d.key
            Prop.BREAK_AFTER -> if (d.kind == Decl.KEYWORD) s.breakAfter = if (d.key == Key.LEFT || d.key == Key.RIGHT) Key.ALWAYS else d.key
            Prop.BREAK_INSIDE -> if (d.kind == Decl.KEYWORD) s.breakInside = d.key
            Prop.TEXT_TRANSFORM -> if (inherit) s.transform = parent.transform else if (d.kind == Decl.KEYWORD) s.transform = d.key
            Prop.LETTER_SPACING -> s.letterSpacing = if (inherit) parent.letterSpacing else if (d.kind == Decl.KEYWORD) 0f else px(s, d, width)
            Prop.WORD_SPACING -> s.wordSpacing = if (inherit) parent.wordSpacing else if (d.kind == Decl.KEYWORD) 0f else px(s, d, width)
            Prop.WHITE_SPACE -> if (inherit) s.whiteSpace = parent.whiteSpace else if (d.kind == Decl.KEYWORD) s.whiteSpace = d.key
            Prop.HYPHENS -> if (inherit) s.hyphens = parent.hyphens else if (d.kind == Decl.KEYWORD) s.hyphens = d.key
            // In a table cell top, middle and bottom place the cell's content in its row; nothing is raised by them.
            Prop.VERTICAL_ALIGN -> if (d.kind == Decl.KEYWORD && (d.key == Key.TOP || d.key == Key.MIDDLE || d.key == Key.BOTTOM)) s.cellAlign = d.key else s.shift = parent.shift + when (d.kind) {
                // Raised by a third of the text around it, lowered by a fifth: where print sets them.
                Decl.KEYWORD -> when (d.key) { Key.SUPER -> -0.35f * parent.size; Key.SUB -> 0.2f * parent.size; else -> 0f }
                Decl.PX, Decl.EM, Decl.REM -> -px(s, d, width)
                Decl.PERCENT -> -d.num / 100f * (if (s.lineHeightPx >= 0f) s.lineHeightPx else s.size * (if (s.lineHeightTimes >= 0f) s.lineHeightTimes else 1.2f))
                else -> 0f
            }
            // `none` cannot take away a parent's line: CSS draws it through the child all the same.
            Prop.TEXT_DECORATION -> s.decoration = parent.decoration or when {
                d.kind != Decl.KEYWORD -> 0
                d.key == Key.UNDERLINE -> Style.UNDERLINE
                d.key == Key.LINE_THROUGH -> Style.LINE_THROUGH
                else -> 0
            }
            Prop.FONT_VARIANT -> if (inherit) s.variant = parent.variant else if (d.kind == Decl.KEYWORD && (d.key == Key.SMALL_CAPS || d.key == Key.ALL_SMALL_CAPS || d.key == Key.NORMAL)) s.variant = d.key
            Prop.LIST_STYLE_TYPE -> if (inherit) s.listType = parent.listType else if (d.kind == Decl.KEYWORD && Key.isListType(d.key)) s.listType = d.key
            Prop.WIDTH -> s.width = if (d.kind == Decl.KEYWORD || inherit) -1f else px(s, d, width)
            Prop.POSITION -> if (d.kind == Decl.KEYWORD) { relative = d.key == Key.RELATIVE; outOfFlow = d.key == Key.ABSOLUTE || d.key == Key.FIXED }
            Prop.TOP -> { top = offset(s, d, width); placedTop = placed(s, d, width) }
            Prop.BOTTOM -> bottom = offset(s, d, width)
            Prop.LEFT -> left = placed(s, d, width)
            Prop.ORPHANS -> if (d.kind == Decl.NUMBER) s.orphans = d.num.toInt().coerceAtLeast(1)
            Prop.WIDOWS -> if (d.kind == Decl.NUMBER) s.widows = d.num.toInt().coerceAtLeast(1)
            Prop.DIRECTION -> if (inherit) s.direction = parent.direction else if (d.kind == Decl.KEYWORD && (d.key == Key.RTL || d.key == Key.LTR)) s.direction = d.key
            Prop.LIST_STYLE_POSITION -> if (inherit) s.listInside = parent.listInside else if (d.kind == Decl.KEYWORD) s.listInside = d.key == Key.INSIDE
            Prop.FLOAT -> if (d.kind == Decl.KEYWORD) s.float = when (d.key) { Key.LEFT, Key.RIGHT -> d.key; Key.START -> if (s.direction == Key.RTL) Key.RIGHT else Key.LEFT; Key.END -> if (s.direction == Key.RTL) Key.LEFT else Key.RIGHT; else -> Key.NONE }
            Prop.CLEAR -> if (d.kind == Decl.KEYWORD) s.clear = if (d.key == Key.LEFT || d.key == Key.RIGHT || d.key == Key.BOTH) d.key else Key.NONE
            Prop.HEIGHT -> s.height = if (d.kind == Decl.KEYWORD || inherit || d.kind == Decl.PERCENT) -1f else px(s, d, width)
            Prop.BORDER_TOP_WIDTH -> s.borderTop = px(s, d, width)
            Prop.BORDER_RIGHT_WIDTH -> s.borderRight = px(s, d, width)
            Prop.BORDER_BOTTOM_WIDTH -> s.borderBottom = px(s, d, width)
            Prop.BORDER_LEFT_WIDTH -> s.borderLeft = px(s, d, width)
            Prop.BORDER_TOP_COLOR -> if (d.kind == Decl.COLOR) s.borderTopColor = d.key
            Prop.BORDER_RIGHT_COLOR -> if (d.kind == Decl.COLOR) s.borderRightColor = d.key
            Prop.BORDER_BOTTOM_COLOR -> if (d.kind == Decl.COLOR) s.borderBottomColor = d.key
            Prop.BORDER_LEFT_COLOR -> if (d.kind == Decl.COLOR) s.borderLeftColor = d.key
            Prop.BORDER_TOP_STYLE -> if (d.kind == Decl.KEYWORD) s.borderTopStyle = borderStyle(d.key)
            Prop.BORDER_RIGHT_STYLE -> if (d.kind == Decl.KEYWORD) s.borderRightStyle = borderStyle(d.key)
            Prop.BORDER_BOTTOM_STYLE -> if (d.kind == Decl.KEYWORD) s.borderBottomStyle = borderStyle(d.key)
            Prop.BORDER_LEFT_STYLE -> if (d.kind == Decl.KEYWORD) s.borderLeftStyle = borderStyle(d.key)
            // Writing mode is parsed and kept: vertical text is set in horizontal lines, by design.
        }
    }

    private companion object {
        /** A book's top margin kept over the reader's 0 from this share of the text size up: a scene break's 1 em or more. */
        const val SCENE_BREAK_EM = 0.95f
        /** HTML's seven font sizes, in px at a 16 px text. */
        val FONT_SIZES = floatArrayOf(10f, 13f, 16f, 18f, 24f, 32f, 48f)
        /** A browser's text size, which a book's root size is written against. */
        const val DEFAULT_SIZE = 16f
    }
}
