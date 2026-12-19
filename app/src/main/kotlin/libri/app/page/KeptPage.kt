package libri.app.page

import android.graphics.Bitmap
import android.graphics.RenderNode
import libri.app.ink.neverDarkened
import libri.core.reader.HighlightLine

/** One of a PageView's kept pages (-1, 0, +1): its layer, inked picture and clean-to-ink fade. Main thread, except [wanted]. */
internal class KeptPage(name: String) {
    val node = RenderNode(name)
    var recorded = false
    /** The page's marks in view px: four numbers and an ARGB color each. */
    var rects = FloatArray(0)
    var colors = IntArray(0)
    /** E-ink by day: each rectangle's line (MarkerLines), its band flat; null, a highlighter's stroke. */
    var lines: Array<HighlightLine>? = null
    /** Bumped whenever the page's content changes, so its inked picture is made again. */
    var content = 0
    var inked: Bitmap? = null
    var inkedFor = ""
    /** PageSource.seed of the page the inked picture is of. */
    var inkedSeed = 0
    var asked = ""
    /** The ink key last made for this slot (PageView.inkKey) and the look, content and size it was made of. */
    var key = ""
    var keyLook = Int.MIN_VALUE
    var keyContent = 0
    var keyWidth = -1
    var keyHeight = -1
    /** The ink key the slot wants now, set every frame: the ink thread reads it before baking. */
    @Volatile var wanted = ""
    /** Counts the page's decoded pictures (onPicture): its Curl still is made again, its ink kept. */
    var pictures = 0
    /** Inking failed: its text is drawn clean. */
    var failed = false
    /** The same text came again (a picture arrived, the paper changed): the old inked picture stands in until rebaked. */
    var standIn = false
    /** The last recording drew the text clean; the ink fades in over it when it comes. */
    var showedClean = false
    /** PageSource.seed of the page that clean recording drew. */
    var cleanSeed = 0
    /**
     * The last recording left the text out while holding for its ink. It is valid only where it was drawn and while
     * the hold lasts, else a page turned away and back would show bare paper until its ink came.
     */
    var heldBack = false
    /** The PageView.frame this page was last drawn in; -1 when not drawn since it was last made. */
    var drawnAt = -1L
    /** Uptime ms the clean-to-ink fade began; 0 for none. */
    var fadeFrom = 0L
    /**
     * A new layout's page (a setting changed) replaces the shown one only once inked, until this uptime ms at most; 0
     * when nothing waits. A setting change thus swaps finished pages with no bare paper or clean text between.
     */
    var swapUntil = 0L
    /** Clean text and inked picture in separate layers, so a fade only sets their alpha. */
    val clean = RenderNode("clean").neverDarkened().apply { setHasOverlappingRendering(false) }
    val ink = RenderNode("inked").neverDarkened().apply { setHasOverlappingRendering(false) }
    var inkOf: Bitmap? = null

    fun changed() { recorded = false; content++; failed = false; standIn = false; showedClean = false; fadeFrom = 0L; heldBack = false; swapUntil = 0L }

    /** Lets the inked picture go for good (a new look, a page turned away). */
    fun dropInk() {
        inked = null; inkedFor = ""; asked = ""; standIn = false; showedClean = false; fadeFrom = 0L; recorded = false; heldBack = false
        inkOf = null; ink.discardDisplayList(); clean.discardDisplayList()
    }
}
