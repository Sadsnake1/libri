package libri.app.platform

import android.content.Context
import android.os.Build

/**
 * An audiobook's sound as 16 kHz mono samples in memory, for reading and listening at one place: decoded by the
 * platform's extractor and decoder, channels averaged, resampled by straight lines. Android 15 and up decodes one way
 * ([PieceDecode]), Android 13 and 14 another ([PacketDecode]). Blocks: off the main thread.
 */
class AudioDecode(context: Context) {
    /** A file in which neither the platform's extractor nor Media3's finds a track whose type begins with audio/. */
    class NoSound(tracks: Int) : Exception("No extractor finds sound in the file ($tracks tracks)")

    private val files = SoundFiles(context)
    private val byPieces = PieceDecode(files)
    private val byPackets = PacketDecode(files)

    /** The kind of sound in the file: its type and its channels. Throws [NoSound]. */
    fun kind(uri: String): Pair<String, Int> = files.kind(uri)

    /** What one file gave: samples written, the slowest seek, its format, and whether Media3's read it. */
    class Part(val samples: Int, val seekMs: Long, val mime: String, val sampleRate: Int, val channels: Int, val media3: Boolean)

    /**
     * Decodes the file at `uri` from `fromS` seconds into `into` from index `at` until `until` or the file's end, in
     * `pieces` stretches side by side; `stop` true ends it early. Throws [NoSound] for a file with no sound track, and
     * what the decoder throws for one it cannot decode.
     */
    fun decode(uri: String, fromS: Double, into: ShortArray, at: Int, until: Int = into.size, pieces: Int = 1, stop: () -> Boolean = { false }): Part =
        if (ownWay) byPieces.decode(uri, fromS, into, at, until, pieces, stop) else byPackets.decode(uri, fromS, into, at, until, pieces, stop)

    /** Lets go of the extractors, pooled decoders and worker threads kept open: call when the decoding is over. */
    fun close() {
        files.close()
        byPackets.close()
        byPieces.close()
    }

    companion object {
        /** Whether this phone decodes a stretch a piece to an extractor (Android 15 and up), not by one pass of pooled decoders. */
        val ownWay: Boolean get() = Build.VERSION.SDK_INT >= 35

        /** The samples a second it makes. */
        const val OUT_RATE = 16_000
    }
}
