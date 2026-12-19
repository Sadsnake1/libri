package libri.engine.epub

import libri.engine.book.BookDetails
import libri.engine.book.ContentsEntry
import libri.engine.book.TextBook
import libri.engine.io.BookError
import libri.engine.io.Decode
import libri.engine.io.Limits
import libri.engine.io.Paths
import libri.engine.io.Zip
import libri.engine.place.Cfi
import libri.engine.util.Interner
import libri.engine.xml.Dom
import libri.engine.xml.Name
import libri.engine.xml.XmlParser

/**
 * An EPUB, read in place from its zip, written from the EPUB specification. Forgiving where real books need it: a
 * reading-order entry with no file is skipped, a missing detail is empty.
 */
class EpubBook(private val zip: Zip, private val names: Interner) : TextBook {
    private class Item(val path: String, val type: String, val properties: String)
    private class Chapter(val path: String, val size: Long, val linear: Boolean, val step: Cfi.Step, val html: Boolean, val picture: Boolean)

    private val chapters = ArrayList<Chapter>()
    private val byPath = HashMap<String, Int>()
    private var packagePath = ""
    private var navPath: String? = null
    private var ncxPath: String? = null
    /** The book's own contents, the nav document's `toc` list, else the NCX's navigation map; null for none. Made once. */
    private val ownContents: List<ContentsEntry>? by lazy { fromNav() ?: fromNcx() }
    private val contentsList: List<ContentsEntry> by lazy { ownContents ?: fromChapters() }
    private var uniqueId = ""

    override val details: BookDetails

    init {
        Protection.check(zip)
        val container = parse("META-INF/container.xml") ?: throw BookError(BookError.Kind.Damaged, "no container")
        val rootfile = find(container, 0, names.intern("rootfile"))
        packagePath = (if (rootfile > 0) container.attrText(rootfile, Name.FULL_PATH) else null)?.let { Paths.clean(Paths.percentDecode(it)) }
            ?: throw BookError(BookError.Kind.Damaged, "the container names no package")
        val pkg = parse(packagePath) ?: throw BookError(BookError.Kind.Damaged, "no package file")
        details = readPackage(pkg)
    }

    // The zip's directory and the reading order: a name's chars and a few numbers an entry.
    override val heldBytes: Long get() = zip.entries.sumOf { 2L * it.name.length + 64 } + chapters.sumOf { 2L * it.path.length + 48 }

    override val chapterCount: Int get() = chapters.size
    override fun chapterPath(index: Int): String = chapters[index].path
    override fun chapterSize(index: Int): Long = chapters[index].size
    override fun chapterIsLinear(index: Int): Boolean = chapters[index].linear
    override fun chapterBytes(index: Int): ByteArray {
        val c = chapters[index]
        // A picture in the spine (a comic's page, a plate) is a page holding it, not its bytes read as text.
        if (c.picture) {
            val name = c.path.substringAfterLast('/').replace("&", "&amp;").replace("\"", "&quot;").replace("<", "&lt;")
            return "<html xmlns=\"http://www.w3.org/1999/xhtml\"><head><title></title></head><body><img src=\"$name\" alt=\"\"/></body></html>".toByteArray()
        }
        return zip.read(c.path, Limits.TEXT_ENTRY_BYTES.toLong()) ?: ByteArray(0)
    }
    override fun resource(path: String): ByteArray? {
        val bytes = zip.read(path) ?: return null
        return when (fontMethods[path]) {
            FontKeys.IDPF -> FontKeys.idpf(bytes, uniqueId)
            FontKeys.ADOBE -> FontKeys.adobe(bytes, uniqueId)
            else -> bytes
        }
    }

    // Fonts the book scrambles (encryption.xml), and the identifier their keys are made from.
    private val fontMethods: Map<String, String> by lazy { zip.read("META-INF/encryption.xml")?.let { FontKeys.methods(it) } ?: emptyMap() }
    override fun chapterOf(path: String): Int = byPath[path] ?: zip.find(path)?.let { byPath[it.name] } ?: -1
    override fun spineStep(index: Int): Cfi.Step = chapters[index].step
    override fun chapterIsHtml(index: Int): Boolean = chapters[index].html

    /** The book's own contents, else one entry per chapter. Made once and kept. */
    override fun contents(): List<ContentsEntry> = contentsList

    override val contentsOwn: Boolean get() = ownContents != null

    private fun fromNav(): List<ContentsEntry>? {
        val path = navPath ?: return null
        val dom = parse(path) ?: return null
        var nav = -1
        for (node in 1 until dom.size) {
            if (!dom.isElement(node) || dom.tag[node] != Name.NAV) continue
            if (nav < 0) nav = node
            if ((dom.attrText(node, Name.EPUB_TYPE) ?: "").split(' ').contains("toc")) { nav = node; break }
        }
        if (nav < 0) return null
        var list = -1
        for (node in nav + 1 until dom.size) {
            if (!within(dom, node, nav)) break
            if (dom.isElement(node) && (dom.tag[node] == Name.OL || dom.tag[node] == Name.UL)) { list = node; break }
        }
        if (list < 0) return null
        val out = ArrayList<ContentsEntry>()
        navList(dom, list, path, 0, out)
        return out.ifEmpty { null }
    }

    /** The items of one list of the nav document, each followed by its own list one level deeper. */
    private fun navList(dom: Dom, list: Int, base: String, depth: Int, out: ArrayList<ContentsEntry>) {
        if (depth >= Limits.CONTENTS_DEPTH) return
        var li = dom.first[list]
        while (li != 0) {
            if (dom.isElement(li) && dom.tag[li] == Name.LI) {
                var label = -1
                var sub = -1
                var c = dom.first[li]
                while (c != 0) {
                    if (dom.isElement(c)) {
                        val tag = dom.tag[c]
                        if (label < 0 && (tag == Name.A || tag == Name.SPAN)) label = c
                        if (sub < 0 && (tag == Name.OL || tag == Name.UL)) sub = c
                    }
                    c = dom.next[c]
                }
                val title = if (label > 0) dom.textOf(label) else ownText(dom, li)
                val href = if (label > 0 && dom.tag[label] == Name.A) dom.attrText(label, Name.HREF) else null
                val at = out.size
                if (sub > 0) navList(dom, sub, base, depth + 1, out)
                entry(title, href, base, depth, at, out)
            }
            li = dom.next[li]
        }
    }

    private fun fromNcx(): List<ContentsEntry>? {
        val path = ncxPath ?: return null
        val dom = parse(path) ?: return null
        val map = find(dom, 0, names.intern("navmap"))
        if (map < 0) return null
        val out = ArrayList<ContentsEntry>()
        ncxPoints(dom, map, path, 0, out, names.intern("navpoint"), names.intern("navlabel"), names.intern("text"))
        return out.ifEmpty { null }
    }

    private fun ncxPoints(dom: Dom, parent: Int, base: String, depth: Int, out: ArrayList<ContentsEntry>, point: Int, label: Int, text: Int) {
        if (depth >= Limits.CONTENTS_DEPTH) return
        var p = dom.first[parent]
        while (p != 0) {
            if (dom.isElement(p) && dom.tag[p] == point) {
                val l = dom.child(p, label)
                val t = if (l > 0) dom.child(l, text) else -1
                val content = dom.child(p, Name.CONTENT)
                val at = out.size
                ncxPoints(dom, p, base, depth + 1, out, point, label, text)
                entry(if (t > 0) dom.textOf(t) else if (l > 0) dom.textOf(l) else "", if (content > 0) dom.attrText(content, Name.SRC) else null, base, depth, at, out)
            }
            p = dom.next[p]
        }
    }

    /** Each chapter of the reading order, named by its first heading (an empty title when none: the app names it). */
    private fun fromChapters(): List<ContentsEntry> {
        val out = ArrayList<ContentsEntry>()
        val headings = intArrayOf(Name.H1, Name.H2, Name.H3, Name.H4, Name.H5, Name.H6)
        for (c in chapters.indices) {
            if (!chapters[c].linear) continue
            val dom = parse(chapters[c].path)
            var title = ""
            if (dom != null) {
                val body = find(dom, 0, Name.BODY)
                var heading = -1
                if (body > 0) for (node in body + 1 until dom.size) if (dom.isElement(node) && dom.tag[node] in headings) { heading = node; break }
                // Only a heading: a chapter's <title> is too often the book's own, a file name or "Unknown".
                if (heading > 0) title = clean(dom.textOf(heading))
            }
            out.add(ContentsEntry(title, c, null, 0))
        }
        return out
    }

    /**
     * Adds an entry at `at`, before its sub-entries. One whose link leads nowhere takes its first sub-entry's place; with
     * none, it is left out.
     */
    private fun entry(title: String, href: String?, base: String, depth: Int, at: Int, out: ArrayList<ContentsEntry>) {
        var chapter = -1
        var fragment: String? = null
        if (href != null) {
            val hash = href.indexOf('#')
            val file = if (hash >= 0) href.substring(0, hash) else href
            chapter = chapterOf(if (file.isEmpty()) base else Paths.resolve(base, Paths.percentDecode(file)))
            if (hash >= 0) fragment = Paths.percentDecode(href.substring(hash + 1)).ifEmpty { null }
        }
        if (chapter < 0) {
            if (at >= out.size) return
            chapter = out[at].chapter
            fragment = out[at].fragment
        }
        out.add(at, ContentsEntry(clean(title), chapter, fragment, depth))
    }

    /** The text directly inside an element, not inside its children. */
    private fun ownText(dom: Dom, node: Int): String {
        val out = StringBuilder()
        var c = dom.first[node]
        while (c != 0) { if (dom.isText(c)) out.append(dom.chars, dom.a0[c], dom.a1[c] - dom.a0[c]); c = dom.next[c] }
        return out.toString()
    }

    private fun within(dom: Dom, node: Int, ancestor: Int): Boolean {
        var n = node
        while (n > ancestor) n = dom.parent[n]
        return n == ancestor
    }

    /** Runs of white space as one space, none at either end. */
    private fun clean(text: String): String {
        val out = StringBuilder(text.length)
        for (c in text) {
            if (c <= ' ') { if (out.isNotEmpty() && out[out.length - 1] != ' ') out.append(' ') } else out.append(c)
        }
        if (out.isNotEmpty() && out[out.length - 1] == ' ') out.setLength(out.length - 1)
        return out.toString()
    }

    private fun readPackage(pkg: Dom): BookDetails {
        val itemName = names.intern("item")
        val itemrefName = names.intern("itemref")
        val items = HashMap<String, Item>()
        var coverPath: String? = null
        var coverId: String? = null
        var title = ""
        var language = ""
        var identifier = ""
        val authors = ArrayList<String>()
        val titleName = names.intern("dc:title")
        val creatorName = names.intern("dc:creator")
        val languageName = names.intern("dc:language")
        val identifierName = names.intern("dc:identifier")
        val packageName = names.intern("package")
        val referenceName = names.intern("reference")
        var uniqueName: String? = null
        // The guide's cover page (EPUB 2's <reference type="cover">), its path.
        var guideCover: String? = null
        for (node in 1 until pkg.size) {
            if (!pkg.isElement(node)) continue
            when (pkg.tag[node]) {
                itemName -> {
                    val id = pkg.attrText(node, Name.ID) ?: continue
                    val href = pkg.attrText(node, Name.HREF) ?: continue
                    val item = Item(Paths.resolve(packagePath, Paths.percentDecode(href)), pkg.attrText(node, Name.MEDIA_TYPE) ?: "", pkg.attrText(node, Name.PROPERTIES) ?: "")
                    items[id] = item
                    val properties = item.properties.split(' ')
                    if ("cover-image" in properties) coverPath = item.path
                    if ("nav" in properties) navPath = item.path
                    if (item.type == "application/x-dtbncx+xml") ncxPath = item.path
                }
                Name.META -> if (pkg.attrText(node, Name.NAME) == "cover") coverId = pkg.attrText(node, Name.CONTENT)
                titleName -> if (title.isEmpty()) title = pkg.textOf(node).trim()
                creatorName -> pkg.textOf(node).trim().let { if (it.isNotEmpty()) authors.add(it) }
                languageName -> if (language.isEmpty()) language = pkg.textOf(node).trim()
                identifierName -> {
                    val id = pkg.textOf(node).trim()
                    if (identifier.isEmpty()) identifier = id
                    if (uniqueId.isEmpty() || (uniqueName != null && pkg.attrText(node, Name.ID) == uniqueName)) uniqueId = id
                }
                packageName -> uniqueName = pkg.attrText(node, names.intern("unique-identifier"))
                referenceName -> if (guideCover == null && pkg.attrText(node, Name.TYPE).equals("cover", ignoreCase = true))
                    pkg.attrText(node, Name.HREF)?.let { guideCover = Paths.resolve(packagePath, Paths.percentDecode(it.substringBefore('#'))) }
            }
        }
        if (coverPath == null && coverId != null) coverPath = items[coverId]?.path
        // Every itemref counts for a CFI's package step, also one that is skipped here for want of a file.
        var spineEntry = 0
        var anyLinear = false
        for (node in 1 until pkg.size) {
            if (!pkg.isElement(node) || pkg.tag[node] != itemrefName) continue
            val step = Cfi.Step((++spineEntry) * 2, pkg.attrText(node, Name.ID))
            val idref = pkg.attrText(node, Name.IDREF) ?: continue
            val item = items[idref] ?: continue
            val entry = zip.find(item.path) ?: continue
            // A cover page kept out of the reading order ahead of it (linear="no", as many publishers mark theirs) is read as
            // its first page: a new book opens on its cover, and a turn back from the title page reaches it.
            val linear = pkg.attrText(node, Name.LINEAR) != "no" ||
                (!anyLinear && (item.path == guideCover || item.path == coverPath || namedCover(idref) || namedCover(item.path.substringAfterLast('/'))))
            anyLinear = anyLinear || linear
            byPath[item.path] = chapters.size
            byPath.putIfAbsent(entry.name, chapters.size)
            chapters.add(Chapter(item.path, entry.size, linear, step, item.type == "text/html", item.type.startsWith("image/") && item.type != "image/svg+xml"))
        }
        if (chapters.isEmpty()) throw BookError(BookError.Kind.Damaged, "the book has no chapters")
        return BookDetails(title, authors, language, identifier, coverPath)
    }

    /** Whether an id or a file name calls its page a cover ("cover", "Cover.xhtml", "front-cover"), not "discover" or "recover". */
    private fun namedCover(name: String): Boolean {
        var i = name.indexOf("cover", ignoreCase = true)
        while (i >= 0) {
            if (!name.startsWith("dis", i - 3, ignoreCase = true) && !name.startsWith("re", i - 2, ignoreCase = true) &&
                !name.startsWith("un", i - 2, ignoreCase = true)) return true
            i = name.indexOf("cover", i + 1, ignoreCase = true)
        }
        return false
    }

    private fun parse(path: String): Dom? {
        val bytes = zip.read(path, Limits.TEXT_ENTRY_BYTES.toLong()) ?: return null
        val text = Decode.text(bytes)
        return XmlParser(names).parse(text.chars, text.length)
    }

    /** The first element named `name` under `from`, in document order, or -1. */
    private fun find(dom: Dom, from: Int, name: Int): Int {
        for (node in from + 1 until dom.size) if (dom.isElement(node) && dom.tag[node] == name) return node
        return -1
    }
}
