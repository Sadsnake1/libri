package libri.engine.xml

import libri.engine.io.Limits
import libri.engine.util.Interner
import libri.engine.util.grown

/**
 * Reads HTML that is not well-formed XML into the same [Dom], as the HTML standard's tokenizer and tree construction
 * say a browser must, written from that standard: saved places count nodes of exactly this tree. The tree is built in
 * arrays of its own, as the standard moves nodes about, then written into the [Dom] in document order.
 */
class HtmlParser(@JvmField internal val names: Interner) {
    // The tree builder's other parts (HtmlHead, HtmlTables, HtmlSelect, HtmlForeign, HtmlFormatting, HtmlNodes: extensions of
    // this class) use what is marked internal; its state as plain fields, which they read as directly as this class does.

    // ---- the tree being built; node 0 is the document; 0 also means "none" for links ----
    @JvmField internal var count = 1
    @JvmField internal var kind = ByteArray(512)
    @JvmField internal var tagOf = IntArray(512)
    @JvmField internal var nsOf = ByteArray(512)
    @JvmField internal var parentOf = IntArray(512)
    @JvmField internal var firstOf = IntArray(512)
    @JvmField internal var lastOf = IntArray(512)
    @JvmField internal var nextOf = IntArray(512)
    @JvmField internal var prevOf = IntArray(512)

    /** An element's attributes are an/av0/av1 from r0 to r1; a text node's chars are pool[r0, r1). */
    @JvmField internal var r0 = IntArray(512)
    @JvmField internal var r1 = IntArray(512)
    /** A joined text node moved to the pool's end: where the room kept after its text ends (0 for none). */
    @JvmField internal var room = IntArray(512)
    @JvmField internal var an = IntArray(128)
    @JvmField internal var av0 = IntArray(128)
    @JvmField internal var av1 = IntArray(128)
    @JvmField internal var ac = 0
    @JvmField internal var pool = CharArray(4096)
    @JvmField internal var poolLen = 0
    /** What the text put in the pool holds ([Noted]), for the tree [emit] makes. */
    @JvmField internal val noted = Noted()

    // ---- the tokenizer ----
    private var s = CharArray(0)
    private var len = 0
    private var pos = 0
    private var state = DATA
    private var endName = 0 // the element whose end closes RAWTEXT, RCDATA or script text
    @JvmField internal var tName = 0
    @JvmField internal var tSelfClosing = false
    /** The last token was a `<br>`; this one is a `</br>` closing it (dispatch). */
    private var openedBr = false
    private var closingBr = false
    @JvmField internal var tAttrName = IntArray(16)
    @JvmField internal var tV0 = IntArray(16)
    @JvmField internal var tV1 = IntArray(16)
    @JvmField internal var tCount = 0
    private var nameBuf = CharArray(64)
    @JvmField internal var cFrom = 0
    @JvmField internal var cTo = 0

    // ---- the tree builder ----
    @JvmField internal var mode = INITIAL
    private var original = INITIAL
    @JvmField internal var stack = IntArray(64)
    @JvmField internal var depth = 0
    @JvmField internal var fmt = IntArray(32)
    @JvmField internal var fmtCount = 0
    @JvmField internal var head = 0
    @JvmField internal var form = 0
    @JvmField internal var foster = false
    @JvmField internal var quirks = true
    private var skipLf = false
    @JvmField internal var again = false
    @JvmField internal var placeParent = 0
    @JvmField internal var placeBefore = 0

    private fun id(name: String): Int = names.intern(name)
    @JvmField internal val font = id("font"); private val nobr = id("nobr"); private val strike = id("strike")
    private val applet = id("applet"); private val marquee = id("marquee"); private val button = id("button"); @JvmField internal val select = id("select")
    @JvmField internal val option = id("option"); @JvmField internal val optgroup = id("optgroup"); @JvmField internal val textarea = id("textarea")
    @JvmField internal val input = id("input")
    private val plaintext = id("plaintext"); private val listing = id("listing"); private val xmp = id("xmp"); private val noembed = id("noembed")
    @JvmField internal val noframes = id("noframes"); @JvmField internal val noscript = id("noscript"); private val frameset = id("frameset"); private val frame = id("frame")
    @JvmField internal val keygen = id("keygen"); private val rb = id("rb"); private val rtc = id("rtc"); @JvmField internal val mglyph = id("mglyph")
    @JvmField internal val malignmark = id("malignmark"); @JvmField internal val annotationXml = id("annotation-xml")
    @JvmField internal val foreignObject = id("foreignobject")
    private val param = id("param"); private val track = id("track"); private val embed = id("embed"); private val wbr = id("wbr"); private val area = id("area")
    @JvmField internal val desc = id("desc"); @JvmField internal val base = id("base"); @JvmField internal val basefont = id("basefont")
    @JvmField internal val bgsound = id("bgsound")
    private val dd = Name.DD; private val dt = Name.DT
    @JvmField internal val mi = id("mi"); @JvmField internal val mo = id("mo"); @JvmField internal val mn = id("mn"); @JvmField internal val ms = id("ms")
    @JvmField internal val mtext = id("mtext")
    private val nul = '\u0000'

    private val formatting = set("a b big code em font i nobr s small strike strong tt u")
    private val special = set(
        "address applet area article aside base basefont bgsound blockquote body br button caption center col colgroup dd details dir div dl dt " +
            "embed fieldset figcaption figure footer form frame frameset h1 h2 h3 h4 h5 h6 head header hgroup hr html iframe img input keygen li link " +
            "listing main marquee menu meta nav noembed noframes noscript object ol p param plaintext pre script search section select source style " +
            "summary table tbody td template textarea tfoot th thead title tr track ul wbr xmp",
    )
    private val closesP = set(
        "address article aside blockquote center details dialog dir div dl fieldset figcaption figure footer header hgroup main menu nav ol p " +
            "search section summary ul",
    )
    private val closesBlock = set(
        "address article aside blockquote button center details dialog dir div dl fieldset figcaption figure footer header hgroup listing main " +
            "menu nav ol pre search section summary ul",
    )
    private val implied = set("dd dt li optgroup option p rb rp rt rtc")
    private val headings = set("h1 h2 h3 h4 h5 h6")
    @JvmField internal val inHeadTags = set("base basefont bgsound link meta noframes script style template title")
    @JvmField internal val tableish = set("table tbody tfoot thead tr")
    @JvmField internal val tableSections = set("tbody tfoot thead")
    @JvmField internal val cellOrRow = set("caption col colgroup tbody td tfoot th thead tr")
    @JvmField internal val breakout = set(
        "b big blockquote body br center code dd div dl dt em embed h1 h2 h3 h4 h5 h6 head hr i img li listing menu meta nobr ol p pre ruby s " +
            "small span strong strike sub sup table tt u ul var",
    )

    private fun set(list: String): BooleanArray {
        val ids = list.split(' ').map { id(it) }
        val out = BooleanArray(ids.max() + 1)
        for (i in ids) out[i] = true
        return out
    }

    internal fun has(set: BooleanArray, tag: Int): Boolean = tag < set.size && set[tag]

    /** Reads `length` chars of `text` (not changed) into a tree. */
    fun parse(text: CharArray, length: Int): Dom {
        s = text; len = length; pos = if (length > 0 && text[0] == '﻿') 1 else 0
        count = 1; ac = 0; poolLen = 0; depth = 0; fmtCount = 0; head = 0; form = 0; foster = false; quirks = true; openedBr = false; closingBr = false
        skipLf = false; mode = INITIAL; state = DATA
        noted.clear()
        kind[0] = ELEMENT; tagOf[0] = Name.DOCUMENT; parentOf[0] = -1; firstOf[0] = 0; lastOf[0] = 0
        pool = pool.grown(length + 64)
        tokenize()
        dispatch(EOF)
        return emit()
    }

    // ---------------------------------------------------------------- tokenizer

    private fun tokenize() {
        while (pos < len) {
            when (state) {
                DATA -> data()
                PLAIN -> { val from = poolLen; copyText(pos, len, false); pos = len; chars(from) }
                else -> rawText()
            }
        }
    }

    /** Text and markup, until the text switches to raw (after `<style>`, `<title>`…) or ends. */
    private fun data() {
        var from = poolLen
        while (pos < len && state == DATA) {
            val c = s[pos]
            if (c == '<' && pos + 1 < len) {
                val d = s[pos + 1]
                if (isAlpha(d) || d == '/' || d == '!' || d == '?') {
                    chars(from)
                    markup()
                    from = poolLen
                    continue
                }
            }
            if (c == '&') { charRef(false); continue }
            put(c)
            pos++
        }
        chars(from)
    }

    /** Text up to the end tag that closes the element it is in; RCDATA reads its character references. */
    private fun rawText() {
        val from = poolLen
        val name = names.text(endName)
        val refs = state == RCDATA
        while (pos < len) {
            val c = s[pos]
            if (c == '<' && pos + 1 < len && s[pos + 1] == '/' && closes(pos + 2, name)) break
            if (refs && c == '&') { charRef(false); continue }
            put(c)
            pos++
        }
        chars(from)
        if (pos >= len) return
        state = DATA
        pos += 2
        tagToken(true)
    }

    private fun closes(at: Int, name: String): Boolean {
        if (at + name.length > len) return false
        for (k in name.indices) if (lower(s[at + k]) != name[k]) return false
        val after = at + name.length
        return after >= len || isSpace(s[after]) || s[after] == '/' || s[after] == '>'
    }

    /** Puts one char of text in the pool, a CR as a line feed (a CR LF as one), as the standard's input stream has them. */
    private fun put(c: Char) {
        if (c == '\r') {
            if (pos + 1 < len && s[pos + 1] == '\n') return
            pool = pool.grown(poolLen + 1); pool[poolLen++] = '\n'; return
        }
        pool = pool.grown(poolLen + 1)
        pool[poolLen++] = c
        if (c.code >= Noted.FROM) noted.note(c)
    }

    private fun copyText(from: Int, to: Int, refs: Boolean) {
        pos = from
        while (pos < to) { if (refs && s[pos] == '&') charRef(false) else { put(s[pos]); pos++ } }
    }

    /** `<` at pos, and what follows it makes markup. */
    private fun markup() {
        val d = s[pos + 1]
        when {
            d == '/' -> {
                if (pos + 2 < len && isAlpha(s[pos + 2])) { pos += 2; tagToken(true) }
                else if (pos + 2 < len && s[pos + 2] == '>') pos += 3
                else if (pos + 2 >= len) { put('<'); put('/'); pos = len }
                else bogusComment(pos + 2)
            }
            d == '!' -> when {
                startsWith(pos + 2, "--") -> comment()
                startsWithIgnoreCase(pos + 2, "doctype") -> doctype()
                startsWith(pos + 2, "[CDATA[") && depth > 0 && nsOf[current()] != HTML -> {
                    val end = indexOf(pos + 9, "]]>")
                    val from = poolLen
                    copyText(pos + 9, if (end < 0) len else end, false)
                    pos = if (end < 0) len else end + 3
                    chars(from)
                }
                else -> bogusComment(pos + 2)
            }
            d == '?' -> bogusComment(pos + 1)
            else -> { pos += 1; tagToken(false) }
        }
    }

    private fun comment() {
        var at = pos + 4
        if (at < len && s[at] == '>') { pos = at + 1; dispatch(COMMENT); return }
        if (at + 1 < len && s[at] == '-' && s[at + 1] == '>') { pos = at + 2; dispatch(COMMENT); return }
        while (at < len) {
            if (s[at] == '-' && startsWith(at, "-->")) { pos = at + 3; dispatch(COMMENT); return }
            if (s[at] == '-' && startsWith(at, "--!>")) { pos = at + 4; dispatch(COMMENT); return }
            at++
        }
        pos = len
        dispatch(COMMENT)
    }

    private fun bogusComment(from: Int) {
        var at = from
        while (at < len && s[at] != '>') at++
        pos = minOf(len, at + 1)
        dispatch(COMMENT)
    }

    private fun doctype() {
        var at = pos + 9
        while (at < len && isSpace(s[at])) at++
        val nameStart = at
        while (at < len && !isSpace(s[at]) && s[at] != '>') at++
        val isHtml = at - nameStart == 4 && lower(s[nameStart]) == 'h' && lower(s[nameStart + 1]) == 't' && lower(s[nameStart + 2]) == 'm' && lower(s[nameStart + 3]) == 'l'
        var publicOld = false
        // An internal subset ("<!DOCTYPE html [ <!ENTITY nbsp '&#160;'> ]>") is passed over whole: its first ">" is no end.
        val open = indexOf(at, "[")
        val firstClose = indexOf(at, ">")
        val subsetEnd = if (open >= 0 && (firstClose < 0 || open < firstClose)) indexOf(open, "]") else -1
        val close = indexOf(if (subsetEnd >= 0) subsetEnd else at, ">").let { if (it < 0) len else it }
        // The old public identifiers of HTML 3 and 4 transitional without a system id put a page in quirks mode; XHTML and HTML 5 do not.
        val rest = String(s, at, close - at).lowercase()
        if (rest.contains("-//w3c//dtd html 4.01 transitional//") && !rest.contains("http://")) publicOld = true
        if (rest.contains("-//w3c//dtd html 3") || rest.contains("-//ietf//dtd html")) publicOld = true
        pos = minOf(len, close + 1)
        quirksFromDoctype = !isHtml || publicOld
        dispatch(DOCTYPE)
    }

    @JvmField internal var quirksFromDoctype = false

    /** A tag's name and attributes, pos at the name's first char. Emits the start or end tag; a tag the file ends inside is dropped. */
    private fun tagToken(end: Boolean) {
        var at = pos
        var n = 0
        while (at < len && !isSpace(s[at]) && s[at] != '/' && s[at] != '>') {
            nameBuf = nameBuf.grown(n + 1)
            nameBuf[n++] = if (s[at] == nul) '�' else lower(s[at])
            at++
        }
        tName = names.intern(nameBuf, 0, n)
        tCount = 0
        tSelfClosing = false
        pos = at
        while (true) {
            while (pos < len && (isSpace(s[pos]) || (s[pos] == '/' && !(pos + 1 < len && s[pos + 1] == '>')))) pos++
            if (pos >= len) return
            if (s[pos] == '>') { pos++; break }
            if (s[pos] == '/') { tSelfClosing = true; pos += 2; break }
            attribute()
        }
        dispatch(if (end) END else START)
    }

    private fun attribute() {
        var n = 0
        // The first char may be '=': it is part of the name, as the standard says.
        while (pos < len && !isSpace(s[pos]) && s[pos] != '/' && s[pos] != '>' && (s[pos] != '=' || n == 0)) {
            nameBuf = nameBuf.grown(n + 1)
            nameBuf[n++] = lower(s[pos])
            pos++
        }
        val name = names.intern(nameBuf, 0, n)
        while (pos < len && isSpace(s[pos])) pos++
        var v0 = poolLen
        var v1 = poolLen
        if (pos < len && s[pos] == '=') {
            pos++
            while (pos < len && isSpace(s[pos])) pos++
            if (pos < len && (s[pos] == '"' || s[pos] == '\'')) {
                val q = s[pos++]
                v0 = poolLen
                while (pos < len && s[pos] != q) { if (s[pos] == '&') charRef(true) else { put(s[pos]); pos++ } }
                v1 = poolLen
                if (pos < len) pos++
            } else {
                v0 = poolLen
                while (pos < len && !isSpace(s[pos]) && s[pos] != '>') { if (s[pos] == '&') charRef(true) else { put(s[pos]); pos++ } }
                v1 = poolLen
            }
        }
        for (k in 0 until tCount) if (tAttrName[k] == name) return // a second one of the same name is dropped
        tAttrName = tAttrName.grown(tCount + 1); tV0 = tV0.grown(tCount + 1); tV1 = tV1.grown(tCount + 1)
        tAttrName[tCount] = name; tV0[tCount] = v0; tV1[tCount] = v1
        tCount++
    }

    /** `&` at pos: the character it names, put in the pool, or the `&` itself. */
    private fun charRef(inAttribute: Boolean) {
        val at = pos + 1
        if (at < len && s[at] == '#') {
            var i = at + 1
            val hex = i < len && (s[i] == 'x' || s[i] == 'X')
            if (hex) i++
            val digits = i
            var v = 0L
            while (i < len && Character.digit(s[i], if (hex) 16 else 10) >= 0) {
                if (v <= 0x10FFFF) v = v * (if (hex) 16 else 10) + Character.digit(s[i], if (hex) 16 else 10)
                i++
            }
            if (i == digits) { put('&'); pos++; return }
            if (i < len && s[i] == ';') i++
            pos = i
            putCode(numeric(v))
            return
        }
        var i = at
        while (i < len && i - at < 32 && (isAlpha(s[i]) || s[i] in '0'..'9')) i++
        if (i == at) { put('&'); pos++; return }
        if (i < len && s[i] == ';') {
            val cp = Entities.named(s, at, i)
            if (cp >= 0) { pos = i + 1; putCode(cp); return }
        }
        // Without its ';': the old names that may stand so, longest first; in an attribute not before '=' or a letter.
        for (end in i downTo at + 2) {
            if (!Entities.isLegacy(s, at, end)) continue
            val next = if (end < len) s[end] else ' '
            if (inAttribute && (next == '=' || isAlpha(next) || next in '0'..'9')) break
            pos = end
            putCode(Entities.named(s, at, end))
            return
        }
        put('&')
        pos++
    }

    private fun numeric(v: Long): Int = when {
        v == 0L || v > 0x10FFFF || v in 0xD800..0xDFFF -> 0xFFFD
        v in 0x80..0x9F -> WINDOWS_1252[(v - 0x80).toInt()].let { if (it == 0) v.toInt() else it }
        else -> v.toInt()
    }

    private fun putCode(cp: Int) {
        pool = pool.grown(poolLen + 2)
        if (cp >= 0x10000) { pool[poolLen++] = Character.highSurrogate(cp); pool[poolLen++] = Character.lowSurrogate(cp) }
        else pool[poolLen++] = cp.toChar()
        if (cp >= Noted.FROM) noted.note(if (cp >= 0x10000) Character.highSurrogate(cp) else cp.toChar())
    }

    /** The text put in the pool since `from` goes to the tree as one run. */
    private fun chars(from: Int) {
        if (poolLen <= from) return
        cFrom = from
        cTo = poolLen
        dispatch(CHARS)
    }

    // ---------------------------------------------------------------- the tree builder

    private fun dispatch(type: Int) {
        // A "</br>" right after a "<br>" is still a <br> of its own, as the standard says, but marked to break no line.
        closingBr = type == END && tName == Name.BR && openedBr
        openedBr = type == START && tName == Name.BR
        again = true
        var guard = 0
        while (again && guard++ < 64) {
            again = false
            if (type == CHARS && skipLf) { skipLf = false; if (pool[cFrom] == '\n') { cFrom++; if (cFrom >= cTo) return } }
            if (type == START || type == END) skipLf = false
            if (foreign(type)) inForeign(type) else byMode(type)
        }
    }

    /** The token by the insertion mode's own rules. */
    internal fun byMode(type: Int) {
        when (mode) {
                INITIAL -> initial(type)
                BEFORE_HTML -> beforeHtml(type)
                BEFORE_HEAD -> beforeHead(type)
                IN_HEAD -> inHead(type)
                IN_HEAD_NOSCRIPT -> inHeadNoscript(type)
                AFTER_HEAD -> afterHead(type)
                IN_BODY -> inBody(type)
                IN_TEXT -> inText(type)
                IN_TABLE -> inTable(type)
                IN_CAPTION -> inCaption(type)
                IN_COLUMN_GROUP -> inColumnGroup(type)
                IN_TABLE_BODY -> inTableBody(type)
                IN_ROW -> inRow(type)
                IN_CELL -> inCell(type)
                IN_SELECT -> inSelect(type)
                IN_SELECT_IN_TABLE -> inSelectInTable(type)
                AFTER_BODY -> afterBody(type)
                else -> afterAfterBody(type)
        }
    }

    internal fun reprocess(next: Int) { mode = next; again = true }

    /** Peels white space off the front of the run; true when the whole run was white space. */
    internal fun leadingSpace(): Int {
        var i = cFrom
        while (i < cTo && isSpace(pool[i])) i++
        return i
    }

    internal fun inBody(type: Int) {
        when (type) {
            CHARS -> { stripNul(); if (cFrom < cTo) { reconstruct(); insertChars() } }
            COMMENT, DOCTYPE -> {}
            EOF -> {}
            START -> startInBody()
            END -> endInBody()
        }
    }

    private fun startInBody() {
        val t = tName
        when {
            t == Name.HTML || t == Name.BODY || t == frameset || t == frame -> {}
            has(inHeadTags, t) -> inHead(START)
            has(closesP, t) -> { closePInButtonScope(); insert(t) }
            has(headings, t) -> { closePInButtonScope(); if (has(headings, tagOf[current()]) && nsOf[current()] == HTML) pop(); insert(t) }
            t == Name.PRE || t == listing -> { closePInButtonScope(); insert(t); skipLf = true }
            t == Name.FORM -> if (form == 0 || inStack(Name.TEMPLATE)) { closePInButtonScope(); val e = insert(t); if (!inStack(Name.TEMPLATE)) form = e }
            t == Name.LI -> { listItem(Name.LI, Name.LI, Name.LI); closePInButtonScope(); insert(t) }
            t == dd || t == dt -> { listItem(t, dd, dt); closePInButtonScope(); insert(t) }
            t == plaintext -> { closePInButtonScope(); insert(t); state = PLAIN }
            t == button -> { if (inScope(button, SCOPE)) { impliedEnds(-1); popUntil(button) }; reconstruct(); insert(t) }
            t == Name.A -> {
                val i = formattingAfterMarker(Name.A)
                if (i >= 0) {
                    val a = fmt[i]
                    adoption(Name.A)
                    val j = fmtIndexOf(a); if (j >= 0) removeFormatting(j)
                    removeFromStack(a)
                }
                reconstruct(); pushFormatting(insert(t))
            }
            t == nobr -> { reconstruct(); if (inScope(nobr, SCOPE)) { adoption(nobr); reconstruct() }; pushFormatting(insert(t)) }
            has(formatting, t) -> { reconstruct(); pushFormatting(insert(t)) }
            t == applet || t == marquee || t == Name.OBJECT -> { reconstruct(); insert(t); pushMarker() }
            t == Name.TABLE -> { if (!quirks) closePInButtonScope(); insert(t); mode = IN_TABLE }
            t == Name.SOURCE || t == param || t == track -> { insert(t); pop() }
            t == area || t == Name.BR || t == embed || t == Name.IMG || t == keygen || t == wbr || t == input -> { reconstruct(); insert(t); pop() }
            t == Name.HR -> { closePInButtonScope(); insert(t); pop() }
            t == Name.IMAGE -> { tName = Name.IMG; startInBody() }
            t == textarea -> { insert(t); skipLf = true; state = RCDATA; endName = t; original = mode; mode = IN_TEXT }
            t == xmp -> { closePInButtonScope(); reconstruct(); raw(RAWTEXT) }
            t == Name.IFRAME || t == noembed -> raw(RAWTEXT)
            t == select -> { reconstruct(); insert(t); mode = if (mode == IN_TABLE || mode == IN_CAPTION || mode == IN_TABLE_BODY || mode == IN_ROW || mode == IN_CELL) IN_SELECT_IN_TABLE else IN_SELECT }
            t == optgroup || t == option -> { if (tagOf[current()] == option) pop(); reconstruct(); insert(t) }
            t == rb || t == rtc -> { if (inScope(Name.RUBY, SCOPE)) impliedEnds(-1); insert(t) }
            t == Name.RP || t == Name.RT -> { if (inScope(Name.RUBY, SCOPE)) impliedEnds(rtc); insert(t) }
            t == Name.MATH -> { reconstruct(); insert(t, MATH); if (tSelfClosing) pop() }
            t == Name.SVG -> { reconstruct(); insert(t, SVG); if (tSelfClosing) pop() }
            has(cellOrRow, t) || t == Name.HEAD -> {}
            else -> { reconstruct(); insert(t) }
        }
    }

    private fun endInBody() {
        val t = tName
        when {
            t == Name.BODY -> if (inScope(Name.BODY, SCOPE)) mode = AFTER_BODY
            t == Name.HTML -> if (inScope(Name.BODY, SCOPE)) reprocess(AFTER_BODY)
            t == Name.TEMPLATE -> inHead(END)
            has(closesBlock, t) -> if (inScope(t, SCOPE)) { impliedEnds(-1); popUntil(t) }
            t == Name.FORM -> {
                val node = form
                form = 0
                if (node != 0 && inScopeNode(node)) { impliedEnds(-1); removeFromStack(node) }
            }
            t == Name.P -> { if (!inScope(Name.P, BUTTON_SCOPE)) insertPlain(Name.P); closeP() }
            t == Name.LI -> if (inScope(Name.LI, LIST_SCOPE)) { impliedEnds(Name.LI); popUntil(Name.LI) }
            t == dd || t == dt -> if (inScope(t, SCOPE)) { impliedEnds(t); popUntil(t) }
            has(headings, t) -> if (headingInScope()) { impliedEnds(-1); while (depth > 0) { val n = pop(); if (has(headings, tagOf[n]) && nsOf[n] == HTML) break } }
            has(formatting, t) -> if (!adoption(t)) otherEnd()
            t == applet || t == marquee || t == Name.OBJECT -> if (inScope(t, SCOPE)) { impliedEnds(-1); popUntil(t); clearToMarker() }
            t == Name.BR -> {
                tCount = 0
                if (closingBr) { tAttrName[0] = Name.CLOSES_BR; tV0[0] = 0; tV1[0] = 0; tCount = 1 }
                tName = Name.BR
                startInBody()
            }
            else -> otherEnd()
        }
    }

    /** Any other end tag: closes the nearest open element of its name, unless a special element stands in the way. */
    private fun otherEnd() {
        var i = depth - 1
        while (i >= 0) {
            val node = stack[i]
            if (tagOf[node] == tName && nsOf[node] == HTML) {
                impliedEnds(tName)
                while (depth > i) pop()
                return
            }
            if (isSpecial(node)) return
            i--
        }
    }

    private fun listItem(t: Int, a: Int, b: Int) {
        var i = depth - 1
        while (i >= 0) {
            val node = stack[i]
            val tag = tagOf[node]
            if ((tag == a || tag == b) && nsOf[node] == HTML) { impliedEnds(tag); popUntil(tag); break }
            if (isSpecial(node) && tag != Name.ADDRESS && tag != Name.DIV && tag != Name.P) break
            i--
        }
    }

    private fun inText(type: Int) {
        when (type) {
            CHARS -> insertChars()
            EOF -> { pop(); reprocess(original) }
            END -> { pop(); mode = original }
            else -> {}
        }
    }

    private fun afterBody(type: Int) {
        when {
            type == CHARS -> { val i = leadingSpace(); if (i > cFrom) { val to = cTo; cTo = i; inBody(CHARS); cTo = to; cFrom = i }; if (cFrom < cTo) reprocess(IN_BODY) }
            type == COMMENT || type == DOCTYPE || type == EOF -> {}
            type == START && tName == Name.HTML -> inBody(type)
            type == END && tName == Name.HTML -> mode = AFTER_AFTER_BODY
            else -> reprocess(IN_BODY)
        }
    }

    private fun afterAfterBody(type: Int) {
        when {
            type == COMMENT || type == DOCTYPE || type == EOF -> {}
            type == CHARS -> { val i = leadingSpace(); if (i > cFrom) { val to = cTo; cTo = i; inBody(CHARS); cTo = to; cFrom = i }; if (cFrom < cTo) reprocess(IN_BODY) }
            type == START && tName == Name.HTML -> inBody(type)
            else -> reprocess(IN_BODY)
        }
    }

    // ---------------------------------------------------------------- the builder's tools

    internal fun current(): Int = if (depth > 0) stack[depth - 1] else 0

    internal fun push(node: Int) { stack = stack.grown(depth + 1); stack[depth++] = node }

    /** Room for one more open element: past [Limits.NESTING] the deepest is closed; returns its place in the formatting list, or -1. */
    internal fun room(): Int {
        if (depth < Limits.NESTING) return -1
        val closed = pop()
        val at = fmtIndexOf(closed)
        if (at >= 0) removeFormatting(at)
        return at
    }

    internal fun pop(): Int = if (depth > 0) stack[--depth] else 0

    internal fun popUntil(tag: Int) { while (depth > 0) { val n = pop(); if (tagOf[n] == tag && nsOf[n] == HTML) break } }

    internal fun inStack(tag: Int): Boolean { for (i in 0 until depth) if (tagOf[stack[i]] == tag) return true; return false }

    internal fun stackIndexOf(node: Int): Int { for (i in depth - 1 downTo 0) if (stack[i] == node) return i; return -1 }

    internal fun removeFromStack(node: Int) {
        val i = stackIndexOf(node)
        if (i < 0) return
        System.arraycopy(stack, i + 1, stack, i, depth - i - 1)
        depth--
    }

    internal fun insertInStack(at: Int, node: Int) {
        stack = stack.grown(depth + 1)
        System.arraycopy(stack, at, stack, at + 1, depth - at)
        stack[at] = node
        depth++
    }

    internal fun isSpecial(node: Int): Boolean = when (nsOf[node]) {
        HTML -> has(special, tagOf[node])
        else -> integrationPoint(node)
    }

    internal fun inScope(tag: Int, scope: Int): Boolean {
        for (i in depth - 1 downTo 0) {
            val node = stack[i]
            if (tagOf[node] == tag && nsOf[node] == HTML) return true
            if (boundary(node, scope)) return false
        }
        return false
    }

    internal fun inScopeNode(target: Int): Boolean {
        for (i in depth - 1 downTo 0) {
            val node = stack[i]
            if (node == target) return true
            if (boundary(node, SCOPE)) return false
        }
        return false
    }

    private fun headingInScope(): Boolean {
        for (i in depth - 1 downTo 0) {
            val node = stack[i]
            if (has(headings, tagOf[node]) && nsOf[node] == HTML) return true
            if (boundary(node, SCOPE)) return false
        }
        return false
    }

    internal fun sectionInTableScope(): Boolean = inScope(Name.TBODY, TABLE_SCOPE) || inScope(Name.THEAD, TABLE_SCOPE) || inScope(Name.TFOOT, TABLE_SCOPE)

    private fun boundary(node: Int, scope: Int): Boolean {
        val tag = tagOf[node]
        val ns = nsOf[node]
        if (scope == SELECT_SCOPE) return !(ns == HTML && (tag == optgroup || tag == option))
        if (ns == HTML) {
            if (tag == Name.HTML || tag == Name.TABLE || tag == Name.TEMPLATE) return true
            if (scope == TABLE_SCOPE) return false
            if (tag == applet || tag == Name.CAPTION || tag == Name.TD || tag == Name.TH || tag == marquee || tag == Name.OBJECT) return true
            if (scope == LIST_SCOPE && (tag == Name.OL || tag == Name.UL)) return true
            if (scope == BUTTON_SCOPE && tag == button) return true
            return false
        }
        if (scope == TABLE_SCOPE) return false
        return integrationPoint(node)
    }

    internal fun impliedEnds(except: Int) {
        while (depth > 0) {
            val node = current()
            if (nsOf[node] != HTML || !has(implied, tagOf[node]) || tagOf[node] == except) return
            pop()
        }
    }

    private fun closeP() { impliedEnds(Name.P); popUntil(Name.P) }

    private fun closePInButtonScope() { if (inScope(Name.P, BUTTON_SCOPE)) closeP() }

    internal fun clearTo(context: Int) {
        while (depth > 1) {
            val tag = tagOf[current()]
            val stop = when (context) {
                TABLE_CONTEXT -> tag == Name.TABLE || tag == Name.TEMPLATE || tag == Name.HTML
                BODY_CONTEXT -> has(tableSections, tag) || tag == Name.TEMPLATE || tag == Name.HTML
                else -> tag == Name.TR || tag == Name.TEMPLATE || tag == Name.HTML
            }
            if (stop) return
            pop()
        }
    }

    internal fun resetMode() {
        for (i in depth - 1 downTo 0) {
            val node = stack[i]
            val last = i == 0
            mode = when (tagOf[node]) {
                select -> { var m = IN_SELECT; for (k in i - 1 downTo 1) if (tagOf[stack[k]] == Name.TABLE) { m = IN_SELECT_IN_TABLE; break }; m }
                Name.TD, Name.TH -> if (!last) IN_CELL else IN_BODY
                Name.TR -> IN_ROW
                Name.TBODY, Name.THEAD, Name.TFOOT -> IN_TABLE_BODY
                Name.CAPTION -> IN_CAPTION
                Name.COLGROUP -> IN_COLUMN_GROUP
                Name.TABLE -> IN_TABLE
                Name.HEAD -> if (!last) IN_HEAD else IN_BODY
                Name.BODY -> IN_BODY
                Name.HTML -> if (head == 0) BEFORE_HEAD else AFTER_HEAD
                else -> if (last) IN_BODY else -1
            }
            if (mode >= 0) return
        }
        mode = IN_BODY
    }

    internal fun stripNul() {
        // A NUL in the text of a page is dropped (the standard's in-body rule); rare enough to handle by moving the run's start.
        while (cFrom < cTo && pool[cFrom] == nul) cFrom++
    }

    internal fun raw(kindOfText: Int) {
        insert(tName)
        state = kindOfText
        endName = tName
        original = mode
        mode = IN_TEXT
    }

    // ---- chars ----

    private fun isSpace(c: Char): Boolean = c == ' ' || c == '\n' || c == '\t' || c == '\r' || c == '\u000C'
    private fun isAlpha(c: Char): Boolean = c in 'a'..'z' || c in 'A'..'Z'
    private fun lower(c: Char): Char = if (c in 'A'..'Z') c + 32 else c

    private fun startsWith(at: Int, what: String): Boolean {
        if (at + what.length > len) return false
        for (k in what.indices) if (s[at + k] != what[k]) return false
        return true
    }

    private fun startsWithIgnoreCase(at: Int, what: String): Boolean {
        if (at + what.length > len) return false
        for (k in what.indices) if (lower(s[at + k]) != what[k]) return false
        return true
    }

    private fun indexOf(from: Int, what: String): Int {
        var i = from
        while (i + what.length <= len) { if (startsWith(i, what)) return i; i++ }
        return -1
    }

    internal companion object {
        const val ELEMENT: Byte = 0
        const val TEXT: Byte = 1

        const val HTML: Byte = 0
        const val SVG: Byte = 1
        const val MATH: Byte = 2

        const val MARKER = -1

        // Tokens.
        const val CHARS = 0
        const val START = 1
        const val END = 2
        const val COMMENT = 3
        const val DOCTYPE = 4
        const val EOF = 5

        // The tokenizer's states.
        const val DATA = 0
        const val RCDATA = 1
        const val RAWTEXT = 2
        const val PLAIN = 3

        // Insertion modes.
        const val INITIAL = 0
        const val BEFORE_HTML = 1
        const val BEFORE_HEAD = 2
        const val IN_HEAD = 3
        const val IN_HEAD_NOSCRIPT = 4
        const val AFTER_HEAD = 5
        const val IN_BODY = 6
        const val IN_TEXT = 7
        const val IN_TABLE = 8
        const val IN_CAPTION = 9
        const val IN_COLUMN_GROUP = 10
        const val IN_TABLE_BODY = 11
        const val IN_ROW = 12
        const val IN_CELL = 13
        const val IN_SELECT = 14
        const val IN_SELECT_IN_TABLE = 15
        const val AFTER_BODY = 16
        const val AFTER_AFTER_BODY = 17

        // Scopes, and what the stack is cleared back to.
        const val SCOPE = 0
        const val LIST_SCOPE = 1
        const val BUTTON_SCOPE = 2
        const val TABLE_SCOPE = 3
        const val SELECT_SCOPE = 4
        const val TABLE_CONTEXT = 0
        const val BODY_CONTEXT = 1
        const val ROW_CONTEXT = 2

        /** What `&#128;` to `&#159;` stand for: windows-1252's characters there, as the standard says (0 where it has none). */
        val WINDOWS_1252 = intArrayOf(
            0x20AC, 0, 0x201A, 0x0192, 0x201E, 0x2026, 0x2020, 0x2021, 0x02C6, 0x2030, 0x0160, 0x2039, 0x0152, 0, 0x017D, 0,
            0, 0x2018, 0x2019, 0x201C, 0x201D, 0x2022, 0x2013, 0x2014, 0x02DC, 0x2122, 0x0161, 0x203A, 0x0153, 0, 0x017E, 0x0178,
        )
    }
}
