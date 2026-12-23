package libri.app

import libri.app.screens.sync.SlowSheet
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/** "Finding this place…" and the jump it stands for: which of the two is first. */
class SlowSheetTest {
    /** As a Sheet is: its host is there from the moment it is shown. */
    private class Window { lateinit var host: String; fun finish() { host.length } }

    /** Libri ended here once ("lateinit property host has not been initialized"): the sheet was finished with no window yet. */
    @Test fun aJumpOverBeforeTheSheetIsShownLeavesItAlone() {
        val sheet = Window()
        // What ended Libri, still so if it is asked.
        assertThrows(UninitializedPropertyAccessException::class.java) { sheet.finish() }
        var shows = 0
        val slow = SlowSheet({ shows++ }, sheet::finish)
        slow.over(gone = false)
        // The time to show it comes after the jump is over.
        slow.due()
        assertEquals(0, shows)
    }

    @Test fun aSlowJumpShowsItAndTakesItAwayOnce() {
        val did = ArrayList<String>()
        val slow = SlowSheet({ did += "shown" }, { did += "finished" })
        slow.due()
        slow.over(gone = false)
        assertEquals(listOf("shown", "finished"), did)
    }

    @Test fun oneCalledOffOrWithItsWindowGoneIsNotFinished() {
        val did = ArrayList<String>()
        val slow = SlowSheet({ did += "shown" }, { did += "finished" })
        slow.due()
        slow.over(gone = true)
        slow.due()
        assertEquals(listOf("shown"), did)
    }
}
