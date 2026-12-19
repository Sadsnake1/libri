package libri.core.audio

/* Reading a tag's or a box's bytes, every read held inside the array: a damaged file reads as zeros, not as an error. */

/** The byte at `at` as 0 to 255, 0 past the end. */
internal fun byteAt(bytes: ByteArray, at: Int): Int = if (at >= 0 && at < bytes.size) bytes[at].toInt() and 0xff else 0

/** Bytes `from` to `to` as a new array, both clamped to the array. */
internal fun sub(bytes: ByteArray, from: Int, to: Int = bytes.size): ByteArray {
    val start = from.coerceIn(0, bytes.size)
    val end = to.coerceIn(start, bytes.size)
    return bytes.copyOfRange(start, end)
}

/** Four bytes from `at`, big-endian. */
internal fun u32(bytes: ByteArray, at: Int): Long =
    (byteAt(bytes, at).toLong() shl 24) or (byteAt(bytes, at + 1).toLong() shl 16) or (byteAt(bytes, at + 2).toLong() shl 8) or
        byteAt(bytes, at + 3).toLong()
