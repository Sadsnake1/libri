package libri.core

import libri.core.audio.DecoderRoom
import libri.core.audio.KeptWays
import libri.core.audio.Pool
import libri.core.audio.Quickest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** How many decoders run side by side is found by trying (core/audio/Quickest). */
class QuickestTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun tried(most: Int, seconds: (Int) -> Double): List<Int> {
        val q = Quickest(most)
        return List(6) { q.next().also { p -> q.took(p, 600.0, seconds(p)) } }
    }

    @Test fun manyAreTakenWhereManyAreSooner() = assertEquals(listOf(4, 1, 8, 2, 8, 8), tried(8) { 12.0 / it })
    @Test fun oneIsTakenWhereOneIsSoonest() = assertEquals(listOf(4, 1, 8, 2, 1, 1), tried(8) { if (it == 1) 7.6 else 16.0 })
    @Test fun noMoreThanThePhoneHas() = assertEquals(listOf(1, 2, 2, 2, 2, 2), tried(2) { 12.0 / it })

    @Test fun aShortStretchSaysNothing() {
        val q = Quickest(8)
        q.took(4, 30.0, 90.0)
        assertEquals(0, q.best)
        assertEquals(4, q.next())
    }

    @Test fun whatWasFoundIsTakenFromTheFirstStretchTillThePhoneIsUpdated() {
        val file = tmp.newFile()
        val ways = KeptWays(file, "one")
        assertEquals(0, ways.of("audio/mpeg 2"))
        val q = Quickest(8, ways.of("audio/mpeg 2"))
        for (p in listOf(4, 1, 8, 2)) { assertEquals(false, q.told); assertEquals(p, q.next()); q.took(p, 600.0, 12.0 / p) }
        assertEquals(true, q.told)
        ways.keep("audio/mpeg 2", q.best)
        ways.keep("audio/mp4a-latm 1", 1)
        val again = Quickest(8, KeptWays(file, "one").of("audio/mpeg 2"))
        assertEquals(listOf(8, 8), List(2) { again.next().also { again.took(it, 600.0, 90.0) } })
        assertEquals(1, KeptWays(file, "one").of("audio/mp4a-latm 1"))
        assertEquals(0, KeptWays(file, "two").of("audio/mpeg 2"))
        KeptWays(file, "two").keep("audio/mpeg 2", 4)
        assertEquals(0, KeptWays(file, "one").of("audio/mpeg 2"))
        // Not a number this phone can take: found anew.
        assertEquals(1, Quickest(2, 8).next())
    }
}

/** What the decoding keeps between stretches (core/audio/Pool), and how large its buffers are. */
class PoolTest {
    @Test fun anAudiobookOfSixtyFilesHoldsOneKindsDecodersAndTwoFilesExtractors() {
        var made = 0
        val gone = ArrayList<Int>()
        val pool = Pool<Int>(4) { gone += it }
        val last = ArrayDeque<String>()
        for (file in 0 until 60) {
            last += "file $file"; if (last.size > 2) last.removeFirst()
            pool.keepOnly(last.toSet())
            repeat(3) { val own = List(4) { pool.take("file $file") ?: made++ }; own.forEach { pool.putBack("file $file", it) } }
            assertEquals(4 * (file + 1), made)
            assertTrue(made - gone.size <= 8)
        }
        assertEquals(null, pool.take("file 10"))
        pool.close()
        assertEquals((0 until 240).toList(), gone.sorted())
        val few = Pool<Int>(1) { gone += it }
        few.putBack("a", 1000); few.putBack("a", 1001)
        assertEquals(1001, gone.last())
        assertEquals(1000, few.take("a"))
    }

    @Test fun theBuffersAreAsLargeAsTheFramesNeed() {
        assertEquals(65_536, DecoderRoom.input(1500, 1))
        assertEquals(100_000, DecoderRoom.input(100_000, 1))
        // Sixty-four frames of what the file says, not of the least a buffer has: 128 KB, not 4 MB.
        assertEquals(64 * 2048, DecoderRoom.input(1500, 64))
        assertEquals(64 * 8192, DecoderRoom.input(0, 64))
        assertEquals(65_536, DecoderRoom.input(100, 64))
    }
}
