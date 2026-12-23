package libri.core.sync.beads

import libri.core.sync.SyncText
import libri.engine.place.Place

/** A section's sentences as the voice reads them: where each stands in the book, and each of its words. */
class Spoken(val section: Int, val sentences: List<Sentence>) {
    /** A sentence from [from] until [to]; its words with a sound, by their first beads (rising) of its `size`, and their places. */
    class Sentence(val from: Place, val to: Place, private val size: Int, private val beads: IntArray, private val wordFrom: Array<Place>, private val wordTo: Array<Place>) {
        val words: Int get() = beads.size

        /**
         * The word read at `bead`, counted from the sentence's first; -1 when it has none. `of` is how many the map gives the
         * sentence: one made before the letters' rules were changed has another number of them, and the words are as far along.
         */
        fun wordAt(bead: Int, of: Int): Int {
            val at = if (of <= 0 || of == size) bead else (bead.toLong() * size / of).toInt()
            return if (beads.isEmpty() || at < beads[0]) -1 else lastAtOrBefore(beads, beads.size, at)
        }

        fun fromOf(word: Int): Place = wordFrom[word]
        fun toOf(word: Int): Place = wordTo[word]
    }

    /** The sentence `place` stands in: the last that begins at or before it, else the first; -1 when there is none. */
    fun at(place: Place): Int = if (sentences.isEmpty()) -1 else sentences.indexOfLast { it.from <= place }.coerceAtLeast(0)

    /** The first sentence that begins at `place` or after it; -1 when none does. */
    fun from(place: Place): Int = sentences.indexOfFirst { it.from >= place }

    companion object {
        /** From a section's text and its sentences; `place` gives a character's place in the book, `past` just past it. */
        fun of(section: Int, text: CharSequence, pieces: List<SyncText.Piece>, letters: Letters, place: (Int) -> Place, past: (Int) -> Place) = Spoken(section, pieces.map { p ->
            val at = SyncText.words(text, p)
            val said = Beads.words(p.text, letters).filter { 2 * it.nth + 1 < at.size }
            Sentence(place(p.start), past(p.end - 1), Beads.sizeOf(p.text, letters), IntArray(said.size) { said[it].bead },
                Array(said.size) { place(at[2 * said[it].nth]) }, Array(said.size) { past(at[2 * said[it].nth + 1] - 1) })
        })

        /** Whether `at` stands on the page that begins at `page` and ends where `next` begins (null: not known, or the book's end). */
        fun onPage(page: Place, next: Place?, at: Place): Boolean =
            at.chapter == page.chapter && at >= page && (next == null || next.chapter != at.chapter || at < next)
    }
}
