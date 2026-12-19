package libri.engine.fb2

import libri.engine.book.BookDetails
import libri.engine.book.ContentsEntry
import libri.engine.book.TextBook
import libri.engine.io.BookError
import libri.engine.io.Decode
import libri.engine.io.Limits
import libri.engine.io.Zip
import libri.engine.util.Interner
import libri.engine.xml.Dom
import libri.engine.xml.Name
import libri.engine.xml.XmlParser
import java.io.ByteArrayOutputStream
import java.nio.charset.Charset
import java.util.Base64

/**
 * FictionBook 2 (and FBZ), from the format's public schema. Each child of the first body becomes a chapter, each further
 * body (the notes) one outside the reading order, written once as XHTML in the old app's shape, so places it saved count
 * the same nodes. Pictures are set aside before the text is decoded, and decoded only when a page needs one.
 */
class Fb2Book(file: ByteArray, private val names: Interner) : TextBook {
    private class Chapter(val bytes: ByteArray, val linear: Boolean)

    private val chapters = ArrayList<Chapter>()
    private val contentsList = ArrayList<ContentsEntry>()

    // Binary k's base64 is binaryData[from[k], to[k]): the file itself, or for UTF-16 the base64 alone.
    private val binaryIds = ArrayList<String>()
    private var binaryFrom = IntArray(8)
    private var binaryTo = IntArray(8)
    private var binaryData = ByteArray(0)
    private var bookSheet: ByteArray? = null

    override val details: BookDetails

    // FB2's names, by number.
    private val description = names.intern("description")
    private val titleInfo = names.intern("title-info")
    private val documentInfo = names.intern("document-info")
    private val bookTitle = names.intern("book-title")
    private val author = names.intern("author")
    private val firstName = names.intern("first-name")
    private val middleName = names.intern("middle-name")
    private val lastName = names.intern("last-name")
    private val nickname = names.intern("nickname")
    private val lang = names.intern("lang")
    private val coverpage = names.intern("coverpage")
    private val epigraph = names.intern("epigraph")
    private val annotation = names.intern("annotation")
    private val poem = names.intern("poem")
    private val stanza = names.intern("stanza")
    private val verse = names.intern("v")
    private val subtitle = names.intern("subtitle")
    private val emptyLine = names.intern("empty-line")
    private val textAuthor = names.intern("text-author")
    private val date = names.intern("date")
    private val emphasis = names.intern("emphasis")
    private val strikethrough = names.intern("strikethrough")
    private val stylesheet = names.intern("stylesheet")
    private val align = names.intern("align")
    private val valign = names.intern("valign")
    private val idChapter = HashMap<String, Int>()
    private var tocCount = 0
    private var keptLength = 0
    private val out = StringBuilder()
    private var chapter = 0

    init {
        val charset = Decode.charsetOf(file)
        val dom = if (charset == Charsets.UTF_16LE || charset == Charsets.UTF_16BE || charset.name().uppercase().let { it.startsWith("UTF-16") || it.startsWith("UTF-32") }) {
            if (file.size > Limits.FB2_WIDE_BYTES) throw BookError(BookError.Kind.TooLarge, "the file is too large")
            val text = Decode.text(file)
            val kept = withoutBinaries(text.chars, text.length)
            XmlParser(names).parse(kept, keptLength)
        } else {
            val text = Decode.text(withoutBinaryBytes(file, charset))
            XmlParser(names).parse(text.chars, text.length)
        }
        val root = firstElement(dom, 0)
        if (root <= 0) throw BookError(BookError.Kind.Damaged, "not a FictionBook")
        val bodies = ArrayList<Int>()
        var desc = -1
        var c = dom.first[root]
        while (c != 0) {
            if (dom.isElement(c)) when (dom.tag[c]) {
                Name.BODY -> bodies.add(c)
                description -> if (desc < 0) desc = c
                stylesheet -> if (bookSheet == null) bookSheet = Fb2Sheet.convert(dom.textOf(c)).toByteArray()
            }
            c = dom.next[c]
        }
        if (bodies.isEmpty()) throw BookError(BookError.Kind.Damaged, "the book has no body")
        details = details(dom, desc)
        // The chapters: each kept child of the first body, then each further body whole.
        val parts = ArrayList<Int>()
        val linear = ArrayList<Boolean>()
        c = dom.first[bodies[0]]
        while (c != 0) {
            if (dom.isElement(c)) {
                val tag = dom.tag[c]
                if (tag == Name.IMAGE || tag == Name.TITLE || tag == epigraph || tag == Name.SECTION) { parts.add(c); linear.add(true) }
            }
            c = dom.next[c]
        }
        for (k in 1 until bodies.size) { parts.add(bodies[k]); linear.add(false) }
        if (parts.isEmpty()) throw BookError(BookError.Kind.Damaged, "the book has no chapters")
        for (k in parts.indices) collectIds(dom, parts[k], k)
        for (k in parts.indices) chapters.add(Chapter(write(dom, parts[k], k, !linear[k]), linear[k]))
    }

    override val heldBytes: Long get() = binaryData.size.toLong() + chapters.sumOf { it.bytes.size.toLong() } + (bookSheet?.size ?: 0)

    override val chapterCount: Int get() = chapters.size
    override fun chapterPath(index: Int): String = "c$index.xhtml"
    override fun chapterSize(index: Int): Long = chapters[index].bytes.size.toLong()
    override fun chapterIsLinear(index: Int): Boolean = chapters[index].linear
    override fun chapterBytes(index: Int): ByteArray = chapters[index].bytes

    override fun resource(path: String): ByteArray? {
        if (path == SHEET) return CSS.toByteArray()
        if (path == BOOK_SHEET) return bookSheet
        if (!path.startsWith("bin/")) return null
        val k = path.substring(4).toIntOrNull() ?: return null
        if (k < 0 || k >= binaryIds.size) return null
        return try {
            Base64.getMimeDecoder().decode(binaryData.copyOfRange(binaryFrom[k], binaryTo[k]))
        } catch (e: IllegalArgumentException) {
            null
        }
    }

    override fun chapterOf(path: String): Int {
        if (!path.startsWith("c") || !path.endsWith(".xhtml")) return -1
        val n = path.substring(1, path.length - 6).toIntOrNull() ?: return -1
        return if (n in 0 until chapters.size) n else -1
    }

    /** Each chapter by its title, with the titled sections inside it one level deeper each, in the book's order. */
    override fun contents(): List<ContentsEntry> = contentsList

    /** FB2's contents are its own sections. */
    override val contentsOwn: Boolean get() = true

    // ---- reading the file ----

    /** The file's bytes without its `<binary>`s, for a one-byte encoding: the base64 stays in `file` ([binaryData]). */
    private fun withoutBinaryBytes(file: ByteArray, charset: Charset): ByteArray {
        val n = file.size
        var at = indexOf(file, n, 0, BINARY_OPEN)
        if (at < 0) return file
        val out = ByteArray(n)
        var m = 0
        var from = 0
        while (at >= 0) {
            System.arraycopy(file, from, out, m, at - from); m += at - from
            val open = indexOf(file, n, at, TAG_END)
            if (open < 0) { from = n; break }
            // A self-closed <binary .../> ends at its own "/>", not at the next picture's "</binary>".
            val empty = open > at && file[open - 1] == '/'.code.toByte()
            val close = if (empty) open + 1 else indexOf(file, n, open, BINARY_CLOSE).let { if (it < 0) n else it }
            val tag = String(file, at, open - at + 1, charset).toCharArray()
            val id = attribute(tag, 0, tag.size, "id")
            if (id != null) keepBinary(id, open + 1, close)
            from = if (empty) open + 1 else minOf(n, close + BINARY_CLOSE.size)
            at = indexOf(file, n, from, BINARY_OPEN)
        }
        if (from < n) { System.arraycopy(file, from, out, m, n - from); m += n - from }
        binaryData = file
        return out.copyOf(m)
    }

    /** Notes that picture `id`'s base64 stands at [from, to) of [binaryData]. */
    private fun keepBinary(id: String, from: Int, to: Int) {
        val k = binaryIds.size
        binaryIds.add(id)
        if (k >= binaryFrom.size) { binaryFrom = binaryFrom.copyOf(k * 2); binaryTo = binaryTo.copyOf(k * 2) }
        binaryFrom[k] = from
        binaryTo[k] = to
    }

    /** Where `what` first stands in b[from, n), or -1. */
    private fun indexOf(b: ByteArray, n: Int, from: Int, what: ByteArray): Int {
        var i = maxOf(0, from)
        val last = n - what.size
        outer@ while (i <= last) {
            for (j in what.indices) if (b[i + j] != what[j]) { i++; continue@outer }
            return i
        }
        return -1
    }

    /** The text with each `<binary>` taken out and its base64 kept aside, so the tree never holds the pictures. */
    private fun withoutBinaries(s: CharArray, n: Int): CharArray {
        var at = indexOf(s, n, 0, "<binary")
        if (at < 0) { keptLength = n; return s }
        val out = CharArray(n)
        var m = 0
        var from = 0
        val data = ByteArrayOutputStream()
        while (at >= 0) {
            System.arraycopy(s, from, out, m, at - from); m += at - from
            val open = indexOf(s, n, at, ">")
            if (open < 0) { from = n; break }
            val empty = open > at && s[open - 1] == '/'
            val close = if (empty) open + 1 else indexOf(s, n, open, "</binary>").let { if (it < 0) n else it }
            val id = attribute(s, at, open, "id")
            if (id != null) {
                val start = data.size()
                for (i in open + 1 until close) { val c = s[i]; if (c > ' ') data.write(c.code) }
                keepBinary(id, start, data.size())
            }
            from = if (empty) open + 1 else minOf(n, close + 9)
            at = indexOf(s, n, from, "<binary")
        }
        if (from < n) { System.arraycopy(s, from, out, m, n - from); m += n - from }
        binaryData = data.toByteArray()
        keptLength = m
        return out
    }

    /** An attribute's value inside the tag s[from, to), found by its name, or null. */
    private fun attribute(s: CharArray, from: Int, to: Int, name: String): String? {
        var i = from
        while (i < to) {
            i = indexOf(s, to, i, name)
            if (i < 0) return null
            val before = s[i - 1]
            var j = i + name.length
            while (j < to && s[j] <= ' ') j++
            if ((before <= ' ') && j < to && s[j] == '=') {
                j++
                while (j < to && s[j] <= ' ') j++
                if (j < to && (s[j] == '"' || s[j] == '\'')) {
                    val q = s[j]
                    val end = indexOf(s, to, j + 1, q.toString())
                    if (end > j) return String(s, j + 1, end - j - 1)
                }
                return null
            }
            i += name.length
        }
        return null
    }

    private fun indexOf(s: CharArray, n: Int, from: Int, what: String): Int {
        var i = from
        val first = what[0]
        while (i + what.length <= n) {
            if (s[i] == first) {
                var k = 1
                while (k < what.length && s[i + k] == what[k]) k++
                if (k == what.length) return i
            }
            i++
        }
        return -1
    }

    private fun details(dom: Dom, desc: Int): BookDetails {
        if (desc < 0) return BookDetails("", emptyList(), "", "", null)
        val info = dom.child(desc, titleInfo)
        val doc = dom.child(desc, documentInfo)
        var title = ""
        var language = ""
        var cover: String? = null
        val authors = ArrayList<String>()
        if (info > 0) {
            var c = dom.first[info]
            while (c != 0) {
                if (dom.isElement(c)) when (dom.tag[c]) {
                    bookTitle -> if (title.isEmpty()) title = clean(dom.textOf(c))
                    author -> person(dom, c).let { if (it.isNotEmpty()) authors.add(it) }
                    lang -> if (language.isEmpty()) language = clean(dom.textOf(c))
                    coverpage -> if (cover == null) {
                        val image = dom.child(c, Name.IMAGE)
                        if (image > 0) cover = pictureOf(dom, image)
                    }
                }
                c = dom.next[c]
            }
        }
        val identifier = if (doc > 0) dom.child(doc, Name.ID).let { if (it > 0) clean(dom.textOf(it)) else "" } else ""
        return BookDetails(title, authors, language, identifier, cover)
    }

    /** A person as the shelf names them: the nickname, else first, middle and last names. */
    private fun person(dom: Dom, node: Int): String {
        val nick = dom.child(node, nickname)
        if (nick > 0) clean(dom.textOf(nick)).let { if (it.isNotEmpty()) return it }
        val parts = ArrayList<String>()
        for (part in intArrayOf(firstName, middleName, lastName)) {
            val e = dom.child(node, part)
            if (e > 0) clean(dom.textOf(e)).let { if (it.isNotEmpty()) parts.add(it) }
        }
        return parts.joinToString(" ")
    }

    /** The path of the binary an `<image>` names (`l:href="#id"`), or null. */
    private fun pictureOf(dom: Dom, image: Int): String? {
        val href = hrefOf(dom, image) ?: return null
        val id = if (href.startsWith("#")) href.substring(1) else return null
        val k = binaryIds.indexOf(id)
        return if (k >= 0) "bin/$k" else null
    }

    /** The `href` of an element, whatever prefix its xlink namespace has in this file (`l:href`, `xlink:href`). */
    private fun hrefOf(dom: Dom, node: Int): String? {
        for (i in dom.a0[node] until dom.a1[node]) {
            val name = names.text(dom.attrName[i])
            if (name == "href" || name.endsWith(":href")) return String(dom.chars, dom.attrV0[i], dom.attrV1[i] - dom.attrV0[i])
        }
        return null
    }

    private fun collectIds(dom: Dom, node: Int, chapter: Int) {
        val end = after(dom, node)
        for (n in node until end) if (dom.isElement(n)) dom.attrText(n, Name.ID)?.let { idChapter.putIfAbsent(it, chapter) }
    }

    /** The first node number after `node`'s subtree. */
    private fun after(dom: Dom, node: Int): Int {
        var n = node
        while (n != 0 && dom.next[n] == 0) n = dom.parent[n]
        return if (n == 0) dom.size else dom.next[n]
    }

    // ---- writing a chapter ----

    private fun write(dom: Dom, part: Int, index: Int, notes: Boolean): ByteArray {
        out.setLength(0)
        chapter = index
        out.append("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n<html xmlns=\"http://www.w3.org/1999/xhtml\">\n    <head><link href=\"")
            .append(SHEET).append("\" rel=\"stylesheet\" type=\"text/css\"/>")
        if (bookSheet != null) out.append("<link href=\"").append(BOOK_SHEET).append("\" rel=\"stylesheet\" type=\"text/css\"/>")
        out.append("</head>\n    <body>")
        val tag = dom.tag[part]
        val at = contentsList.size
        when {
            notes -> element(dom, part, "body", BODY, "body notesBodyType", 0)
            tag == Name.IMAGE -> image(dom, part)
            tag == Name.TITLE -> element(dom, part, "section", TITLE, null, 0)
            else -> element(dom, part, "section", SECTION, null, 0)
        }
        // The chapter's own entry goes before the ones its sections added.
        contentsList.add(at, ContentsEntry(chapterTitle(dom, part, notes), index, null, 0))
        out.append("</body>\n</html>")
        return out.toString().toByteArray(Charsets.UTF_8)
    }

    /** A chapter's name in the contents: its title, else (notes) the body's name, else its first subtitle or paragraph. */
    private fun chapterTitle(dom: Dom, part: Int, notes: Boolean): String {
        if (dom.tag[part] == Name.TITLE) return clean(dom.textOf(part))
        val own = dom.child(part, Name.TITLE)
        if (own > 0) return clean(dom.textOf(own))
        if (notes) return (dom.attrText(part, Name.NAME) ?: "").replaceFirstChar { it.uppercaseChar() }
        for (n in part + 1 until after(dom, part)) {
            if (dom.isElement(n) && (dom.tag[n] == subtitle || dom.tag[n] == Name.P)) return clean(dom.textOf(n))
        }
        return ""
    }

    /** One element as the HTML tag `html`, its children read in context `ctx`; `depth` is how deep in sections it stands. */
    private fun element(dom: Dom, node: Int, html: String, ctx: Int, classes: String?, depth: Int) {
        out.append('<').append(html)
        val id = dom.attrText(node, Name.ID)
        val sectionTitle = dom.tag[node] == Name.SECTION && depth > 0 && dom.child(node, Name.TITLE) > 0
        val shownId = id ?: if (sectionTitle) "libri-toc-${++tocCount}" else null
        if (shownId != null) attr("id", shownId)
        attr("class", classes ?: names.text(dom.tag[node]).let { if (dom.tag[node] == Name.STYLE) styleClass(dom, node) else it })
        if (dom.tag[node] == Name.TD || dom.tag[node] == Name.TH) {
            for (name in intArrayOf(Name.COLSPAN, Name.ROWSPAN, align, valign)) dom.attrText(node, name)?.let { if (it.isNotEmpty()) attr(names.text(name), it) }
        } else if (dom.tag[node] == Name.TR) dom.attrText(node, align)?.let { if (it.isNotEmpty()) attr("align", it) }
        out.append('>')
        if (sectionTitle) contentsList.add(ContentsEntry(clean(dom.textOf(dom.child(node, Name.TITLE))), chapter, shownId, minOf(depth, Limits.CONTENTS_DEPTH)))
        children(dom, node, ctx, if (dom.tag[node] == Name.SECTION) depth + 1 else depth)
        out.append("</").append(html).append('>')
    }

    /** A `<style name="x">` keeps its name as a class beside "style", so the book's own sheet can reach it. */
    private fun styleClass(dom: Dom, node: Int): String {
        val name = dom.attrText(node, Name.NAME)?.trim()
        return if (name.isNullOrEmpty()) "style" else "style $name"
    }

    private fun children(dom: Dom, node: Int, ctx: Int, depth: Int) {
        var c = dom.first[node]
        while (c != 0) {
            if (dom.isText(c)) text(dom.chars, dom.a0[c], dom.a1[c]) else child(dom, c, ctx, depth)
            c = dom.next[c]
        }
    }

    /** An element in context `ctx` as its HTML tag, or left out when the context has no place for it (in text, its words kept). */
    private fun child(dom: Dom, c: Int, ctx: Int, depth: Int) {
        val tag = dom.tag[c]
        when (ctx) {
            BODY -> when (tag) {
                Name.IMAGE -> image(dom, c)
                Name.TITLE -> element(dom, c, "section", TITLE, null, depth)
                epigraph, Name.SECTION -> element(dom, c, "section", SECTION, null, depth)
            }
            SECTION -> when (tag) {
                Name.TITLE -> element(dom, c, "header", TITLE, null, depth)
                epigraph, Name.CITE -> element(dom, c, "blockquote", SECTION, null, depth)
                Name.IMAGE -> image(dom, c)
                annotation -> element(dom, c, "aside", SECTION, null, depth)
                Name.SECTION -> element(dom, c, "section", SECTION, null, depth)
                Name.P, textAuthor -> element(dom, c, "p", INLINE, null, depth)
                poem -> element(dom, c, "blockquote", POEM, null, depth)
                subtitle -> element(dom, c, "h2", INLINE, null, depth)
                emptyLine -> out.append("<br class=\"empty-line\"/>")
                Name.TABLE -> element(dom, c, "table", TABLE, null, depth)
            }
            TITLE -> when (tag) {
                Name.P -> element(dom, c, "h1", INLINE, null, depth)
                emptyLine -> out.append("<br class=\"empty-line\"/>")
            }
            STANZA_TITLE -> when (tag) {
                Name.P -> element(dom, c, "strong", INLINE, null, depth)
                emptyLine -> out.append("<br class=\"empty-line\"/>")
            }
            POEM -> when (tag) {
                Name.TITLE -> element(dom, c, "header", STANZA_TITLE, null, depth)
                epigraph -> element(dom, c, "blockquote", SECTION, null, depth)
                subtitle -> element(dom, c, "h2", INLINE, null, depth)
                textAuthor, date -> element(dom, c, "p", INLINE, null, depth)
                stanza -> stanza(dom, c, depth)
            }
            STANZA -> when (tag) {
                Name.TITLE -> element(dom, c, "header", STANZA_TITLE, null, depth)
                subtitle -> element(dom, c, "p", INLINE, null, depth)
            }
            TABLE -> if (tag == Name.TR) element(dom, c, "tr", ROW, null, depth)
            ROW -> when (tag) {
                Name.TH -> element(dom, c, "th", INLINE, null, depth)
                Name.TD -> element(dom, c, "td", INLINE, null, depth)
            }
            INLINE -> when (tag) {
                Name.STRONG -> element(dom, c, "strong", INLINE, null, depth)
                emphasis -> element(dom, c, "em", INLINE, null, depth)
                Name.STYLE -> element(dom, c, "span", INLINE, null, depth)
                Name.A -> anchor(dom, c, depth)
                strikethrough -> element(dom, c, "s", INLINE, null, depth)
                Name.SUB -> element(dom, c, "sub", INLINE, null, depth)
                Name.SUP -> element(dom, c, "sup", INLINE, null, depth)
                Name.CODE -> element(dom, c, "code", INLINE, null, depth)
                Name.IMAGE -> image(dom, c)
                // A tag FB2 does not have here: its words are kept, in the text around it.
                else -> children(dom, c, INLINE, depth)
            }
        }
    }

    /** A stanza: one paragraph holding its title, then each line (written as text is, its links with it) and a `<br>`. */
    private fun stanza(dom: Dom, node: Int, depth: Int) {
        out.append("<p")
        dom.attrText(node, Name.ID)?.let { attr("id", it) }
        attr("class", "stanza")
        out.append('>')
        children(dom, node, STANZA, depth)
        var c = dom.first[node]
        while (c != 0) {
            if (dom.isElement(c) && dom.tag[c] == verse) {
                children(dom, c, INLINE, depth)
                out.append("<br/>")
            }
            c = dom.next[c]
        }
        out.append("</p>")
    }

    /** A link: inside the book it names the chapter its target is in; a note's mark is marked as one. */
    private fun anchor(dom: Dom, node: Int, depth: Int) {
        out.append("<a")
        dom.attrText(node, Name.ID)?.let { attr("id", it) }
        val note = dom.attrText(node, Name.TYPE) == "note"
        attr("class", if (note) "a noteref" else "a")
        val href = hrefOf(dom, node)
        if (href != null) {
            if (href.startsWith("#")) {
                val target = idChapter[href.substring(1)]
                attr("href", if (target == null || target == chapter) href else "c$target.xhtml$href")
            } else attr("href", href)
        }
        if (note) attr("epub:type", "noteref")
        out.append('>')
        children(dom, node, INLINE, depth)
        out.append("</a>")
    }

    private fun image(dom: Dom, node: Int) {
        out.append("<img")
        pictureOf(dom, node)?.let { attr("src", it) }
        dom.attrText(node, Name.ALT)?.let { attr("alt", it) }
        dom.attrText(node, Name.TITLE)?.let { attr("title", it) }
        out.append("/>")
    }

    private fun attr(name: String, value: String) {
        out.append(' ').append(name).append("=\"")
        for (ch in value) when (ch) {
            '&' -> out.append("&amp;"); '<' -> out.append("&lt;"); '"' -> out.append("&quot;")
            else -> out.append(ch)
        }
        out.append('"')
    }

    private fun text(chars: CharArray, from: Int, to: Int) {
        for (i in from until to) when (val ch = chars[i]) {
            '&' -> out.append("&amp;"); '<' -> out.append("&lt;"); '>' -> out.append("&gt;")
            else -> out.append(ch)
        }
    }

    private fun firstElement(dom: Dom, parent: Int): Int {
        var c = dom.first[parent]
        while (c != 0) { if (dom.isElement(c)) return c; c = dom.next[c] }
        return -1
    }

    private fun clean(text: String): String {
        val out = StringBuilder(text.length)
        for (c in text) if (c <= ' ') { if (out.isNotEmpty() && out[out.length - 1] != ' ') out.append(' ') } else out.append(c)
        if (out.isNotEmpty() && out[out.length - 1] == ' ') out.setLength(out.length - 1)
        return out.toString()
    }

    companion object {
        /** An FBZ: the first `.fb2` file in the zip. */
        fun fromZip(zip: Zip, names: Interner): Fb2Book {
            val entry = zip.entries.firstOrNull { it.name.lowercase().endsWith(".fb2") } ?: throw BookError(BookError.Kind.Damaged, "the zip holds no FB2 file")
            return Fb2Book(zip.read(entry, Limits.FB2_BYTES.toLong()), names)
        }

        private val BINARY_OPEN = "<binary".toByteArray(Charsets.ISO_8859_1)
        private val BINARY_CLOSE = "</binary>".toByteArray(Charsets.ISO_8859_1)
        private val TAG_END = ">".toByteArray(Charsets.ISO_8859_1)

        // The contexts a child is read in, as the FB2 schema nests its elements.
        private const val BODY = 0
        private const val SECTION = 1
        private const val TITLE = 2
        private const val STANZA_TITLE = 3
        private const val POEM = 4
        private const val STANZA = 5
        private const val TABLE = 6
        private const val ROW = 7
        private const val INLINE = 8

        private const val SHEET = "libri-fb2.css"
        private const val BOOK_SHEET = "book.css"

        /** How an FB2 looks before the reader's settings. */
        const val CSS =
            "body>img,section>img{display:block;margin:1em auto}" +
                ".title{margin:1em 0;text-align:center;page-break-after:avoid}" +
                "body>section>.title{margin:2em 0 1.5em}" +
                ".title h1{font-size:1.3em;margin:0;text-align:center}" +
                "section section .title h1{font-size:1.15em}section section section .title h1{font-size:1em}" +
                ".notesBodyType>.title{margin:1em 0}.notesBodyType section .title{margin:1em 0 .5em;text-align:left}" +
                ".notesBodyType section .title h1{font-size:1em;text-align:left}" +
                "p{margin:0;text-indent:1.5em}" +
                "h1+p,h2+p,header+p,blockquote+p,aside+p,table+p,p:first-child{text-indent:0}" +
                "h2,.subtitle{font-size:1em;text-align:center;margin:1em 0}" +
                ".epigraph{margin:1em 0 1em 30%;font-style:italic}.epigraph p{text-indent:0}" +
                ".text-author{text-align:right;text-indent:0;font-style:italic}.date{text-align:right;text-indent:0}" +
                ".poem{margin:1em 0 1em 2em}.poem .title{text-align:left;margin:0 0 .5em}" +
                ".stanza{margin:1em 0;text-indent:0}" +
                ".cite{margin:1em 1.5em}.annotation{margin:1em 1.5em;font-style:italic}" +
                "td,th{padding:.25em}" +
                ".noteref{font-size:.75em;vertical-align:super}" +
                "code{font-family:monospace}"
    }
}
