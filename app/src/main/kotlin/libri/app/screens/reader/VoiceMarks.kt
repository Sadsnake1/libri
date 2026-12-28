package libri.app.screens.reader

import android.view.Choreographer
import libri.app.kit.Tokens
import libri.app.page.Voice
import libri.core.reader.VoiceScroll
import libri.core.sync.beads.BeadMap
import libri.core.sync.beads.Spoken
import libri.engine.book.Page
import libri.engine.book.Reader
import libri.engine.layout.HitTest
import libri.engine.place.Place

/**
 * What [Listening] shows on the page: how far it is read, or the sentence read (PageView.voice), and in scrolled text the
 * text moved so the row read stays at one height (VoiceScroll) while `follows` says so. Main thread.
 */
internal class VoiceMarks(private val screen: ReaderScreen, private val follows: () -> Boolean) {
    /** What stands on the page, so the same is not laid out again at every tick; null: ask anew. */
    private var shown: Shown? = null
    /** Raised when the voice goes elsewhere or the marks go, so an answer still out does nothing. */
    private var run = 0
    /** A question is out: the next word waits for its answer, or a slow phone would only ever answer words gone by. */
    private var out = false
    /** Since when nothing is read; 0 while something is. */
    private var nothingSince = 0L
    /** Scrolled text drifts up under the voice, frame by frame, while there is something to follow. */
    private val drift = VoiceScroll.Drift()
    private var drifting = false
    private var frameAt = 0L
    private val frame = Choreographer.FrameCallback { now -> onFrame(now) }
    /** The text is being moved by this at this moment: a page it moves on to is no turn of the reader's. */
    var moves = false
        private set
    /** What the page shows now: where its row read stands is asked of it. */
    private var parts = emptyList<Voice.Part>()

    private data class Shown(val sentence: Int, val word: Int, val chapter: Int, val page: Int, val playing: Boolean, val layout: Any?)
    /** The last sentence, word and end of it shown, whatever was laid out anew since; null once the voice went elsewhere. */
    private var last: Triple<Int, Int, Place>? = null

    /** The page changed: the marks are laid out again at the next tick. */
    fun redraw() { shown = null }

    /** The voice went elsewhere: the text waits for its new place. */
    fun anew() { shown = null; last = null; parts = emptyList(); run++; out = false }

    /** The text stays where the reader put it. */
    fun still() {
        if (drifting) Choreographer.getInstance().removeFrameCallback(frame)
        drifting = false
        drift.stop()
    }

    fun clear(slow: Boolean = false) {
        still()
        anew()
        screen.page.voice(null, slow)
    }

    /** Nothing of the book is read (music, credits): the marks go, after some seconds. On E-ink they stay: the panel is drawn once less. */
    fun nothing(now: Long) {
        if (nothingSince == 0L) nothingSince = now
        if (now - nothingSince > NOTHING_MS && !Tokens.still && screen.page.voiced) clear(slow = true)
    }

    /**
     * The sentence and the word under `r`, on the page shown; `to`: where the lines under it end, the sentence's end or that of
     * one after it.
     */
    fun show(r: BeadMap.Reading, s: Spoken.Sentence, first: Int, from: Place, to: Place, playing: Boolean) {
        nothingSince = 0L
        val reader = screen.reader ?: return
        val tp = screen.pages ?: return
        val page = screen.shownPage ?: return
        // With E-ink on only the sentence: a word would redraw the panel several times a second.
        val word = if (Tokens.still) -1 else s.wordAt(r.bead, r.of)
        val now = Shown(first, word, page.chapter, page.index, playing, screen.spec?.key)
        if (now == shown || out) return
        shown = now
        out = true
        val mine = run
        // In scrolled text a sentence can run on to the page under this one, or stand on it: only then is that asked as well.
        val end = page.end
        val under = tp.next.takeIf { screen.app.settings.scrollText && it?.chapter == page.chapter && (end == null || to > end) }
        val at = if (word >= 0) s.toOf(word) else s.from
        // The voice in the middle of a page beside the shown one: how far, for a reader who turns to it.
        val beside = if (Tokens.still || !playing) null else listOf(tp.next, tp.previous).firstOrNull { it != null && it !== under && at > it.place && !readTo(it, at) }
        val before = last
        // On from the word before it, or from the sentence before: what lies between comes into ink with it.
        val since = when {
            before == null || !playing -> null
            before.first == r.sentence && word - before.second in 1..WORDS_ON -> before.third
            before.first == r.sentence - 1 && word < WORDS_ON -> s.from
            else -> null
        }
        val on = since != null || before != null && before.first == r.sentence - 1
        last = Triple(r.sentence, word, at)
        fun drawn(parts: List<Voice.Part>) {
            out = false
            // On a page looked at while the voice reads another no word comes in: nothing to move.
            val cameOn = on && parts.any { it.fresh.isNotEmpty() }
            this.parts = parts
            stood = parts
            this.at = at
            screen.page.voice(Voice(parts, inks = playing && !Tokens.still, cameOn, ::stands))
        }
        fun ask(p: Page, done: (Voice.Part?) -> Unit) = reader.spokenOn(p, from, to, if (word >= 0) s.fromOf(word) else null, at, since) { on ->
            if (mine == run) done(on?.let { part(p, it) })
        }
        // Not laid out as shown (a page shown quickly, before its chapter): asked again at the next tick.
        fun again() { out = false; shown = null }
        // The page beside, not on screen now, stands as it did when it cannot be asked.
        fun rest(parts: List<Voice.Part>) = if (beside == null) drawn(parts) else ask(beside) { b ->
            drawn(parts + listOfNotNull(b ?: stood.firstOrNull { screen.samePage(it.page, beside) }))
        }
        ask(page) { here ->
            if (here == null) again() else if (under == null) rest(listOf(here)) else ask(under) { if (it == null) again() else rest(listOf(here, it)) }
        }
    }

    /** What was shown last and where the voice had read up to: kept while the next is asked for, and while the marks fade. */
    private var stood = emptyList<Voice.Part>()
    private var at: Place? = null

    /** How far kept page `offset` is read ([Voice.stands]), asked of the pages as they stand: a page turned to is right in its first frame. */
    private fun stands(offset: Int): HitTest.Edge? {
        val tp = screen.pages ?: return null
        val p = (if (offset > 0) tp.next else if (offset < 0) tp.previous else tp.current) ?: return null
        val at = at ?: return null
        val edge = standing(p, at, stood.firstOrNull { screen.samePage(it.page, p) }) ?: return null
        return HitTest.Edge(edge.x, edge.top + tp.top, edge.foot + tp.top, edge.left)
    }

    /** What a page shows, in the view's px across, and from the page's top down. */
    private fun part(page: Page, on: Reader.SpokenOn): Voice.Part {
        val tp = screen.pages
        val scale = tp?.scale ?: 1f
        val left = tp?.left ?: 0f
        fun px(r: FloatArray) = FloatArray(r.size) { i -> r[i] * scale + if (i % 2 == 0) left else 0f }
        val edge = on.edge?.let { HitTest.Edge(it.x * scale + left, it.top * scale, it.foot * scale, it.left) }
        return Voice.Part(page, px(on.lines), px(on.word), px(on.fresh), edge) { screen.topOf(page) ?: Float.NaN }
    }

    /** Scrolled text: moved so the row read stands where it should. Asked at every tick, so a page that was not here yet is no end of it. */
    fun hold() {
        if (drifting || !follows()) return
        if (Tokens.calm) { row()?.let { r -> r.by(VoiceScroll.by(r.top, r.foot, r.high)) }; return }
        if (behind() == 0f) return
        drifting = true
        frameAt = 0L
        Choreographer.getInstance().postFrameCallback(frame)
    }

    /** The row read as it stands now, from the text area's top, how far along it the voice is, and the area's height. */
    private class Row(val top: Float, val foot: Float, val along: Float, val high: Float)

    private fun Row.by(px: Float) { if (px != 0f && !atEnd(px)) move(px) }

    /** At the chapter's end the voice reads on down to the foot. */
    private fun atEnd(by: Float): Boolean = by > 0 && screen.page.chapterEndSeen()

    private fun row(): Row? {
        val at = parts.firstOrNull { it.edge != null && !it.top().isNaN() } ?: return null
        val edge = at.edge ?: return null
        val area = screen.area()
        val top = at.top() - area[1]
        val along = ((edge.x - area[0]) / maxOf(1f, area[2] - area[0])).let { if (edge.left) 1 - it else it }
        return Row(top + edge.top, top + edge.foot, along, area[3] - area[1])
    }

    /** Where the row read stands, from the text area's top: its top, its foot and the area's height; null while that is not known. */
    fun stands(): Triple<Float, Float, Float>? = row()?.let { Triple(it.top, it.foot, it.high) }

    private fun behind(): Float = row()?.let { VoiceScroll.ahead(it.top, it.foot, it.along, it.high) }?.takeIf { !atEnd(it) } ?: 0f

    private fun onFrame(now: Long) {
        if (!drifting) return
        val s = if (frameAt == 0L) 0f else (now - frameAt) / 1e9f
        frameAt = now
        val by = behind()
        val r = row()
        if (!follows() || r == null || by == 0f && !drift.moves) { still(); return }
        val px = drift.step(by, r.foot - r.top, s)
        if (px != 0 && (atEnd(px.toFloat()) || !move(px.toFloat()))) { still(); return }
        Choreographer.getInstance().postFrameCallback(frame)
    }

    /** The text up by `by` px, never past the chapter's end. */
    private fun move(by: Float): Boolean {
        moves = true
        try { return screen.page.follow(-by) } finally { moves = false }
    }

    internal companion object {
        /** Nothing of the page is read: a row of no height at its top. */
        private val TO_COME = HitTest.Edge(0f, 0f, 0f, false)

        /** Whether page `p` is read to its end when the voice has read up to `at`. */
        fun readTo(p: Page, at: Place): Boolean = at.chapter > p.chapter || at.chapter == p.chapter && p.end.let { it != null && at >= it }

        /** Where what is not read yet begins on page `p`, null for nowhere: as `known` has it, else all of the page or none by its place. */
        fun standing(p: Page, at: Place, known: Voice.Part?): HitTest.Edge? = if (known != null) known.edge else if (readTo(p, at)) null else TO_COME

        /** Nothing read for this long: the marks go. Shorter, and a pause between chapters would flash the page. */
        private const val NOTHING_MS = 4000L
        /** The voice is on from the word before when it is no further than so many words: a tick may miss one. */
        private const val WORDS_ON = 4
    }
}
