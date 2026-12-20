package libri.core.sync

/*
 * A jump that lands beside the place asked for when that place is not heard (music, an effect; the review of 19
 * December, items 16 and 21), a file of its own (its review of 20 December, 3.12): phone_search's to_audio_beside and
 * to_book_beside, over the Search they extend. "About here" in the app.
 */

/**
 * A jump's place: on what was asked (`beside` false) or beside it. `minutes`: the stretches of the voice it took (one
 * for each step tried, the first included); `offS`: how many seconds from the one asked a jump to the book looked.
 */
class Beside<T>(val found: T, val beside: Boolean, val minutes: Int = 1, val offS: Double = 0.0)

/**
 * A jump to the sound that may land beside the sentence asked for (phone_search's to_audio_beside). First the jump as
 * it is. Not found: the sure sentence nearest a fitting window's middle in the same stretch of reading (Search.anchored,
 * believed as any sentence is), then the same [BESIDE_STEP_S] of reading back, as far on, twice that back and on. The
 * place found is that sentence's own, never a guess for s. Null when nothing is believed within a minute each side.
 * On the four pairs (2026-12-19), with 20 or 90 s of the sound covered round the place: of 136 jumps 1 found as it
 * stands, 129 landed beside (half within 30 s), 6 nothing, none on a wrong second; the wrong books, 80 jumps, none
 * found.
 */
fun Search.toAudioBeside(s: Int, guessFirst: Boolean = false): Beside<Search.ToAudio>? {
    toAudio(s, guessFirst = guessFirst)?.let { return Beside(it, beside = false) }
    // A text too short for a step beside (it would ask sentence -1): the plain try is all.
    if (sentences.size < 3) return null
    // Nothing beside either: the miss said is the asked sentence's own, not the last step's.
    val own = missed
    val step = BESIDE_STEP_S * cps
    val steps: DoubleArray = doubleArrayOf(0.0, -step, step, -2 * step, 2 * step)
    fun stepAt(d: Double) = if (d == 0.0) s else minOf(sentences.size - 2, maxOf(1, Search.searchLeft(c, c[s] + d)))
    // The steps' readings told to the voice at once, in their order, the first missing (its review of 20 December,
    // 3.4): it reads the next while the search lays this one.
    val ahead = LinkedHashSet<Int>()
    for (d in steps) aheadOf(c[stepAt(d)], ahead)
    tellVoice(ahead)
    var minutes = 1
    for (d in steps) {
        val k = stepAt(d)
        if (d != 0.0) minutes++
        toAudio(k, null, narrowFirst = true, anchor = true)?.let { return Beside(it, beside = true, minutes = minutes) }
    }
    missed = own
    return null
}

/**
 * From the sound to the book, landing beside (phone_search's to_book_beside): first [Search.toBook] as it is; not found, the
 * same for the second [BESIDE_STEP_S] earlier, then later, then twice and three times that. The sentence found is the
 * one spoken at that other second, never a guess for t. On the four pairs (2026-12-19), as [toAudioBeside] was tried:
 * of 136 jumps 2 found as they stand, 128 beside (half of them 30 s off), 6 nothing; none beside on a wrong sentence
 * (one found as it stands was, 13 sentences off under the noise).
 */
fun Search.toBookBeside(t: Double): Beside<Search.ToBook>? {
    toBook(t)?.let { return Beside(it, beside = false) }
    val own = missed
    val steps = (1..3).flatMap { k -> listOf(-k * BESIDE_STEP_S, k * BESIDE_STEP_S) }.filter { t + it in 15.0..(dur - 15.0) }
    for ((i, d) in steps.withIndex()) {
        // This step's first reading and the next step's told to the voice in that order, so the next is read while
        // this one lays (3.4); one step ahead only, as a step found ends the jump.
        val a = LinkedHashSet<Int>()
        for (x in listOfNotNull(d, steps.getOrNull(i + 1))) aheadOf(known.chOf(t + x), a)
        tellVoice(a)
        toBook(t + d)?.let { return Beside(it, beside = true, offS = d) }
    }
    missed = own
    return null
}
