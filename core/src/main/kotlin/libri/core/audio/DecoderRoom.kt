package libri.core.audio

/** How large a decoder's input buffer is asked to be. */
object DecoderRoom {
    /** The least that is asked: a lone frame of any kind of sound goes in. */
    const val LEAST = 65_536
    /** A frame's most bytes when the file does not say. */
    private const val FRAME = 8192

    /** For `frames` frames a buffer, of `said` bytes at the most as the file says (0: it does not). To the next KB, so files of a kind ask alike. */
    fun input(said: Int, frames: Int): Int = if (frames <= 1) maxOf(LEAST, said) else maxOf(LEAST, frames * (((if (said > 0) said else FRAME) + 1023) / 1024 * 1024))
}
