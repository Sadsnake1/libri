package libri.app

import libri.app.kit.NameFit
import org.junit.Assert.assertEquals
import org.junit.Test

/** A font's name in a list of fonts (kit/FaceName): made smaller to fit its room before it is cut. */
class NameFitTest {
    @Test fun aNameThatFitsKeepsItsSize() {
        assertEquals(1f, NameFit.share(200f, 30f, 340f, 80f), 0f)
        assertEquals(1f, NameFit.share(340f, 80f, 340f, 80f), 0f)
    }

    @Test fun aNameALittleTooWideIsMadeSmallerNotCut() {
        // "NotoSansArmenian" picked in the Aa sheet's wheel: whole on the row over it, cut to "NotoSansArme…" when picked.
        assertEquals(0.85f, NameFit.share(400f, 40f, 340f, 80f), 1e-4f)
    }

    @Test fun aFontThatDrawsFarTallerThanItsSizeIsBroughtIntoItsRow() {
        assertEquals(0.8f, NameFit.share(200f, 100f, 340f, 80f), 1e-4f)
        assertEquals("by the tighter of the two", 0.75f, NameFit.share(400f, 100f, 300f, 80f), 1e-4f)
    }

    @Test fun noNameIsMadeTooSmallToRead() {
        assertEquals(NameFit.LEAST, NameFit.share(2000f, 40f, 340f, 80f), 0f)
        assertEquals(NameFit.LEAST, NameFit.share(200f, 900f, 340f, 80f), 0f)
    }
}
