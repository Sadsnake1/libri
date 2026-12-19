package libri.core.game

/*
 * The machines that play them: a radio, an amplifier, a tape deck, the two as a hi-fi stack, a reel-to-reel recorder and
 * three speakers. The prototype's, number for number (PieceArt.kt).
 */

/** A radio: its grille, the tuning dial and the slider. */
fun radio(): Art {
    val w = 54.0
    val h = 36.0
    val a = shell(w, h, Binding.CLOTH, true)
    val cx = w - 13
    a.r(4.0, 5.0, 26.0, 26.0, Tone.INK)
    a.r(5.0, 6.0, 24.0, 24.0, Tone.GRAY)
    var y = 9.0
    while (y < 29) {
        a.r(5.0, y, 24.0, 1.0, Tone.INK)
        y += 4
    }
    a.ring(cx, 13.0, 7.0, Tone.INK, Tone.PAPER)
    a.r(cx - .5, 8.0, 1.0, 5.5, Tone.INK)
    a.r(w - 22, 25.0, 18.0, 1.5, Tone.INK)
    a.r(w - 16, 23.5, 1.5, 4.5, Tone.INK)
    return a
}

/** An amplifier: its display, three keys, a line and the volume knob. */
fun amplifier(tone: String): Art {
    val w = 66.0
    val h = 24.0
    val a = shell(w, h, tone, true)
    val d = markOf(tone)
    if (tone == Binding.LEATHER) {
        a.r(5.0, 5.0, 22.0, 8.0, Tone.PAPER)
        a.r(7.0, 7.0, 12.0, 1.5, Tone.INK)
        a.r(7.0, 9.5, 16.0, 1.5, Tone.INK)
    } else {
        a.r(5.0, 5.0, 22.0, 8.0, Tone.INK)
        a.r(7.0, 7.0, 12.0, 1.5, Tone.PAPER)
        a.r(7.0, 9.5, 16.0, 1.5, Tone.PAPER)
    }
    for (x in doubleArrayOf(31.0, 37.0, 43.0)) a.r(x, 6.5, 3.5, 3.5, d)
    a.r(31.0, 14.0, 15.5, 1.0, d)
    a.ring(w - 10, 12.0, 6.0, d, fillOf(tone))
    a.r(w - 10.5, 7.5, 1.0, 4.0, d)
    return a
}

/** A tape deck: the cassette's window, two meters and a row of keys. */
fun tapeDeck(): Art {
    val w = 66.0
    val h = 24.0
    val a = shell(w, h, Binding.CLOTH, true)
    a.r(5.0, 4.0, 24.0, 16.0, Tone.INK)
    a.r(6.0, 5.0, 22.0, 14.0, Tone.PAPER)
    a.r(9.0, 9.0, 16.0, 6.0, Tone.INK)
    a.r(11.0, 10.5, 3.0, 3.0, Tone.PAPER)
    a.r(20.0, 10.5, 3.0, 3.0, Tone.PAPER)
    for (x in doubleArrayOf(34.0, 48.0)) {
        a.r(x, 5.0, 12.0, 7.0, Tone.INK)
        a.r(x + 1, 6.0, 10.0, 5.0, Tone.PAPER)
        a.r(x + 6.5, 6.5, 1.0, 4.5, Tone.INK)
    }
    for (i in 0 until 5) a.r(34 + i * 5.4, 16.0, 3.8, 2.5, Tone.INK)
    return a
}

/** A hi-fi stack: an ink amplifier on a tape deck. */
fun hifiStack(): Art {
    val a = Art(66.0, 48.0)
    a.put(amplifier(Binding.LEATHER), 0.0, 0.0)
    a.put(tapeDeck(), 0.0, 24.0)
    return a
}

/** A reel-to-reel recorder: two reels with three holes each, the head, two meters and four keys. */
fun reelRecorder(): Art {
    val w = 48.0
    val h = 60.0
    val a = shell(w, h, Binding.CLOTH, true)
    for (cx in doubleArrayOf(13.0, w - 13)) {
        a.ring(cx, 15.0, 10.0, Tone.INK, Tone.PAPER)
        a.disc(cx, 10.0, 2.0, Tone.INK)
        a.disc(cx - 4.5, 18.0, 2.0, Tone.INK)
        a.disc(cx + 4.5, 18.0, 2.0, Tone.INK)
        a.r(cx - .5, 14.5, 1.0, 1.0, Tone.INK)
    }
    a.r(w / 2 - 7, 28.0, 14.0, 5.0, Tone.INK)
    a.r(1.0, 36.5, w - 2, 1.0, Tone.INK)
    for (x in doubleArrayOf(6.0, w - 20)) {
        a.r(x, 41.0, 14.0, 8.0, Tone.INK)
        a.r(x + 1, 42.0, 12.0, 6.0, Tone.PAPER)
        a.r(x + 7.5, 42.5, 1.0, 5.5, Tone.INK)
    }
    for (i in 0 until 4) a.r(8 + i * 8.5, 53.0, 6.0, 2.5, Tone.INK)
    return a
}

/** A small speaker: a slot and one cone. */
fun smallSpeaker(tone: String): Art {
    val w = 24.0
    val h = 36.0
    val a = shell(w, h, tone, false)
    a.r(7.0, 5.0, w - 14, 1.5, markOf(tone))
    a.ring(w / 2, 21.0, 8.0, markOf(tone), fillOf(tone))
    a.disc(w / 2, 21.0, 3.0, markOf(tone))
    return a
}

/** A speaker `h` tall (42 to 60): a small cone over a large one. */
fun speaker(h: Double, tone: String): Art {
    val w = 24.0
    val a = shell(w, h, tone, false)
    a.ring(w / 2, 11.0, 4.5, markOf(tone), fillOf(tone))
    a.ring(w / 2, h - 16, w / 2 - 3, markOf(tone), fillOf(tone))
    a.disc(w / 2, h - 16, 3.0, markOf(tone))
    return a
}

/** A speaker `h` tall (42 to 60) with a cloth front: gray cloth with its weave, a badge at the foot. */
fun clothSpeaker(h: Double): Art {
    val w = 30.0
    val a = shell(w, h, Binding.LEATHER, false)
    a.r(3.0, 3.0, w - 6, h - 13, Tone.GRAY)
    var y = 6.0
    while (y < h - 11) {
        a.r(3.0, y, w - 6, .5, Tone.INK)
        y += 3
    }
    a.r(w / 2 - 4, h - 6, 8.0, 1.5, Tone.PAPER)
    return a
}
