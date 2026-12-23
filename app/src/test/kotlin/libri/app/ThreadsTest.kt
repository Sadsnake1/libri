package libri.app

import libri.app.shell.Threads
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger

/** Waiting for the database thread. */
class ThreadsTest {
    private val threads = Threads()

    @Test fun whatTheDatabaseThreadWasTooBusyToBeginIsNotDoneLater() {
        // A pair said not to be kept, and kept after all, would stand with its map deleted.
        val free = CountDownLatch(1)
        threads.store { free.await() }
        val done = AtomicInteger()
        assertNull(threads.stored(50) { done.incrementAndGet() })
        free.countDown()
        assertEquals("done", threads.stored { "done" })
        assertEquals(0, done.get())
    }

    @Test fun whatWasBegunIsWaitedFor() {
        assertEquals(7, threads.stored(1000) { Thread.sleep(1500); 7 })
    }
}
