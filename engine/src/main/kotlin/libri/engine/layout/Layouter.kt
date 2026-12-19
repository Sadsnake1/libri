package libri.engine.layout

import libri.engine.book.HiddenNotes
import libri.engine.css.Key
import libri.engine.css.Style
import libri.engine.css.Styler
import libri.engine.text.FontBook
import libri.engine.xml.Dom
import libri.engine.xml.Name

/** Tells the layout how big a picture is, in px, without decoding it. */
interface PictureSizes {
    /** Writes the picture's width and height into `into` and returns true; false when it is unknown or missing. */
    fun size(dom: Dom, node: Int, into: IntArray): Boolean
}

/**
 * Walks a chapter's tree once and lays it out as it goes: blocks stack downward, runs of inline content become
 * paragraphs, with no second tree of boxes. It can lay out a part alone ([startParagraph], [stopAtHeight]); pictures,
 * rules and whole tables count as paragraphs of their own, so the count is the same however far the layout goes.
 */
class Layouter(
    @JvmField internal val dom: Dom,
    @JvmField internal val styler: Styler,
    @JvmField internal val fonts: FontBook,
    @JvmField internal val paragraph: Paragraph,
    private val pictures: PictureSizes?,
    @JvmField internal val spec: LayoutSpec,
    @JvmField internal val out: ChapterLayout,
    /**
     * What the file's links point at inside it ([HiddenNotes.fragments]), for the notes it hides (HiddenNotes.showHidden):
     * read when a hidden note first asks, once for the chapter and the layouters of its tables.
     */
    private val pointedAt: Lazy<Set<String>>,
    /** Whether this is the book's first file, where a picture before any words is the cover ([picture]). */
    private val firstFile: Boolean = false,
) {
    // Its parts in DropCaps, ChapterOpening and SceneBreaks (extensions of this class) use what is marked internal; its
    // state as plain fields, which they read as directly as this class does.

    /** Paragraphs before this one are walked but not set. */
    var startParagraph = 0

    /** Instead of [startParagraph], when 0 or more: the part starts at the first paragraph reaching this node (its number then in [startParagraph]). */
    var startNode = -1

    /** Layout stops after the paragraph that passes this height. */
    var stopAtHeight = Float.MAX_VALUE

    /** When 0 or more: [stopAtHeight] counts from the top of the first paragraph set that holds this node or comes after it. */
    var stopNode = -1

    /** The height asked for past [stopNode]'s paragraph, while that paragraph is not reached yet. */
    private var stopReach = 0f

    /** After [run] from a [startParagraph]: the paragraph of a float passed over that may stand beside its first lines, or -1. */
    var floatBefore = -1
        internal set
    private var floatBeforeSide = Key.NONE

    @JvmField internal var y = 0f
    @JvmField internal var pendingMargin = 0f
    @JvmField internal var breakNext = false
    @JvmField internal var paragraphIndex = 0
    private var stopped = false
    private val pictureSize = IntArray(2)

    // The marker waiting for the first row of its list item: its chars (none when markLength is 0), how it is set, and where it goes.
    @JvmField internal var markLength = 0
    private var markFace = 0
    private var markSize = 0f
    private var markColor = 0
    private var markEdge = 0f
    private var markSide = OUTSIDE_LEFT
    private var markIndent = 0f
    /** The paragraph being gathered opens with a drop cap: its first line has no indent of its own. */
    @JvmField internal var afterCap = false
    /** A picture of a paragraph's line stood on a row of its own, and only spaces came after it: a `<br>` now ends its line. */
    private var pictureLine = false
    @JvmField internal val markChars = CharArray(24)

    /** The fragments (null: the file's start) the book's own contents name in this file ([namedAtStart]). */
    @JvmField internal var contentsAt: List<String?> = emptyList()

    /** The paragraph Libri's own drop cap opens ([LayoutSpec.dropCaps]); -1 for none, or once made. */
    @JvmField internal var capParagraph = -1
    /** A picture initial took the room under Libri's opening: its paragraph does not take it again. */
    @JvmField internal var floatOpened = false
    /** Words after a made drop cap still to set in small capitals. */
    @JvmField internal var openingWords = 0
    /** The letters of the word those words have reached so far (a full stop after three or fewer is an abbreviation's). */
    @JvmField internal var openingLetters = 0

    /** Whether this file holds running text, where alone Libri's opening is made ([holdsRunningText]). */
    private var runningText = false

    /** Libri's chapter opening: may begin where a page does ([OPEN_MAY]), sets its title lines ([OPEN_IN]), then ends ([OPEN_NONE]). */
    @JvmField internal var opening = OPEN_NONE
    private var openingLines = 0
    /** A scene break was set: the next paragraph has no indent. */
    @JvmField internal var afterBreak = false
    /** The last paragraph's line height, in px: a scene break's line. */
    @JvmField internal var textLine = 0f

    // The block whose inline content is being gathered: where a picture met inside a line goes.
    @JvmField internal var blockNode = 0
    @JvmField internal var blockStyle: Style? = null
    /** Whether the block being set is verse, or inside verse, in Libri's way ([verseWidth]). */
    private var verseBlock = false
    /** Blocks' lines of verse in em by node and face ([verseEms]), kept by the session for the chapter; null: measured each time. */
    @JvmField internal var verseLines: HashMap<Long, FloatArray>? = null
    private var verseBuf = CharArray(64)
    @JvmField internal var blockX = 0f
    @JvmField internal var blockWidth = 0f
    /** The last node inside [blockNode]: when it lies before [startNode], none of the block's paragraphs is the part's first. */
    private var blockEnd = Int.MAX_VALUE

    // A floating picture's side, the part of the line it takes ([floatX0, floatX1)) and where it ends.
    @JvmField internal var floatSide = Key.NONE
    @JvmField internal var floatX0 = 0f
    @JvmField internal var floatX1 = 0f
    @JvmField internal var floatBottom = 0f

    private var tables: TableLayout? = null

    /** For a table measuring its cells: nested tables are measured ([nestedLeast], [nestedMost]), lines placed at their start. */
    internal var measuring = false
    /** How many tables this layouter's text stands inside (0 for a chapter's own). */
    internal var tableDepth = 0
    /** The narrowest a block is laid out, in px; table cells keep to their columns however narrow. */
    internal var least = 20f
    internal var nestedLeast = 0f
        private set
    internal var nestedMost = 0f
        private set
    /** While measuring, the narrowest the cell's text can be set: its widest word between the insets round it. */
    internal var textLeast = 0f
        private set
    // The margins and paddings at the left and at the right of the blocks being laid out, the cell's own counted.
    private var leftInsets = 0f
    private var rightInsets = 0f

    /** Asked at each block whether to stop ([Halt]); never, unless the session is given one. */
    @JvmField var halt: Halt = Halt.NEVER

    /** The chapter's tables measured so far, shared by every layouter of the chapter, so each table is measured once. */
    internal var measures: HashMap<Int, Long>? = null

    fun run(body: Int, bodyStyle: Style) {
        if (startNode >= 0) startParagraph = Int.MAX_VALUE
        if (stopNode >= 0) { stopReach = stopAtHeight; stopAtHeight = Float.MAX_VALUE }
        // Libri's opening only in a file of running text: a title page, a list of contents or a page of short lines keeps
        // the book's own spacing.
        runningText = spec.libriSetting && holdsRunningText(body)
        if (runningText) opening = OPEN_MAY
        // A file the book's own contents name at its start opens a chapter even with no title line; any other file does
        // only under a title line (block's opening), so a converter's split of a long chapter gets no cap.
        if (spec.dropCaps && namedAtStart(body)) capParagraph = capAtTop(body)
        block(body, bodyStyle, 0f, spec.width, 0)
        // A rule as the chapter's last thing is no scene break: nothing follows it.
        if (spec.libriSetting && !stopped && out.rowCount > 0 && out.rowFlags[out.rowCount - 1] and ChapterLayout.SCENE != 0) dropLastRow()
        if (floatBottom > y) y = floatBottom
        out.height = y
        out.paragraphs = paragraphIndex
        out.complete = !stopped
    }

    /** A table cell laid out alone, from y = 0 (for [TableLayout]); returns its height. */
    internal fun cell(node: Int, st: Style, x: Float, width: Float): Float {
        y = 0f; pendingMargin = 0f; breakNext = false; markLength = 0; markIndent = 0f
        floatSide = Key.NONE; floatBottom = 0f
        nestedLeast = 0f; nestedMost = 0f
        textLeast = 0f; leftInsets = 0f; rightInsets = 0f
        block(node, st, x, width, 0)
        if (floatBottom > y) y = floatBottom
        return y
    }

    /**
     * The share of its own side insets a block keeps: less than 1 in Libri's way where all would pass [INDENT_MOST] of the
     * width, or, for verse ([verseWidth], `verse` its widest line), where they would turn its lines over.
     */
    private fun indentShare(st: Style, x: Float, width: Float, verse: Float): Float {
        if (!spec.libriSetting || measuring || tableDepth > 0) return 1f
        val own = maxOf(0f, st.marginLeft) + maxOf(0f, st.marginRight) + maxOf(0f, st.paddingLeft) + maxOf(0f, st.paddingRight)
        if (own <= 0f) return 1f
        val round = maxOf(0f, x) + maxOf(0f, spec.width - (x + width))
        val left = spec.width * INDENT_MOST - round
        var share = if (own <= left) 1f else maxOf(0f, left) / own
        // A margin meant to set verse in from a wide page's edge leaves a phone's lines turned over: it gives way to them.
        if (verse > 0f) share = minOf(share, maxOf(0f, width - verse * VERSE_SLACK) / own)
        return share
    }

    /** Whether a block has side insets of its own, or two `<br>` among its children: the blocks worth asking [verseWidth]. */
    private fun mayBeVerse(node: Int, st: Style): Boolean {
        if (st.marginLeft > 0f || st.marginRight > 0f || st.paddingLeft > 0f || st.paddingRight > 0f) return true
        var breaks = 0
        var c = dom.first[node]
        while (c != 0) {
            if (dom.isElement(c) && dom.tag[c] == Name.BR && ++breaks >= 2) return true
            c = dom.next[c]
        }
        return false
    }

    /**
     * The widest line of a block of verse that fits `width`, in px (a hair when none does); 0 when the block is not verse.
     * Verse is lines ended by `<br>` (two at least, blocks inside ending lines too), three in four of them no longer than
     * [VERSE_TURNS] widths: on a phone a line of verse may turn over, but prose whose paragraphs are parted by `<br>` runs
     * on for lines. The lines are measured once a chapter and face ([verseLines]), in em, so a new type size or page
     * width only multiplies them.
     */
    private fun verseWidth(node: Int, st: Style, width: Float): Float {
        val face = faceOf(st)
        val key = (node.toLong() shl 24) or face.toLong()
        val cache = verseLines
        val ems = cache?.get(key) ?: verseEms(node, face).also { cache?.put(key, it) }
        if (ems.isEmpty()) return 0f
        var short = 0
        var widest = 0f
        for (em in ems) {
            val line = em * st.size
            if (line <= width * VERSE_TURNS) short++
            if (line <= width) widest = maxOf(widest, line)
        }
        return if (short * 4 >= ems.size * 3) maxOf(widest, 0.01f) else 0f
    }

    /**
     * A block's lines, ended by `<br>` and by the blocks inside it, in em of `face`: its words measured as the paragraph
     * will shape them, a space between each (italics inside near enough). Empty when it is not verse: fewer than two
     * `<br>`, a table inside, or more than [VERSE_CHARS] characters.
     */
    private fun verseEms(node: Int, face: Int): FloatArray {
        verseBuf[0] = ' '
        val space = paragraph.width(paragraph.word(face, verseBuf, 1), 1f)
        var lines = FloatArray(16)
        var count = 0
        var breaks = 0
        var line = 0f
        var words = 0
        var chars = 0
        fun endLine() {
            if (words > 0) {
                if (count == lines.size) lines = lines.copyOf(count * 2)
                lines[count++] = line
            }
            line = 0f
            words = 0
        }
        val text = dom.chars
        var n = dom.first[node]
        while (n != 0) {
            var down = false
            if (dom.isText(n)) {
                var i = dom.a0[n]
                val end = dom.a1[n]
                chars += end - i
                if (chars > VERSE_CHARS) return NOT_VERSE
                while (i < end) {
                    while (i < end && text[i].isWhitespace()) i++
                    val start = i
                    while (i < end && !text[i].isWhitespace()) i++
                    if (i == start) continue
                    if (i - start > verseBuf.size) verseBuf = CharArray((i - start) * 2)
                    text.copyInto(verseBuf, 0, start, i)
                    line += (if (words > 0) space else 0f) + paragraph.width(paragraph.word(face, verseBuf, i - start), 1f)
                    words++
                }
            } else if (dom.isElement(n)) {
                val tag = dom.tag[n]
                if (tag == Name.TABLE) return NOT_VERSE
                if (tag == Name.BR) { breaks++; endLine() }
                else {
                    if (tag in VERSE_BLOCKS) endLine()
                    down = dom.first[n] != 0
                }
            }
            if (down) { n = dom.first[n]; continue }
            // On in document order, staying under `node`; a block left ends its line.
            while (n != 0 && n != node && dom.next[n] == 0) {
                n = dom.parent[n]
                if (n != node && dom.isElement(n) && dom.tag[n] in VERSE_BLOCKS) endLine()
            }
            n = if (n == node || n == 0) 0 else dom.next[n]
        }
        endLine()
        return if (breaks >= 2 && count > 0) lines.copyOf(count) else NOT_VERSE
    }

    /** `number`: a list item's place in its list. */
    private fun block(node: Int, st: Style, x: Float, width: Float, number: Int) {
        if (stopped) return
        halt.why().let { if (it != Halt.GO) throw LayoutStopped(it == Halt.TOO_LONG) }
        if (st.breakBefore == Key.ALWAYS && out.rowCount > 0) breakNext = true
        // Where the book begins a page, a chapter's opening may begin (also in a part laid out alone, with no rows before).
        if (runningText && st.breakBefore == Key.ALWAYS && dom.tag[node] != Name.BODY) { opening = OPEN_MAY; openingLines = 0 }
        // The first paragraph under an opening takes the drop cap.
        if (opening == OPEN_IN && spec.dropCaps && dom.tag[node] == Name.P && st.align != Key.CENTER && lettersIn(node, TITLE_LINE + 1) > TITLE_LINE) capParagraph = node
        clear(st.clear)
        pendingMargin = maxOf(pendingMargin, st.marginTop)
        // Verse in Libri's way: its insets give way to its lines (indentShare), and it and the blocks inside it are set ragged.
        val wasVerse = verseBlock
        val verse = if (!verseBlock && spec.libriSetting && !measuring && tableDepth == 0 && mayBeVerse(node, st)) verseWidth(node, st, width) else 0f
        if (verse > 0f) verseBlock = true
        val k = indentShare(st, x, width, verse)
        val marginLeft = st.marginLeft * k
        val marginRight = st.marginRight * k
        val paddingLeft = st.paddingLeft * k
        val paddingRight = st.paddingRight * k
        val room = width - marginLeft - marginRight
        var boxX = x + marginLeft
        var boxWidth = maxOf(least, room)
        // A block's own width, placed by its auto margins. Not the body's, whose margins are the reader's, nor a cell's; nor a
        // floated block's: its text is not set beside it, so its width would only squeeze it (a sidenote made a subtitle).
        if (st.width >= 0f && st.float == Key.NONE && (st.display == Key.BLOCK || st.display == Key.LIST_ITEM) && dom.tag[node] != Name.BODY) {
            val w = maxOf(least, minOf(st.width + st.paddingLeft + st.paddingRight, room))
            // While measuring, at its start (the right in right-to-left text), whatever its margins say.
            if (measuring) { if (st.direction == Key.RTL) boxX += room - w }
            else if (st.autoLeft) boxX += if (st.autoRight) (room - w) / 2f else room - w
            boxWidth = w
        }
        val wasLeft = leftInsets; val wasRight = rightInsets
        leftInsets += st.marginLeft + st.paddingLeft; rightInsets += st.marginRight + st.paddingRight
        // A cell's borders are drawn round the cell by its table, not round its content.
        val lined = st.display != Key.TABLE_CELL
        if (lined && st.borderTop > 0f) border(node, boxX, boxWidth, st.borderTop, st.borderTopColor, st.borderTopDouble)
        if (st.paddingTop > 0f) { y += pendingMargin + st.paddingTop; pendingMargin = 0f }
        val innerX = boxX + paddingLeft
        val innerWidth = maxOf(least, boxWidth - paddingLeft - paddingRight)
        if (st.display == Key.LIST_ITEM) marker(st, number, innerX, innerWidth)
        paragraph.begin()
        val wasNode = blockNode; val wasStyle = blockStyle; val wasX = blockX; val wasWidth = blockWidth; val wasEnd = blockEnd
        blockNode = node; blockStyle = st; blockX = innerX; blockWidth = innerWidth
        if (startNode >= 0) blockEnd = lastNodeOf(node)
        // Items count from the list's `start`, a `value` setting the count anew; a `reversed` list counts down.
        val reversed = dom.tag[node] == Name.OL && dom.attr(node, REVERSED) >= 0
        var count = if (dom.tag[node] == Name.OL) attrNumber(node, Name.START, if (reversed) items(node) else 1) else 1
        var child = dom.first[node]
        while (child != 0 && !stopped) {
            if (dom.isText(child)) {
                text(child, st)
            } else {
                val cs = styler.style(dom, child, st, innerWidth)
                // A note the book hides, kept apart from its mark, shown (HiddenNotes.showHidden).
                if (cs.display == Key.NONE && HiddenNotes.showHidden(dom, child, pointedAt)) cs.display = Key.BLOCK
                val tag = dom.tag[child]
                when {
                    cs.display == Key.NONE -> {}
                    // A <br> breaks the line and nothing more, whatever display a book gives it, as a browser does.
                    tag == Name.BR -> inline(child, cs, innerWidth)
                    // A picture that cannot be shown, among words, leaves its alt text among them.
                    (tag == Name.IMG || tag == Name.IMAGE) && cs.float == Key.NONE && !shown(child) && (!paragraph.isEmpty || wordsNext(child, st, innerWidth)) -> altText(child, cs)
                    // A small one among words is set in the line.
                    (tag == Name.IMG || tag == Name.IMAGE) && cs.float == Key.NONE && (!paragraph.isEmpty || wordsNext(child, st, innerWidth)) && inlinePicture(child, cs) -> {}
                    tag == Name.IMG || tag == Name.IMAGE -> { flush(node, st, innerX, innerWidth); opening = OPEN_NONE; picture(child, cs, innerX, innerWidth); pictureLine = true }
                    tag == Name.SVG -> { flush(node, st, innerX, innerWidth); opening = OPEN_NONE; svg(child, cs, innerX, innerWidth) }
                    tag == Name.HR -> {
                        flush(node, st, innerX, innerWidth)
                        // A rule under the title being set is part of the title: it draws nothing, and the opening goes on.
                        if (!(spec.libriSetting && opening == OPEN_IN)) {
                            opening = OPEN_NONE
                            if (spec.libriSetting) sceneBreak(child, innerX, innerWidth) else rule(child, cs, innerX, innerWidth)
                        }
                    }
                    // A paragraph of only asterisks, dots or a dinkus is Libri's break too.
                    spec.libriSetting && cs.display == Key.BLOCK && breakMarks(child) -> { flush(node, st, innerX, innerWidth); opening = OPEN_NONE; sceneBreak(child, innerX, innerWidth); paragraph.begin() }
                    // Only a <table> is laid out as one: a div shown as a table has no rows or cells, and is a block.
                    cs.display == Key.TABLE && tag == Name.TABLE -> { flush(node, st, innerX, innerWidth); opening = OPEN_NONE; table(child, cs, innerX, innerWidth); paragraph.begin() }
                    cs.float != Key.NONE && onlyPicture(child) > 0 -> {
                        flush(node, st, innerX, innerWidth)
                        val picture = onlyPicture(child)
                        picture(picture, if (picture == child) cs else floated(picture, cs), innerX, innerWidth, boxWidth = if (picture == child) 0f else cs.width)
                    }
                    cs.display == Key.BLOCK || cs.display == Key.TABLE || cs.display == Key.TABLE_ROW || cs.display == Key.TABLE_CELL -> {
                        flush(node, st, innerX, innerWidth); block(child, cs, innerX, innerWidth, 0); paragraph.begin()
                    }
                    cs.display == Key.LIST_ITEM -> {
                        flush(node, st, innerX, innerWidth)
                        if (tag == Name.LI) count = attrNumber(child, Name.VALUE, count)
                        block(child, cs, innerX, innerWidth, count)
                        count += if (reversed) -1 else 1
                        paragraph.begin()
                    }
                    else -> inline(child, cs, innerWidth)
                }
            }
            child = dom.next[child]
        }
        flush(node, st, innerX, innerWidth)
        leftInsets = wasLeft; rightInsets = wasRight
        blockNode = wasNode; blockStyle = wasStyle; blockX = wasX; blockWidth = wasWidth; blockEnd = wasEnd
        verseBlock = wasVerse
        if (st.display == Key.LIST_ITEM) { markLength = 0; markIndent = 0f } // an item with no line of its own shows no marker
        if (st.paddingBottom > 0f) { y += pendingMargin + st.paddingBottom; pendingMargin = 0f }
        if (lined && st.borderBottom > 0f && !stopped) border(lastNodeOf(node), boxX, boxWidth, st.borderBottom, st.borderBottomColor, st.borderBottomDouble)
        // Under a heading no more than a line and a half of the reader's text, whatever the book asks.
        val bottom = if (dom.tag[node] in Name.H1..Name.H6) minOf(st.marginBottom, spec.fontSize * HEADING_GAP) else st.marginBottom
        pendingMargin = maxOf(pendingMargin, bottom)
        if (st.breakAfter == Key.ALWAYS) breakNext = true
    }

    internal fun inline(node: Int, st: Style, width: Float, caps: Boolean = true) {
        val tag = dom.tag[node]
        if (tag == Name.BR) {
            // The <br> after a picture on a row of its own ends the picture's line; a "</br>" closing a <br> breaks nothing.
            val endsPicture = pictureLine && paragraph.isBlank
            pictureLine = false
            if (!endsPicture && dom.attr(node, Name.CLOSES_BR) < 0) paragraph.lineBreak(node, faceOf(st), st)
            return
        }
        if (caps && st.float != Key.NONE && dropCap(node, st)) return
        if (Name.isPicture(tag)) {
            // On a row of its own between the line's words, or its alt text in the line when it cannot be shown.
            val st0 = blockStyle ?: return
            if (tag != Name.SVG && !shown(node)) { altText(node, st); return }
            if (tag != Name.SVG && (!paragraph.isEmpty || wordsNext(node, st0, blockWidth)) && inlinePicture(node, st)) return
            flush(blockNode, st0, blockX, blockWidth)
            if (tag == Name.SVG) svg(node, st, blockX, blockWidth) else picture(node, st, blockX, blockWidth)
            pictureLine = true
            return
        }
        // Its side padding and margin take room in the line, as in a browser; a negative margin takes none back.
        val rtl = st.direction == Key.RTL
        val left = maxOf(0f, st.marginLeft) + maxOf(0f, st.paddingLeft)
        val right = maxOf(0f, st.marginRight) + maxOf(0f, st.paddingRight)
        val before = if (rtl) right else left
        val after = if (rtl) left else right
        if (before > 0f && blockStyle != null && !stopped) paragraph.gap(node, faceOf(st), st, before)
        var child = dom.first[node]
        // Not past where a part's layout stopped: words taken after it would be broken otherwise than in the whole chapter.
        while (child != 0 && !stopped) {
            if (dom.isText(child)) {
                text(child, st)
            } else {
                val cs = styler.style(dom, child, st, width)
                if (cs.display == Key.NONE && HiddenNotes.showHidden(dom, child, pointedAt)) cs.display = Key.BLOCK
                val around = blockStyle
                val ctag = dom.tag[child]
                when {
                    cs.display == Key.NONE -> {}
                    // A block inside an inline element is laid out as a block, the words before it ended as a paragraph.
                    around != null && ctag != Name.BR && (cs.display == Key.BLOCK || cs.display == Key.LIST_ITEM || cs.display == Key.TABLE) -> {
                        flush(blockNode, around, blockX, blockWidth)
                        if (cs.display == Key.TABLE && ctag == Name.TABLE) table(child, cs, blockX, blockWidth) else block(child, cs, blockX, blockWidth, 0)
                        paragraph.begin()
                    }
                    else -> inline(child, cs, width, caps)
                }
            }
            child = dom.next[child]
        }
        if (after > 0f && blockStyle != null && !stopped) paragraph.gap(node, faceOf(st), st, after)
    }

    /** A text node, in its style; small capitals from the font when it has them, else made. */
    private fun text(node: Int, st: Style) {
        var from = dom.a0[node]
        val to = dom.a1[node]
        if (capParagraph >= 0 && blockNode == capParagraph && paragraph.isEmpty && !afterCap) from = madeCap(node, from, to)
        if (openingWords > 0 && from < to) from = opening(node, st, from, to)
        if (from >= to) return
        if (pictureLine) for (i in from until to) if (dom.chars[i] > ' ') { pictureLine = false; break }
        // A paragraph surely before the part asked for is walked past, its text not gathered.
        if (paragraphIndex < startParagraph && (startNode < 0 || blockEnd < startNode)) { paragraph.pass(dom, node, from, to); return }
        val face = faceOf(st)
        if (st.variant == Key.NORMAL) { paragraph.text(dom, node, face, st, Paragraph.PLAIN, from, to); return }
        val own = fonts.smallCaps(face)
        val all = st.variant == Key.ALL_SMALL_CAPS
        if (own >= 0) paragraph.text(dom, node, own, st, if (all) Paragraph.LOWER else Paragraph.PLAIN, from, to)
        else paragraph.text(dom, node, face, st, if (all) Paragraph.ALL_SMALL else Paragraph.SMALL, from, to)
    }

    /** Sets the paragraph gathered so far inside block `node`, if there is one. */
    private fun flush(node: Int, st: Style, x: Float, width: Float) {
        pictureLine = false
        if (paragraph.isEmpty) return
        val index = paragraphIndex++
        // Libri's opening, decided alike whether the paragraph is set or passed over: a title line, or the first under them.
        val blank = paragraph.drawsNothing
        val title = !blank && opening != OPEN_NONE && openingLines < OPENING_MOST && titleLike(node, st)
        val wasOpen = opening
        val opened = !blank && !title && wasOpen == OPEN_IN
        if (title) { opening = OPEN_IN; openingLines++ } else if (!blank) opening = OPEN_NONE
        // A paragraph before the part asked for is passed over; so are blank lines round an opening's title.
        val walked = before(index, paragraph.lastNode)
        val roundTitle = blank && !paragraph.isBlank && wasOpen != OPEN_NONE
        if (walked || roundTitle) {
            if (!roundTitle) {
                // Walked past, it still gives a scene break after it its line, as when it is set.
                val wm = fonts.metrics(faceOf(st))
                textLine = st.lineHeight(wm.ascent, wm.descent, wm.lineGap)
                // A paragraph is a line at least: a float passed over reaches no further down than it is tall.
                if (floatBefore >= 0 && index > floatBefore && !blank) {
                    floatBeforeLeft -= st.size
                    if (floatBeforeLeft <= 0f) floatBefore = -1
                }
            }
            paragraph.begin(); markLength = 0; markIndent = 0f; afterCap = false; afterBreak = false
            return
        }
        val partStart = index == startParagraph && startParagraph > 0
        if (partStart) { y = 0f; pendingMargin = 0f }
        setting(paragraph.lastNode)
        val m = fonts.metrics(faceOf(st))
        val lineHeight = st.lineHeight(m.ascent, m.descent, m.lineGap)
        val baseline = (lineHeight - (m.ascent + m.descent) * st.size) / 2f + m.ascent * st.size
        if (title && wasOpen == OPEN_MAY) openingRoom(index, node)
        else if (title) pendingMargin = spec.fontSize * OPENING_INNER
        // The first paragraph under the title: two lines down, and no indent.
        else if (opened && !partStart && !floatOpened) pendingMargin = OPENING_UNDER * lineHeight
        if (!blank && !title) floatOpened = false
        val rtl = st.direction == Key.RTL
        besideFloat(x, width, lineHeight)
        paragraph.rtl = rtl
        val rowsBefore = out.rowCount
        val indent = (if (afterCap || opened || afterBreak || title) 0f else st.indent) + markIndent
        afterBreak = false
        textLine = lineHeight
        afterCap = false
        openingWords = 0
        val align = if (measuring) { if (rtl) Key.RIGHT else Key.LEFT }
            // Verse is never justified: a line turned over would be stretched to the width.
            else if (verseBlock && st.align == Key.JUSTIFY) { if (rtl) Key.RIGHT else Key.LEFT }
            else alignOf(st)
        // A heading in Libri's way: its lines near the same length.
        val balance = spec.libriSetting && !measuring && dom.tag[node] in Name.H1..Name.H6
        val below = paragraph.layout(out, x, y + pendingMargin, width, lineHeight, baseline, st.size, indent, align, st.wordSpacing, index, node, breakNext, balance)
        if (measuring) measureWords(rowsBefore, indent)
        if (out.rowCount > rowsBefore) {
            y = below
            pendingMargin = 0f
            breakNext = false
            // A heading goes over with what follows it, all its lines; a block asking not to be parted from what follows,
            // its last line (a converter's "keep with next" on body text would set a line to a page otherwise).
            val tag = dom.tag[node]
            if (tag in Name.H1..Name.H6) for (r in rowsBefore until out.rowCount) out.rowFlags[r] = out.rowFlags[r] or ChapterLayout.KEEP_WITH_NEXT
            else if (st.breakAfter == Key.AVOID) out.rowFlags[out.rowCount - 1] = out.rowFlags[out.rowCount - 1] or ChapterLayout.KEEP_WITH_NEXT
            if (markLength > 0) {
                val word = paragraph.word(markFace, markChars, markLength)
                val w = paragraph.width(word, markSize)
                val markX = when (markSide) {
                    OUTSIDE_LEFT -> markEdge - w
                    INSIDE_LEFT -> x + st.indent
                    INSIDE_RIGHT -> x + width - st.indent - w
                    else -> markEdge
                }
                out.addMark(rowsBefore, word, markFace, markSize, markColor, markX)
                markLength = 0
            }
        }
        markIndent = 0f
        paragraph.begin()
        stopIfPast()
    }

    /** Takes the words of the rows from `rowsFrom` on into [textLeast], the paragraph's first word set in by `indent`. */
    private fun measureWords(rowsFrom: Int, indent: Float) {
        val sides = leftInsets + rightInsets
        for (r in rowsFrom until out.rowCount) {
            if (out.rowFlags[r] and ChapterLayout.BOX != 0) continue
            val first = out.rowFlags[r] and ChapterLayout.FIRST != 0
            val s0 = out.rowSeg0[r]
            for (s in s0 until out.rowSeg1[r]) {
                val word = out.segWord[s]
                if (word < 0) continue
                val lead = if (first && s == s0) indent else 0f
                textLeast = maxOf(textLeast, sides + lead + paragraph.width(word, out.segSize[s]))
            }
        }
    }

    /** The alignment to set a paragraph with: start and end taken to the side its direction puts them. */
    private fun alignOf(st: Style): Int = when (st.align) {
        Key.START -> if (st.direction == Key.RTL) Key.RIGHT else Key.LEFT
        Key.END -> if (st.direction == Key.RTL) Key.LEFT else Key.RIGHT
        else -> st.align
    }

    /** Tells the paragraph about a floating picture beside its first lines, or moves below one that leaves no room. */
    private fun besideFloat(x: Float, width: Float, lineHeight: Float) {
        if (floatSide == Key.NONE) return
        val top = y + pendingMargin
        if (floatBottom <= top) { floatSide = Key.NONE; return }
        val cut = if (floatSide == Key.LEFT) floatX1 - x else x + width - floatX0
        if (cut <= 0f) return
        if (cut > width - MIN_BESIDE) { y = floatBottom; pendingMargin = 0f; floatSide = Key.NONE; return }
        // A hair over a whole number of lines is that number: a float ending on a line's foot does not narrow the next line.
        paragraph.floatLines = Math.ceil(((floatBottom - top) / lineHeight - 0.01f).toDouble()).toInt()
        paragraph.floatCut = cut
        paragraph.floatShift = if (floatSide == Key.LEFT) cut else 0f
    }

    /** Whether paragraph `index`, whose last node is `last`, lies before the part asked for: walked, not set. */
    internal fun before(index: Int, last: Int): Boolean {
        if (startNode >= 0 && startParagraph == Int.MAX_VALUE && last >= startNode) startParagraph = index
        return index < startParagraph
    }

    /** A paragraph about to be set, whose last node is `last`: when it is the first to reach [stopNode], the stop counts from its top. */
    internal fun setting(last: Int) {
        if (last > lastSet) lastSet = last
        if (stopNode < 0 || last < stopNode || stopAtHeight != Float.MAX_VALUE) return
        stopAtHeight = y + pendingMargin + stopReach
    }

    private var lastSet = -1

    /** Stops a part's layout once past the height asked for, unless only white space follows; then nothing more is set. */
    internal fun stopIfPast() {
        if (y > stopAtHeight && !nothingAfter(lastSet)) stopped = true
    }

    private fun nothingAfter(last: Int): Boolean {
        if (last < 0) return false
        for (n in last + 1 until dom.size) {
            if (dom.isElement(n)) return false
            for (i in dom.a0[n] until dom.a1[n]) if (dom.chars[i] > ' ') return false
        }
        return true
    }

    /** A float passed over before [startParagraph]: the last such may reach down beside it. */
    internal fun passedFloat(index: Int, side: Int, tall: Float) {
        floatBefore = index
        floatBeforeSide = side
        floatBeforeLeft = tall
    }

    /** How much of a float passed over still reaches down, in px: each paragraph passed after it takes its text size off. */
    private var floatBeforeLeft = 0f

    /** Moves below a floating picture: for `clear`, and before anything that cannot stand beside one (a picture, a rule, a table). */
    internal fun clear(side: Int) {
        // Before the first paragraph laid out, it ends a float passed over the same way.
        if (side != Key.NONE && floatBefore >= 0 && paragraphIndex <= startParagraph && (side == Key.BOTH || side == floatBeforeSide)) floatBefore = -1
        if (floatSide == Key.NONE || side == Key.NONE) return
        if (side == Key.BOTH || side == floatSide) {
            if (floatBottom > y + pendingMargin) { y = floatBottom; pendingMargin = 0f }
            floatSide = Key.NONE
        }
    }

    /** Readies a list item's marker for its first row: outside, a space short of the text; inside, setting the line in. */
    private fun marker(st: Style, number: Int, itemX: Float, itemWidth: Float) {
        markLength = 0
        markIndent = 0f
        val type = st.listType
        if (type == Key.NONE) return
        val n = when (type) {
            Key.DISC -> { markChars[0] = '•'; 1 }
            Key.CIRCLE -> { markChars[0] = '◦'; 1 }
            Key.SQUARE -> { markChars[0] = '▪'; 1 }
            else -> ListNumbers.write(type, number, markChars)
        }
        markFace = faceOf(st)
        markSize = st.size
        markColor = if (st.colorSet) st.color else 0
        markLength = n
        val space = paragraph.spaceWidth(markFace, markSize)
        val rtl = st.direction == Key.RTL
        if (st.listInside) {
            markSide = if (rtl) INSIDE_RIGHT else INSIDE_LEFT
            markIndent = paragraph.width(paragraph.word(markFace, markChars, n), markSize) + space
        } else {
            markSide = if (rtl) OUTSIDE_RIGHT else OUTSIDE_LEFT
            markEdge = if (rtl) itemX + itemWidth + space else itemX - space
        }
    }

    /** A picture on a row of its own, never larger than the page; centered, or at the side when it floats. */
    private fun picture(node: Int, st: Style, x: Float, width: Float, inSvg: Boolean = false, boxWidth: Float = 0f) {
        if (pictures == null) return
        if (!shown(node)) {
            // Its alt text centered on a line of its own, so a missing picture leaves a trace.
            val s = st.child()
            s.align = Key.CENTER; s.indent = 0f
            paragraph.begin()
            if (altText(node, st)) flush(node, s, x, width) else paragraph.begin()
            return
        }
        var w = pictureSize[0].toFloat()
        var h = pictureSize[1].toFloat()
        // In an SVG's room the picture keeps its own shape, as large as fits.
        if (inSvg && st.width > 0f && st.height > 0f) { val k = minOf(st.width / w, st.height / h); w *= k; h *= k }
        else if (st.width > 0f && st.height > 0f) { w = st.width; h = st.height }
        else if (st.width > 0f) { h *= st.width / w; w = st.width }
        else if (st.height > 0f) { w *= st.height / h; h = st.height }
        val floats = st.float == Key.LEFT || st.float == Key.RIGHT
        // In a floated box with a width, that width is the most the picture takes, not its size.
        val most = if (boxWidth > 0f) minOf(boxWidth, width) else if (floats && st.width <= 0f) width * FLOAT_SHARE else width
        val scale = minOf(1f, most / w, spec.height / h)
        w *= scale
        h *= scale
        // The book's cover, its first file's first paragraph and tall: as large as the page takes, and alone on it.
        val room = spec.height - y - pendingMargin
        val cover = !floats && !measuring && firstFile && paragraphIndex == 0 && h >= spec.height * COVER_TALL && room >= h
        if (cover) {
            val k = minOf(width / w, room / h)
            w *= k
            h *= k
        }
        if (!floats) {
            if (box(node, if (measuring) x else x + (width - w) / 2f, w, h, 0) && cover) breakNext = true
            return
        }
        clear(Key.BOTH)
        val gap = maxOf(st.size * 0.5f, 6f)
        val fx = if (st.float == Key.LEFT) x + st.marginLeft else x + width - w - st.marginRight
        // A picture initial under Libri's opening takes the room under the title, so its paragraph starts beside it.
        if (opening == OPEN_IN && !floatOpened) {
            val m = fonts.metrics(faceOf(st))
            pendingMargin = maxOf(pendingMargin, OPENING_UNDER * st.lineHeight(m.ascent, m.descent, m.lineGap))
            floatOpened = true
        }
        y += pendingMargin
        pendingMargin = 0f
        if (!box(node, fx, w, h, 0, advance = false)) { passedFloat(paragraphIndex - 1, st.float, h + maxOf(st.marginBottom, gap * 0.5f)); return }
        val top = y // after the box: a part laid out from this picture starts it at 0
        floatSide = st.float
        if (st.float == Key.LEFT) { floatX0 = x; floatX1 = fx + w + maxOf(st.marginRight, gap) } else { floatX0 = fx - maxOf(st.marginLeft, gap); floatX1 = x + width }
        floatBottom = top + h + maxOf(st.marginBottom, gap * 0.5f)
    }

    /** Sets picture `node` in the line when no taller than [INLINE_LINES] lines; false, nothing added, otherwise. */
    private fun inlinePicture(node: Int, st: Style): Boolean {
        val block = blockStyle ?: return false
        if (st.float != Key.NONE || !shown(node)) return false
        var w = pictureSize[0].toFloat()
        var h = pictureSize[1].toFloat()
        if (st.width > 0f && st.height > 0f) { w = st.width; h = st.height }
        else if (st.width > 0f) { h *= st.width / w; w = st.width }
        else if (st.height > 0f) { w *= st.height / h; h = st.height }
        val m = fonts.metrics(faceOf(block))
        if (h > block.lineHeight(m.ascent, m.descent, m.lineGap) * INLINE_LINES) return false
        if (w > blockWidth) { h *= blockWidth / w; w = blockWidth }
        paragraph.picture(node, faceOf(st), st, w, h)
        return true
    }

    /** Whether words follow `node` on its line: past white space and pictures, into inline elements, up to a break or a block. */
    private fun wordsNext(node: Int, parent: Style, width: Float): Boolean {
        var n = dom.next[node]
        while (n != 0) {
            if (dom.isText(n)) {
                for (i in dom.a0[n] until dom.a1[n]) if (dom.chars[i] > ' ') return true
            } else {
                val tag = dom.tag[n]
                if (tag == Name.BR) return false
                val d = styler.style(dom, n, parent, width).display
                if (d == Key.BLOCK || d == Key.LIST_ITEM || d == Key.TABLE || d == Key.TABLE_ROW || d == Key.TABLE_CELL) return false
                if (d != Key.NONE && tag != Name.IMG && tag != Name.IMAGE) {
                    for (k in n + 1..lastNodeOf(n)) if (dom.isText(k)) for (i in dom.a0[k] until dom.a1[k]) if (dom.chars[i] > ' ') return true
                }
            }
            n = dom.next[n]
        }
        return false
    }

    /** Whether picture `node` can be drawn: its size is known and not empty; the size is left in [pictureSize]. */
    private fun shown(node: Int): Boolean {
        val sizes = pictures ?: return false
        return sizes.size(dom, node, pictureSize) && pictureSize[0] > 0 && pictureSize[1] > 0
    }

    /** A picture's alt text, trimmed, added to the paragraph in italic. False when it has none. */
    private fun altText(node: Int, st: Style): Boolean {
        val alt = dom.attr(node, Name.ALT)
        if (alt < 0) return false
        var a = dom.attrV0[alt]
        var b = dom.attrV1[alt]
        while (a < b && dom.chars[a] <= ' ') a++
        while (b > a && dom.chars[b - 1] <= ' ') b--
        if (a >= b) return false
        val s = st.child()
        s.italic = true; s.face = -1
        paragraph.text(dom, node, faceOf(s), s, Paragraph.PLAIN, a, b)
        return true
    }

    /** An SVG that holds a picture (the usual cover page): that picture, filling the SVG's room. SVG itself is not drawn. */
    private fun svg(node: Int, st: Style, x: Float, width: Float) {
        val end = lastNodeOf(node)
        for (n in node + 1..end) {
            if (dom.isElement(n) && (dom.tag[n] == Name.IMAGE || dom.tag[n] == Name.IMG)) { picture(n, st, x, width, inSvg = true); return }
        }
    }

    /** The one picture a floating element holds and nothing else to read (white space aside), or 0. */
    private fun onlyPicture(node: Int): Int {
        if (dom.tag[node] == Name.IMG || dom.tag[node] == Name.IMAGE) return node
        var found = 0
        for (n in node + 1..lastNodeOf(node)) {
            if (dom.isText(n)) { for (i in dom.a0[n] until dom.a1[n]) if (dom.chars[i] > ' ') return 0; continue }
            val tag = dom.tag[n]
            if (tag == Name.IMG || tag == Name.IMAGE) { if (found != 0) return 0; found = n }
        }
        return found
    }

    /** A floating box's style handed to the picture inside it: the picture floats, its own size kept (the box's width caps it). */
    private fun floated(picture: Int, box: Style): Style {
        val own = styler.style(dom, picture, box, blockWidth)
        val s = own.child()
        s.float = box.float
        s.width = own.width
        s.height = own.height
        s.marginLeft = box.marginLeft; s.marginRight = box.marginRight; s.marginBottom = box.marginBottom
        return s
    }

    /** A rule: a line a px thick, the width the book asks for (else the block's), centered. */
    private fun rule(node: Int, st: Style, x: Float, width: Float) {
        if (st.breakBefore == Key.ALWAYS && out.rowCount > 0) breakNext = true
        pendingMargin = maxOf(pendingMargin, st.marginTop)
        val room = maxOf(1f, width - st.marginLeft - st.marginRight)
        val w = if (st.width >= 0f) minOf(st.width, room) else room
        box(node, x + st.marginLeft + (room - w) / 2f, w, 1f, ChapterLayout.RULE)
        pendingMargin = maxOf(pendingMargin, st.marginBottom)
        if (st.breakAfter == Key.ALWAYS) breakNext = true
    }

    /** A block's top or bottom border: a line across its box, at most [MOST_BORDER] px thick, in its color. */
    private fun border(node: Int, x: Float, width: Float, thickness: Float, color: Int, double: Boolean) {
        val row = out.rowCount
        // A double border under three px is one line, as browsers draw it.
        val kind = if (double && thickness >= 3f) ChapterLayout.RULE or ChapterLayout.DOUBLE else ChapterLayout.RULE
        if (box(node, x, width, minOf(thickness, MOST_BORDER), kind) && out.rowCount > row) out.rowColor[row] = color
    }

    /** A table: its caption as blocks, then its rows (one paragraph in all, so a partial layout counts alike). */
    private fun table(node: Int, st: Style, x: Float, width: Float) {
        clear(Key.BOTH)
        pendingMargin = maxOf(pendingMargin, st.marginTop)
        val boxX = x + st.marginLeft
        val boxWidth = maxOf(least, width - st.marginLeft - st.marginRight)
        var c = dom.first[node]
        while (c != 0) {
            if (dom.isElement(c) && dom.tag[c] == Name.CAPTION) {
                val cs = styler.style(dom, c, st, boxWidth)
                if (cs.display != Key.NONE) block(c, cs, boxX, boxWidth, 0)
            }
            c = dom.next[c]
        }
        markLength = 0
        val index = paragraphIndex++
        if (before(index, lastNodeOf(node)) || stopped) return
        val memo = measures ?: HashMap<Int, Long>().also { measures = it }
        if (measuring) {
            val packed = memo.getOrPut(node) {
                val t = tables ?: TableLayout(dom, styler, fonts, paragraph, pictures, spec, memo, tableDepth, pointedAt).also { tables = it }
                t.measured(node, st, boxWidth)
                (t.least.toRawBits().toLong() shl 32) or (t.most.toRawBits().toLong() and 0xFFFFFFFFL)
            }
            nestedLeast = maxOf(nestedLeast, Float.fromBits((packed ushr 32).toInt()) + st.marginLeft + st.marginRight)
            nestedMost = maxOf(nestedMost, boxX + Float.fromBits(packed.toInt()) + st.marginRight)
            pendingMargin = st.marginBottom
            return
        }
        if (index == startParagraph && startParagraph > 0) { y = 0f; pendingMargin = 0f }
        setting(lastNodeOf(node))
        y += pendingMargin
        pendingMargin = 0f
        val t = tables ?: TableLayout(dom, styler, fonts, paragraph, pictures, spec, memo, tableDepth, pointedAt).also { tables = it }
        y += t.layout(node, st, boxX, boxWidth, y, out, index, breakNext)
        breakNext = false
        pendingMargin = st.marginBottom
        stopIfPast()
    }

    /** A box row (a picture, a rule) at `x`, `w` × `h`; a paragraph of its own. False when it lies before [startParagraph]. */
    private fun box(node: Int, x: Float, w: Float, h: Float, kind: Int, advance: Boolean = true): Boolean {
        markLength = 0
        val index = paragraphIndex++
        if (before(index, node)) { if (advance) floatBefore = -1; return false } // a box in the flow ends any float before it
        if (index == startParagraph && startParagraph > 0) { y = 0f; pendingMargin = 0f }
        setting(node)
        if (advance) clear(Key.BOTH)
        y += pendingMargin
        pendingMargin = 0f
        var flags = ChapterLayout.BOX or ChapterLayout.FIRST or ChapterLayout.LAST or kind
        if (breakNext) { flags = flags or ChapterLayout.BREAK_BEFORE; breakNext = false }
        // A picture goes over with its caption.
        if (captionFollows(node)) flags = flags or ChapterLayout.KEEP_WITH_NEXT
        out.addRow(y, h, y + h, x, 0f, out.segCount, out.segCount, flags, index, node, w)
        if (advance) y += h
        stopIfPast()
        return true
    }

    /** Whether a figcaption comes next after `node`, or after the element that holds it and nothing else. */
    private fun captionFollows(node: Int): Boolean {
        var n = node
        repeat(3) {
            var next = dom.next[n]
            while (next != 0 && !dom.isElement(next)) next = dom.next[next]
            if (next != 0) return dom.tag[next] == Name.FIGCAPTION
            n = dom.parent[n]
            if (n == 0) return false
        }
        return false
    }

    /** The last node inside `node` (itself when it has no children): what a row drawn after its content belongs to. */
    internal fun lastNodeOf(node: Int): Int {
        var n = node
        while (n != 0 && dom.next[n] == 0) n = dom.parent[n]
        return (if (n == 0) dom.size else dom.next[n]) - 1
    }

    /** How many list items a list holds (where a reversed list counts down from). */
    private fun items(node: Int): Int {
        var n = 0
        var c = dom.first[node]
        while (c != 0) { if (dom.isElement(c) && dom.tag[c] == Name.LI) n++; c = dom.next[c] }
        return n
    }

    /** An attribute that holds a whole number (`start`, `value`), or `otherwise`. */
    private fun attrNumber(node: Int, name: Int, otherwise: Int): Int {
        val i = dom.attr(node, name)
        if (i < 0) return otherwise
        var v = 0
        var any = false
        var negative = false
        for (k in dom.attrV0[i] until dom.attrV1[i]) {
            val c = dom.chars[k]
            if (c == '-' && !any) negative = true
            else if (c in '0'..'9') { v = minOf(v * 10 + (c - '0'), 1_000_000); any = true }
            else if (c > ' ') break
        }
        return if (!any) otherwise else if (negative) -v else v
    }

    internal fun faceOf(st: Style): Int {
        if (st.face < 0) st.face = sized(fonts.face(st.family, st.weight, st.italic), st.size)
        return st.face
    }

    /** `face` in the optical size its text's size calls for beside the reader's, in a few steps so a chapter makes few faces. */
    private fun sized(face: Int, size: Float): Int {
        val r = size / spec.fontSize
        val opsz = when {
            r < 0.7f -> 8f
            r < 0.85f -> 10f
            r <= 1.2f -> return face
            r <= 1.6f -> 18f
            r <= 2.4f -> 28f
            else -> 48f
        }
        return fonts.opticalSize(face, opsz)
    }

    private val REVERSED = dom.names.intern("reversed")

    internal companion object {
        // Where a list marker goes.
        const val OUTSIDE_LEFT = 0
        const val OUTSIDE_RIGHT = 1
        const val INSIDE_LEFT = 2
        const val INSIDE_RIGHT = 3

        /** A floating picture with no width of its own takes at most this share of the line. */
        const val FLOAT_SHARE = 0.5f
        /** How many lines of its block's text a picture among words may be and still be set in the line. */
        const val INLINE_LINES = 1.5f

        /** A picture opening the book's first file this tall a share of the page is the cover. */
        const val COVER_TALL = 0.4f

        /** The least room beside a float worth setting lines in, in px; with less, the text goes below it. */
        const val MIN_BESIDE = 60f

        /** Borders are drawn as plain lines, no thicker than this, in px. */
        const val MOST_BORDER = 3f

        /** The most space under a heading, in em of the reader's size. */
        const val HEADING_GAP = 1.5f
        /** Libri's chapter opening: its top this share of the page down; the lines of space under it; between its number and title, in em. */
        const val OPENING_DOWN = 1f / 6f
        const val OPENING_UNDER = 2f
        const val OPENING_INNER = 0.5f
        /** In Libri's way, the most of the text's width all of a block's indents may take together. */
        const val INDENT_MOST = 0.25f
        /** Verse's widest line is taken this much wider, for the italics and the spaces measured near enough ([verseWidth]). */
        const val VERSE_SLACK = 1.04f
        /** A line of verse is at most this many widths long: turned over once on a phone, where prose runs on for lines. */
        const val VERSE_TURNS = 1.6f
        /** The most characters a block may hold to be asked whether it is verse: a long poem's part, not a whole book's. */
        const val VERSE_CHARS = 40_000
        /** What [verseEms] gives for a block that is not verse. */
        private val NOT_VERSE = FloatArray(0)
        /** The blocks that end a line of verse where they begin and end. */
        private val VERSE_BLOCKS = intArrayOf(Name.P, Name.DIV, Name.BLOCKQUOTE, Name.LI).also { it.sort() }
        /** Libri's opening: none, one may begin, its title being set ([opening]); its title lines at most; a centered title line's letters at most. */
        const val OPEN_NONE = 0
        const val OPEN_MAY = 1
        const val OPEN_IN = 2
        const val OPENING_MOST = 3
        const val TITLE_LINE = 60
        /** Elements set in a line: a number line's words may stand in them. */
        val INLINE_TAGS = intArrayOf(Name.SPAN, Name.A, Name.I, Name.EM, Name.B, Name.STRONG, Name.SMALL, Name.BIG, Name.SUP, Name.SUB, Name.U)
        /** Parts words as a space does when counting them. */
        const val NO_BREAK_SPACE = '\u00A0'
    }
}
