package libri.engine.layout

import libri.engine.css.Key
import libri.engine.css.Style
import libri.engine.css.Styler
import libri.engine.text.FontBook
import libri.engine.util.grown
import libri.engine.xml.Dom
import libri.engine.xml.Name

/**
 * A table, laid out as a browser's automatic table layout does in its plain cases. Each cell is laid out alone at its
 * column's width, then put in its row. A table row is a band a page is never cut inside; a row taller than a page has
 * its cells set one below another instead.
 */
internal class TableLayout(
    private val dom: Dom,
    private val styler: Styler,
    private val fonts: FontBook,
    private val paragraph: Paragraph,
    private val pictures: PictureSizes?,
    private val spec: LayoutSpec,
    /** The chapter's tables measured so far, by node: their narrowest and widest as two floats' bits. */
    private val measures: HashMap<Int, Long>,
    /** How many tables this one stands inside (0 for a table in the chapter itself). */
    private val depth: Int,
    /** What the chapter's links point at, for the notes its cells hide (Layouter's own). */
    private val pointedAt: Lazy<Set<String>>,
) {
    private val measuring = ChapterLayout()
    private val measure = Layouter(dom, styler, fonts, paragraph, pictures, spec, measuring, pointedAt).also { it.measuring = true; it.measures = measures; it.tableDepth = depth + 1 }

    // Lazy: a table met while measuring never needs them.
    private val scratch by lazy(LazyThreadSafetyMode.NONE) { ChapterLayout() }
    private val cells by lazy(LazyThreadSafetyMode.NONE) { Layouter(dom, styler, fonts, paragraph, pictures, spec, scratch, pointedAt).also { it.measures = measures; it.tableDepth = depth + 1; it.least = 1f } }
    private val border = dom.names.intern("border")
    private val cellpadding = dom.names.intern("cellpadding")
    private val align = dom.names.intern("align")

    // The table's cells, in document order: node, style, row, column, spans, and their measures.
    private var count = 0
    private var cellNode = IntArray(16)
    private var cellStyle = arrayOfNulls<Style>(16)
    private var cellRow = IntArray(16)
    private var cellCol = IntArray(16)
    private var colSpan = IntArray(16)
    private var rowSpan = IntArray(16)
    private var cellMin = FloatArray(16)
    private var cellMax = FloatArray(16)
    private val rowStyles = ArrayList<Style>()

    /** Lays out table `table` `width` px wide at (`x`, `top`) into `out` as paragraph `paragraphIndex`; returns its height. */
    fun layout(table: Int, st: Style, x: Float, width: Float, top: Float, out: ChapterLayout, paragraphIndex: Int, breakBefore: Boolean): Float {
        collect(table, st, width)
        if (count == 0) return 0f
        val rows = rowStyles.size
        var cols = 0
        for (i in 0 until count) cols = maxOf(cols, cellCol[i] + colSpan[i])
        if (cols == 0) return 0f
        val lines = (dom.attrText(table, border)?.trim()?.toFloatOrNull() ?: 0f) > 0f
        val padAttr = dom.attrText(table, cellpadding)?.trim()?.toFloatOrNull()
        val min = FloatArray(cols)
        val max = FloatArray(cols)
        columns(table, st, width, padAttr, min, max)
        var sumMin = 0f; var sumMax = 0f
        for (c in 0 until cols) { sumMin += min[c]; sumMax += max[c] }
        val target = if (st.width > 0f) minOf(st.width, width) else minOf(width, sumMax)
        val widths = FloatArray(cols)
        when {
            sumMax <= target -> for (c in 0 until cols) widths[c] = if (sumMax > 0f) max[c] * target / sumMax else target / cols
            sumMin >= target -> for (c in 0 until cols) widths[c] = if (sumMin > 0f) min[c] * target / sumMin else target / cols
            else -> for (c in 0 until cols) widths[c] = min[c] + (max[c] - min[c]) * (target - sumMin) / (sumMax - sumMin)
        }
        val colX = FloatArray(cols + 1)
        for (c in 0 until cols) colX[c + 1] = colX[c] + widths[c]
        val tableWidth = colX[cols]
        val centered = dom.attrText(table, align)?.trim()?.lowercase() == "center"
        val left = when {
            centered -> x + (width - tableWidth) / 2f
            st.direction == Key.RTL -> x + width - tableWidth
            else -> x
        }
        val rtl = st.direction == Key.RTL
        fun cellX(i: Int): Float = if (rtl) left + tableWidth - colX[cellCol[i] + colSpan[i]] else left + colX[cellCol[i]]
        fun cellWidth(i: Int): Float = colX[cellCol[i] + colSpan[i]] - colX[cellCol[i]]

        // Each cell laid out at its width into the scratch layout; then the rows' heights.
        scratch.clear()
        scratch.dom = dom
        val first = IntArray(count)
        val end = IntArray(count)
        val height = FloatArray(count)
        for (i in 0 until count) {
            first[i] = scratch.rowCount
            height[i] = cells.cell(cellNode[i], padded(i, padAttr), cellX(i), cellWidth(i))
            end[i] = scratch.rowCount
        }
        val rowHeight = FloatArray(rows)
        for (i in 0 until count) if (rowSpan[i] == 1) rowHeight[cellRow[i]] = maxOf(rowHeight[cellRow[i]], height[i])
        for (i in 0 until count) if (rowSpan[i] > 1) {
            val last = minOf(rows, cellRow[i] + rowSpan[i]) - 1
            var have = 0f
            for (r in cellRow[i]..last) have += rowHeight[r]
            if (height[i] > have) rowHeight[last] += height[i] - have
        }
        val rowTop = FloatArray(rows + 1)
        for (r in 0 until rows) rowTop[r + 1] = rowTop[r] + rowHeight[r]

        // Bands: a row, joined to the next while a cell spans into it.
        var r = 0
        var cursor = top
        var breakNext = breakBefore
        // Cells in their rows' order let each band look at its own cells only (else quadratic in a long table).
        var sorted = true
        for (i in 1 until count) if (cellRow[i] < cellRow[i - 1]) { sorted = false; break }
        var bandFrom = 0
        while (r < rows) {
            if (sorted) while (bandFrom < count && cellRow[bandFrom] < r) bandFrom++
            val from = if (sorted) bandFrom else 0
            var stop = r + 1
            for (i in from until count) { if (sorted && cellRow[i] >= stop) break; if (cellRow[i] in r until stop) stop = maxOf(stop, minOf(rows, cellRow[i] + rowSpan[i])) }
            var grow = true
            // A span counts only as far as the table's last row.
            while (grow) {
                grow = false
                for (i in from until count) {
                    if (sorted && cellRow[i] >= stop) break
                    if (cellRow[i] in r until stop && minOf(rows, cellRow[i] + rowSpan[i]) > stop) { stop = minOf(rows, cellRow[i] + rowSpan[i]); grow = true }
                }
            }
            var to = count
            if (sorted) { to = from; while (to < count && cellRow[to] < stop) to++ }
            val bandHeight = rowTop[stop] - rowTop[r]
            val dy = cursor - rowTop[r]
            var started = false
            fun flags(): Int {
                var f = ChapterLayout.BAND
                if (!started) { f = f or ChapterLayout.BAND_START; started = true; if (breakNext) { f = f or ChapterLayout.BREAK_BEFORE; breakNext = false } }
                return f
            }
            if (r == 0 && (st.borderTop > 0f || lines)) rule(out, table, left, top, tableWidth, minOf(maxOf(st.borderTop, 1f), MOST), st.borderTopColor, paragraphIndex, flags())
            if (bandHeight > spec.height) {
                // Too tall for a page: the band's cells one below another, at the table's width.
                for (i in from until to) {
                    if (cellRow[i] !in r until stop) continue
                    val brk = if (breakNext) ChapterLayout.BREAK_BEFORE.also { breakNext = false } else 0
                    // Taken as laid out when already at the table's width, or past [DEEP]: else nested tables double the work.
                    if ((cellX(i) == left && cellWidth(i) == tableWidth) || depth >= DEEP) {
                        out.copyRows(scratch, first[i], end[i], cursor, paragraphIndex, STACK_FLAGS, brk)
                        cursor += height[i]
                        continue
                    }
                    measuring.clear()
                    measuring.dom = dom
                    measure.measuring = false // laid out for good, tables inside it too
                    val h = try { measure.cell(cellNode[i], padded(i, padAttr), left, tableWidth) } finally { measure.measuring = true }
                    out.copyRows(measuring, 0, measuring.rowCount, cursor, paragraphIndex, STACK_FLAGS, brk)
                    cursor += h
                }
            } else {
                for (i in from until to) {
                    if (cellRow[i] !in r until stop) continue
                    val cs = cellStyle[i]!!
                    val bx = cellX(i)
                    val bw = cellWidth(i)
                    val by = rowTop[cellRow[i]] + dy
                    val bh = rowTop[minOf(rows, cellRow[i] + rowSpan[i])] - rowTop[cellRow[i]]
                    val background = if (cs.background != 0) cs.background else rowStyles[cellRow[i]].background
                    if (background ushr 24 != 0) rule(out, cellNode[i], bx, by, bw, bh, background, paragraphIndex, flags())
                    val lineTop = sideLine(cs.borderTop, lines)
                    val lineBottom = sideLine(cs.borderBottom, lines)
                    val lineLeft = sideLine(cs.borderLeft, lines)
                    val lineRight = sideLine(cs.borderRight, lines)
                    if (lineTop > 0f) rule(out, cellNode[i], bx, by, bw, minOf(lineTop, MOST), cs.borderTopColor, paragraphIndex, flags())
                    if (lineBottom > 0f) rule(out, cellNode[i], bx, by + bh - minOf(lineBottom, MOST), bw, minOf(lineBottom, MOST), cs.borderBottomColor, paragraphIndex, flags())
                    if (lineLeft > 0f) rule(out, cellNode[i], bx, by, minOf(lineLeft, MOST), bh, cs.borderLeftColor, paragraphIndex, flags())
                    if (lineRight > 0f) rule(out, cellNode[i], bx + bw - minOf(lineRight, MOST), by, minOf(lineRight, MOST), bh, cs.borderRightColor, paragraphIndex, flags())
                    val room = bh - height[i]
                    val shift = when (cs.cellAlign) { Key.TOP -> 0f; Key.BOTTOM -> room; else -> room / 2f }
                    if (end[i] > first[i]) out.copyRows(scratch, first[i], end[i], by + shift, paragraphIndex, KEEP_FLAGS, flags())
                }
                cursor += bandHeight
            }
            r = stop
        }
        // The table's own bottom border; its top went with the first band.
        if (st.borderBottom > 0f || lines) rule(out, lastNode(table), left, cursor - 1f, tableWidth, minOf(maxOf(st.borderBottom, 1f), MOST), st.borderBottomColor, paragraphIndex, ChapterLayout.BAND or ChapterLayout.BAND_START)
        return cursor - top
    }

    /** A cell side's line, in px: its own border, else a px when the table has `border` lines, else none. */
    private fun sideLine(border: Float, lines: Boolean): Float = if (border > 0f) border else if (lines) 1f else 0f

    /** The narrowest and widest table `table` can be, into [least] and [most], from its cells' measures alone. */
    fun measured(table: Int, st: Style, width: Float) {
        least = 0f
        most = 0f
        collect(table, st, width)
        var cols = 0
        for (i in 0 until count) cols = maxOf(cols, cellCol[i] + colSpan[i])
        if (cols == 0) return
        val min = FloatArray(cols)
        val max = FloatArray(cols)
        columns(table, st, width, dom.attrText(table, cellpadding)?.trim()?.toFloatOrNull(), min, max)
        for (c in 0 until cols) { least += min[c]; most += max[c] }
        if (st.width > 0f) most = st.width
    }

    var least = 0f
        private set
    var most = 0f
        private set

    /** Each column's narrowest and widest, from its cells' measures (a spanning cell's shared out), and the book's widths. */
    private fun columns(table: Int, st: Style, width: Float, padAttr: Float?, min: FloatArray, max: FloatArray) {
        val cols = min.size
        val fixed = FloatArray(cols) { -1f }
        columnWidths(table, st, width, fixed)
        for (i in 0 until count) measure(i, padAttr)
        for (pass in 0..1) for (i in 0 until count) {
            val c = cellCol[i]
            val n = colSpan[i]
            if ((n == 1) != (pass == 0)) continue
            val w = cellStyle[i]!!.width
            if (n == 1) {
                min[c] = maxOf(min[c], cellMin[i]); max[c] = maxOf(max[c], cellMax[i])
                if (w > 0f) fixed[c] = maxOf(fixed[c], w)
            } else {
                var sMin = 0f; var sMax = 0f
                for (k in c until c + n) { sMin += min[k]; sMax += max[k] }
                if (cellMin[i] > sMin) for (k in c until c + n) min[k] += (cellMin[i] - sMin) / n
                if (cellMax[i] > sMax) for (k in c until c + n) max[k] += (cellMax[i] - sMax) / n
            }
        }
        for (c in 0 until cols) if (fixed[c] > 0f) { max[c] = maxOf(min[c], fixed[c]) }
        for (c in 0 until cols) max[c] = maxOf(max[c], min[c])
    }

    /** The table's rows and cells, with their grid places (cells skip places a cell above spans into). */
    private fun collect(table: Int, st: Style, width: Float) {
        count = 0
        rowStyles.clear()
        var spans = IntArray(8)
        fun row(tr: Int, parent: Style) {
            val rs = styler.style(dom, tr, parent, width)
            if (rs.display == Key.NONE) return
            val r = rowStyles.size
            rowStyles.add(rs)
            var col = 0
            var c = dom.first[tr]
            while (c != 0) {
                if (dom.isElement(c) && (dom.tag[c] == Name.TD || dom.tag[c] == Name.TH)) {
                    val cs = styler.style(dom, c, rs, width)
                    if (cs.display != Key.NONE) {
                        while (col < spans.size && spans[col] > 0) col++
                        val cspan = number(c, Name.COLSPAN).coerceIn(1, 64)
                        val rspan = number(c, Name.ROWSPAN).coerceIn(1, 64)
                        add(c, cs, r, col, cspan, rspan)
                        spans = spans.grown(col + cspan)
                        for (k in col until col + cspan) spans[k] = maxOf(spans[k], rspan)
                        col += cspan
                    }
                }
                c = dom.next[c]
            }
            for (k in spans.indices) if (spans[k] > 0) spans[k]--
        }
        var c = dom.first[table]
        while (c != 0) {
            if (dom.isElement(c)) {
                val tag = dom.tag[c]
                if (tag == Name.TR) row(c, st)
                else if (tag == Name.TBODY || tag == Name.THEAD || tag == Name.TFOOT) {
                    val gs = styler.style(dom, c, st, width)
                    if (gs.display != Key.NONE) {
                        var tr = dom.first[c]
                        while (tr != 0) { if (dom.isElement(tr) && dom.tag[tr] == Name.TR) row(tr, gs); tr = dom.next[tr] }
                    }
                }
            }
            c = dom.next[c]
        }
    }

    private fun add(node: Int, st: Style, row: Int, col: Int, cspan: Int, rspan: Int) {
        val i = count
        if (i == cellNode.size) {
            val m = i * 2
            cellNode = cellNode.copyOf(m); cellStyle = cellStyle.copyOf(m); cellRow = cellRow.copyOf(m); cellCol = cellCol.copyOf(m)
            colSpan = colSpan.copyOf(m); rowSpan = rowSpan.copyOf(m); cellMin = cellMin.copyOf(m); cellMax = cellMax.copyOf(m)
        }
        cellNode[i] = node; cellStyle[i] = st; cellRow[i] = row; cellCol[i] = col; colSpan[i] = cspan; rowSpan[i] = rspan
        count = i + 1
    }

    /** Widths the table's `<col>` elements give (attribute or style), by column. */
    private fun columnWidths(table: Int, st: Style, width: Float, fixed: FloatArray) {
        var col = 0
        fun one(node: Int, parent: Style) {
            val cs = styler.style(dom, node, parent, width)
            val span = number(node, SPAN).coerceIn(1, 64)
            for (k in 0 until span) { if (col < fixed.size && cs.width > 0f) fixed[col] = cs.width; col++ }
        }
        var c = dom.first[table]
        while (c != 0) {
            if (dom.isElement(c)) {
                if (dom.tag[c] == Name.COL) one(c, st)
                else if (dom.tag[c] == Name.COLGROUP) {
                    var k = dom.first[c]
                    var any = false
                    val gs = styler.style(dom, c, st, width)
                    while (k != 0) { if (dom.isElement(k) && dom.tag[k] == Name.COL) { one(k, gs); any = true }; k = dom.next[k] }
                    if (!any) one(c, st)
                }
            }
            c = dom.next[c]
        }
    }

    private val SPAN = dom.names.intern("span")

    /** A cell's narrowest (widest word or picture) and widest (lines unbroken) widths, from a layout at a great width. */
    private fun measure(i: Int, padAttr: Float?) {
        measuring.clear()
        measuring.dom = dom
        val st = padded(i, padAttr)
        measure.cell(cellNode[i], st, 0f, WIDE)
        var most = measure.nestedMost + st.paddingRight + st.marginRight
        var least = measure.nestedLeast
        val words = paragraph
        for (row in 0 until measuring.rowCount) {
            val reach = if (measuring.rowFlags[row] and ChapterLayout.RTL != 0) WIDE - measuring.rowX[row] + st.paddingLeft + st.marginLeft
                else measuring.rowX[row] + measuring.rowWidth[row] + st.paddingRight + st.marginRight
            most = maxOf(most, reach)
            if (measuring.rowFlags[row] and ChapterLayout.BOX != 0) { least = maxOf(least, minOf(measuring.rowWidth[row], PICTURE_LEAST)); continue }
            for (s in measuring.rowSeg0[row] until measuring.rowSeg1[row]) {
                val word = measuring.segWord[s]
                if (word >= 0) least = maxOf(least, words.width(word, measuring.segSize[s]))
            }
        }
        val sides = st.paddingLeft + st.paddingRight + st.marginLeft + st.marginRight
        cellMax[i] = most
        cellMin[i] = maxOf(least + sides, measure.textLeast)
    }

    /** A cell's style with the table's `cellpadding` when the book sets no padding of its own. */
    private fun padded(i: Int, padAttr: Float?): Style {
        val st = cellStyle[i]!!
        if (padAttr == null || st.paddingLeft != DEFAULT_PADDING || st.paddingTop != DEFAULT_PADDING) return st
        val s = st.child()
        s.display = st.display; s.width = st.width; s.cellAlign = st.cellAlign; s.background = st.background
        s.borderTop = st.borderTop; s.borderRight = st.borderRight; s.borderBottom = st.borderBottom; s.borderLeft = st.borderLeft
        s.paddingTop = padAttr; s.paddingRight = padAttr; s.paddingBottom = padAttr; s.paddingLeft = padAttr
        cellStyle[i] = s
        return s
    }

    private fun rule(out: ChapterLayout, node: Int, x: Float, y: Float, w: Float, h: Float, color: Int, paragraphIndex: Int, flags: Int) {
        val row = out.addRow(y, h, y + h, x, 0f, out.segCount, out.segCount, ChapterLayout.BOX or ChapterLayout.RULE or flags, paragraphIndex, node, w)
        out.rowColor[row] = color
    }

    private fun number(node: Int, name: Int): Int = dom.attrText(node, name)?.trim()?.toIntOrNull() ?: 1

    private fun lastNode(node: Int): Int {
        var n = node
        while (n != 0 && dom.next[n] == 0) n = dom.parent[n]
        return (if (n == 0) dom.size else dom.next[n]) - 1
    }

    private companion object {
        /** From this many tables deep, a band too tall for a page keeps its cells as they were laid out at their columns. */
        const val DEEP = 3

        /** The width a cell is laid out at to learn how wide its text would like to be. */
        const val WIDE = 100_000f

        /** A picture can be shrunk: it asks at most this much of its column. */
        const val PICTURE_LEAST = 80f

        /** What the engine's sheet gives a cell: a book that leaves it so takes the table's cellpadding. */
        const val DEFAULT_PADDING = 1f

        /** Lines no thicker than this, in px. */
        const val MOST = 3f

        /** What a cell's rows keep of their flags in a band: their kind and direction, not their paragraph's ends. */
        const val KEEP_FLAGS = ChapterLayout.BOX or ChapterLayout.RULE or ChapterLayout.HYPHEN or ChapterLayout.RTL or ChapterLayout.BIDI

        /** A cell's rows stacked one below another keep what the pager reads too, so no page is cut inside a nested table's row. */
        const val STACK_FLAGS = KEEP_FLAGS or ChapterLayout.BAND or ChapterLayout.BAND_START or ChapterLayout.FIRST or ChapterLayout.LAST or ChapterLayout.BREAK_BEFORE
    }
}
