package libri.app

import libri.app.page.Voice
import libri.app.screens.reader.VoiceMarks
import libri.engine.book.Page
import libri.engine.layout.HitTest
import libri.engine.place.Place
import libri.engine.render.DisplayList
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

/** What is faint on a page the reader turns to while a voice reads: all that is still to be read, and nothing else. */
class VoiceStandsTest {
    /** Page `index` of `chapter`, its words from node 10 * index; the chapter's third page is its last. */
    private fun page(chapter: Int, index: Int) =
        Page(chapter, index, 3, DisplayList(), Place(chapter, 10 * index, 0), 0.0, 0, 9, end = if (index < 2) Place(chapter, 10 * (index + 1), 0) else null)

    private fun stands(p: Page, at: Place) = VoiceMarks.standing(p, at, null)

    @Test fun aPageAheadIsFaintWholeAndOneBehindInFullInk() {
        val at = Place(2, 14, 3)
        assertNull(stands(page(2, 0), at))
        val ahead = stands(page(2, 2), at)!!
        assertEquals(0f, ahead.top, 0f)
        assertEquals(0f, ahead.foot, 0f)
        assertNull(stands(page(1, 2), at))
        assertEquals(0f, stands(page(3, 0), at)!!.foot, 0f)
    }

    @Test fun aPageReadToItsLastWordIsInFullInkAndTheNextStillFaint() {
        val at = Place(2, 10, 0)
        assertNull(stands(page(2, 0), at))
        assertEquals(0f, stands(page(2, 1), at)!!.foot, 0f)
    }

    @Test fun thePageTheVoiceIsInStandsAsItWasLaidOut() {
        val p = page(2, 1)
        val none = FloatArray(0)
        val edge = HitTest.Edge(120f, 300f, 340f, false)
        assertSame(edge, VoiceMarks.standing(p, Place(2, 14, 3), Voice.Part(p, none, none, none, edge) { 0f }))
        assertNull(VoiceMarks.standing(p, Place(2, 14, 3), Voice.Part(p, none, none, none, null) { 0f }))
    }
}
