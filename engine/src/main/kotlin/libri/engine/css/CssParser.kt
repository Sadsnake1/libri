package libri.engine.css

import libri.engine.io.Limits
import libri.engine.io.Paths
import libri.engine.util.Interner
import kotlin.math.abs
import kotlin.math.roundToInt

/** Reads a style sheet into rules. Forgiving, as browsers are: what it cannot read it skips, to the next `;` or `}`. */
class CssParser(private val names: Interner) {
    /** Counts what is dropped, when set (`desk sweep` sets one); the reader leaves it null. */
    @JvmField var tally: CssTally? = null

    /** Parses `css`, the sheet at `path` inside the book (fonts and imports resolve against it), into `into`. */
    fun parse(css: String, path: String, into: StyleSheet) {
        block(stripComments(css), path, into)
    }

    /** The declarations of a `style="..."` attribute or of a rule's body. */
    fun declarations(body: String, out: MutableList<Decl>) {
        for (part in body.split(';')) {
            val colon = part.indexOf(':')
            if (colon <= 0) continue
            val name = part.substring(0, colon).trim().lowercase()
            var value = part.substring(colon + 1).trim()
            var important = false
            val bang = value.lastIndexOf('!')
            if (bang >= 0 && value.substring(bang + 1).trim().equals("important", ignoreCase = true)) {
                important = true
                value = value.substring(0, bang).trim()
            }
            if (value.isNotEmpty()) declaration(name, value, important, out)
        }
    }

    /** `depth`: how many @media and @supports blocks it stands in; past [Limits.NESTING] the rest is left. */
    private fun block(css: String, path: String, into: StyleSheet, depth: Int = 0) {
        if (depth > Limits.NESTING) return
        val n = css.length
        var i = 0
        while (i < n) {
            while (i < n && css[i] <= ' ') i++
            if (i >= n) break
            if (css[i] == '}') { i++; continue }
            if (css[i] == '@') {
                val semi = css.indexOf(';', i).let { if (it < 0) n else it }
                val open = css.indexOf('{', i).let { if (it < 0) n else it }
                if (semi < open) {
                    val rule = css.substring(i, semi).trim()
                    if (rule.startsWith("@import")) importOf(rule)?.let { into.imports.add(Paths.resolve(path, it)) }
                    i = semi + 1
                    continue
                }
                val close = matching(css, open)
                val head = css.substring(i, open).trim().lowercase()
                val body = css.substring(minOf(open + 1, n), close)
                when {
                    head.startsWith("@font-face") -> fontFace(body, path, into)
                    head.startsWith("@media") -> if (mediaApplies(head.substring(6))) block(body, path, into, depth + 1)
                    head.startsWith("@supports") -> block(body, path, into, depth + 1)
                    else -> tally?.droppedRule(head.substringBefore(' ').substringBefore('{'))
                }
                i = close + 1
                continue
            }
            val open = css.indexOf('{', i)
            if (open < 0) break
            val close = css.indexOf('}', open).let { if (it < 0) n else it }
            val decls = ArrayList<Decl>()
            declarations(css.substring(open + 1, close), decls)
            if (decls.isNotEmpty()) {
                val shared = decls.toTypedArray()
                for (one in css.substring(i, open).split(',')) {
                    val selector = Selector.parse(one, names)
                    tally?.selector(one, selector)
                    if (selector == null) continue
                    into.rules.add(Rule(selector, shared, into.origin))
                }
            }
            i = close + 1
        }
    }

    private fun declaration(name: String, value: String, important: Boolean, out: MutableList<Decl>) {
        val lower = value.lowercase()
        when (name) {
            "margin", "padding" -> {
                val parts = lower.split(' ', '\t', '\n').filter { it.isNotEmpty() }
                val base = if (name == "margin") Prop.MARGIN_TOP else Prop.PADDING_TOP
                val picks = sidePicks(parts.size) ?: run { tally?.unreadValue(name); return }
                // A margin may be auto (`margin: 0 auto` centers a block with a width); a padding may not.
                for (side in 0..3) {
                    val part = parts[picks[side]]
                    (length(base + side, part, important) ?: if (name == "margin" && part == "auto") keyword(base + side, part, important) else null)?.let { out.add(it) }
                }
            }
            "list-style" -> {
                // The shorthand's marker type and position, in any order.
                if (lower == "inherit") { out.add(Decl(Prop.LIST_STYLE_TYPE, Decl.INHERIT, 0f, 0, null, important)); return }
                var typed = false
                for (word in lower.split(' ', '\t', '\n')) {
                    val key = Key.of(word)
                    if (!typed && Key.isListType(key)) { out.add(Decl(Prop.LIST_STYLE_TYPE, Decl.KEYWORD, 0f, key, null, important)); typed = true }
                    else if (key == Key.INSIDE || key == Key.OUTSIDE) out.add(Decl(Prop.LIST_STYLE_POSITION, Decl.KEYWORD, 0f, key, null, important))
                }
            }
            "border", "border-top", "border-right", "border-bottom", "border-left" -> {
                // A width, a style and a color in any order; a style alone draws a line a px wide, `none` draws none.
                val sides = when (name) { "border" -> 0..3; "border-top" -> 0..0; "border-right" -> 1..1; "border-bottom" -> 2..2; else -> 3..3 }
                var width: Decl? = null
                var paint: Int? = null
                var none = false
                var styled = false
                var double = false
                for (word in lower.split(' ', '\t', '\n')) {
                    if (word.isEmpty()) continue
                    if (word == "none" || word == "hidden") none = true
                    else if (word in BORDER_STYLES) { styled = true; double = word == "double" }
                    else {
                        val w = borderWidth(Prop.BORDER_TOP_WIDTH, word, important)
                        if (w != null) width = w else color(word)?.let { paint = it }
                    }
                }
                for (side in sides) {
                    val w = if (none) 0f else width?.num ?: if (styled) 1f else -1f
                    if (w >= 0f) out.add(Decl(Prop.BORDER_TOP_WIDTH + side, if (none || width == null) Decl.PX else width.kind, w, 0, null, important))
                    paint?.let { out.add(Decl(Prop.BORDER_TOP_COLOR + side, Decl.COLOR, 0f, it, null, important)) }
                    // The shorthand sets a style it leaves out to none, as CSS does (a width alone draws nothing).
                    out.add(Decl(styleProp(side), Decl.KEYWORD, 0f, if (!styled || none) Key.NONE else if (double) Key.DOUBLE else Key.SOLID, null, important))
                }
            }
            "border-width", "border-color", "border-style" -> {
                val parts = lower.split(' ', '\t', '\n').filter { it.isNotEmpty() }
                val picks = sidePicks(parts.size) ?: return
                for (side in 0..3) {
                    val word = parts[picks[side]]
                    when (name) {
                        "border-width" -> borderWidth(Prop.BORDER_TOP_WIDTH + side, word, important)?.let { out.add(it) }
                        "border-color" -> color(word)?.let { out.add(Decl(Prop.BORDER_TOP_COLOR + side, Decl.COLOR, 0f, it, null, important)) }
                        else -> {
                            if (word == "none" || word == "hidden") out.add(Decl(styleProp(side), Decl.KEYWORD, 0f, Key.NONE, null, important))
                            else if (word in BORDER_STYLES) out.add(Decl(styleProp(side), Decl.KEYWORD, 0f, if (word == "double") Key.DOUBLE else Key.SOLID, null, important))
                        }
                    }
                }
            }
            else -> {
                val prop = Prop.of(name)
                if (prop < 0) { tally?.unknownProperty(name); return }
                if (lower == "inherit") { out.add(Decl(prop, Decl.INHERIT, 0f, 0, null, important)); return }
                val decl = when (prop) {
                    Prop.FONT_FAMILY -> Decl(prop, Decl.TEXT, 0f, 0, value, important)
                    Prop.BORDER_TOP_WIDTH, Prop.BORDER_RIGHT_WIDTH, Prop.BORDER_BOTTOM_WIDTH, Prop.BORDER_LEFT_WIDTH -> borderWidth(prop, lower, important)
                    Prop.COLOR, Prop.BACKGROUND_COLOR, Prop.BORDER_TOP_COLOR, Prop.BORDER_RIGHT_COLOR, Prop.BORDER_BOTTOM_COLOR, Prop.BORDER_LEFT_COLOR -> color(lower)?.let { Decl(prop, Decl.COLOR, 0f, it, null, important) }
                    Prop.FONT_SIZE -> fontSize(lower, important)
                    Prop.FONT_WEIGHT -> lower.toFloatOrNull()?.let { Decl(prop, Decl.NUMBER, it, 0, null, important) } ?: keyword(prop, lower, important)
                    Prop.LINE_HEIGHT, Prop.ORPHANS, Prop.WIDOWS ->
                        lower.toFloatOrNull()?.let { Decl(prop, Decl.NUMBER, it, 0, null, important) } ?: length(prop, lower, important) ?: keyword(prop, lower, important)
                    Prop.MARGIN_TOP, Prop.MARGIN_RIGHT, Prop.MARGIN_BOTTOM, Prop.MARGIN_LEFT, Prop.PADDING_TOP, Prop.PADDING_RIGHT,
                    Prop.PADDING_BOTTOM, Prop.PADDING_LEFT, Prop.TEXT_INDENT, Prop.LETTER_SPACING, Prop.WORD_SPACING, Prop.WIDTH,
                    Prop.HEIGHT, Prop.MAX_WIDTH, Prop.VERTICAL_ALIGN, Prop.TOP, Prop.BOTTOM, Prop.LEFT -> length(prop, lower, important) ?: keyword(prop, lower, important)
                    // Values of several words in any order (`underline dotted`, `solid underline`): the first word known.
                    Prop.TEXT_DECORATION, Prop.LIST_STYLE_TYPE -> lower.split(' ', '\t', '\n').firstNotNullOfOrNull { keyword(prop, it, important) }
                    else -> keyword(prop, lower.substringBefore(' '), important)
                }
                if (decl != null) out.add(decl) else tally?.unreadValue(name)
            }
        }
    }

    /** A border's width: a length, or thin, medium or thick (1, 3 and 5 px). */
    private fun borderWidth(prop: Int, word: String, important: Boolean): Decl? = when (word) {
        "thin" -> Decl(prop, Decl.PX, 1f, 0, null, important)
        "medium" -> Decl(prop, Decl.PX, 3f, 0, null, important)
        "thick" -> Decl(prop, Decl.PX, 5f, 0, null, important)
        else -> length(prop, word, important)
    }

    private fun keyword(prop: Int, word: String, important: Boolean): Decl? {
        val key = Key.of(word)
        return if (key == Key.UNKNOWN) null else Decl(prop, Decl.KEYWORD, 0f, key, null, important)
    }

    private fun fontSize(value: String, important: Boolean): Decl? {
        val px = when (value) {
            "xx-small" -> 9f; "x-small" -> 10f; "small" -> 13f; "medium" -> 16f; "large" -> 18f; "x-large" -> 24f; "xx-large" -> 32f
            else -> -1f
        }
        if (px > 0) return Decl(Prop.FONT_SIZE, Decl.PX, px, 0, null, important)
        if (value == "smaller") return Decl(Prop.FONT_SIZE, Decl.EM, 0.833f, 0, null, important)
        if (value == "larger") return Decl(Prop.FONT_SIZE, Decl.EM, 1.2f, 0, null, important)
        val d = length(Prop.FONT_SIZE, value, important) ?: return null
        return if (d.kind == Decl.PERCENT) Decl(Prop.FONT_SIZE, Decl.EM, d.num / 100f, 0, null, important) else d
    }

    private fun length(prop: Int, value: String, important: Boolean): Decl? {
        if (value == "0") return Decl(prop, Decl.PX, 0f, 0, null, important)
        var split = value.length
        while (split > 0 && !(value[split - 1].isDigit() || value[split - 1] == '.')) split--
        val number = value.substring(0, split).toFloatOrNull() ?: return null
        return when (value.substring(split)) {
            "px" -> Decl(prop, Decl.PX, number, 0, null, important)
            "em" -> Decl(prop, Decl.EM, number, 0, null, important)
            "rem" -> Decl(prop, Decl.REM, number, 0, null, important)
            "%" -> Decl(prop, Decl.PERCENT, number, 0, null, important)
            "pt" -> Decl(prop, Decl.PX, number * 96f / 72f, 0, null, important)
            "pc" -> Decl(prop, Decl.PX, number * 16f, 0, null, important)
            "in" -> Decl(prop, Decl.PX, number * 96f, 0, null, important)
            "cm" -> Decl(prop, Decl.PX, number * 96f / 2.54f, 0, null, important)
            "mm" -> Decl(prop, Decl.PX, number * 96f / 25.4f, 0, null, important)
            "ex" -> Decl(prop, Decl.EM, number * 0.5f, 0, null, important)
            "ch" -> Decl(prop, Decl.EM, number * 0.5f, 0, null, important)
            else -> null
        }
    }

    /** An @font-face: each file of its src in order; a weight range (a variable font) at normal and bold where it holds them. */
    private fun fontFace(body: String, path: String, into: StyleSheet) {
        var family = ""
        var weights = listOf(400)
        var italic = false
        val files = ArrayList<String>()
        for (part in body.split(';')) {
            val colon = part.indexOf(':')
            if (colon <= 0) continue
            val value = part.substring(colon + 1).trim()
            when (part.substring(0, colon).trim().lowercase()) {
                "font-family" -> family = value.trim('"', '\'', ' ')
                "font-style" -> italic = value.startsWith("italic") || value.startsWith("oblique")
                "font-weight" -> {
                    fun one(w: String): Int? = when (w) { "bold" -> 700; "normal" -> 400; else -> w.toIntOrNull() }
                    val ends = value.split(' ').filter { it.isNotEmpty() }.mapNotNull(::one)
                    weights = when {
                        ends.isEmpty() -> listOf(400)
                        ends.size == 1 -> listOf(ends[0])
                        else -> {
                            val lo = minOf(ends[0], ends[1]); val hi = maxOf(ends[0], ends[1])
                            listOf(400, 700).filter { it in lo..hi }.ifEmpty { listOf(lo) }
                        }
                    }
                }
                "src" -> {
                    var at = value.indexOf("url(")
                    while (at >= 0) {
                        val end = value.indexOf(')', at)
                        if (end < 0) break
                        files += Paths.resolve(path, value.substring(at + 4, end).trim().trim('"', '\''))
                        at = value.indexOf("url(", end)
                    }
                }
            }
        }
        if (family.isEmpty()) return
        for (file in files) for (w in weights) into.fontFaces.add(FontFaceRule(family, w, italic, file))
    }

    companion object {
        private val BORDER_STYLES = setOf("solid", "dotted", "dashed", "double", "groove", "ridge", "inset", "outset")

        fun stripComments(css: String): String {
            if (css.indexOf("/*") < 0) return css
            val out = StringBuilder(css.length)
            var i = 0
            while (true) {
                val a = css.indexOf("/*", i)
                if (a < 0) { out.append(css, i, css.length); break }
                out.append(css, i, a)
                val b = css.indexOf("*/", a + 2)
                if (b < 0) break
                i = b + 2
            }
            return out.toString()
        }

        /** The index of the `}` that closes the `{` at `open`, or the end of the text. */
        fun matching(css: String, open: Int): Int {
            var depth = 0
            var i = open
            while (i < css.length) {
                if (css[i] == '{') depth++
                else if (css[i] == '}') { depth--; if (depth == 0) return i }
                i++
            }
            return css.length
        }

        /** Whether an `@media` list applies to a book page: `all` and `screen`, not `print`, landscape nor a dark page (the reader's paper colors the text); `not` turns one round. */
        fun mediaApplies(query: String): Boolean {
            for (one in query.split(',')) {
                val plain = one.trim().lowercase()
                if (plain.startsWith("not ")) { if (!mediaApplies(plain.substring(4))) return true; continue }
                val q = one.replace(" ", "").lowercase()
                if (q.isEmpty() || q.startsWith("(") || q.startsWith("all") || q.startsWith("screen") || q.startsWith("onlyscreen")) {
                    if (!q.contains("orientation:landscape") && !q.contains("prefers-color-scheme:dark")) return true
                }
            }
            return false
        }

        private fun importOf(rule: String): String? {
            val quote = rule.indexOfAny(charArrayOf('"', '\''))
            if (quote >= 0) {
                val end = rule.indexOf(rule[quote], quote + 1)
                if (end > quote) return rule.substring(quote + 1, end)
            }
            val at = rule.indexOf("url(")
            val end = if (at < 0) -1 else rule.indexOf(')', at)
            return if (end > at) rule.substring(at + 4, end).trim() else null
        }

        /** A color as ARGB, or null: hex of 3, 4, 6 or 8 digits, `rgb()`/`rgba()`, `hsl()`/`hsla()`, and the names books use. */
        fun color(value: String): Int? {
            if (value.startsWith("#")) {
                val hex = value.substring(1)
                val full = if (hex.length == 3 || hex.length == 4) hex.map { "$it$it" }.joinToString("") else hex
                val n = full.toLongOrNull(16) ?: return null
                return when (full.length) {
                    6 -> (0xFF000000L or n).toInt()
                    8 -> ((n and 0xFF) shl 24 or (n shr 8)).toInt()
                    else -> null
                }
            }
            val rgb = value.startsWith("rgb")
            if (rgb || value.startsWith("hsl")) {
                val open = value.indexOf('(')
                val close = value.indexOf(')')
                if (open < 0 || close < open) return null
                val parts = value.substring(open + 1, close).split(',', ' ', '/').filter { it.isNotEmpty() }
                if (parts.size < 3) return null
                fun share(s: String): Float? = if (s.endsWith("%")) s.dropLast(1).toFloatOrNull()?.div(100f) else null
                val alpha = if (parts.size > 3) (((share(parts[3]) ?: parts[3].toFloatOrNull() ?: 1f) * 255).roundToInt()).coerceIn(0, 255) else 255
                if (rgb) {
                    fun channel(s: String): Int = ((share(s)?.times(255f) ?: s.toFloatOrNull() ?: 0f).roundToInt()).coerceIn(0, 255)
                    return (alpha shl 24) or (channel(parts[0]) shl 16) or (channel(parts[1]) shl 8) or channel(parts[2])
                }
                val h = parts[0]
                val hue = when {
                    h.endsWith("deg") -> h.dropLast(3).toFloatOrNull()
                    h.endsWith("turn") -> h.dropLast(4).toFloatOrNull()?.times(360f)
                    h.endsWith("rad") -> h.dropLast(3).toFloatOrNull()?.times(180f / Math.PI.toFloat())
                    else -> h.toFloatOrNull()
                } ?: return null
                val sat = (share(parts[1]) ?: return null).coerceIn(0f, 1f)
                val light = (share(parts[2]) ?: return null).coerceIn(0f, 1f)
                val c = (1f - abs(2f * light - 1f)) * sat
                val hh = ((hue % 360f) + 360f) % 360f / 60f
                val x = c * (1f - abs(hh % 2f - 1f))
                val (r, g, b) = when (hh.toInt()) {
                    0 -> Triple(c, x, 0f); 1 -> Triple(x, c, 0f); 2 -> Triple(0f, c, x)
                    3 -> Triple(0f, x, c); 4 -> Triple(x, 0f, c); else -> Triple(c, 0f, x)
                }
                val m = light - c / 2f
                fun ch(v: Float): Int = ((v + m) * 255f).roundToInt().coerceIn(0, 255)
                return (alpha shl 24) or (ch(r) shl 16) or (ch(g) shl 8) or ch(b)
            }
            return when (value) {
                "black" -> 0xFF000000.toInt(); "white" -> 0xFFFFFFFF.toInt(); "red" -> 0xFFFF0000.toInt(); "green" -> 0xFF008000.toInt()
                "blue" -> 0xFF0000FF.toInt(); "gray", "grey" -> 0xFF808080.toInt(); "silver" -> 0xFFC0C0C0.toInt(); "maroon" -> 0xFF800000.toInt()
                "navy" -> 0xFF000080.toInt(); "purple" -> 0xFF800080.toInt(); "teal" -> 0xFF008080.toInt(); "olive" -> 0xFF808000.toInt()
                "yellow" -> 0xFFFFFF00.toInt(); "orange" -> 0xFFFFA500.toInt(); "transparent" -> 0
                else -> null
            }
        }
    }

    /** The style property of border side `side` (0 top, 1 right, 2 bottom, 3 left). */
    private fun styleProp(side: Int): Int = when (side) { 0 -> Prop.BORDER_TOP_STYLE; 1 -> Prop.BORDER_RIGHT_STYLE; 2 -> Prop.BORDER_BOTTOM_STYLE; else -> Prop.BORDER_LEFT_STYLE }

    /** Which of a shorthand's `n` values each side (top, right, bottom, left) takes; null for a count CSS does not allow. */
    private fun sidePicks(n: Int): IntArray? = when (n) {
        1 -> intArrayOf(0, 0, 0, 0)
        2 -> intArrayOf(0, 1, 0, 1)
        3 -> intArrayOf(0, 1, 2, 1)
        4 -> intArrayOf(0, 1, 2, 3)
        else -> null
    }
}
