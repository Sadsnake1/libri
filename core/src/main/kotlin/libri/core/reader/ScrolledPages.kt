package libri.core.reader

/**
 * Scrolled text as numbers, in px from the text area's top: the kept pages one under another, the shown one moved up by
 * [y]. A chapter's end and start are walls: past the end a finger pulls towards the next chapter; a gesture begun at the
 * start goes back past it. The view moves and draws it (ScrolledText). Main thread.
 */
class ScrolledPages(private val pages: Pages) {
    /** The kept pages by offset: -1 the one before, 0 the shown one, 1 the next. */
    interface Pages {
        /** Whether there is a page at `offset`, here or still coming. */
        fun has(offset: Int): Boolean

        fun ready(offset: Int): Boolean

        /** How far its text and pictures go down from its top, in px; 0 when not known. */
        fun height(offset: Int): Float

        /** Where each of its lines starts, from its top, in px; null when not known (a picture page). */
        fun rowTops(offset: Int): FloatArray?

        /** Where each of those lines' boxes ends; null when not known. */
        fun rowBottoms(offset: Int): FloatArray?

        /** Its chapter's last page (its file's, or the last before a chapter that begins on a page of its own). */
        fun endsChapter(offset: Int): Boolean

        /** Whether a chapter of the contents begins on it. */
        fun opensEntry(offset: Int): Boolean

        fun chapterAfter(offset: Int): Boolean

        /** Whether a turn is playing: the text holds still until it ends. */
        val turning: Boolean

        /** The next page (1) or the one before (-1) becomes the shown one. */
        fun turn(direction: Int)
    }

    /** The text area's height, in px; 0 when the pages turn rather than scroll. */
    var band = 0f
        private set

    /** How far the shown page stands moved up, in px: 0 at its place, never past its height. */
    var y = 0f
        private set

    val scrolling: Boolean get() = band > 0f

    /** Whether a move has run the text since the last turn or jump; until then the page shows alone, as a turned one. */
    var free = false
        private set

    /** Whether the page shown after a turn or a jump was short ([shortBelow]). */
    private var short = false

    /** Whether the gesture going on began at the chapter's start, and may go back past it. */
    private var passStart = false

    /** How far the finger has pulled past a chapter's end, in px; the text moves only [pullShift]. */
    var pull = 0f
        private set

    /** How much of the last move the end wall kept back, in px. */
    private var heldBack = 0f

    /** Whether the gesture began with the chapter's end seen: only then may it pull, so a long swipe opens nothing. */
    private var pullable = false

    /** Whether the last move was stopped by a wall: a fling then stops, waiting for no page. */
    private var walled = false

    /** What a motion could not move yet (its next page still coming), and for how many frames it has waited. */
    private var owed = 0f
    private var waits = 0

    /** [endWall] cached for the pages kept, and whether the next was here then. */
    private var wall = Float.NaN
    private var wallKnown = false
    private var wallReady = false

    /** A band of 0 turns the pages again. */
    fun area(band: Float) {
        this.band = band
        free = false
        short = false
        stopMotion()
        place(0f)
    }

    /** The shown page after a turn or a jump, `landing` px up from its top ([landing]). */
    fun toTop(landing: Float = 0f) {
        stopMotion()
        free = false
        place(-landing)
        short = shortBelow(landing)
    }

    /** The kept pages changed without a move: the cached wall goes. */
    fun pagesChanged() {
        wallKnown = false
    }

    fun touchDown() {
        wallKnown = false
        pull = 0f
        passStart = opensChapter() && y >= -1f
        pullable = endSeen() >= 0
    }

    /**
     * The finger moved the text `dy` px: as [scrollBy], but what the end wall keeps back becomes [pull] when allowed;
     * moving back down undoes the pull before the text moves. False when nothing moved or pulled.
     */
    fun drag(dy: Float): Boolean {
        if (pull > 0f) {
            if (dy < 0f) { pull -= dy; return true }
            pull -= dy
            if (pull >= 0f) return true
            val rest = -pull
            pull = 0f
            scrollBy(rest)
            return true
        }
        val moved = scrollBy(dy)
        if (dy < 0f && pullable && heldBack > 0f && endSeen() >= 0 && pages.chapterAfter(endSeen())) {
            pull = heldBack
            return true
        }
        return moved
    }

    /** How far the text moves up for the pull, in px: a little of the finger's way, at most a share of the area. */
    fun pullShift(): Float = minOf(pull * PULL_GIVE, band * PULL_MOST)

    fun pulledEnough(): Boolean = pull > 0f && pullShift() >= band * PULL_OPENS

    /** The finger lifted: the offset of the chapter's last page (0 or 1) when the pull opens the next, else -1. */
    fun release(): Int {
        val open = if (pulledEnough()) endSeen() else -1
        pull = 0f
        return open
    }

    /** With the text at its end wall, the offset of the chapter's last page among those kept (0 or 1); else -1. */
    fun endSeen(): Int {
        val w = endWall() ?: return -1
        if (y > w + 1f) return -1
        return if (pages.endsChapter(0)) 0 else 1
    }

    /** Where the chapter's last line ends in the area; NaN when its end is not among the pages kept. */
    fun chapterFoot(): Float = when {
        pages.endsChapter(0) -> y + textHeight(0)
        pages.has(1) && pages.ready(1) && pages.endsChapter(1) -> y + pageHeight(0) + textHeight(1)
        else -> Float.NaN
    }

    /** Moves the text `dy` px (up below 0), turning pages as they pass the top; false when stopped where it was. */
    fun scrollBy(dy: Float): Boolean {
        heldBack = 0f
        if (!scrolling || dy == 0f || pages.turning) return false
        var to = y + dy
        // Where the text stood before this move (a page turned to in the move is entered at its edge).
        var from = y
        var turned = false
        walled = false
        // Page by page, so one long move crosses no wall unseen.
        while (true) {
            // Text found past a wall known only once its page came stops where it is.
            if (dy < 0f) endWall()?.let { w ->
                if (to < w) {
                    val held = if (from >= w - 0.5f) w else from
                    heldBack = held - to
                    to = held
                    walled = true
                }
            }
            if (dy > 0f && !passStart && opensChapter() && to > 0f) { to = 0f; walled = true }
            if (to <= -pageHeight(0) && pages.has(1) && pages.ready(1)) {
                val h = pageHeight(0)
                pages.turn(1)
                to += h
                from = 0f
            } else if (to > 0f && pages.has(-1) && pages.ready(-1)) {
                // Back into another chapter, the gesture's pass is spent.
                if (opensChapter()) passStart = false
                pages.turn(-1)
                to -= pageHeight(0)
                from = -pageHeight(0)
            } else break
            wallKnown = false
            turned = true
        }
        // At the book's end the last page stays at its place; a next page not here yet holds the text where it is.
        val floor = when {
            !pages.has(1) -> 0f
            !pages.ready(1) -> minOf(from, 0f)
            else -> -pageHeight(0) + 0.5f
        }
        to = to.coerceIn(floor, 0f)
        if (to == y && !turned) return false
        free = true
        place(to)
        return true
    }

    fun stopMotion() {
        owed = 0f
        waits = 0
    }

    /**
     * One frame of a motion moving the text `dy` px plus what earlier frames owe. [WAITING] while the next page is still
     * coming (owed, for up to [WAIT_FRAMES] frames, rather than stopping half way); [STOPPED] at a wall or the book's end.
     */
    fun step(dy: Float): Int {
        val d = dy + owed
        if (d == 0f) return STILL
        if (scrollBy(d)) {
            owed = 0f
            return MOVED
        }
        if (!walled && pages.has(if (d < 0f) 1 else -1) && waits < WAIT_FRAMES) {
            owed = d
            waits++
            return WAITING
        }
        owed = 0f
        return STOPPED
    }

    /**
     * Where a fling at `vy` px/s that would stop at `end` should glide to instead: a wall it would run past, or the line
     * nearest `end` within a quarter of the area; null to let it run and rest on a line after.
     */
    fun aim(vy: Float, end: Float): Float? {
        val wallStop = when {
            vy < 0f -> endWall()?.takeIf { end < it && y >= it - 0.5f }
            vy > 0f && !passStart && opensChapter() && end > 0f -> 0f
            else -> null
        }
        if (wallStop != null) return wallStop
        val rest = lineRest(end) ?: return null
        return if (Math.abs(rest - end) < band / 4f) rest else null
    }

    /** The scroll nearest `at` that puts a kept page's line top at the area's top; null when none is known. */
    fun lineRest(at: Float): Float? {
        var best = Float.NaN
        forEachStop(previous = true) { s -> if (best.isNaN() || Math.abs(s - at) < Math.abs(best - at)) best = s }
        return if (best.isNaN()) null else best
    }

    /** How far a page's scroll moves the text: to the next page's top (1), or back to the previous page's (-1). */
    fun pageDistance(direction: Int): Float = if (direction > 0) pageHeight(0) + y else pageHeight(-1) - y

    /**
     * How far above the area's top a turn on leaves the next page: its first line not wholly seen comes to the top, so
     * nothing seen shows again; 0 when the shown page was seen alone, ends its chapter, or all of the next was seen.
     */
    fun landing(): Float {
        if (!scrolling || !runsOn() || !pages.ready(1) || pages.endsChapter(0)) return 0f
        val tops = pages.rowTops(1) ?: return 0f
        val feet = pages.rowBottoms(1)
        val seen = band - (y + pageHeight(0))
        for (i in tops.indices) {
            if (!whole(tops[i], rowFoot(tops, feet, i, textHeight(1)), seen)) return if (tops[i] > 0f && tops[i] < pageHeight(1)) tops[i] else 0f
        }
        return 0f
    }

    /** Whether the next page's lines show under the shown one: once moved, or under a short page within a chapter. */
    fun runsOn(): Boolean {
        if (free) return true
        if (!short) return false
        return pages.ready(1) && !pages.opensEntry(1)
    }

    /** How far down the text is seen: the area's foot while the pages run on, else the shown page's end. */
    fun seenFoot(): Float = if (runsOn()) band else minOf(band, y + pageHeight(0))

    /** As far as its text goes; a chapter's last page stands the whole area, so the next starts as on a page of its own. */
    fun pageHeight(offset: Int): Float = if (pages.endsChapter(offset)) band else textHeight(offset)

    fun offsetOf(offset: Int): Float = when {
        !scrolling -> 0f
        offset < 0 -> -pageHeight(-1)
        offset > 0 -> pageHeight(0)
        else -> 0f
    }

    /** The kept page shown at `at` px down the area: 1 under the shown one, else 0. */
    fun pageAt(at: Float): Int = if (scrolling && runsOn() && at >= y + pageHeight(0) && pages.ready(1)) 1 else 0

    private fun place(to: Float) {
        y = to
        wallKnown = false
    }

    /** Whether the page shown from `landing` leaves more than [SHORT_PAGE] empty inside its chapter: the next fills it. */
    private fun shortBelow(landing: Float): Boolean {
        if (!scrolling || pages.endsChapter(0)) return false
        return band - (pageHeight(0) - landing) > band * SHORT_PAGE
    }

    /** Where scrolling stops at the chapter's end, its last line whole at the foot; null when it ends elsewhere. */
    private fun endWall(): Float? {
        if (!scrolling) return null
        val ready = pages.ready(1)
        if (!wallKnown || ready != wallReady) {
            wallKnown = true
            wallReady = ready
            wall = endWallNow()
        }
        return if (wall.isNaN()) null else wall
    }

    private fun endWallNow(): Float {
        val exact = when {
            pages.endsChapter(0) -> band - textHeight(0)
            pages.has(1) && pages.ready(1) && pages.endsChapter(1) -> band - pageHeight(0) - textHeight(1)
            else -> return Float.NaN
        }
        if (exact >= 0f) return 0f
        // The least scrolled line stop at or past the exact place.
        var best = Float.NaN
        forEachStop(previous = false) { s -> if (s <= exact + 0.5f && (best.isNaN() || s > best)) best = s }
        return if (best.isNaN()) exact else best
    }

    /** Whether the shown page opens its chapter: scrolling back stops at its top. */
    private fun opensChapter(): Boolean = scrolling && pages.has(-1) && pages.endsChapter(-1)

    /** Each scroll putting a line's top at the area's top: the shown and next pages, and with `previous` the one before. */
    private inline fun forEachStop(previous: Boolean, at: (Float) -> Unit) {
        pages.rowTops(0)?.let { tops -> for (t in tops) at(-t) }
        if (pages.has(1) && pages.ready(1)) pages.rowTops(1)?.let { tops -> val top = pageHeight(0); for (t in tops) at(-(top + t)) }
        if (previous && pages.ready(-1)) pages.rowTops(-1)?.let { tops -> val top = -pageHeight(-1); for (t in tops) at(-(top + t)) }
    }

    /** How far a page's text goes, to its last line's foot; the area's height when not known. */
    private fun textHeight(offset: Int): Float {
        val h = pages.height(offset)
        return if (h > 0f) minOf(h, band) else band
    }

    private fun rowFoot(tops: FloatArray, feet: FloatArray?, i: Int, end: Float): Float =
        if (feet != null && i < feet.size) feet[i] else if (i + 1 < tops.size) tops[i + 1] else end

    /** Whether a line's letters were seen whole above `seen` (the space under them may have been cut). */
    private fun whole(top: Float, foot: Float, seen: Float): Boolean = top + (foot - top) * LETTERS_DOWN <= seen + 0.5f

    companion object {
        /** What [step] did. */
        const val MOVED = 0
        const val STILL = 1
        const val WAITING = 2
        const val STOPPED = 3

        const val WAIT_FRAMES = 30

        /** The share of the area a page shown after a turn may leave empty before the next page's lines fill it. */
        const val SHORT_PAGE = 0.1f

        /** How far down a line's box its letters go, descenders and all. */
        const val LETTERS_DOWN = 0.9f

        /** How much of the pull the text follows, and the most of the area it moves for it. */
        const val PULL_GIVE = 0.5f
        const val PULL_MOST = 0.15f

        /** The pull, as a share of the area, at which letting go opens the next chapter. */
        const val PULL_OPENS = 0.08f
    }
}
