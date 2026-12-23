package libri.app.page

import android.graphics.Canvas
import android.graphics.PointF
import libri.app.ink.PageLetters

/**
 * What a [PageView] shows: pages of text, a PDF or a comic. Offsets are -1, 0, +1 from the current page; a source
 * prepares pages off the main thread and calls [Listener.onReady] when one can be drawn.
 */
interface PageSource {
    /** False at the book's first page (for -1) or last page (for +1). */
    fun has(offset: Int): Boolean

    /** A turn waits for this rather than showing bare paper. */
    fun ready(offset: Int): Boolean = true

    /** The page's height in view px when scrolled end to end; 0 when not known (the text area then). */
    fun scrolledHeight(offset: Int): Float = 0f

    /** The page's line tops in view px (scrolled text rests on one); null when not known. */
    fun rowTops(offset: Int): FloatArray? = null

    /** The foot of each line box in [rowTops], in view px; null when not known. */
    fun rowBottoms(offset: Int): FloatArray? = null

    /**
     * Whether the page is its chapter's last (its file's, or the last before a contents entry that starts a page).
     * Scrolled text leaves the rest of its area empty and stops there.
     */
    fun endsChapter(offset: Int): Boolean = false

    /** Whether a contents entry begins on the page (scrolled text does not run it on under a short page). */
    fun opensEntry(offset: Int): Boolean = false

    /** The next chapter's name, where scrolled text pulled past this one's end goes; null at the end or when not known. */
    fun nextChapter(offset: Int): String? = null

    fun openNextChapter(offset: Int) {}

    /** Draws the page at the canvas's origin; false when not ready yet (the view then shows paper alone). */
    fun draw(canvas: Canvas, offset: Int, textColor: Int): Boolean

    /** Whether the page has any text to ink; a cover picture has none. */
    fun hasText(offset: Int): Boolean = true

    /** The page's text without its pictures: ink goes on text, never on a picture. */
    fun drawText(canvas: Canvas, offset: Int, textColor: Int): Boolean = draw(canvas, offset, textColor)

    /** The page's pictures alone; line art takes `textColor` (AndroidPen.picture). */
    fun drawPictures(canvas: Canvas, offset: Int, textColor: Int) {}

    /** The page's lines in view px, for the lab inks (FootStrip); null when it has no text. */
    fun letters(offset: Int): PageLetters? = null

    /** Stable per page: seeds the ink's specks. */
    fun seed(offset: Int): Int = offset

    /** The page at `offset` is now the current one. */
    fun turn(offset: Int)

    fun size(width: Int, height: Int)

    /** True for text drawn through the ink effect; false for PDF and comics. */
    val inked: Boolean
    var listener: Listener?

    /**
     * The shown page for TalkBack (PageAccess): a piece per paragraph in reading order. `done` comes on the main thread,
     * or not at all when the page changed meanwhile (the view asks again).
     */
    fun speakable(width: Int, height: Int, done: (List<Spoken>) -> Unit) = done(emptyList())

    /** E.g. "Page 12 of 300". */
    fun pageLabel(): String = ""

    interface Listener {
        fun onReady(offset: Int)

        /** A picture of the page was decoded: redraw without inking again (the ink holds letters only). */
        fun onPicture(offset: Int)
    }
}

/** A piece of the shown page for TalkBack: its words, its bounds in view px and a point of the first link in it, if any. */
class Spoken(val text: String, val left: Float, val top: Float, val right: Float, val bottom: Float, val link: PointF? = null)
