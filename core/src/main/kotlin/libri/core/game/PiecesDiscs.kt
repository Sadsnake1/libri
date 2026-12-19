package libri.core.game

/*
 * Discs and records: a disc case facing out, disc cases lying flat, a single, a floppy disk, a record in its sleeve, a crate
 * of records. The prototype's, number for number (PieceArt.kt).
 */

/** A disc case facing out: its hinge, the disc and a title. */
fun discCase(tone: String): Art {
    val w = 34.0
    val h = 30.0
    val a = Art(w, h)
    val d = markOf(tone)
    a.r(0.0, 0.0, w, h, Tone.INK)
    if (tone != Binding.LEATHER) a.r(1.0, 1.0, w - 2, h - 2, fillOf(tone))
    a.r(0.0, 0.0, 4.0, h, Tone.INK)
    a.ring(4 + (w - 4) / 2, 13.0, 9.0, d, fillOf(tone), 2.0)
    a.r(8.0, h - 5, w - 12, 2.0, d)
    return a
}

private val DISC_WINDOWS = intArrayOf(Tone.PAPER, Tone.GRAY, Tone.PAPER, Tone.PAPER, Tone.GRAY)
private val DISC_SHORT = intArrayOf(0, 1, 0, 2, 0, 1, 2, 0)

/** `n` disc cases lying flat, three units each, `w` long: ink with a pale window, only the right ends differing (by `k`). */
fun discPile(w: Double, n: Int, k: Int): Art {
    val a = Art(w, (n * 3).toDouble())
    for (j in 0 until n) {
        val short = if (j > 0 && j < n - 1) DISC_SHORT[(j + k) % 8] else 0
        val y = ((n - 1 - j) * 3).toDouble()
        a.r(0.0, y, w - short, 3.0, Tone.INK)
        a.r(4.0, y + .75, w - short - 5, 1.5, DISC_WINDOWS[(j * 3 + k) % 5])
    }
    return a
}

/** A single in its sleeve: a title, the record and its middle. */
fun single(tone: String): Art {
    val s = 30.0
    val a = shell(s, s, tone, true)
    a.r(5.0, 4.0, s - 10, 2.0, markOf(tone))
    a.disc(s / 2, s / 2 + 3, 7.0, markOf(tone))
    a.disc(s / 2, s / 2 + 3, 3.0, fillOf(tone))
    return a
}

/** A floppy disk: its cut corner, the shutter and its window, a label with two lines. */
fun floppy(tone: String): Art {
    val s = 30.0
    val a = shell(s, s, tone, true)
    val d = markOf(tone)
    val e = insetOf(tone)
    a.r(s - 2, 0.0, 2.0, 2.0, Tone.PAPER)
    a.r(s - 3, 0.0, 1.0, 1.0, Tone.INK)
    a.r(s - 2, 2.0, 2.0, 1.0, Tone.INK)
    a.r(s - 3, 1.0, 1.0, 2.0, Tone.INK)
    a.r(7.0, e, 15.0, 10 - e, d)
    a.r(16.0, 2.5, 3.5, 6.0, fillOf(tone))
    a.label(tone, 4.0, 14.0, s - 8, s - 16)
    a.r(7.0, 18.5, s - 14, 1.5, Tone.INK)
    a.r(7.0, 22.5, s - 19, 1.5, Tone.INK)
    return a
}

/** A record in its sleeve, facing out, `s` square (42 or 48): the record, its label and its hole, the sleeve's opening. */
fun record(s: Double, tone: String): Art {
    val a = Art(s, s)
    val d = markOf(tone)
    val e = insetOf(tone)
    a.r(0.0, 0.0, s, s, Tone.INK)
    if (tone != Binding.LEATHER) a.r(1.0, 1.0, s - 2, s - 2, fillOf(tone))
    a.ring(s / 2, s / 2, s / 2 - 7, d, fillOf(tone))
    a.disc(s / 2, s / 2, 5.0, d)
    a.disc(s / 2, s / 2, 1.0, fillOf(tone))
    a.r(s - 4, e, 1.0, s - 2 * e, d)
    return a
}

private val CRATE_SLEEVES = doubleArrayOf(2.0, 1.5, 3.0, 1.5, 2.0, 2.5, 1.5, 2.0, 3.0, 1.5, 2.0, 2.0, 1.5, 3.0, 2.0, 1.5, 2.5, 2.0, 1.5, 2.0)
private val CRATE_FILLS = intArrayOf(Tone.PAPER, Tone.GRAY, Tone.PAPER, Tone.PAPER, Tone.GRAY, Tone.PAPER, Tone.GRAY, Tone.PAPER)

/** A crate of records: the sleeves' edges over the crate's front, with its hand hole. */
fun recordCrate(): Art {
    val w = 54.0
    val h = 36.0
    val a = Art(w, h)
    a.r(0.0, 0.0, w, h, Tone.INK)
    var x = 2.5
    var i = 0
    while (x + CRATE_SLEEVES[i % 20] <= w - 2.5) {
        val cw = CRATE_SLEEVES[i % 20]
        if (i % 5 != 3) a.r(x, 1.0, cw, 12.0, CRATE_FILLS[i % 8])
        x += cw + .5
        i++
    }
    a.r(1.5, 13.0, w - 3, h - 14.5, Tone.PAPER)
    a.r(w / 2 - 8, 17.0, 16.0, 4.0, Tone.INK)
    a.r(1.5, 25.0, w - 3, 1.0, Tone.INK)
    return a
}
