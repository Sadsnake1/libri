package libri.core.audio

/**
 * Slices a batch of compressed audio packets (ordered by presentation time `timesUs`, `0 until packetCount`) across
 * parallel decoder pieces (`pieces(from, until, workers)`), giving each piece `[p0, p1)` a pre-roll of [preroll] packets
 * before its start time so stateful audio codecs (AAC MDCT/SBR, MP3 bit reservoir, Opus LPC) warm up identically before
 * [Landing] begins writing at `p0`, and [tail] extra packets past its end time so [Landing] interpolates cleanly to `p1`.
 */
object PacketSlices {
    class Slice(
        val outFrom: Int,
        val outTo: Int,
        val fromS: Double,
        val packetFrom: Int,
        val packetTo: Int,
    )

    fun cut(
        outFrom: Int,
        outTo: Int,
        baseAt: Int,
        baseFromS: Double,
        outRate: Int,
        workers: Int,
        timesUs: LongArray,
        packetCount: Int,
        eof: Boolean,
        preroll: Int = 8,
        tail: Int = 4,
    ): List<Slice> {
        if (packetCount <= 0 || outTo <= outFrom) return emptyList()
        val parts = pieces(outFrom, outTo, workers)
        return parts.map { p ->
            val p0 = p[0]
            val p1 = p[1]
            val sliceFromS = baseFromS + (p0 - baseAt).toDouble() / outRate
            val sliceToS = baseFromS + (p1 - baseAt).toDouble() / outRate
            val fromUs = Math.round(sliceFromS * 1_000_000.0)
            val toUs = Math.round(sliceToS * 1_000_000.0)
            val startIdx = lastAtOrBefore(timesUs, packetCount, fromUs)
            val pktFrom = maxOf(0, startIdx - preroll)
            val pktTo = if (p1 == outTo && eof) {
                packetCount
            } else {
                val endIdx = firstAfter(timesUs, packetCount, toUs)
                minOf(packetCount, endIdx + tail)
            }
            Slice(p0, p1, sliceFromS, pktFrom, maxOf(pktFrom + 1, pktTo).coerceAtMost(packetCount))
        }
    }

    /**
     * Whether packets `0 until packetCount` carry a decoding through `endUs`: the file ends among them, or [tail] of them
     * stand past it, all that a slice ending there takes ([cut]).
     */
    fun reach(timesUs: LongArray, packetCount: Int, endUs: Long, eof: Boolean, tail: Int = 4): Boolean =
        eof || packetCount - firstAfter(timesUs, packetCount, endUs) >= tail

    /** Index of the last packet in `0 until count` with `timesUs[i] <= targetUs`, or `0` when all stand past it. */
    private fun lastAtOrBefore(timesUs: LongArray, count: Int, targetUs: Long): Int {
        var lo = 0
        var hi = count - 1
        var ans = 0
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (timesUs[mid] <= targetUs) {
                ans = mid
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }
        return ans
    }

    /** Index of the first packet in `0 until count` with `timesUs[i] > targetUs`, or `count` when none stands past it. */
    private fun firstAfter(timesUs: LongArray, count: Int, targetUs: Long): Int {
        var lo = 0
        var hi = count
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (timesUs[mid] <= targetUs) lo = mid + 1 else hi = mid
        }
        return lo
    }
}
