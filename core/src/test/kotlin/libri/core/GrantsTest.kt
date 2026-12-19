package libri.core

import libri.core.library.Grants
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Android keeps so many lasting permissions for an app and drops the oldest past them: Libri says so first. */
class GrantsTest {
    @Test fun saysSoBeforeAndroidWouldDropTheOldest() {
        assertEquals(512, Grants.MOST)
        assertFalse(Grants.nearMost(100))
        assertTrue("a few picks before the most", Grants.nearMost(Grants.MOST - Grants.ROOM))
        assertTrue(Grants.nearMost(600))
    }
}
