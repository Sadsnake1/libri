package libri.engine.layout

import libri.engine.place.Place
import libri.engine.text.BreakFinder
import libri.engine.text.WordCache
import libri.engine.util.FloatList
import libri.engine.xml.Name

/**
 * Between points on a page (px from its text area's top left) and places in the book, both ways. Words sit where
 * [libri.engine.render.PageBuilder] draws them: the two must stay in step. Reading thread only.
 */
object HitTest {
    /** The place under (x, y) on page `page`: the char edge nearest the point; on a picture or a rule, that element's start. */
    fun placeAt(l: ChapterLayout, words: WordCache, chapter: Int, page: Int, x: Float, y: Float): Place {
        val row = rowAt(l, page, x, y)
        if (row < 0) return Place(chapter, 0, 0)
        if (l.rowFlags[row] and ChapterLayout.BOX != 0) return Place(chapter, l.rowNode[row], 0)
        if (l.rowFlags[row] and ChapterLayout.BIDI != 0) return placeInBidiRow(l, words, chapter, row, x)
        val stretch = l.rowStretch[row]
        var left = l.rowX[row]
        var before = -1 // the last segment with chars left of the point
        var beforeRight = left
        for (s in l.rowSeg0[row] until l.rowSeg1[row]) {
            val w = width(l, words, s)
            if (l.segTo[s] > l.segFrom[s]) {
                if (x < left + w) {
                    // In the space before this word: the nearer of the two words' edges.
                    if (before >= 0 && x < left) {
                        return if (x - beforeRight < left - x) Place(chapter, l.segNode[before], l.segTo[before]) else Place(chapter, l.segNode[s], l.segFrom[s])
                    }
                    return Place(chapter, l.segNode[s], l.segFrom[s] + caret(l, words, s, w, x - left))
                }
                before = s
                beforeRight = left + w
            }
            left += w
            if (l.segSpace[s] > 0f) left += l.segSpace[s] + stretch
        }
        if (before < 0) return Place(chapter, l.rowNode[row], 0)
        return Place(chapter, l.segNode[before], l.segTo[before])
    }

    /**
     * The word around a place (the char there, else the one before), or null: letters, digits and marks of any script, a
     * hyphen or apostrophe between letters joining them ("într-o", "don't"); never past a space, a break or its paragraph.
     */
    fun wordAt(l: ChapterLayout, place: Place): Pair<Place, Place>? {
        val dom = l.dom ?: return null
        val s = segmentOf(l, place)
        if (s < 0) return null
        val k = place.offset - l.segFrom[s]
        val cursor = Cursor(l, dom.chars, dom.a0)
        if (!(cursor.at(s, k) && cursor.isWord())) {
            // The char before, in this segment or the one it runs on from.
            val placed = if (k > 0) cursor.at(s, k - 1) else cursor.at(s, 0) && cursor.back()
            if (!placed || !cursor.isWord()) return null
        }
        val start = cursor.copy()
        while (true) {
            val probe = start.copy()
            if (!probe.back()) break
            if (probe.isWord()) { start.set(probe); continue }
            if (!probe.isJoiner()) break
            if (!probe.back() || !probe.isWord()) break
            start.set(probe)
        }
        val end = cursor.copy()
        while (true) {
            val probe = end.copy()
            if (!probe.forward()) break
            if (probe.isWord()) { end.set(probe); continue }
            if (!probe.isJoiner()) break
            if (!probe.forward() || !probe.isWord()) break
            end.set(probe)
        }
        val last = l.segFrom[end.s] + end.k + (if (end.isHighSurrogate()) 2 else 1)
        return Place(place.chapter, l.segNode[start.s], l.segFrom[start.s] + start.k) to Place(place.chapter, l.segNode[end.s], last)
    }

    /**
     * Adds to `into` the rectangles covering the text from `from` to `to` (not included) on page `page`, one per row.
     * `underLetters`: each ends just under its row's letters, not at the row's foot, which stands far off in wide-set lines.
     */
    fun rects(l: ChapterLayout, words: WordCache, page: Int, from: Place, to: Place, into: FloatList, underLetters: Boolean = false) {
        if (page < 0 || page >= l.pageCount || from >= to) return
        val first = l.pageRow[page]
        val pageTop = l.rowY[first]
        for (row in first until l.pageRow[page + 1]) {
            if (l.rowFlags[row] and ChapterLayout.BOX != 0) continue
            val stretch = l.rowStretch[row]
            var left = l.rowX[row]
            var lo = Float.NaN
            var hi = 0f
            // A selection starting at a word's end covers the space after it (and one ending at a word's start, before it).
            var spaceFrom = Float.NaN
            val xs = placed(l, words, row)
            for (s in l.rowSeg0[row] until l.rowSeg1[row]) {
                val w = width(l, words, s)
                val n = l.segTo[s] - l.segFrom[s]
                val at = if (xs != null) l.rowX[row] + xs[s - l.rowSeg0[row]] else left
                if (n > 0) {
                    val a = charsBefore(l, s, from)
                    val b = charsBefore(l, s, to)
                    if (a < b) {
                        var x0 = at + (if (a == 0 && !isRtl(l, words, s)) 0f else edgeOf(l, words, s, w, a))
                        val x1 = at + edgeOf(l, words, s, w, b)
                        if (!spaceFrom.isNaN()) { x0 = minOf(x0, spaceFrom); spaceFrom = Float.NaN }
                        if (lo.isNaN()) { lo = minOf(x0, x1); hi = maxOf(x0, x1) } else { lo = minOf(lo, x0, x1); hi = maxOf(hi, x0, x1) }
                    } else if (xs == null && !lo.isNaN() && l.segNode[s] == to.node && l.segFrom[s] == to.offset) {
                        hi = maxOf(hi, at)
                    } else if (xs == null && l.segNode[s] == from.node && l.segTo[s] == from.offset && l.segSpace[s] > 0f) {
                        spaceFrom = at + w
                    }
                }
                left += w
                if (l.segSpace[s] > 0f) left += l.segSpace[s] + stretch
            }
            if (lo.isNaN()) continue
            val top = l.rowY[row] - pageTop
            var foot = l.rowHeight[row]
            if (underLetters) {
                var size = 0f
                for (s in l.rowSeg0[row] until l.rowSeg1[row]) size = maxOf(size, l.segSize[s])
                if (size > 0f) foot = minOf(foot, l.rowBase[row] - l.rowY[row] + size * UNDER)
            }
            into.add(lo); into.add(top); into.add(hi); into.add(top + foot)
        }
    }

    /**
     * Where the text before `at` ends on page `page` and that from it on begins: across at `x`, in the row from `top` to `foot`,
     * which meets its neighbors halfway; what comes after stands to the row's right (`left`: its left) and under `foot`. Null
     * when `at` stands after the page: all of it is before. A page after `at` has it all still to come: a row of no height at
     * its top.
     */
    class Edge(@JvmField val x: Float, @JvmField val top: Float, @JvmField val foot: Float, @JvmField val left: Boolean)

    fun edge(l: ChapterLayout, words: WordCache, chapter: Int, page: Int, at: Place): Edge? {
        if (page < 0 || page >= l.pageCount) return null
        val first = l.pageRow[page]
        val end = l.pageRow[page + 1]
        if (at <= firstPlace(l, chapter, page)) return Edge(0f, 0f, 0f, false)
        if (at.chapter > chapter) return null
        val row = rowOf(l, at)
        if (row >= end) return null
        val pageTop = l.rowY[first]
        // Between a row and the one under it; a table's cells side by side are no rows under one another.
        fun under(r: Int): Float {
            var n = r + 1
            val foot = l.rowY[r] + l.rowHeight[r]
            while (n < end && l.rowY[n] < l.rowY[r] + l.rowHeight[r] / 2) n++
            return (if (n < end) (foot + l.rowY[n]) / 2 else foot) - pageTop
        }
        val top = if (row == first) 0f else under(row - 1).coerceAtMost(l.rowY[row] - pageTop + l.rowHeight[row] / 2)
        val before = FloatList(4)
        rects(l, words, page, startOf(l, chapter, row), at, before)
        if (before.size == 0) return Edge(0f, top, top, false)
        val left = l.rowFlags[row] and ChapterLayout.RTL != 0
        return Edge(before.data[if (left) 0 else 2], top, under(row), left)
    }

    /** How far under the letters' line a line under them stands, in their size: clear of a g's tail. */
    private const val UNDER = 0.36f

    /** The text from `from` to `to` (not included) as the page shows it: white space folded, line breaks kept, no soft hyphens. */
    fun text(l: ChapterLayout, from: Place, to: Place): String {
        val dom = l.dom ?: return ""
        if (from >= to) return ""
        val out = StringBuilder()
        var s = firstSegmentOf(l, from.node)
        var row = if (s < l.segCount) rowOfSegment(l, s) else l.rowCount
        var gap = 0.toChar()
        // Started at a word's end: the space after it is the first char, as in [rects] (and the space before an end, below).
        var leading = false
        while (s < l.segCount) {
            if (l.segNode[s] > to.node || (l.segNode[s] == to.node && l.segFrom[s] >= to.offset)) break
            val a = charsBefore(l, s, from)
            val b = charsBefore(l, s, to)
            if (a >= b && l.segNode[s] == from.node && l.segTo[s] == from.offset) leading = true
            if (a < b) {
                if (gap != 0.toChar() && (out.isNotEmpty() || (leading && gap == ' '))) out.append(gap)
                gap = 0.toChar()
                val base = dom.a0[l.segNode[s]] + l.segFrom[s]
                for (i in base + a until base + b) if (dom.chars[i] != SOFT_HYPHEN) out.append(dom.chars[i])
            }
            // What stands between this word and the next.
            while (row < l.rowCount && l.rowSeg1[row] <= s) row++
            var nextRow = row
            while (nextRow < l.rowCount && l.rowSeg1[nextRow] <= s + 1) nextRow++
            val between = when {
                l.segBreak[s].toInt() == BreakFinder.MUST -> '\n'
                s + 1 < l.segCount && nextRow < l.rowCount && l.rowParagraph[nextRow] != l.rowParagraph[row] -> '\n'
                l.segSpace[s] > 0f -> ' '
                else -> 0.toChar()
            }
            if (between == '\n' || (between == ' ' && gap == 0.toChar())) gap = between
            s++
        }
        if (out.isNotEmpty() && gap == ' ' && s < l.segCount && l.segNode[s] == to.node && l.segFrom[s] == to.offset) out.append(' ')
        return out.toString()
    }

    /** Page `page`'s text for a screen reader: a piece per paragraph in reading order, a picture's alt text a piece of its own. */
    fun pieces(l: ChapterLayout, chapter: Int, page: Int): List<TextPiece> {
        val out = ArrayList<TextPiece>()
        if (page < 0 || page >= l.pageCount) return out
        val first = l.pageRow[page]
        val end = l.pageRow[page + 1]
        val pageTop = l.rowY[first]
        var r = first
        while (r < end) {
            if (l.rowFlags[r] and ChapterLayout.BOX != 0) {
                if (l.rowFlags[r] and ChapterLayout.RULE == 0) {
                    val alt = l.dom?.attrText(l.rowNode[r], Name.ALT)?.trim() ?: ""
                    out += TextPiece(alt, l.rowY[r] - pageTop, l.rowY[r] + l.rowHeight[r] - pageTop, true)
                }
                r++
                continue
            }
            var last = r
            while (last + 1 < end && l.rowParagraph[last + 1] == l.rowParagraph[r] && l.rowFlags[last + 1] and ChapterLayout.BOX == 0) last++
            var s0 = -1
            var s1 = -1
            for (row in r..last) {
                for (s in l.rowSeg0[row] until l.rowSeg1[row]) {
                    if (l.segTo[s] <= l.segFrom[s]) continue
                    if (s0 < 0) s0 = s
                    s1 = s
                }
            }
            if (s0 >= 0) {
                val words = text(l, Place(chapter, l.segNode[s0], l.segFrom[s0]), Place(chapter, l.segNode[s1], l.segTo[s1])).trim()
                if (words.isNotEmpty()) out += TextPiece(words, l.rowY[r] - pageTop, l.rowY[last] + l.rowHeight[last] - pageTop, false)
            }
            r = last + 1
        }
        return out
    }

    /** No piece of the page is near the point ([pieceAt]). */
    const val NONE = Int.MIN_VALUE

    /** The piece `wanted` takes nearest (x, y) within `reach` px: a segment, or a box row as -1 - row; [NONE] when none. */
    fun pieceAt(l: ChapterLayout, words: WordCache, page: Int, x: Float, y: Float, reach: Float, wanted: (Int) -> Boolean): Int {
        if (page < 0 || page >= l.pageCount) return NONE
        val first = l.pageRow[page]
        val pageTop = l.rowY[first]
        var best = NONE
        var bestDistance = Float.MAX_VALUE
        for (row in first until l.pageRow[page + 1]) {
            val top = l.rowY[row] - pageTop
            val dy = distance(y, top, top + l.rowHeight[row])
            if (dy > reach) continue
            if (l.rowFlags[row] and ChapterLayout.BOX != 0) {
                val d = maxOf(dy, distance(x, l.rowX[row], l.rowX[row] + l.rowWidth[row]))
                if (d <= reach && d < bestDistance && wanted(l.rowNode[row])) { best = -1 - row; bestDistance = d }
                continue
            }
            eachPlaced(l, words, row) { s, at, w ->
                if (w > 0f) {
                    val d = maxOf(dy, distance(x, at, at + w))
                    if (d <= reach && d < bestDistance && wanted(l.segNode[s])) { best = s; bestDistance = d }
                }
            }
        }
        return best
    }

    /** The rectangles of a page's pieces that `wanted` takes (its links), four numbers each in the page's px, in reading order. */
    fun rectsOf(l: ChapterLayout, words: WordCache, page: Int, wanted: (Int) -> Boolean): FloatArray {
        if (page < 0 || page >= l.pageCount) return EMPTY
        var out = EMPTY
        var n = 0
        fun add(a: Float, b: Float, c: Float, d: Float) {
            if (n + 4 > out.size) out = out.copyOf(maxOf(16, out.size * 2))
            out[n] = a; out[n + 1] = b; out[n + 2] = c; out[n + 3] = d; n += 4
        }
        val first = l.pageRow[page]
        val pageTop = l.rowY[first]
        for (row in first until l.pageRow[page + 1]) {
            val top = l.rowY[row] - pageTop
            val bottom = top + l.rowHeight[row]
            if (l.rowFlags[row] and ChapterLayout.BOX != 0) {
                if (wanted(l.rowNode[row])) add(l.rowX[row], top, l.rowX[row] + l.rowWidth[row], bottom)
                continue
            }
            eachPlaced(l, words, row) { s, at, w -> if (w > 0f && wanted(l.segNode[s])) add(at, top, at + w, bottom) }
        }
        return if (n == 0) EMPTY else out.copyOf(n)
    }

    private val EMPTY = FloatArray(0)

    /** The row holding a place; a place in nothing drawn belongs to the row that follows it. */
    fun rowOf(l: ChapterLayout, place: Place): Int {
        // Rows and nodes are both in the book's order: the last row that starts at or before the place.
        var best = 0
        for (row in 0 until l.rowCount) {
            val node: Int
            val from: Int
            val s = l.rowSeg0[row]
            if (l.rowFlags[row] and ChapterLayout.BOX != 0 || s >= l.rowSeg1[row]) { node = l.rowNode[row]; from = 0 } else { node = l.segNode[s]; from = l.segFrom[s] }
            if (node < place.node || (node == place.node && from <= place.offset)) best = row else break
        }
        if (best + 1 < l.rowCount && pastEnd(l, best, place)) best++
        return best
    }

    private fun pastEnd(l: ChapterLayout, row: Int, place: Place): Boolean {
        val s1 = l.rowSeg1[row]
        if (l.rowFlags[row] and ChapterLayout.BOX != 0 || l.rowSeg0[row] >= s1) return place.node > l.rowNode[row]
        val node = l.segNode[s1 - 1]
        return place.node > node || (place.node == node && place.offset > l.segTo[s1 - 1])
    }

    /**
     * Where the first row of page `page` seen at `y` px down from its first row's top begins: scrolled text's place. A
     * row counts while half of it or more is still seen below `y`, so a reopening that puts this row at the top moves
     * the text at most half a row (a row with a sliver seen counted once, and came back whole: a row lower). The page's
     * first place at 0.
     */
    fun placeFrom(l: ChapterLayout, chapter: Int, page: Int, y: Float): Place {
        val first = l.pageRow[page]
        val end = l.pageRow[page + 1]
        val top = l.rowY[first]
        var row = first
        while (row + 1 < end && l.rowY[row] - top + l.rowHeight[row] / 2 < y) row++
        return startOf(l, chapter, row)
    }

    /** How far down page `page` (from its first row's top) the row holding `place` begins; null when it is not on the page. */
    fun rowTopOn(l: ChapterLayout, page: Int, place: Place): Float? {
        val row = rowOf(l, place)
        val first = l.pageRow[page]
        if (row < first || row >= l.pageRow[page + 1]) return null
        return l.rowY[row] - l.rowY[first]
    }

    /** The first place on a page: what is saved as "where the reader is". */
    fun firstPlace(l: ChapterLayout, chapter: Int, page: Int): Place = startOf(l, chapter, l.pageRow[page])

    private fun startOf(l: ChapterLayout, chapter: Int, row: Int): Place {
        val s = l.rowSeg0[row]
        if (l.rowFlags[row] and ChapterLayout.BOX != 0 || s >= l.rowSeg1[row]) return Place(chapter, l.rowNode[row], 0)
        return Place(chapter, l.segNode[s], l.segFrom[s])
    }

    // ---- inside ----

    private const val SOFT_HYPHEN = '­'

    /** How much farther a rule counts than the words beside it, when a point is on both. */
    private const val RULE_FARTHER = 10_000f

    /** Calls `each` with each segment of row `row`, the x it stands at on the page and its width, in px. */
    private inline fun eachPlaced(l: ChapterLayout, words: WordCache, row: Int, each: (s: Int, at: Float, w: Float) -> Unit) {
        val stretch = l.rowStretch[row]
        var left = l.rowX[row]
        val xs = placed(l, words, row)
        for (s in l.rowSeg0[row] until l.rowSeg1[row]) {
            val w = width(l, words, s)
            each(s, if (xs != null) l.rowX[row] + xs[s - l.rowSeg0[row]] else left, w)
            left += w
            if (l.segSpace[s] > 0f) left += l.segSpace[s] + stretch
        }
    }

    /** Where the words of a bidi row stand ([Bidi.positions]), or null for a plain row. */
    private fun placed(l: ChapterLayout, words: WordCache, row: Int): FloatArray? =
        if (l.rowFlags[row] and ChapterLayout.BIDI == 0) null else Bidi.positions(l, words, row, FloatArray(l.rowSeg1[row] - l.rowSeg0[row]))

    private fun isRtl(l: ChapterLayout, words: WordCache, s: Int): Boolean = l.segWord[s] >= 0 && words.rtl[l.segWord[s]].toInt() == 1

    /** [edge], seen from the word's left: in a word shaped right to left its first char stands at its right. */
    private fun edgeOf(l: ChapterLayout, words: WordCache, s: Int, w: Float, k: Int): Float = if (isRtl(l, words, s)) w - edge(l, words, s, w, k) else edge(l, words, s, w, k)

    /** The place under x in a bidi row: in the word under it, else the nearest word's nearer end. */
    private fun placeInBidiRow(l: ChapterLayout, words: WordCache, chapter: Int, row: Int, x: Float): Place {
        val s0 = l.rowSeg0[row]
        val xs = placed(l, words, row)!!
        var best = -1
        var bestDistance = Float.MAX_VALUE
        for (s in s0 until l.rowSeg1[row]) {
            if (l.segTo[s] <= l.segFrom[s]) continue
            val left = l.rowX[row] + xs[s - s0]
            val d = distance(x, left, left + width(l, words, s))
            if (d < bestDistance) { best = s; bestDistance = d }
        }
        if (best < 0) return Place(chapter, l.rowNode[row], 0)
        val w = width(l, words, best)
        var dx = x - (l.rowX[row] + xs[best - s0])
        if (isRtl(l, words, best)) dx = w - dx
        return Place(chapter, l.segNode[best], l.segFrom[best] + caret(l, words, best, w, dx))
    }

    private fun width(l: ChapterLayout, words: WordCache, s: Int): Float = Bidi.width(l, words, s)

    /**
     * How far the edge before char `k` of segment `s` stands from the word's left, in px of its drawn width `w`; chars
     * with no advance of their own share the one before evenly.
     */
    private fun edge(l: ChapterLayout, words: WordCache, s: Int, w: Float, k: Int): Float {
        val n = l.segTo[s] - l.segFrom[s]
        val word = l.segWord[s]
        if (n <= 0 || k <= 0) return 0f
        val count = if (word >= 0) words.c0[word + 1] - words.c0[word] else 0
        if (count < n) return if (k >= n) w else w * k / n
        val c0 = words.c0[word]
        val upTo = minOf(k, n)
        var total = 0f
        for (i in 0 until count) total += words.charAdvance[c0 + i]
        if (total <= 0f) return w * upTo / count
        var x = 0f
        var i = 0
        while (i < count) {
            var j = i + 1
            while (j < count && words.charAdvance[c0 + j] == 0f) j++
            val a = words.charAdvance[c0 + i]
            if (upTo < j) return (x + a * (upTo - i) / (j - i)) / total * w
            x += a
            i = j
        }
        return w
    }

    /** The char edge nearest `dx` px into segment `s`, from 0 to its length. */
    private fun caret(l: ChapterLayout, words: WordCache, s: Int, w: Float, dx: Float): Int {
        val n = l.segTo[s] - l.segFrom[s]
        if (dx <= 0f) return 0
        if (dx >= w) return n
        var before = 0f
        for (k in 1..n) {
            val e = edge(l, words, s, w, k)
            if (dx < e) return if (dx - before < e - dx) k - 1 else k
            before = e
        }
        return n
    }

    /** The row nearest (x, y) on a page: nearest in height, then across; -1 for an empty page. */
    private fun rowAt(l: ChapterLayout, page: Int, x: Float, y: Float): Int {
        if (page < 0 || page >= l.pageCount) return -1
        val first = l.pageRow[page]
        val end = l.pageRow[page + 1]
        if (first >= end) return -1
        val pageTop = l.rowY[first]
        var best = first
        var bestDistance = Float.MAX_VALUE
        var bestAcross = Float.MAX_VALUE
        for (row in first until end) {
            val top = l.rowY[row] - pageTop
            val d = distance(y, top, top + l.rowHeight[row])
            if (d > bestDistance) continue
            val across = distance(x, l.rowX[row], l.rowX[row] + l.rowWidth[row])
            // A rule is chosen only when nothing else is there.
            val rule = l.rowFlags[row] and ChapterLayout.RULE != 0
            val a = if (rule) across + RULE_FARTHER else across
            if (d < bestDistance || a < bestAcross) { best = row; bestDistance = d; bestAcross = a }
        }
        return best
    }

    private fun distance(v: Float, from: Float, to: Float): Float = if (v < from) from - v else if (v > to) v - to else 0f

    /** How many chars of segment `s` lie before place `at`. */
    private fun charsBefore(l: ChapterLayout, s: Int, at: Place): Int {
        val node = l.segNode[s]
        val n = l.segTo[s] - l.segFrom[s]
        return when {
            node < at.node -> n
            node > at.node -> 0
            else -> (at.offset - l.segFrom[s]).coerceIn(0, n)
        }
    }

    /** The first segment whose node is `node` or later; segCount when none is. */
    private fun firstSegmentOf(l: ChapterLayout, node: Int): Int {
        var lo = 0
        var hi = l.segCount
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (l.segNode[mid] < node) lo = mid + 1 else hi = mid
        }
        return lo
    }

    /** The segment holding a place's char (one that starts at it wins over one that ends at it), or -1. */
    private fun segmentOf(l: ChapterLayout, place: Place): Int {
        var s = firstSegmentOf(l, place.node)
        var ending = -1
        while (s < l.segCount && l.segNode[s] == place.node) {
            if (l.segTo[s] > l.segFrom[s]) {
                if (place.offset >= l.segFrom[s] && place.offset < l.segTo[s]) return s
                if (place.offset == l.segTo[s]) ending = s
                if (l.segFrom[s] > place.offset) break
            }
            s++
        }
        return ending
    }

    private fun rowOfSegment(l: ChapterLayout, s: Int): Int {
        var lo = 0
        var hi = l.rowCount - 1
        while (lo < hi) {
            val mid = (lo + hi + 1) ushr 1
            if (l.rowSeg0[mid] <= s) lo = mid else hi = mid - 1
        }
        return lo
    }

    /** Char `k` of segment `s`, stepping across segments where the text runs on; stops at a space, a break, a paragraph's end. */
    private class Cursor(private val l: ChapterLayout, private val chars: CharArray, private val a0: IntArray) {
        var s = 0
        var k = 0

        fun copy(): Cursor = Cursor(l, chars, a0).also { it.s = s; it.k = k }
        fun set(other: Cursor) { s = other.s; k = other.k }

        /** Stands on char `k` of segment `s`; false (and does not move) when the segment has no such char. */
        fun at(segment: Int, char: Int): Boolean {
            if (segment < 0 || segment >= l.segCount || char < 0 || char >= length(segment)) return false
            s = segment
            k = char
            return true
        }

        private fun length(segment: Int): Int = l.segTo[segment] - l.segFrom[segment]
        private fun char(segment: Int, char: Int): Char = chars[a0[l.segNode[segment]] + l.segFrom[segment] + char]
        fun char(): Char = char(s, k)

        /** Whether nothing stands between the end of segment `a` and the start of the one after it. */
        private fun runsOn(a: Int): Boolean {
            if (a + 1 >= l.segCount || l.segSpace[a] > 0f || l.segBreak[a].toInt() == BreakFinder.MUST) return false
            return l.rowParagraph[rowOfSegment(l, a)] == l.rowParagraph[rowOfSegment(l, a + 1)]
        }

        fun back(): Boolean {
            if (k > 0) { k--; return true }
            var p = s
            while (true) {
                if (p == 0 || !runsOn(p - 1)) return false
                p--
                if (length(p) > 0) { s = p; k = length(p) - 1; return true }
            }
        }

        fun forward(): Boolean {
            if (k + 1 < length(s)) { k++; return true }
            var p = s
            while (true) {
                if (!runsOn(p)) return false
                p++
                if (length(p) > 0) { s = p; k = 0; return true }
            }
        }

        fun isHighSurrogate(): Boolean = Character.isHighSurrogate(char()) && k + 1 < length(s) && Character.isLowSurrogate(char(s, k + 1))

        /** Whether the char is part of a word: a letter or digit of any script, a mark, a soft hyphen or a joiner of letters. */
        fun isWord(): Boolean {
            val c = char()
            if (c < '\u0080') return c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9'
            if (Character.isHighSurrogate(c) && k + 1 < length(s)) return Character.isLetterOrDigit(Character.toCodePoint(c, char(s, k + 1)))
            if (Character.isLowSurrogate(c) && k > 0) return Character.isLetterOrDigit(Character.toCodePoint(char(s, k - 1), c))
            if (Character.isLetterOrDigit(c)) return true
            val type = Character.getType(c)
            if (type == Character.NON_SPACING_MARK.toInt() || type == Character.COMBINING_SPACING_MARK.toInt() || type == Character.ENCLOSING_MARK.toInt()) return true
            return c == SOFT_HYPHEN || c == '‌' || c == '‍'
        }

        /** A hyphen or an apostrophe, which joins two letters into one word. */
        fun isJoiner(): Boolean {
            val c = char()
            return c == '-' || c == '‐' || c == '‑' || c == '\'' || c == '’'
        }
    }
}

/** A paragraph of a page (or a picture on it) as a screen reader reads it ([HitTest.pieces]); top and bottom in the page's px. */
class TextPiece(@JvmField val text: String, @JvmField val top: Float, @JvmField val bottom: Float, @JvmField val picture: Boolean)
