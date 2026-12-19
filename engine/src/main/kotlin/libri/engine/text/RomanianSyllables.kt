package libri.engine.text

/**
 * Where a Romanian word may be hyphenated, from the language's own syllable rules (DOOM), written here: Android ships no
 * Romanian patterns.
 *
 * - One consonant between vowels goes with the next: ca-să, ve-che (ch and gh before e or i are one consonant).
 * - Two: the first stays, the second goes (car-te), unless they are b, c, d, f, g, h, p, t or v before l or r, which go
 *   together (ta-blă, co-dru).
 * - Three or more: the first stays, the rest go (as-tru), unless the first three are one of a few groups whose first two
 *   stay (lpt, mpt, mpț, nct, ncț, ncș, ndv, rct, rtf, stm: punc-tul, somp-tu-os).
 * - Consonants and a final i make no syllable of their own (ve-chi, un-ghi, po-mi are one syllable each at the end),
 *   so no break stands before them, unless the consonants end in b, c, d, f, g, h, p, t or v before l or r, where the
 *   i is heard (so-cri, noș-tri). A final i that is its own syllable (ci-ti) loses its break too: a missed break costs
 *   less than a wrong one.
 *
 * It never splits between two vowels: telling a diphthong (oa-meni) from a hiatus (po-et) needs a dictionary, and a
 * missed break costs less than a wrong one. No break leaves fewer than [EDGE] letters at either end of the word.
 */
object RomanianSyllables {
    private const val VOWELS = "aăâeiîouy"
    private const val STOPS = "bcdfghptv"
    private val KEEP_TWO = setOf("lpt", "mpt", "mpț", "mpţ", "nct", "ncț", "ncţ", "ncș", "ncş", "ndv", "rct", "rtf", "stm")

    /** The least letters a break leaves before or after it. */
    const val EDGE = 2

    /** The places `word` may break before, rising, as offsets into it; none for a word with anything but letters. */
    fun points(word: String): IntArray {
        val w = word.lowercase()
        if (w.length < 2 * EDGE || w.any { !it.isLetter() }) return IntArray(0)
        val out = ArrayList<Int>()
        var i = 0
        // From one vowel group to the next: the consonants between them are split by the rules above.
        while (i < w.length && !isVowel(w, i)) i++
        while (i < w.length) {
            while (i < w.length && isVowel(w, i)) i++
            val from = i
            while (i < w.length && !isVowel(w, i)) i++
            if (i >= w.length) break
            val at = split(w, from, i)
            if (at >= EDGE && w.length - at >= EDGE && !silentEnd(w, at)) out += at
        }
        return out.toIntArray()
    }

    /** Where the consonants w[from, to) between two vowels are cut: the next syllable starts there. */
    private fun split(w: String, from: Int, to: Int): Int {
        // ch and gh before e or i are one consonant.
        val n = to - from
        if (n == 2 && isDigraph(w, from)) return from
        if (n <= 1) return from
        if (n == 2) {
            val a = w[from]
            val b = w[from + 1]
            return if (a in STOPS && (b == 'l' || b == 'r')) from else from + 1
        }
        if (w.substring(from, from + 3) in KEEP_TWO) return from + 2
        // A digraph after the first consonant stays whole with the next syllable.
        return from + 1
    }

    /** Whether all of `w` after `at` is consonants and a final i, which make no syllable, unless they end in a stop before l or r. */
    private fun silentEnd(w: String, at: Int): Boolean {
        val last = w.length - 1
        if (w[last] != 'i' || last == at) return false
        for (k in at until last) if (isVowel(w, k)) return false
        return !(last - at >= 2 && w[last - 2] in STOPS && (w[last - 1] == 'l' || w[last - 1] == 'r'))
    }

    /** "ch" or "gh" at `at` before e or i. */
    private fun isDigraph(w: String, at: Int): Boolean =
        (w[at] == 'c' || w[at] == 'g') && w[at + 1] == 'h' && at + 2 < w.length && (w[at + 2] == 'e' || w[at + 2] == 'i')

    private fun isVowel(w: String, at: Int): Boolean = w[at] in VOWELS
}
