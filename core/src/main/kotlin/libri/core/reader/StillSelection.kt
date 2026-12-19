package libri.core.reader

import java.text.BreakIterator

/** With E-ink on, the least time between two drawings of a selection being dragged, in ms: three a second at most. */
const val STILL_SELECTION_MS = 300L

/**
 * With E-ink on, whether a selection whose handle (or held finger) is moving is drawn again now: only when the word
 * under the finger has changed, and no sooner than [STILL_SELECTION_MS] after it was last drawn. `lastDrawn` and `now`
 * are on one clock, in ms. When the finger lifts the selection is drawn once more, exactly, whatever this says.
 */
fun drawSelectionNow(lastDrawn: Long, now: Long, wordChanged: Boolean): Boolean =
    wordChanged && now - lastDrawn >= STILL_SELECTION_MS

/**
 * How many words `text` holds, a part of one counting whole. With one end of a selection held, the count changes when
 * the other end, under the finger, reaches another word. Words as the platform's word breaker finds them, so scripts
 * written without spaces count by their words too.
 */
fun wordsIn(text: String): Int {
    val breaks = BreakIterator.getWordInstance()
    breaks.setText(text)
    var count = 0
    var start = breaks.first()
    var end = breaks.next()
    while (end != BreakIterator.DONE) {
        if (Character.isLetterOrDigit(text.codePointAt(start))) count++
        start = end
        end = breaks.next()
    }
    return count
}
