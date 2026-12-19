package libri.core.audio

/**
 * The header that puts an AAC frame from an MP4 in an ADTS stream, where each frame carries its own length, so many
 * frames can go to a decoder in one buffer. Made from the track's AudioSpecificConfig by [of].
 */
class Adts private constructor(private val third: Int, private val channelsLow: Int) {
    /** Writes the 7-byte header for a frame of `frameBytes` bytes into `out` from 0. */
    fun header(frameBytes: Int, out: ByteArray) {
        val length = frameBytes + SIZE
        out[0] = 0xFF.toByte()
        out[1] = 0xF1.toByte()
        out[2] = third.toByte()
        out[3] = ((channelsLow shl 6) or (length ushr 11)).toByte()
        out[4] = ((length ushr 3) and 0xFF).toByte()
        out[5] = (((length and 7) shl 5) or 0x1F).toByte()
        out[6] = 0xFC.toByte()
    }

    companion object {
        /** The header's size in bytes. */
        const val SIZE = 7

        /** The most a frame may be, header and all: ADTS keeps a frame's length in 13 bits. */
        const val MOST = 8191

        /**
         * The header for a track with this AudioSpecificConfig, or null where ADTS cannot say it: a core other than AAC
         * Main, LC, SSR or LTP, a sample rate off ADTS's table, or channels set by a program config. With SBR or PS
         * signaled in the config, the header says the core; the decoder finds the SBR in the frames.
         */
        fun of(config: ByteArray): Adts? {
            val bits = Bits(config)
            var type = bits.type() ?: return null
            val rate = bits.take(4) ?: return null
            if (rate == 15) return null
            val channels = bits.take(4) ?: return null
            if (type == SBR || type == PS) {
                val outer = bits.take(4) ?: return null
                if (outer == 15 && bits.take(24) == null) return null
                type = bits.type() ?: return null
            }
            if (type !in 1..4 || channels !in 1..7) return null
            return Adts(((type - 1) shl 6) or (rate shl 2) or (channels ushr 2), channels and 3)
        }

        private const val SBR = 5
        private const val PS = 29
    }

    /** Reads a config bit by bit, most significant first. */
    private class Bits(private val bytes: ByteArray) {
        private var at = 0

        fun take(n: Int): Int? {
            if (at + n > bytes.size * 8) return null
            var v = 0
            repeat(n) {
                v = (v shl 1) or ((bytes[at ushr 3].toInt() ushr (7 - (at and 7))) and 1)
                at++
            }
            return v
        }

        /** An audio object type: 5 bits, or 6 more past 31. */
        fun type(): Int? {
            val t = take(5) ?: return null
            return if (t == 31) take(6)?.let { 32 + it } else t
        }
    }
}
