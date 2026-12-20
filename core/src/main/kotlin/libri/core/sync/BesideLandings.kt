package libri.core.sync

/**
 * Where jumps of a pair landed beside the place asked (a stretch the voice could not be heard in: music, an effect), for
 * as long as Libri runs: the same jump asked again goes straight there, with no search. Only the same jump: to the
 * audiobook from the same sentence, to the book from within [BOOK_REACH_S] of the same second; a nearby place is
 * searched for, as it may be found exactly (the review of 20 December, 1.2). The distance said is the landing's from the
 * place asked now. A pair's landings live under its key, which names its files and its making, so a pair made again
 * starts with none. At most [MOST] a pair, the oldest let go first. Any one thread.
 */
class BesideLandings {
    /**
     * A jump that landed beside: asked from `from` (a character of the book, or a second of the audiobook), landed at
     * `at` (the character of the sentence found, or the second it is heard at), its place in the app's terms (`index`
     * and `ms` of the audiobook, or the book's `cfi`).
     */
    class Landing(val toBook: Boolean, val from: Double, val at: Double, val index: Int, val ms: Long, val cfi: String?)

    private val all = HashMap<String, ArrayDeque<Landing>>()

    /** The landing kept for pair `key` from the same place, the same way; null when there is none. */
    fun near(key: String, toBook: Boolean, from: Double): Landing? =
        all[key]?.lastOrNull { it.toBook == toBook && Math.abs(it.from - from) <= (if (toBook) BOOK_REACH_S else AUDIO_REACH) }

    /** A jump of pair `key` landed beside: kept for the same jump asked again. */
    fun keep(key: String, b: Landing) {
        val mine = all.getOrPut(key) { ArrayDeque() }
        mine.removeAll { it.toBook == b.toBook && it.from == b.from }
        mine.addLast(b)
        while (mine.size > MOST) mine.removeFirst()
    }

    companion object {
        /** The landings kept for each pair. */
        const val MOST = 64
        /** To the book, a second this near the one asked is the same tap again (about a sentence heard). */
        const val BOOK_REACH_S = 4.0
        /** To the audiobook, the same sentence: its first character, the same. */
        private const val AUDIO_REACH = 0.5

        /**
         * How far a landing stands from the place asked now, in seconds of the audiobook (below 0: before it): to the
         * book, the seconds between; to the audiobook, the characters between at `secondsPerChar`.
         */
        fun awayS(l: Landing, from: Double, secondsPerChar: Double): Double =
            if (l.toBook) l.at - from else (l.at - from) * secondsPerChar
    }
}
