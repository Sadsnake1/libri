package libri.core.game

/*
 * Tapes: cassettes in three looks, two cassettes one on the other, a cassette on a pile of its cases, the cases lying flat,
 * a video tape, a tape reel in its box, a pocket tape player and a tape player. The prototype's, number for number
 * (PieceArt.kt).
 */

/** A cassette's foot: the plate with its two holes. */
private fun Art.plate(w: Double, h: Double, d: Int) {
    r(8.0, 18.0, w - 16, 1.0, d)
    r(8.0, 18.0, 1.0, h - 18, d)
    r(w - 9, 18.0, 1.0, h - 18, d)
    r(w / 2 - 6.5, 20.5, 1.5, 1.5, d)
    r(w / 2 + 5, 20.5, 1.5, 1.5, d)
}

/** A cassette facing out, 38 by 24. `look` 0: a title and a window; 1: one big window; 2: an ink band across the label's head. */
fun cassette(tone: String, look: Int): Art {
    val w = 38.0
    val h = 24.0
    val a = shell(w, h, tone, true)
    val d = markOf(tone)
    val wx = w / 2 - 10
    a.label(tone, 3.0, 3.0, w - 6, 13.0)
    if (look == 1) {
        a.r(6.0, 6.0, w - 12, 7.0, Tone.INK)
        a.r(9.0, 7.5, 4.0, 4.0, Tone.PAPER)
        a.r(w - 13, 7.5, 4.0, 4.0, Tone.PAPER)
        a.r(10.5, 9.0, 1.0, 1.0, Tone.INK)
        a.r(w - 11.5, 9.0, 1.0, 1.0, Tone.INK)
        a.r(14.5, 9.0, w - 29, 1.0, Tone.LINE)
    } else if (look == 2) {
        a.r(4.0, 4.0, w - 8, 3.5, if (tone != Binding.LEATHER) Tone.INK else Tone.LINE)
        a.r(wx, 9.5, 20.0, 4.5, Tone.INK)
        a.r(wx + 2, 10.25, 3.0, 3.0, Tone.PAPER)
        a.r(wx + 15, 10.25, 3.0, 3.0, Tone.PAPER)
        a.r(wx + 6.5, 11.25, 7.0, 1.0, Tone.LINE)
    } else {
        a.r(6.0, 5.5, w - 18, 1.5, Tone.INK)
        a.r(wx, 9.0, 20.0, 5.0, Tone.INK)
        a.r(wx + 2, 10.0, 3.0, 3.0, Tone.PAPER)
        a.r(wx + 15, 10.0, 3.0, 3.0, Tone.PAPER)
        a.r(wx + 6.5, 11.0, 7.0, 1.0, Tone.LINE)
    }
    a.plate(w, h, d)
    return a
}

/** Two cassettes, one on the other: `bottom`'s tone under `top`'s. */
fun twoHigh(bottom: String, top: String): Art {
    val a = Art(38.0, 48.0)
    a.put(cassette(bottom, 0), 0.0, 24.0)
    a.put(cassette(top, 0), 0.0, 0.0)
    return a
}

/** A cassette (four rows) on `row`: from row 5 it stands on a pile of its own cases, one case a row, pile `k`. */
fun onCases(c: Art, row: Int, k: Int): Art {
    if (row == 4) return c
    val a = Art(38.0, (row * ROW).toDouble())
    a.put(c, 0.0, 0.0)
    a.put(casePile(38.0, row - 4, k), 0.0, 24.0)
    return a
}

private val CASE_TONES = arrayOf(Binding.CLOTH, Binding.GRAY, Binding.LEATHER, Binding.CLOTH, Binding.GRAY, Binding.CLOTH, Binding.LEATHER)
private val CASE_SHORT = intArrayOf(0, 2, 1, 0, 2, 1)

/** `n` cassette cases lying flat, spine out, one row of the field each, `w` long; `k` picks their tones and lengths. */
fun casePile(w: Double, n: Int, k: Int): Art {
    val a = Art(w, (n * 6).toDouble())
    for (j in 0 until n) {
        val short = if (j > 0 && j < n - 1) CASE_SHORT[(j + k) % 6] else 0
        val cw = w - short
        val y = ((n - 1 - j) * 6).toDouble()
        val tone = CASE_TONES[(j + k) % 7]
        val e = insetOf(tone)
        a.r(0.0, y, cw, 6.0, Tone.INK)
        if (tone != Binding.LEATHER) a.r(1.0, y + 1, cw - 2, 4.0, fillOf(tone))
        a.r(4.0, y + 2.25, 16.0, 1.5, markOf(tone))
        a.r(cw - 7, y + e, 1.0, 6 - 2 * e, markOf(tone))
    }
    return a
}

/** A video tape: its label and its two reels. */
fun videoTape(tone: String): Art {
    val w = 44.0
    val h = 24.0
    val a = shell(w, h, tone, true)
    val leather = tone == Binding.LEATHER
    if (leather) {
        a.r(4.0, 3.0, w - 8, 5.0, Tone.PAPER)
        a.r(7.0, 4.75, 18.0, 1.5, Tone.INK)
    } else {
        a.r(4.0, 3.0, w - 8, 5.0, Tone.INK)
        a.r(5.0, 4.0, w - 10, 3.0, Tone.PAPER)
        a.r(7.0, 4.75, 18.0, 1.5, Tone.INK)
    }
    for (x in doubleArrayOf(5.0, w - 18)) {
        a.r(x, 11.0, 13.0, 9.0, if (leather) Tone.PAPER else Tone.INK)
        a.disc(x + 6.5, 15.5, 3.5, if (leather) Tone.INK else Tone.PAPER)
        a.r(x + 6, 15.0, 1.0, 1.0, if (leather) Tone.PAPER else Tone.INK)
    }
    return a
}

/** A tape reel in its box: the reel's rim, three holes and its hub. */
fun reelBox(tone: String): Art {
    val s = 42.0
    val a = shell(s, s, tone, true)
    val d = markOf(tone)
    val cx = s / 2
    val cy = s / 2 + 3
    a.r(8.0, 4.0, s - 16, 2.0, d)
    a.ring(cx, cy, s / 2 - 8, d, fillOf(tone))
    a.disc(cx, cy - 7, 3.0, d)
    a.disc(cx - 6, cy + 4, 3.0, d)
    a.disc(cx + 6, cy + 4, 3.0, d)
    a.r(cx - 1, cy - 1, 2.0, 2.0, d)
    return a
}

/** A pocket tape player: its window, four keys, a dial and a slider. */
fun pocketPlayer(tone: String): Art {
    val w = 30.0
    val h = 42.0
    val a = shell(w, h, tone, true)
    val d = markOf(tone)
    a.r(4.0, 5.0, w - 8, 15.0, Tone.INK)
    a.r(5.0, 6.0, w - 10, 13.0, Tone.PAPER)
    a.r(8.0, 9.5, w - 16, 6.0, Tone.INK)
    a.r(10.0, 11.0, 3.0, 3.0, Tone.PAPER)
    a.r(w - 13, 11.0, 3.0, 3.0, Tone.PAPER)
    for (i in 0 until 4) a.r(4.5 + i * 5.5, 24.0, 4.0, 2.5, d)
    a.ring(w - 9, 34.0, 4.0, d, fillOf(tone))
    a.r(5.0, 33.5, 9.0, 1.0, d)
    return a
}

/** A tape player: two speakers, the deck with its two reels, a row of keys. Flat on top. */
fun tapePlayer(): Art {
    val w = 66.0
    val h = 30.0
    val a = shell(w, h, Binding.CLOTH, true)
    val dx = w / 2 - 10
    for (cx in doubleArrayOf(12.0, w - 12)) {
        a.ring(cx, 18.0, 8.0, Tone.INK, Tone.GRAY)
        a.disc(cx, 18.0, 3.0, Tone.INK)
    }
    a.r(dx, 10.0, 20.0, 15.0, Tone.INK)
    a.r(dx + 1, 11.0, 18.0, 13.0, Tone.PAPER)
    a.r(dx + 3, 14.0, 14.0, 6.0, Tone.INK)
    a.r(dx + 5, 15.5, 3.0, 3.0, Tone.PAPER)
    a.r(dx + 12, 15.5, 3.0, 3.0, Tone.PAPER)
    for (i in 0 until 5) a.r(dx + i * 4.25, 4.0, 3.0, 2.5, Tone.INK)
    a.r(4.0, 4.5, 14.0, 1.0, Tone.INK)
    a.r(w - 18, 4.5, 14.0, 1.0, Tone.INK)
    return a
}
