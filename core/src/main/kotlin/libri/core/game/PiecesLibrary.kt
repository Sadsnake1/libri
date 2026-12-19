package libri.core.game

/* Things from the library: a card catalog, an archive box, a bundle of papers. The prototype's, number for number (PieceArt.kt). */

/** A card catalog, three by three drawers, each with its label holder and its pull. */
fun cardCatalog(): Art {
    val a = Art(48.0, 48.0)
    a.r(0.0, 0.0, 48.0, 48.0, Tone.INK)
    for (row in 0 until 3) for (col in 0 until 3) {
        val x = 1.5 + col * 15
        val y = 3.0 + row * 14
        a.r(x + .5, y + .5, 14.0, 13.0, Tone.PAPER)
        a.r(x + 3.5, y + 3, 8.0, 3.5, Tone.INK)
        a.r(x + 4.5, y + 4, 6.0, 1.5, Tone.PAPER)
        a.r(x + 5.5, y + 9.5, 4.0, 1.5, Tone.INK)
    }
    return a
}

/** An archive box: its lid's line, a label and a hand hole. */
fun archiveBox(tone: String): Art {
    val w = 32.0
    val h = 36.0
    val a = shell(w, h, tone, false)
    val d = markOf(tone)
    val e = insetOf(tone)
    a.r(e, 7.0, w - 2 * e, 1.0, d)
    if (tone == Binding.LEATHER) {
        a.r(6.0, 12.0, w - 12, 9.0, Tone.PAPER)
        a.r(9.0, 15.75, w - 18, 1.5, Tone.INK)
    } else {
        a.r(6.0, 12.0, w - 12, 9.0, Tone.INK)
        a.r(7.0, 13.0, w - 14, 7.0, Tone.PAPER)
        a.r(9.0, 15.75, w - 18, 1.5, Tone.INK)
    }
    a.ring(w / 2, 28.0, 3.5, d, fillOf(tone))
    return a
}

/** A bundle of papers `w` long, tied across its middle. */
fun paperBundle(w: Double): Art {
    val h = 18.0
    val a = Art(w, h)
    a.r(0.0, 0.0, w, h, Tone.INK)
    a.r(1.0, 1.0, w - 2, h - 2, Tone.PAPER)
    var y = 3.0
    while (y < h - 2) {
        a.r(1.0, y, w - 2, .5, Tone.LINE)
        y += 2
    }
    a.r(w / 2 - 1.5, 0.0, 3.0, h, Tone.INK)
    return a
}
