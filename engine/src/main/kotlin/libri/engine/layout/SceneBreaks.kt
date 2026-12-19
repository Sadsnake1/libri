package libri.engine.layout

import libri.engine.css.Key
import libri.engine.layout.Layouter.Companion.INLINE_TAGS
import libri.engine.layout.Layouter.Companion.NO_BREAK_SPACE
import libri.engine.xml.Name

/* Libri's scene breaks: the dinkus set for a book's `<hr>`, or for a paragraph of only asterisks, dots or a dinkus. */

/** Libri's scene break: a dinkus of the font's asterisks on a row of its own, a line of space either side; never first. */
internal fun Layouter.sceneBreak(node: Int, x: Float, width: Float) {
    markLength = 0
    val index = paragraphIndex++
    if (before(index, lastNodeOf(node))) { afterBreak = true; return }
    if (index == startParagraph && startParagraph > 0) { y = 0f; pendingMargin = 0f }
    afterBreak = true
    if (out.rowCount == 0) return
    setting(node)
    clear(Key.BOTH)
    val face = faceOf(blockStyle ?: return)
    val m = fonts.metrics(face)
    // The last paragraph's line height, else the reader's size by [SCENE_LINE].
    val line = if (textLine > 0f) textLine else spec.fontSize * SCENE_LINE
    y += line
    pendingMargin = 0f
    // An asterisk stands about between the capitals' middle and top, so the row is centered by the capitals.
    val size = spec.fontSize * DINKUS_SIZE
    val cap = m.capHeight * size
    val baseline = y + line / 2f + cap * DINKUS_MIDDLE
    markChars[0] = '*'
    val word = paragraph.word(face, markChars, 1)
    val w = paragraph.width(word, size)
    var flags = ChapterLayout.FIRST or ChapterLayout.LAST or ChapterLayout.SCENE or ChapterLayout.KEEP_WITH_NEXT
    if (breakNext) { flags = flags or ChapterLayout.BREAK_BEFORE; breakNext = false }
    val row = out.addRow(y, line, baseline, x, 0f, out.segCount, out.segCount, flags, index, node, width)
    val left = x + (width - w) / 2f
    val apart = w * DINKUS_APART
    out.addMark(row, word, face, size, 0, left - apart)
    out.addMark(row, word, face, size, 0, left)
    out.addMark(row, word, face, size, 0, left + apart)
    y += line
    pendingMargin = line
    stopIfPast()
}

/** Takes the last row back, a scene break's (with its marks): the chapter ends on the space before it. */
internal fun Layouter.dropLastRow() {
    val row = out.rowCount - 1
    while (out.markCount > 0 && out.markRow[out.markCount - 1] == row) out.markCount--
    y = out.rowY[row]
    pendingMargin = 0f
    out.rowCount = row
}

/** Whether element `n` holds only a scene break's marks ([BREAK_MARKS]) and spaces. */
internal fun Layouter.breakMarks(n: Int): Boolean {
    var marks = 0
    for (m in n + 1..lastNodeOf(n)) {
        if (dom.isText(m)) {
            for (i in dom.a0[m] until dom.a1[m]) {
                val c = dom.chars[i]
                if (c <= ' ' || c == NO_BREAK_SPACE) continue
                if (BREAK_MARKS.indexOf(c) < 0) return false
                if (++marks > MOST_MARKS) return false
            }
        } else if (dom.tag[m] !in INLINE_TAGS && dom.tag[m] != Name.BR) return false
    }
    return marks > 0
}

/** Libri's scene break: its line, in the reader's size, before any paragraph is set; the marks a paragraph that is one holds at most. */
private const val SCENE_LINE = 1.5f
private const val MOST_MARKS = 12
private const val BREAK_MARKS = "*\u2217\u204E\u2051\u2055\u2731\u2732\u273B\u00B7\u2022\u2219.\u2026\u2042\u22EF"
/** Its dinkus: the asterisks' size in the reader's text size; from one to the next, in an asterisk's width; their middle above the baseline, in the capitals' height. */
private const val DINKUS_SIZE = 1.35f
private const val DINKUS_APART = 2f
private const val DINKUS_MIDDLE = 0.72f
