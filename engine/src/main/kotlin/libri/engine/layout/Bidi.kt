package libri.engine.layout

import libri.engine.text.WordCache
import java.text.Bidi as Levels

/**
 * Right-to-left text: which way each word runs (`java.text.Bidi`), and where a line's words stand, in two levels: the
 * paragraph's direction and runs going the other way inside it.
 */
internal object Bidi {
    /** Whether a char is a letter of a right-to-left script; not U+FEFF, which some books put before every em dash. */
    fun isRtl(c: Char): Boolean {
        val code = c.code
        // Arabic-Indic digits and their separators run left to right.
        if (code in 0x0660..0x066C || code in 0x06F0..0x06F9) return false
        return code in 0x0590..0x08FF || code in 0xFB1D..0xFDFF || code in 0xFE70..0xFEFC || code == 0x200F
    }

    /** Whether a char is a right-to-left letter or may start one past U+FFFF: a text with none has none ([hasRtl]). */
    fun mayBeRtl(c: Char): Boolean = isRtl(c) || c.code == 0xD802 || c.code == 0xD803

    fun hasRtl(chars: CharArray, from: Int, to: Int): Boolean {
        for (i in from until to) if (isRtl(chars[i]) || (Character.isHighSurrogate(chars[i]) && i + 1 < to && Character.toCodePoint(chars[i], chars[i + 1]) in 0x10800..0x10FFF)) return true
        return false
    }

    /** Sets segLevel for segments seg0 until seg1, each word the level of its first char that is not white space. */
    fun levels(out: ChapterLayout, seg0: Int, seg1: Int, text: CharArray, length: Int, pos: IntArray, end: IntArray, rtl: Boolean) {
        val b = Levels(text, 0, null, 0, length, if (rtl) Levels.DIRECTION_RIGHT_TO_LEFT else Levels.DIRECTION_LEFT_TO_RIGHT)
        for (s in seg0 until seg1) {
            val j = s - seg0
            var i = pos[j]
            while (i < end[j] && text[i] <= ' ') i++
            val level = if (i < end[j]) b.getLevelAt(i) else if (rtl) 1 else 0
            out.segLevel[s] = (level and 1).toByte()
        }
    }

    /** Each word's left edge in row `row`, in px from the row's x, into `xs` (returned, grown if need be). */
    fun positions(l: ChapterLayout, words: WordCache, row: Int, xs: FloatArray): FloatArray {
        val s0 = l.rowSeg0[row]
        val s1 = l.rowSeg1[row]
        val out = if (xs.size >= s1 - s0) xs else FloatArray(s1 - s0)
        val stretch = l.rowStretch[row]
        val rtl = l.rowFlags[row] and ChapterLayout.RTL != 0
        val base: Byte = if (rtl) 1 else 0
        var total = 0f
        for (s in s0 until s1) { total += width(l, words, s); if (s < s1 - 1) total += gap(l, s, stretch) }
        var cursor = if (rtl) total else 0f
        var s = s0
        while (s < s1) {
            if (l.segLevel[s] == base) {
                val w = width(l, words, s)
                if (rtl) { out[s - s0] = cursor - w; cursor -= w + gap(l, s, stretch) } else { out[s - s0] = cursor; cursor += w + gap(l, s, stretch) }
                s++
                continue
            }
            // A run the other way: its width, then its words from its far edge back.
            var e = s
            var run = 0f
            while (e < s1 && l.segLevel[e] != base) { run += width(l, words, e); if (e + 1 < s1 && l.segLevel[e + 1] != base) run += gap(l, e, stretch); e++ }
            val left = if (rtl) cursor - run else cursor
            if (rtl) {
                var x = left
                for (k in s until e) { out[k - s0] = x; x += width(l, words, k) + gap(l, k, stretch) }
                cursor = left - gap(l, e - 1, stretch)
            } else {
                var x = left + run
                for (k in s until e) { val w = width(l, words, k); out[k - s0] = x - w; x -= w + gap(l, k, stretch) }
                cursor = left + run + gap(l, e - 1, stretch)
            }
            s = e
        }
        return out
    }

    private fun gap(l: ChapterLayout, s: Int, stretch: Float): Float = if (l.segSpace[s] > 0f) l.segSpace[s] + stretch else 0f

    /** A segment's word in px, letter spacing included, as the page draws it. */
    fun width(l: ChapterLayout, words: WordCache, s: Int): Float {
        val word = l.segWord[s]
        if (word < 0) return 0f
        val w = words.advance[word] * l.segSize[s]
        val spacing = l.segSpacing[s]
        return if (spacing == 0f) w else w + spacing * (words.g1[word] - words.g0[word])
    }
}
