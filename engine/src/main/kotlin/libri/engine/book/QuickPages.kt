package libri.engine.book

import libri.engine.layout.ChapterLayout
import libri.engine.layout.HitTest
import libri.engine.layout.Pager
import libri.engine.place.Place
import libri.engine.util.grown
import libri.engine.xml.Dom

/* A Reader's quick pages: the page shown at once, from a part of its chapter laid out alone, before the chapter is laid out in full. */

/**
 * The quick first page, handed over before its chapter is laid out in full: from the paragraph the saved index says it
 * starts in, else at a new book's start by [quickTo]. False when it cannot be made; nothing has been shown then.
 */
internal fun Reader.quick(r: Int, fraction: Double): Boolean {
    val idx = index!!
    if (!idx.complete) return fraction <= 0.0 && quickTo(r, Place(progress.chapterAt(0.0), 0, 0))
    val c = progress.chapterAt(fraction)
    val n = idx.pagesIn(c)
    return n > 0 && quickPage(r, c, Math.round(progress.within(fraction, c) * n).toInt().coerceIn(0, n - 1))
}

/**
 * Page `p` of chapter `c`, a chapter not laid out yet, handed over from the paragraph the complete index says it starts
 * in. False when it cannot be made; nothing has been shown then.
 */
internal fun Reader.quickPage(r: Int, c: Int, p: Int): Boolean {
    if (r != request.get() || layouts[c] != null || c in unreadable) return false
    val idx = index!!
    val n = idx.pagesIn(c)
    if (p !in 0 until n) return false
    val s = spec!!
    val l = scratch
    val paragraph = idx.paragraphOf(c, p)
    val skip = idx.rowsBefore(c, p)
    // The rows before the page (a guessed height) plus a page and a half; when short, once more three times as far. A line
    // to land on in this chapter may need the page after too: a page further.
    var reach = s.height * (if (landing?.chapter == c) 2.5f else 1.5f) + skip * s.fontSize * 1.6f
    var first = -1
    var end = -1
    for (attempt in 0 until 2) {
        if (!laysOut(c) { live!!.layout(c, s, l, paragraph, reach, tree = it) }) return false
        first = rowOfParagraph(l, paragraph, skip)
        end = if (p + 1 < n) rowOfParagraph(l, idx.paragraphOf(c, p + 1), idx.rowsBefore(c, p + 1)) else if (l.complete) l.rowCount else -1
        if ((first >= 0 && end > first) || l.complete) break
        reach *= 3f
    }
    if (first < 0 || first >= l.rowCount || end <= first) return false
    l.pageRow = l.pageRow.grown(3)
    l.pageRow[0] = first
    l.pageRow[1] = end
    l.pageCount = 1
    // Scrolled text standing at a line below the page's top shows the next page's lines too: handed with it when laid out.
    val line = landingTop(l, c, 0)
    if (line > 0f && p + 1 < n) {
        val next = if (p + 2 < n) rowOfParagraph(l, idx.paragraphOf(c, p + 2), idx.rowsBefore(c, p + 2)) else if (l.complete) l.rowCount else -1
        if (next > end) { l.pageRow[2] = next; l.pageCount = 2 }
    }
    val current = build(l, c, p, 0)
    val after = if (l.pageCount == 2) build(l, c, p + 1, 1) else null
    hand(r, null, current, after, p > 0 || linearBeyond(c, -1), true, line)
    chapter = c
    page = p
    return true
}

/** The quick page of place `at`: from its chapter's start when the text before it is short ([quickTo]), else from its own paragraph ([quickAt]). */
internal fun Reader.quickPlace(r: Int, at: Place): Boolean = if (shortBefore(at)) quickTo(r, at) else quickAt(r, at)

/** Whether the text of `at`'s chapter before `at` is short enough to lay out at an opening ([QUICK_EXACT_CHARS]). */
internal fun Reader.shortBefore(at: Place): Boolean {
    val c = at.chapter.coerceIn(0, book.chapterCount - 1)
    val dom = treeOrNull(c) ?: return true
    // Its own text node, or the next one after an element.
    var n = at.node
    while (n in 1 until dom.size && !dom.isText(n)) n++
    if (n <= 0 || n >= dom.size) return true
    return dom.a0[n] + at.offset <= QUICK_EXACT_CHARS
}

/**
 * The quick first page at a saved place deep in a chapter with no saved index: laid out from the place's paragraph, its
 * number in the chapter a guess by its chars. False when it cannot be made; nothing has been shown then.
 */
internal fun Reader.quickAt(r: Int, at: Place): Boolean {
    val c = at.chapter.coerceIn(0, book.chapterCount - 1)
    if (r != request.get() || layouts[c] != null || c in unreadable) return false
    val s = spec!!
    val l = scratch
    var first = 0
    // A place deep in a long paragraph is tried once more, from where its line turned out to be.
    var reach = s.height * QUICK_PAGES
    for (attempt in 0 until 2) {
        if (!laysOut(c) { live!!.layout(c, s, l, stopAtHeight = reach, startNode = at.node, tree = it) } || l.rowCount == 0) return false
        first = HitTest.rowOf(l, at)
        // A page starts at a band's first row, never inside a table's row.
        while (first > 0 && l.rowFlags[first] and ChapterLayout.BAND != 0 && l.rowFlags[first] and ChapterLayout.BAND_START == 0) first--
        Pager.paginate(l, s.height, first)
        if (l.pageCount >= 2 || l.complete) break
        if (attempt == 1) return false
        reach = l.rowY[first] + s.height * QUICK_PAGES
    }
    if (l.pageCount == 0) return false
    val opening = first == 0 && l.rowParagraph[0] == 0
    val p = if (opening) 0 else guessPage(l, c)
    val current = build(l, c, p, 0, alone = !opening)
    val after = if (l.pageCount >= 3 || (l.complete && l.pageCount >= 2)) build(l, c, p + 1, 1, alone = !opening) else null
    hand(r, null, current, after, p > 0 || linearBeyond(c, -1), l.pageCount > 1 || !l.complete || linearBeyond(c, 1), landingTop(l, c, 0))
    chapter = c
    page = p
    adopt(c)
    return true
}

/**
 * The quick page of a jump to a chapter not laid out yet, laid out from its start until two pages past `at`. False
 * when it cannot be made; nothing has been shown then.
 */
internal fun Reader.quickTo(r: Int, at: Place): Boolean {
    val c = at.chapter.coerceIn(0, book.chapterCount - 1)
    if (r != request.get() || layouts[c] != null || c in unreadable) return false
    val s = spec!!
    val l = scratch
    var p = 0
    var reach = s.height * 2
    var node = at.node
    for (attempt in 0 until 2) {
        if (!laysOut(c) { live!!.layout(c, s, l, 0, reach, stopNode = node, tree = it) } || l.rowCount == 0) return false
        val row = HitTest.rowOf(l, at)
        p = l.pageOfRow(row)
        if (p + 1 < l.pageCount || l.complete) break
        if (attempt == 1) return false
        reach = l.rowY[row] + s.height * 2
        node = -1
    }
    if (l.pageCount == 0) return false
    val current = build(l, c, p)
    val before = if (p > 0) build(l, c, p - 1) else null
    val after = if (p + 2 < l.pageCount || (l.complete && p + 1 < l.pageCount)) build(l, c, p + 1) else null
    hand(r, before, current, after, p > 0 || linearBeyond(c, -1), p + 1 < l.pageCount || !l.complete || linearBeyond(c, 1), landingTop(l, c, p))
    chapter = c
    page = p
    adopt(c)
    return true
}

/** How far down page `k` of `l` (chapter `c`) the opening's line to land on begins, in px; -1 when none is wanted or it is not there. */
internal fun Reader.landingTop(l: ChapterLayout, c: Int, k: Int): Float {
    val at = landing ?: return -1f
    if (at.chapter != c || k !in 0 until l.pageCount) return -1f
    return HitTest.rowTopOn(l, k, at) ?: -1f
}

/** Lays out part of chapter `c` for a quick page, `layout` given its tree; false when the chapter is damaged. */
private inline fun Reader.laysOut(c: Int, layout: (Dom) -> Unit): Boolean {
    val dom = treeOrNull(c) ?: return false
    try {
        layout(dom)
    } catch (e: Throwable) {
        passOverDamaged(e)
        return false
    }
    return true
}

/** How far into its chapter's file a place is, 0 to 1, by its chars: a page's place while its chapter's pages are not known. */
internal fun charsWithin(dom: Dom?, at: Place): Double {
    if (dom == null || dom.charCount <= 0) return 0.0
    var n = at.node.coerceIn(0, dom.size)
    while (n < dom.size && !dom.isText(n)) n++
    val pos = if (n >= dom.size) dom.charCount else dom.a0[n] + (if (n == at.node) at.offset else 0)
    return (pos.toDouble() / dom.charCount).coerceIn(0.0, 1.0)
}

/** A guess at the number in its chapter of page 0 of `l`, a part laid out from inside it: how many such pages the chars before fill. */
private fun guessPage(l: ChapterLayout, chapter: Int): Int {
    val start = charsWithin(l.dom, HitTest.firstPlace(l, chapter, 0))
    val end = if (l.pageCount > 1) charsWithin(l.dom, HitTest.firstPlace(l, chapter, 1)) else 1.0
    return if (end <= start) 0 else (start / (end - start)).toInt().coerceAtLeast(0)
}

/** The row `skip` rows into a paragraph, or -1 when the layout does not reach it; may be the row just past the last, as a page's end. */
private fun rowOfParagraph(l: ChapterLayout, paragraph: Int, skip: Int): Int {
    for (row in 0 until l.rowCount) {
        if (l.rowParagraph[row] == paragraph) return if (row + skip <= l.rowCount) row + skip else -1
        if (l.rowParagraph[row] > paragraph) return -1
    }
    return -1
}

/** How many page heights a quick page at a saved place lays out from its paragraph. */
private const val QUICK_PAGES = 3f
/** The most chars before a saved place that an opening lays out from the chapter's start (about 25 pages, within the 250 ms budget). */
private const val QUICK_EXACT_CHARS = 40_000
