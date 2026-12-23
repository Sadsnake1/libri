package libri.core.reader

/**
 * Whose the page is while a voice reads the book: the voice's, which it follows, or the reader's ([held]), who turned, scrolled
 * or went elsewhere. The voice reads on all the same; the page follows again once the voice is on what is shown, or the way
 * back is taken. Times are of one clock, in ms. `changed` is called when [lost] may have. One thread.
 */
class VoiceFollow(private val changed: () -> Unit = {}) {
    /** Where the voice is to the reader's eye: on what is shown, about to be or at its edge, or elsewhere. */
    enum class Sight { HERE, NEAR, GONE }

    /** The page stands where the reader put it. */
    var held = false
        private set
    /** Held, and the voice is elsewhere. */
    var away = false
        private set(value) { if (field != value) { field = value; if (!value) hushed = false; changed() } }
    /** The way back was put away, till the page follows again. */
    private var hushed = false
    /** The finger is on the text. */
    private var touching = false
    /** Until when a turn is the voice's own. */
    private var ownUntil = 0L
    /** When the reader went elsewhere by a jump whose page is still to come; 0: none is. */
    private var jumpedAt = 0L

    /** The way back to the voice is to be offered. */
    val lost: Boolean get() = away && !hushed

    /** The page is about to be turned under the voice. */
    fun turns(now: Long) { ownUntil = now + OWN_MS }

    /**
     * Another page is shown. `turn`: turned, by the reader or by [turns]; else only handed over: gone to, laid out anew, or a page
     * shown quickly come whole, which is the reader's doing after a jump alone. `voices`: scrolled text moved on to it under the voice.
     */
    fun turned(turn: Boolean, voices: Boolean, now: Long) {
        if (voices) return
        if (turn && now < ownUntil) { ownUntil = 0L; return }
        if (jumpedAt != 0L && now - jumpedAt < COMES_MS) { jumpedAt = 0L; held = true; return }
        if (turn) held = true
    }

    /** Contents, Go to page, a search's find, a link or the way back: the page that comes is the reader's. */
    fun jumped(now: Long) {
        held = true
        touching = false
        ownUntil = 0L
        jumpedAt = now
    }

    /** Scrolled by hand, and the finger lifted. */
    fun looked() { held = true; touching = true }
    fun lifted() { touching = false }

    /** Scrolled text glides by itself from what the reader did. */
    fun glides() { held = true }

    /** Where the voice is, told at every tick; `quiet`: nothing of the reader's is under way on the page. */
    fun sees(sight: Sight, quiet: Boolean, now: Long) {
        if (!held || jumpedAt != 0L && now - jumpedAt < WAITS_MS) return
        if (sight == Sight.HERE && quiet && !touching) onPage() else away = sight == Sight.GONE
    }

    /** The page follows the voice: the way back taken, or the voice sent somewhere. */
    fun follows() {
        jumpedAt = 0L
        touching = false
        onPage()
    }

    /** A jump's page that is still to come is the reader's all the same. */
    private fun onPage() {
        held = false
        away = false
    }

    /** The way back is put away, for as long as the page is the reader's. */
    fun hush() { hushed = true; changed() }

    private companion object {
        const val OWN_MS = 1200L
        /** A jump's page may take this long to come; so long the page still shown says nothing; a jump to the same page brings none. */
        const val COMES_MS = 10_000L
        const val WAITS_MS = 2500L
    }
}
