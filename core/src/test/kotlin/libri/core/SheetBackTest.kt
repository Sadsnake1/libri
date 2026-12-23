package libri.core

import libri.core.reader.PAPER_KINDS
import libri.core.reader.PaperKind
import libri.core.reader.TileKind
import libri.core.reader.paperLayers
import libri.core.reader.sheetBack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The back of a sheet, as the Curl shows it. */
class SheetBackTest {
    @Test fun onionskinsBackHasNoLinesOfThePageUnderIt() {
        for (dark in listOf(false, true)) {
            val front = paperLayers(PaperKind.ONION, dark)
            assertTrue(front.any { it.tile?.kind == TileKind.GHOST })
            val back = sheetBack(front)
            assertFalse(back.any { it.tile?.kind == TileKind.GHOST })
            assertEquals(front.filter { it.tile?.kind != TileKind.GHOST }, back)
        }
    }

    @Test fun everyOtherPapersBackIsItsFront() {
        for (kind in PAPER_KINDS - PaperKind.ONION) for (dark in listOf(false, true)) {
            assertEquals(kind, paperLayers(kind, dark), sheetBack(paperLayers(kind, dark)))
        }
    }
}
