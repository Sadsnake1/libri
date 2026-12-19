package libri.core.dict

/*
 * A small, tolerant HTML reader for Wiktionary's pages: elements and attributes, character references, comments, void
 * elements, raw text, omitted end tags (</p>, </li>, </td>...) and stray ones, mended as a browser mends well-made
 * pages. It never throws. Left out: the full tree builder (no foster parenting, no misnesting repair), foreign content
 * beyond "/>" in <svg> and <math>, and the rarer named references (an unknown one stays as written). innerHTML writes
 * the tree back as a browser does.
 */

sealed class HtmlNode {
    var parent: HtmlElement? = null
        internal set

    /** Takes this node out of its parent; it may be put nowhere else. */
    fun remove() {
        parent?.nodes?.remove(this)
        parent = null
    }
}

class HtmlText(val data: String) : HtmlNode()

class HtmlComment(val data: String) : HtmlNode()

class HtmlElement(
    /** Lower case; "#root" for the tree's root, which holds the whole text read. */
    val tag: String,
    val attributes: List<Pair<String, String>>,
) : HtmlNode() {
    internal val nodes = ArrayList<HtmlNode>()

    val childNodes: List<HtmlNode> get() = nodes

    fun attribute(name: String): String? = attributes.firstOrNull { it.first == name }?.second

    val id: String get() = attribute("id") ?: ""

    fun hasClass(name: String): Boolean {
        val classes = attribute("class") ?: return false
        return classes.split(CLASS_SPACE).any { it == name }
    }

    val children: List<HtmlElement> get() = nodes.filterIsInstance<HtmlElement>()

    val firstElementChild: HtmlElement? get() = nodes.firstOrNull { it is HtmlElement } as HtmlElement?

    val nextElementSibling: HtmlElement?
        get() {
            val siblings = parent?.nodes ?: return null
            var i = siblings.indexOf(this) + 1
            while (i < siblings.size) {
                val n = siblings[i++]
                if (n is HtmlElement) return n
            }
            return null
        }

    /** Every element inside this one, in document order. */
    fun descendants(): List<HtmlElement> {
        val out = ArrayList<HtmlElement>()
        fun walk(e: HtmlElement) {
            for (n in e.nodes) if (n is HtmlElement) { out.add(n); walk(n) }
        }
        walk(this)
        return out
    }

    /** This element or the nearest one around it with the tag. */
    fun closest(tag: String): HtmlElement? {
        var e: HtmlElement? = this
        while (e != null && e.tag != tag) e = e.parent
        return e
    }

    /** As the DOM's textContent: all text within, comments left out. */
    val textContent: String
        get() = StringBuilder().also { text(this, it) }.toString()

    val innerHTML: String
        get() = StringBuilder().also { out -> for (n in nodes) write(n, out) }.toString()

    /** A deep copy, with no parent. */
    fun copy(): HtmlElement {
        val c = HtmlElement(tag, attributes)
        for (n in nodes) {
            val k = when (n) {
                is HtmlElement -> n.copy()
                is HtmlText -> HtmlText(n.data)
                is HtmlComment -> HtmlComment(n.data)
            }
            k.parent = c
            c.nodes.add(k)
        }
        return c
    }

    internal fun append(node: HtmlNode) {
        node.parent = this
        nodes.add(node)
    }

    private companion object {
        val CLASS_SPACE = Regex("[\\t\\n\\f\\r ]+")

        fun text(e: HtmlElement, out: StringBuilder) {
            for (n in e.nodes) when (n) {
                is HtmlText -> out.append(n.data)
                is HtmlElement -> text(n, out)
                is HtmlComment -> {}
            }
        }

        fun write(n: HtmlNode, out: StringBuilder) {
            when (n) {
                is HtmlText -> if (n.parent?.tag in RAW_TEXT) out.append(n.data) else escape(n.data, false, out)
                is HtmlComment -> out.append("<!--").append(n.data).append("-->")
                is HtmlElement -> {
                    out.append('<').append(n.tag)
                    for ((name, value) in n.attributes) {
                        out.append(' ').append(name).append("=\"")
                        escape(value, true, out)
                        out.append('"')
                    }
                    out.append('>')
                    if (n.tag in VOID) return
                    for (k in n.nodes) write(k, out)
                    out.append("</").append(n.tag).append('>')
                }
            }
        }

        fun escape(s: String, attribute: Boolean, out: StringBuilder) {
            for (c in s) when (c) {
                '&' -> out.append("&amp;")
                ' ' -> out.append("&nbsp;")
                '<' -> out.append("&lt;")
                '>' -> out.append("&gt;")
                '"' -> if (attribute) out.append("&quot;") else out.append(c)
                else -> out.append(c)
            }
        }
    }
}

object Html {
    /** Reads HTML (a whole page or a piece of one) into a tree under a "#root" element. */
    fun parse(html: String): HtmlElement = Reader(html.replace("\r\n", "\n").replace('\r', '\n')).read()
}

private val VOID = setOf(
    "area", "base", "basefont", "bgsound", "br", "col", "embed", "frame", "hr", "img", "input", "keygen", "link", "meta",
    "param", "source", "track", "wbr",
)

/** Elements whose content is text up to their end tag, never markup; written back unescaped. */
private val RAW_TEXT = setOf("script", "style", "xmp", "iframe", "noembed", "noframes", "plaintext")

/** Elements whose content is text with character references, up to their end tag. */
private val ESCAPABLE_RAW_TEXT = setOf("title", "textarea")

/** HTML's "special" elements: an end tag of another kind does not close past them. */
private val SPECIAL = setOf(
    "address", "applet", "area", "article", "aside", "base", "basefont", "bgsound", "blockquote", "body", "br", "button",
    "caption", "center", "col", "colgroup", "dd", "details", "dir", "div", "dl", "dt", "embed", "fieldset", "figcaption",
    "figure", "footer", "form", "frame", "frameset", "h1", "h2", "h3", "h4", "h5", "h6", "head", "header", "hgroup", "hr",
    "html", "iframe", "img", "input", "keygen", "li", "link", "listing", "main", "marquee", "menu", "meta", "nav",
    "noembed", "noframes", "noscript", "object", "ol", "p", "param", "plaintext", "pre", "script", "search", "section",
    "select", "source", "style", "summary", "table", "tbody", "td", "template", "textarea", "tfoot", "th", "thead",
    "title", "tr", "track", "ul", "wbr", "xmp",
)

/** Where looking for an open element to close stops. */
private val SCOPE = setOf("applet", "caption", "html", "table", "td", "th", "marquee", "object", "template")
private val LIST_SCOPE = SCOPE + setOf("ol", "ul")
private val BUTTON_SCOPE = SCOPE + "button"
private val TABLE_SCOPE = setOf("html", "table", "template")
private val TABLE_PARTS = setOf("table", "caption", "tbody", "thead", "tfoot", "tr", "td", "th")

/** What a start tag closes when open (a new <li> the last <li>), and what stops the looking. */
private val LI = setOf("li")
private val DD_DT = setOf("dd", "dt")
private val ITEM_STOP = SPECIAL - setOf("address", "div", "p")
private val CELLS = setOf("td", "th")
private val CELL_STOP = setOf("tr", "table", "tbody", "thead", "tfoot", "html", "template")
private val ROW = setOf("tr")
private val ROW_STOP = setOf("table", "tbody", "thead", "tfoot", "html", "template")
private val BODIES = setOf("tbody", "thead", "tfoot")

/** Start tags that close an open <p>. */
private val CLOSES_P = setOf(
    "address", "article", "aside", "blockquote", "center", "details", "dialog", "dir", "div", "dl", "fieldset",
    "figcaption", "figure", "footer", "form", "h1", "h2", "h3", "h4", "h5", "h6", "header", "hgroup", "hr", "main", "menu",
    "nav", "ol", "p", "pre", "search", "section", "summary", "table", "ul", "li", "dd", "dt", "listing", "plaintext", "xmp",
)

private val HEADINGS = setOf("h1", "h2", "h3", "h4", "h5", "h6")

/** Deeper than this, elements are put beside each other instead of inside, so no walk recurses too deep. */
private const val MAX_DEPTH = 512

/** Named character references pages use: not HTML's whole table. */
private val ENTITIES: Map<String, String> = mapOf(
    "amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'", "nbsp" to " ", "shy" to "­",
    "AMP" to "&", "LT" to "<", "GT" to ">", "QUOT" to "\"",
    "ndash" to "–", "mdash" to "—", "hellip" to "…", "lsquo" to "‘", "rsquo" to "’",
    "sbquo" to "‚", "ldquo" to "“", "rdquo" to "”", "bdquo" to "„", "laquo" to "«",
    "raquo" to "»", "lsaquo" to "‹", "rsaquo" to "›", "middot" to "·", "bull" to "•",
    "prime" to "′", "Prime" to "″", "thinsp" to " ", "ensp" to " ", "emsp" to " ",
    "zwj" to "‍", "zwnj" to "‌", "lrm" to "‎", "rlm" to "‏", "deg" to "°", "times" to "×",
    "divide" to "÷", "minus" to "−", "plusmn" to "±", "copy" to "©", "reg" to "®",
    "trade" to "™", "sect" to "§", "para" to "¶", "dagger" to "†", "Dagger" to "‡",
    "larr" to "←", "rarr" to "→", "uarr" to "↑", "darr" to "↓", "harr" to "↔",
    "lArr" to "⇐", "rArr" to "⇒", "hArr" to "⇔", "frac12" to "½", "frac14" to "¼",
    "frac34" to "¾", "sup1" to "¹", "sup2" to "²", "sup3" to "³", "micro" to "µ",
    "cent" to "¢", "pound" to "£", "euro" to "€", "yen" to "¥", "iexcl" to "¡",
    "iquest" to "¿", "acute" to "´", "cedil" to "¸", "uml" to "¨", "macr" to "¯",
    "not" to "¬", "ordf" to "ª", "ordm" to "º", "curren" to "¤", "brvbar" to "¦",
    "szlig" to "ß", "aelig" to "æ", "AElig" to "Æ", "oelig" to "œ", "OElig" to "Œ",
    "oslash" to "ø", "Oslash" to "Ø", "aring" to "å", "Aring" to "Å", "ccedil" to "ç",
    "Ccedil" to "Ç", "ntilde" to "ñ", "Ntilde" to "Ñ", "eth" to "ð", "thorn" to "þ",
)

/** The ones a page may write without the closing semicolon. */
private val WITHOUT_SEMICOLON = setOf("amp", "lt", "gt", "quot", "nbsp", "copy", "reg", "AMP", "LT", "GT", "QUOT")

private class Reader(val s: String) {
    var i = 0
    val root = HtmlElement("#root", emptyList())
    val stack = arrayListOf(root)
    val text = StringBuilder()

    val current: HtmlElement get() = stack[stack.size - 1]

    fun read(): HtmlElement {
        while (i < s.length) {
            val c = s[i]
            when {
                c == '<' && s.startsWith("<!--", i) -> comment()
                c == '<' && (s.startsWith("<!", i) || s.startsWith("<?", i)) -> bogusComment()
                c == '<' && i + 2 < s.length && s[i + 1] == '/' && s[i + 2].isAsciiLetter() -> endTag()
                c == '<' && s.startsWith("</>", i) -> i += 3
                c == '<' && s.startsWith("</", i) -> bogusComment()
                c == '<' && i + 1 < s.length && s[i + 1].isAsciiLetter() -> startTag()
                c == '&' -> reference(text, false)
                else -> { text.append(c); i++ }
            }
        }
        flush()
        return root
    }

    /** Appends the text read so far to the open element. */
    fun flush() {
        if (text.isEmpty()) return
        val last = current.nodes.lastOrNull()
        val joined = if (last is HtmlText) { last.remove(); last.data + text } else text.toString()
        current.append(HtmlText(joined))
        text.setLength(0)
    }

    fun comment() {
        flush()
        val end = s.indexOf("-->", i + 4)
        val data = if (end < 0) s.substring(i + 4) else s.substring(i + 4, end)
        current.append(HtmlComment(data))
        i = if (end < 0) s.length else end + 3
    }

    /** <!DOCTYPE …>, <![CDATA[…]]>, <?…>: nothing the reader keeps (CDATA's text inside <svg> or <math> aside). */
    fun bogusComment() {
        if (s.startsWith("<![CDATA[", i) && inForeign()) {
            val end = s.indexOf("]]>", i + 9)
            text.append(if (end < 0) s.substring(i + 9) else s.substring(i + 9, end))
            i = if (end < 0) s.length else end + 3
            return
        }
        val end = s.indexOf('>', i + 2)
        i = if (end < 0) s.length else end + 1
    }

    fun inForeign(): Boolean = stack.any { it.tag == "svg" || it.tag == "math" }

    fun name(): String {
        val start = i
        while (i < s.length && !isTagSpace(s[i]) && s[i] != '/' && s[i] != '>') i++
        return s.substring(start, i).lowercase()
    }

    fun endTag() {
        i += 2
        val tag = name()
        val end = s.indexOf('>', i)
        if (end < 0) { i = s.length; return }
        i = end + 1
        flush()
        close(tag)
    }

    fun startTag() {
        i++
        val tag = name()
        val attributes = ArrayList<Pair<String, String>>()
        var selfClosing = false
        while (true) {
            while (i < s.length && isTagSpace(s[i])) i++
            if (i >= s.length) return // A tag cut off by the end of the text is dropped.
            if (s[i] == '>') { i++; break }
            if (s[i] == '/') {
                i++
                if (i < s.length && s[i] == '>') { selfClosing = true; i++; break }
                continue
            }
            val start = i
            i++ // An attribute's name may begin with '='.
            while (i < s.length && !isTagSpace(s[i]) && s[i] != '/' && s[i] != '>' && s[i] != '=') i++
            val attribute = s.substring(start, i).lowercase()
            while (i < s.length && isTagSpace(s[i])) i++
            var value = ""
            if (i < s.length && s[i] == '=') {
                i++
                while (i < s.length && isTagSpace(s[i])) i++
                value = attributeValue()
            }
            if (attributes.none { it.first == attribute }) attributes.add(attribute to value)
        }
        flush()
        open(tag, attributes, selfClosing)
    }

    fun attributeValue(): String {
        val out = StringBuilder()
        if (i < s.length && (s[i] == '"' || s[i] == '\'')) {
            val quote = s[i++]
            while (i < s.length && s[i] != quote) if (s[i] == '&') reference(out, true) else out.append(s[i++])
            if (i < s.length) i++
        } else {
            while (i < s.length && !isTagSpace(s[i]) && s[i] != '>') if (s[i] == '&') reference(out, true) else out.append(s[i++])
        }
        return out.toString()
    }

    /** The character reference at `i`, decoded into `out`; anything else is kept as written. */
    fun reference(out: StringBuilder, inAttribute: Boolean) {
        var j = i + 1
        if (j < s.length && s[j] == '#') {
            j++
            val hex = j < s.length && (s[j] == 'x' || s[j] == 'X')
            if (hex) j++
            val start = j
            var code = 0
            while (j < s.length && (if (hex) s[j].isHexDigit() else s[j] in '0'..'9')) {
                // Capped, so many digits cannot overflow.
                code = minOf(0x110000, code * (if (hex) 16 else 10) + Character.digit(s[j], 16))
                j++
            }
            if (j == start) { out.append('&'); i++; return }
            if (j < s.length && s[j] == ';') j++
            val valid = code in 1..0x10FFFF && code !in 0xD800..0xDFFF
            out.appendCodePoint(if (valid) code else 0xFFFD)
            i = j
            return
        }
        val start = j
        while (j < s.length && (s[j].isAsciiLetter() || s[j] in '0'..'9')) j++
        val name = s.substring(start, j)
        val decoded = ENTITIES[name]
        if (decoded != null && j < s.length && s[j] == ';') {
            out.append(decoded)
            i = j + 1
        } else if (decoded != null && name in WITHOUT_SEMICOLON && !(inAttribute && j < s.length && s[j] == '=')) {
            out.append(decoded)
            i = j
        } else {
            out.append('&')
            i++
        }
    }

    fun open(tag: String, attributes: List<Pair<String, String>>, selfClosing: Boolean) {
        // One of each: the page's own, or the root standing for them.
        if ((tag == "html" || tag == "head" || tag == "body") && stack.any { it.tag == tag }) return
        if (tag in CLOSES_P) closeIn("p", BUTTON_SCOPE)
        when (tag) {
            in HEADINGS -> if (current.tag in HEADINGS) stack.removeAt(stack.size - 1)
            "li" -> closeOpen(LI, ITEM_STOP)
            "dd", "dt" -> closeOpen(DD_DT, ITEM_STOP)
            "td", "th" -> closeOpen(CELLS, CELL_STOP)
            "tr" -> closeOpen(ROW, ROW_STOP)
            "tbody", "thead", "tfoot" -> closeOpen(BODIES, TABLE_SCOPE)
            "option" -> if (current.tag == "option") stack.removeAt(stack.size - 1)
        }
        val element = HtmlElement(tag, attributes)
        current.append(element)
        if (tag in VOID || (selfClosing && inForeign()) || stack.size >= MAX_DEPTH) return
        stack.add(element)
        if (inForeign()) return
        when (tag) {
            in RAW_TEXT -> rawText(tag, false)
            in ESCAPABLE_RAW_TEXT -> rawText(tag, true)
            // A newline right after these is not part of their text.
            "pre", "listing" -> if (i < s.length && s[i] == '\n') i++
        }
    }

    /** The text of a <style>, <script>, <title> and the like, up to its end tag, which closes it. */
    fun rawText(tag: String, references: Boolean) {
        if (tag == "textarea" && i < s.length && s[i] == '\n') i++
        var end = i
        while (true) {
            end = s.indexOf("</", end)
            if (end < 0) { end = s.length; break }
            val after = end + 2 + tag.length
            if (s.regionMatches(end + 2, tag, 0, tag.length, ignoreCase = true) && (after >= s.length || isTagSpace(s[after]) || s[after] == '/' || s[after] == '>')) break
            end += 2
        }
        if (references) {
            while (i < end) if (s[i] == '&') reference(text, false) else text.append(s[i++])
        } else {
            text.append(s, i, end)
        }
        i = end
        flush()
        if (i < s.length) {
            val close = s.indexOf('>', i)
            i = if (close < 0) s.length else close + 1
        }
        stack.removeAt(stack.size - 1)
    }

    /** An end tag: the open element it ends, and whatever is still open inside it, closed; a stray one passed over. */
    fun close(tag: String) {
        when (tag) {
            "html", "body" -> return
            "br" -> { open("br", emptyList(), false); return }
        }
        if (tag in SPECIAL || tag in TABLE_PARTS) {
            val scope = when {
                tag in TABLE_PARTS -> TABLE_SCOPE
                tag == "li" -> LIST_SCOPE
                tag == "p" -> BUTTON_SCOPE
                else -> SCOPE
            }
            if (!closeIn(tag, scope) && tag == "p") current.append(HtmlElement("p", emptyList()))
        } else {
            for (k in stack.size - 1 downTo 1) {
                val e = stack[k]
                if (e.tag == tag) { popTo(k); return }
                if (e.tag in SPECIAL) return
            }
        }
    }

    /** Closes the nearest open `tag`, unless an element of `scope` comes first; whether one was closed. */
    fun closeIn(tag: String, scope: Set<String>): Boolean {
        for (k in stack.size - 1 downTo 1) {
            val e = stack[k]
            if (e.tag == tag) { popTo(k); return true }
            if (e.tag in scope) return false
        }
        return false
    }

    /** Closes the nearest open element of `tags`, unless one of `stop` comes first. */
    fun closeOpen(tags: Set<String>, stop: Set<String>) {
        for (k in stack.size - 1 downTo 1) {
            val e = stack[k]
            if (e.tag in tags) { popTo(k); return }
            if (e.tag in stop) return
        }
    }

    fun popTo(k: Int) {
        while (stack.size > k) stack.removeAt(stack.size - 1)
    }
}

/** Text made safe to put in markup: its &, < and > as references. */
internal fun escapeHtml(s: String): String = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

private fun isTagSpace(c: Char): Boolean = c == ' ' || c == '\t' || c == '\n' || c == '\u000C'

private fun Char.isAsciiLetter(): Boolean = this in 'a'..'z' || this in 'A'..'Z'

private fun Char.isHexDigit(): Boolean = this in '0'..'9' || this in 'a'..'f' || this in 'A'..'F'
