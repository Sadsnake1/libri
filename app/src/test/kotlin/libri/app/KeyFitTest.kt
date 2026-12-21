package libri.app

import libri.app.kit.keyFit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A wide key's words and icon in the room it has, in dp. */
class KeyFitTest {
    /** Aa's Navigation and Ink & Paper on a phone 384 dp wide: 82 and 89 dp of words, 120 for them and the icon's 28. */
    @Test fun twoKeysToARowKeepTheirIconsAtFullSize() {
        for (words in listOf(82f, 89f)) keyFit(words, 28f, 120f).let {
            assertTrue(it.withIcon)
            assertEquals(1f, it.share, 0f)
        }
    }

    @Test fun wordsShrinkBeforeTheIconGoesAndTheIconGoesBeforeTheDots() {
        val narrow = keyFit(89f, 28f, 108f)
        assertTrue(narrow.withIcon)
        assertTrue("smaller, and in its room", narrow.share < 1f && 89f * narrow.share <= 80f)

        val narrower = keyFit(100f, 28f, 104f)
        assertFalse("at the least size still too wide beside it", narrower.withIcon)
        assertEquals("whole without it", 1f, narrower.share, 0f)

        assertEquals("no smaller than that: dots", 0.8f, keyFit(200f, 28f, 104f).share, 0f)
    }

    @Test fun aKeyWithNoIconHasNone() {
        assertFalse(keyFit(50f, 0f, 104f).withIcon)
    }
}
