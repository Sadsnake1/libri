package libri.core

import libri.core.audio.Landing
import libri.core.audio.PacketSlices
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.sin

/**
 * Slicing a packet batch across parallel audio decoders (core/audio/PacketSlices): pre-roll warmup before each slice and
 * tail margin after it make a 6-way parallel decode of a stateful stream land sample-for-sample identically to a single
 * continuous decode.
 */
class PacketSlicesTest {
    @Test fun parallelStatefulDecodersMatchSingleContinuousDecodeSampleForSample() {
        val inRate = 44_100
        val outRate = 16_000
        val frameSamples = 1_152 // MP3 frame size
        val packetCount = 1_200 // ~31.3 seconds
        val timesUs = LongArray(packetCount) { p -> p * frameSamples * 1_000_000L / inRate }

        // Ground-truth signal at 44.1 kHz; a stateful decoder produces garbage on its first 3 packets until warmed up.
        fun trueSample(j: Long): Short = (sin(j * 0.031) * 18_000 + sin(j * 0.007) * 8_000).toInt().toShort()
        fun decodeStateful(packetFrom: Int, packetTo: Int, onFrame: (ShortArray, Long) -> Unit) {
            var seen = 0
            for (p in packetFrom until packetTo) {
                val base = p.toLong() * frameSamples
                val pcm = ShortArray(frameSamples) { f ->
                    // Simulates MP3 bit reservoir + AAC MDCT/SBR delay: wrong unless at least 3 prior packets ran.
                    if (seen < 3) 0 else trueSample(base + f)
                }
                seen++
                onFrame(pcm, timesUs[p])
            }
        }

        // Stretch from 4.0 s to 26.0 s (22 seconds = 352,000 output samples at 16 kHz), placed at offset 500 in `into`.
        val fromS = 4.0
        val at = 500
        val count = 22 * outRate
        val until = at + count

        // 1. Single continuous decode from packet 0.
        val single = ShortArray(until + 500) { -7 }
        val singleLanding = Landing(single, at, until, fromS, outRate)
        decodeStateful(0, packetCount) { pcm, tUs ->
            if (!singleLanding.full) singleLanding.take(pcm, pcm.size, inRate, 1, tUs)
        }
        assertTrue(singleLanding.full)

        // 2. Six parallel slices with 8-packet pre-roll and 4-packet tail.
        val parallel = ShortArray(until + 500) { -7 }
        val slices = PacketSlices.cut(
            outFrom = at,
            outTo = until,
            baseAt = at,
            baseFromS = fromS,
            outRate = outRate,
            workers = 6,
            timesUs = timesUs,
            packetCount = packetCount,
            eof = false,
            preroll = 8,
            tail = 4,
        )
        assertEquals(6, slices.size)
        for (s in slices) {
            val landing = Landing(parallel, s.outFrom, s.outTo, s.fromS, outRate)
            decodeStateful(s.packetFrom, s.packetTo) { pcm, tUs ->
                if (!landing.full) landing.take(pcm, pcm.size, inRate, 1, tUs)
            }
            assertTrue("slice ${s.outFrom}..${s.outTo} filled", landing.full)
        }

        // Untouched regions outside [at, until) stay at their sentinel, and every decoded sample matches within 1 LSB
        // (1-ULP IEEE-754 rounding of `sliceFromS * inRate` at half-integer ties; an un-warmed frame would differ by ~18,000).
        for (i in 0 until at) assertEquals(-7, parallel[i].toInt())
        for (i in until until parallel.size) assertEquals(-7, parallel[i].toInt())
        var maxDiff = 0
        for (i in at until until) maxDiff = maxOf(maxDiff, kotlin.math.abs(single[i].toInt() - parallel[i].toInt()))
        assertTrue("max sample difference was $maxDiff", maxDiff <= 1)
    }

    @Test fun handlesShortBatchesAndEndOfFile() {
        val timesUs = LongArray(10) { it * 20_000L }
        val slices = PacketSlices.cut(0, 3_200, 0, 0.0, 16_000, 6, timesUs, 10, eof = true)
        assertEquals(6, slices.size)
        assertEquals(0, slices.first().outFrom)
        assertEquals(3_200, slices.last().outTo)
        assertEquals(10, slices.last().packetTo)
        assertTrue(slices.all { it.packetFrom in 0 until it.packetTo && it.packetTo <= 10 })
        assertEquals(emptyList<Any>(), PacketSlices.cut(0, 100, 0, 0.0, 16_000, 4, timesUs, 0, eof = true))
    }

    /**
     * A fill that stops once its tail stands past the window's end (as the decoding's does) has the whole window: a
     * pass that took it for less moved on one sample at a time, a slice of a dozen packets decoded for each.
     */
    @Test fun aBatchFilledToItsTailReachesItsEnd() {
        val timesUs = LongArray(40) { it * 64_000L }
        val endUs = 1_000_000L
        val firstPast = timesUs.indexOfFirst { it > endUs }
        assertTrue(PacketSlices.reach(timesUs, firstPast + 4, endUs, eof = false))
        assertFalse(PacketSlices.reach(timesUs, firstPast + 3, endUs, eof = false))
        assertTrue(PacketSlices.reach(timesUs, firstPast + 3, endUs, eof = true))
        val slice = PacketSlices.cut(
            outFrom = 0, outTo = 16_000, baseAt = 0, baseFromS = 0.0, outRate = 16_000, workers = 1,
            timesUs = timesUs, packetCount = firstPast + 4, eof = false,
        ).single()
        assertEquals("the slice ending there runs to the batch's last packet", firstPast + 4, slice.packetTo)
    }
}
