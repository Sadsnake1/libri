package libri.core.game

/* The book-like pieces: a book facing out, a boxed set, ring binders. The prototype's, number for number (PieceArt.kt). */

/** A book standing cover out: the hinge beside the spine is its one rule. `look` 0 two title bars, 2 a jacket band, 4 a frame. */
fun facing(w: Double, h: Double, tone: String, look: Int): Art {
    val a = Art(w, h)
    val d = markOf(tone)
    val e = insetOf(tone)
    a.r(0.0, 0.0, w, h, Tone.INK)
    if (tone != Binding.LEATHER) a.r(1.0, 1.0, w - 2, h - 1, fillOf(tone))
    a.r(0.0, 0.0, .5, .5, Tone.PAPER)
    a.r(w - .5, 0.0, .5, .5, Tone.PAPER)
    a.r(3.0, e, 1.0, h - e, d)
    val left = 4 + e
    val right = w - e
    val bw = right - left
    if (look == 0) {
        a.r(left + 4, 10.0, bw - 8, 2.0, d)
        a.r(left + 7, 14.5, bw - 14, 2.0, d)
    }
    if (look == 2) a.r(4.0, half(h * .56), w - 4 - e, 11.0, d)
    if (look == 4) {
        a.r(left + 3, 5.0, bw - 6, 1.0, d)
        a.r(left + 3, h - 7, bw - 6, 1.0, d)
        a.r(left + 3, 5.0, 1.0, h - 11, d)
        a.r(right - 4, 5.0, 1.0, h - 11, d)
        a.r(left + 8, half(h * .36), bw - 16, 2.0, d)
    }
    return a
}

/** A boxed set: one slipcase, the same spine `n` times `sw` wide, the volume shown by pips. */
fun boxSet(n: Int, sw: Double, h: Double, tone: String): Art {
    val w = n * sw + 2
    val a = Art(w, h)
    val d = markOf(tone)
    a.r(0.0, 0.0, w, h, Tone.INK)
    for (i in 0 until n) {
        val x = 1 + i * sw
        val iw = if (i < n - 1) sw - 1 else sw
        if (tone != Binding.LEATHER) a.r(x, 2.5, iw, h - 2.5, fillOf(tone))
        else a.r(x + iw, 2.5, if (i < n - 1) 1.0 else 0.0, h - 2.5, Tone.PAPER)
        a.r(x + 2, 9.0, iw - 4, 9.0, d)
        for (p in 0..i) a.r(x + iw / 2 - .75, h - 8 - p * 3, 1.5, 1.5, d)
    }
    return a
}

/** A ring binder's spine: the label pocket and the finger hole. */
fun binder(w: Double, h: Double, tone: String): Art {
    val a = shell(w, h, tone, false)
    if (tone == Binding.LEATHER) {
        a.r(3.0, 8.0, w - 6, 22.0, Tone.PAPER)
        a.r(w / 2 - 1, 11.0, 2.0, 16.0, Tone.INK)
    } else {
        a.r(3.0, 8.0, w - 6, 22.0, Tone.INK)
        a.r(4.0, 9.0, w - 8, 20.0, Tone.PAPER)
        a.r(w / 2 - 1, 12.0, 2.0, 14.0, Tone.INK)
    }
    a.ring(w / 2, h - 11, 3.5, markOf(tone), fillOf(tone))
    return a
}

/** Two binders side by side, each in its own tone. */
fun twoBinders(h: Double, left: String, right: String): Art {
    val a = Art(28.0, h)
    a.put(binder(14.0, h, left), 0.0, 0.0)
    a.put(binder(14.0, h, right), 14.0, 0.0)
    return a
}
