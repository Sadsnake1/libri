package libri.engine.layout

/**
 * Cuts a chapter's strip of rows into pages, with the manners of print: no orphans or widows, a heading kept with what
 * follows, boxes and table rows never cut. Pages that would draw nothing are no pages.
 */
object Pager {
    /** The most of a page a run kept with the next may carry over: more, and it stays where it is. */
    private const val KEPT_MOST = 0.5f

    /** Cuts the rows from row `from` on into pages. A page's end depends only on where it starts. */
    fun paginate(l: ChapterLayout, pageHeight: Float, from: Int = 0) {
        l.pageCount = 0
        if (l.rowCount <= from) return
        var first = from
        l.addPage(from)
        var top = l.rowY[from]
        var i = bandEnd(l, from)
        while (i < l.rowCount) {
            val flags = l.rowFlags[i]
            // A forced break after a page that draws nothing yet is not taken: it would leave that page blank.
            val forced = flags and ChapterLayout.BREAK_BEFORE != 0 && !blank(l, first, i)
            val end = bandEnd(l, i)
            if (forced || bottomOf(l, i, end) > top + pageHeight + 0.01f) {
                var cut = i
                // A row of a table is not cut inside, but at its first row what is kept with it goes over too.
                if (!forced && (flags and ChapterLayout.BAND == 0 || flags and ChapterLayout.BAND_START != 0)) cut = mannerly(l, first, i, pageHeight)
                // A scene break never opens a page: the page break is one already.
                while (cut < l.rowCount && l.rowFlags[cut] and ChapterLayout.SCENE != 0) cut++
                if (cut >= l.rowCount) break
                // A page of nothing but empty lines is no page: it begins at the cut instead.
                if (!forced && cut > first && blank(l, first, cut)) l.pageRow[l.pageCount - 1] = cut
                else l.addPage(cut)
                first = cut
                top = l.rowY[cut]
                i = bandEnd(l, cut)
                continue
            }
            i = end
        }
        if (l.complete) while (l.pageCount > 0 && blank(l, l.pageRow[l.pageCount - 1], l.rowCount)) l.pageCount--
        l.pageRow[l.pageCount] = l.rowCount
    }

    /** Whether rows `from` until `to` draw nothing: no picture or rule, no word, no list's mark. */
    private fun blank(l: ChapterLayout, from: Int, to: Int): Boolean {
        for (r in from until to) {
            if (l.rowFlags[r] and ChapterLayout.BOX != 0) return false
            for (s in l.rowSeg0[r] until l.rowSeg1[r]) if (l.segWord[s] >= 0) return false
        }
        for (m in 0 until l.markCount) if (l.markRow[m] in from until to) return false
        return true
    }

    /** The row after the band that starts at row `i` (the row after `i` itself when it starts none). */
    private fun bandEnd(l: ChapterLayout, i: Int): Int {
        if (l.rowFlags[i] and ChapterLayout.BAND == 0) return i + 1
        var j = i + 1
        while (j < l.rowCount && l.rowFlags[j] and ChapterLayout.BAND != 0 && l.rowFlags[j] and ChapterLayout.BAND_START == 0) j++
        return j
    }

    private fun bottomOf(l: ChapterLayout, i: Int, end: Int): Float {
        var bottom = l.rowY[i] + l.rowHeight[i]
        for (k in i + 1 until end) bottom = maxOf(bottom, l.rowY[k] + l.rowHeight[k])
        return bottom
    }

    /**
     * Moves a cut at row `i` up so no paragraph is left with a single line on either side, and what is kept with the next
     * goes over with it (before a picture or a table's row too); never above the page's second row, nor into a band, nor
     * by a kept run of more than half a page.
     */
    private fun mannerly(l: ChapterLayout, pageFirst: Int, i: Int, pageHeight: Float): Int {
        var cut = i
        val flags = l.rowFlags
        val para = l.rowParagraph
        // A picture or a table's row is not a paragraph's line: no widow or orphan to mind, only what is kept with it.
        if (flags[cut] and ChapterLayout.BOX == 0 && flags[cut] and ChapterLayout.BAND_START == 0) {
            // A widow: the cut would carry only the paragraph's last line over.
            if (flags[cut] and ChapterLayout.LAST != 0 && flags[cut] and ChapterLayout.FIRST == 0 && para[cut - 1] == para[cut]) cut--
            // An orphan: the row above the cut is its paragraph's first line, alone at the foot.
            if (cut - 1 > pageFirst && flags[cut - 1] and ChapterLayout.FIRST != 0 && flags[cut - 1] and ChapterLayout.LAST == 0 && para[cut] == para[cut - 1]) cut--
        }
        // A heading (or anything marked so) goes over with what follows it; a kept run over half a page stays where it is.
        var kept = cut
        while (kept - 1 > pageFirst && flags[kept - 1] and ChapterLayout.KEEP_WITH_NEXT != 0) kept--
        // A kept run that reaches the page's first row is the whole page: it stays where it is. So does a kept row that
        // is the last of its paragraph's several lines: carried, it would open the page alone.
        val wholePage = kept - 1 == pageFirst && flags[pageFirst] and ChapterLayout.KEEP_WITH_NEXT != 0
        val alone = kept < cut && flags[kept] and ChapterLayout.LAST != 0 && flags[kept] and ChapterLayout.FIRST == 0 && para[kept - 1] == para[kept]
        if (!wholePage && !alone && l.rowY[cut] - l.rowY[kept] <= pageHeight * KEPT_MOST) cut = kept
        if (cut > pageFirst && flags[cut] and ChapterLayout.BAND != 0 && flags[cut] and ChapterLayout.BAND_START == 0) return i
        return if (cut > pageFirst) cut else i
    }
}
