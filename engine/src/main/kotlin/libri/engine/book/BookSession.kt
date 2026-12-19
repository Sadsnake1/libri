package libri.engine.book

import libri.engine.css.CssParser
import libri.engine.css.CssTally
import libri.engine.css.EngineSheet
import libri.engine.css.Key
import libri.engine.css.StyleSet
import libri.engine.css.StyleSheet
import libri.engine.css.Styler
import libri.engine.io.Decode
import libri.engine.io.Paths
import libri.engine.layout.ChapterLayout
import libri.engine.layout.Halt
import libri.engine.layout.LayoutSpec
import libri.engine.layout.Layouter
import libri.engine.layout.Pager
import libri.engine.layout.Paragraph
import libri.engine.layout.PictureSizes
import libri.engine.render.DisplayList
import libri.engine.render.PageBuilder
import libri.engine.render.PictureProbe
import libri.engine.text.BreakFinder
import libri.engine.text.FontBook
import libri.engine.text.Hyphenator
import libri.engine.text.Fonts
import libri.engine.text.Shaper
import libri.engine.text.WordCache
import libri.engine.util.Interner
import libri.engine.xml.Dom
import libri.engine.xml.Name

/** One open book on one thread: its parsed sheets, fonts and shaped words. Lays chapters out and builds pages. */
class BookSession(
    val book: TextBook, private val names: Interner, platformFonts: Fonts, shaper: Shaper, defaultFamily: String,
    hyphenator: Hyphenator = Hyphenator.None,
    /** Pictures' sizes by path, width × 2^32 + height (-1: unreadable); thread-safe when sessions on several threads share it. */
    private val pictureSizes: MutableMap<String, Long> = HashMap(),
) {
    val fonts = FontBook(platformFonts, defaultFamily)
    val words = WordCache(shaper)
    private val cssParser = CssParser(names)
    private val paragraph = Paragraph(words, BreakFinder(), hyphenator)
    private val engineSheet = StyleSheet(StyleSheet.ENGINE).also { cssParser.parse(EngineSheet.CSS, "", it) }
    /** Over the engine's sheet in Libri's way of setting a book. */
    private val libriSheet = StyleSheet(StyleSheet.ENGINE).also { cssParser.parse(EngineSheet.LIBRI, "", it) }
    private val bookSheets = HashMap<String, StyleSheet?>()
    private val readerSheets = HashMap<String, StyleSheet>()
    private val styleSets = HashMap<String, StyleSet>()
    // A chapter's own <style> sheets, parsed once, by the chapter's path and the sheet's text.
    private val chapterSheets = HashMap<String, StyleSheet>()
    private val picturePaths = HashMap<Long, String>()
    /** Where the book's own contents point inside each chapter (null: its start), for a drop cap ([Layouter.contentsAt]). */
    private val contentsAt = HashMap<Int, List<String?>>()

    private fun contentsIn(chapter: Int): List<String?> = contentsAt.getOrPut(chapter) {
        if (book.contentsOwn) book.contents().filter { it.chapter == chapter }.map { it.fragment } else emptyList()
    }

    /** Each chapter's blocks of verse, their lines in em ([Layouter.verseLines]): measured at its first layout, not at each. */
    private val verseLines = HashMap<Int, HashMap<Long, FloatArray>>()

    /** For measuring only: sets every paragraph by first fit. The reader never sets it. */
    var firstFitOnly: Boolean
        get() = paragraph.firstFitOnly
        set(value) { paragraph.firstFitOnly = value }

    /** Counts what the book's sheets drop, when set (`desk sweep` sets one): see [CssTally]. */
    var cssTally: CssTally?
        get() = cssParser.tally
        set(value) { cssParser.tally = value }

    /** What the last [layout] spent, in ms, by step. */
    val timing = Timing()

    class Timing {
        @JvmField var parse = 0.0
        @JvmField var styles = 0.0
        @JvmField var layout = 0.0

        /** Of [layout], the part spent setting paragraphs in lines. */
        @JvmField var lines = 0.0

        /** How many paragraphs total fit could not set. */
        @JvmField var firstFit = 0

        /** How many paragraphs total fit set at each of its three tries: without hyphens, with them, with looser limits. */
        @JvmField val tries = IntArray(3)
        @JvmField var paginate = 0.0
    }

    /**
     * Lays out chapter `chapter` for `spec` into `into` and cuts it into pages; the start and stop arguments lay out a part
     * only ([Layouter]). A layout stopped by `halt` throws LayoutStopped and leaves `into` half made.
     */
    fun layout(
        chapter: Int, spec: LayoutSpec, into: ChapterLayout, startParagraph: Int = 0, stopAtHeight: Float = Float.MAX_VALUE,
        startNode: Int = -1, stopNode: Int = -1, tree: Dom? = null, halt: Halt = Halt.NEVER,
    ) {
        paragraph.halt = halt
        try {
            var t = System.nanoTime()
            val dom = tree ?: book.chapterTree(chapter, names)
            timing.parse = since(t); t = System.nanoTime()
            val path = book.chapterPath(chapter)
            val set = styleSetFor(dom, path, spec)
            timing.styles = since(t); t = System.nanoTime()
            into.clear()
            into.dom = dom
            paragraph.nanos = 0L
            paragraph.fellBack = 0
            paragraph.settledBy.fill(0)
            paragraph.language = spec.language
            val html = dom.child(0, Name.HTML)
            val body = if (html > 0) dom.child(html, Name.BODY) else -1
            if (body > 0) {
                val styler = Styler(set, fonts, cssParser, spec.fontSize)
                styler.pageHeight = spec.height
                if (spec.libriSetting) styler.headingCaps = FloatArray(6) { LayoutSpec.HEADING_SIZES[minOf(it, LayoutSpec.HEADING_SIZES.size - 1)] * spec.fontSize }
                fonts.readerFamily = spec.family
                val root = styler.root(fonts.family(spec.family))
                // A book in a right-to-left language runs right to left unless it says otherwise.
                if (rightToLeft(spec.language)) root.direction = Key.RTL
                val htmlStyle = styler.style(dom, html, root, spec.width)
                val bodyStyle = styler.style(dom, body, htmlStyle, spec.width)
                val pointedAt = lazy(LazyThreadSafetyMode.NONE) { HiddenNotes.fragments(dom, path) }
                var from = startParagraph
                var fromNode = startNode
                while (true) {
                    val layouter = Layouter(dom, styler, fonts, paragraph, Pictures(chapter, path), spec, into, pointedAt, firstFile = chapter == 0)
                    layouter.halt = halt
                    layouter.verseLines = verseLines.getOrPut(chapter) { HashMap() }
                    if (spec.dropCaps) layouter.contentsAt = contentsIn(chapter)
                    layouter.startParagraph = from
                    layouter.startNode = fromNode
                    layouter.stopAtHeight = stopAtHeight
                    layouter.stopNode = stopNode
                    layouter.run(body, bodyStyle)
                    // A float passed over may stand beside the first paragraph asked for: laid out again from the float.
                    val started = layouter.startParagraph
                    if (started == 0 || started == Int.MAX_VALUE || layouter.floatBefore < 0) break
                    from = layouter.floatBefore
                    fromNode = -1
                    into.clear()
                    into.dom = dom
                }
            }
            timing.layout = since(t); t = System.nanoTime()
            timing.lines = paragraph.nanos / 1e6
            timing.firstFit = paragraph.fellBack
            paragraph.settledBy.copyInto(timing.tries)
            Pager.paginate(into, spec.height)
            timing.paginate = since(t)
        } finally {
            paragraph.halt = Halt.NEVER
        }
    }

    /** Builds page `page` of a chapter laid out by this session, its text area starting at (`left`, `top`). */
    fun page(layout: ChapterLayout, page: Int, left: Float, top: Float, into: DisplayList) = PageBuilder.build(layout, words, page, left, top, into)

    /** A chapter's tree alone, nothing laid out. */
    fun tree(chapter: Int): Dom = book.chapterTree(chapter, names)

    /** The file of picture `node` of chapter `chapter`, or null. Reading thread only. */
    fun pictureBytes(chapter: Int, node: Int): ByteArray? {
        val path = picturePaths[(chapter.toLong() shl 32) or node.toLong()] ?: run {
            val dom = tree(chapter)
            if (node <= 0 || node >= dom.size || !dom.isElement(node)) return null
            pathOf(dom, node, book.chapterPath(chapter)) ?: return null
        }
        return book.resource(path)
    }

    /** A picture element's file, resolved against its chapter's path, or null when it names none. */
    private fun pathOf(dom: Dom, node: Int, chapterPath: String): String? {
        val href = dom.attrText(node, Name.SRC) ?: dom.attrText(node, Name.XLINK_HREF) ?: dom.attrText(node, Name.HREF) ?: return null
        return Paths.resolve(chapterPath, Paths.percentDecode(href))
    }

    /** The sheets a chapter names, with the engine's own and the reader's, as one indexed set; kept per distinct list. */
    private fun styleSetFor(dom: Dom, path: String, spec: LayoutSpec): StyleSet {
        val sheets = ArrayList<StyleSheet>()
        val addedSheets = HashSet<String>()
        val key = StringBuilder(spec.readerCss.hashCode().toString())
        if (spec.libriSetting) key.append("|libri")
        // A slider dragged makes a new reader sheet at each step: past a few, all are let go and made again as asked.
        if (spec.readerCss !in readerSheets && readerSheets.size >= KEPT_READER_SHEETS) { readerSheets.clear(); styleSets.clear() }
        sheets.add(engineSheet)
        if (spec.libriSetting) sheets.add(libriSheet)
        if (spec.readerCss.isNotEmpty()) sheets.add(readerSheets.getOrPut(spec.readerCss) { StyleSheet(StyleSheet.READER).also { cssParser.parse(spec.readerCss, "", it) } })
        val head = dom.child(0, Name.HTML).let { if (it > 0) dom.child(it, Name.HEAD) else -1 }
        if (head > 0) {
            var node = dom.first[head]
            while (node != 0) {
                if (dom.isElement(node)) {
                    if (dom.tag[node] == Name.LINK && (dom.attrText(node, Name.REL) ?: "").contains("stylesheet", ignoreCase = true)) {
                        val href = dom.attrText(node, Name.HREF)
                        if (href != null) {
                            val sheetPath = Paths.resolve(path, Paths.percentDecode(href))
                            addBookSheet(sheetPath, sheets, 0, addedSheets)
                            key.append('|').append(sheetPath)
                        }
                    } else if (dom.tag[node] == Name.STYLE) {
                        val css = dom.textOf(node)
                        val sheet = chapterSheets.getOrPut(path + "\u0000" + css) {
                            StyleSheet(StyleSheet.BOOK).also { cssParser.parse(css, path, it); declareFonts(it) }
                        }
                        sheets.add(sheet)
                        key.append("|#").append(css.hashCode())
                    }
                }
                node = dom.next[node]
            }
        }
        return styleSets.getOrPut(key.toString()) { StyleSet(sheets) }
    }

    /** A book's sheet and the sheets it imports, each once (`added`): repeated imports would otherwise fan out. */
    private fun addBookSheet(path: String, into: MutableList<StyleSheet>, depth: Int, added: HashSet<String>) {
        if (!added.add(path)) return
        val sheet = bookSheets.getOrPut(path) {
            val bytes = book.resource(path) ?: return@getOrPut null
            val text = Decode.text(bytes)
            StyleSheet(StyleSheet.BOOK).also {
                cssParser.parse(String(text.chars, 0, text.length), path, it)
                declareFonts(it)
            }
        } ?: return
        if (depth < 8) for (imported in sheet.imports) addBookSheet(imported, into, depth + 1, added)
        into.add(sheet)
    }

    private fun declareFonts(sheet: StyleSheet) {
        for (f in sheet.fontFaces) fonts.declare(f.family, f.weight, f.italic) { book.resource(f.path) }
    }

    /** Picture sizes for one chapter, read from the files' first bytes, with each picture's path for [pictureBytes]. */
    private inner class Pictures(private val chapter: Int, private val chapterPath: String) : PictureSizes {
        override fun size(dom: Dom, node: Int, into: IntArray): Boolean {
            val path = pathOf(dom, node, chapterPath) ?: return false
            picturePaths[(chapter.toLong() shl 32) or node.toLong()] = path
            val packed = pictureSizes.getOrPut(path) {
                val bytes = book.resource(path)
                if (bytes != null && PictureProbe.size(bytes, into)) (into[0].toLong() shl 32) or into[1].toLong() else -1L
            }
            if (packed < 0) return false
            into[0] = (packed ushr 32).toInt()
            into[1] = packed.toInt()
            return true
        }
    }

    private fun rightToLeft(language: String): Boolean = language.lowercase().substringBefore('-').substringBefore('_') in RTL_LANGUAGES

    private fun since(start: Long): Double = (System.nanoTime() - start) / 1e6
}

private val RTL_LANGUAGES = setOf("ar", "he", "iw", "fa", "ur", "yi", "ji", "ps", "sd", "ug", "dv", "ckb", "syr", "arc")

/** How many sets of the reader's settings a session keeps the parsed sheets of. */
private const val KEPT_READER_SHEETS = 4
