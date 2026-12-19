package libri.engine.layout

import libri.engine.css.Key
import libri.engine.css.Style
import libri.engine.layout.Layouter.Companion.INLINE_TAGS
import libri.engine.layout.Layouter.Companion.NO_BREAK_SPACE
import libri.engine.layout.Layouter.Companion.OPENING_DOWN
import libri.engine.layout.Layouter.Companion.TITLE_LINE
import libri.engine.xml.Name

/* Libri's chapter opening: the room above it, and which lines are its title (a heading, a chapter's number, a short centered line). */

/** The room above Libri's opening, as a row that draws nothing, carrying a waiting page break. Its row is the title's paragraph's. */
internal fun Layouter.openingRoom(index: Int, node: Int) {
    pendingMargin = 0f
    val room = spec.height * OPENING_DOWN
    var flags = ChapterLayout.FIRST or ChapterLayout.LAST or ChapterLayout.KEEP_WITH_NEXT
    if (breakNext) { flags = flags or ChapterLayout.BREAK_BEFORE; breakNext = false }
    out.addRow(y, room, y, 0f, 0f, out.segCount, out.segCount, flags, index, node, 0f)
    y += room
}

/** Whether block `node` (style `st`) is a title line: a heading, a chapter's number, or a short line the book centers. */
internal fun Layouter.titleLike(node: Int, st: Style): Boolean {
    val tag = dom.tag[node]
    if (tag in Name.H1..Name.H6) return true
    if (tag == Name.BODY) return false
    if (numberLine(node)) return true
    return st.align == Key.CENTER && lettersIn(node, TITLE_LINE + 1) in 1..TITLE_LINE
}

/** The letters (not spaces) in element `n`'s text, counted up to `most`. */
internal fun Layouter.lettersIn(n: Int, most: Int): Int {
    var count = 0
    for (m in n + 1..lastNodeOf(n)) {
        if (!dom.isText(m)) continue
        for (i in dom.a0[m] until dom.a1[m]) if (dom.chars[i] > ' ' && dom.chars[i] != NO_BREAK_SPACE && ++count >= most) return count
    }
    return count
}

/**
 * Whether element `n` holds only a chapter's number: a few words, one of them a number in figures or Roman numerals in
 * capitals, every other one starting with a capital ("CHAPTER III.", "12", "Book II"), and no question or exclamation
 * at its end. A short first sentence ("I ran.", "Did I?") is no number line, in any language.
 */
private fun Layouter.numberLine(n: Int): Boolean {
    val text = StringBuilder()
    for (m in n + 1..lastNodeOf(n)) {
        if (dom.isText(m)) text.append(dom.chars, dom.a0[m], dom.a1[m] - dom.a0[m]).append(' ')
        else if (dom.tag[m] !in INLINE_TAGS && dom.tag[m] != Name.BR) return false
    }
    val line = text.trim()
    if (line.isEmpty() || line.length > NUMBER_LINE) return false
    if (line.last() == '?' || line.last() == '!') return false
    val words = line.split(' ', ' ', '.', ':', '-', '–', '—').filter { it.isNotBlank() }
    if (words.isEmpty() || words.size > NUMBER_WORDS) return false
    val number = words.indexOfFirst { w -> w.all { it.isDigit() } || (w.length <= 7 && w.all { it in "IVXLCDM" }) }
    if (number < 0) return false
    return words.indices.all { it == number || words[it][0].isUpperCase() }
}

/** A number line is no longer than this, in chars, and of no more words than [NUMBER_WORDS]. */
private const val NUMBER_LINE = 30
private const val NUMBER_WORDS = 3
