package libri.app.platform

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.media3.inspector.MediaExtractorCompat
import libri.core.audio.Pool
import java.io.IOException
import java.nio.ByteBuffer

/**
 * An audiobook's files opened for their sound: by the platform's extractor, else by Media3's; both kept for the next
 * stretch. Opts in to Media3's unstable extractor, its version pinned.
 */
@androidx.annotation.OptIn(markerClass = [UnstableApi::class])
internal class SoundFiles(private val context: Context) {
    private fun soundTrack(x: SoundExtractor): Int = (0 until x.trackCount).firstOrNull { x.format(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true } ?: -1

    /** Files by address, as the platform's extractor found them: with sound, or without (read through Media3's). */
    private val withSound = HashSet<String>()
    /** Each file's kind of sound, its type and channels, by its address: found once. */
    private val kinds = HashMap<String, Pair<String, Int>>()

    /** The kind of sound in the file: its type and its channels. Throws [AudioDecode.NoSound]. */
    fun kind(uri: String): Pair<String, Int> {
        synchronized(kinds) { kinds[uri]?.let { return it } }
        val opened = open(uri)
        val found = try { opened.first.format(opened.second).let { (it.getString(MediaFormat.KEY_MIME) ?: "") to it.getInteger(MediaFormat.KEY_CHANNEL_COUNT) } }
            finally { putBack(uri, opened) }
        synchronized(kinds) { kinds[uri] = found }
        return found
    }

    /**
     * An MP3 sought by several extractors at once lands only near each second asked (seconds off at a varying bitrate);
     * Android 15's per-extractor path decodes an MP3 in one piece, while the packet-slab path seeks once and splits frames.
     */
    fun isMp3(uri: String): Boolean = kind(uri).first == MediaFormat.MIMETYPE_AUDIO_MPEG
    private val throughMedia3 = HashSet<String>()

    /**
     * Media3's extractor on the last file read through it, kept open for its next stretch: it holds the file's whole
     * sample table (some 90 MB for a 25-hour audiobook), too much to make again or to have several of. Let go by [close].
     */
    private var kept: Kept? = null
    private class Kept(val uri: String, val extractor: Media3Extractor, val track: Int)

    /** The platform's extractor on the file and its sound track; null when it finds no sound (or cannot read it). */
    private fun platform(uri: String): Pair<SoundExtractor, Int>? {
        val parsed = Uri.parse(uri)
        val platform = PlatformExtractor(MediaExtractor())
        try {
            if (parsed.scheme == "file") platform.x.setDataSource(parsed.path ?: uri) else platform.x.setDataSource(context, parsed, null)
            val track = soundTrack(platform)
            if (track >= 0) return platform to track
        } catch (_: IOException) {
            // Not readable by the platform's extractor: Media3's may read it.
        }
        platform.release()
        return null
    }

    /** Whether the file is read through Media3's extractor: the platform's is tried once for each file. */
    fun byMedia3(uri: String): Boolean {
        synchronized(withSound) { if (uri in withSound) return false; if (uri in throughMedia3) return true }
        val found = platform(uri)
        found?.first?.release()
        synchronized(withSound) { if (found != null) withSound += uri else throughMedia3 += uri }
        return found == null
    }

    /** Media3's extractor on the file and its sound track: the one kept when it is this file's. Throws [AudioDecode.NoSound]. */
    @Synchronized
    private fun media3(uri: String): Pair<SoundExtractor, Int> {
        kept?.let { if (it.uri == uri) return it.extractor to it.track }
        releaseKeptAndIdle()
        val media3 = Media3Extractor(MediaExtractorCompat(context))
        try {
            // By its address, so its own data source opens the file again at each seek (given an opened file, it closes it
            // once it has read the tracks, and the first seek then fails).
            media3.x.setDataSource(Uri.parse(uri), 0L)
        } catch (_: IOException) {
            media3.release()
            throw AudioDecode.NoSound(0)
        }
        val track = soundTrack(media3)
        if (track < 0) { media3.release(); throw AudioDecode.NoSound(media3.trackCount) }
        media3.select(track)
        kept = Kept(uri, media3, track)
        return media3 to track
    }

    /**
     * The platform's extractors open on a file and not in use, by its address, each with its sound track selected:
     * opening reads the whole sample table again (most of a piece's seek). Let go once two files after it were read, and by [close].
     */
    private val idle = Pool<Pair<SoundExtractor, Int>>(MOST_OPEN) { it.first.release() }

    /** The file opened for its sound: the platform's extractor, else Media3's (kept). Throws [AudioDecode.NoSound] when neither finds any. */
    fun open(uri: String): Pair<SoundExtractor, Int> {
        if (byMedia3(uri)) return media3(uri)
        idle.take(uri)?.let { return it }
        val opened = platform(uri) ?: throw AudioDecode.NoSound(0)
        opened.first.select(opened.second)
        return opened
    }

    /** The file's reading is over for now: the platform's extractor waits for the next, Media3's is kept anyway. */
    fun putBack(uri: String, opened: Pair<SoundExtractor, Int>) { if (opened.first is PlatformExtractor) idle.putBack(uri, opened) }

    /** The files read last: extractors of those before the last two go. */
    private val last = LastTwo()
    fun turnTo(uri: String) = idle.keepOnly(last.now(uri))

    /** Lets go of every extractor kept open. */
    @Synchronized
    fun close() = releaseKeptAndIdle()

    private fun releaseKeptAndIdle() {
        kept?.extractor?.release()
        kept = null
        idle.close()
    }

    private companion object {
        /** The most extractors kept open on a file. */
        private const val MOST_OPEN = 8
    }
}

/** The last two of the names given, the newest last. */
internal class LastTwo {
    private val names = ArrayDeque<String>()
    fun now(name: String): Set<String> = synchronized(names) { names.remove(name); names.addLast(name); if (names.size > 2) names.removeFirst(); names.toSet() }
}

/**
 * The calls the decoding makes of an extractor, the platform's or Media3's (which reads files the platform's finds no
 * sound in, as an audiobook with its cover kept as a picture track).
 */
internal interface SoundExtractor {
    val trackCount: Int
    fun format(track: Int): MediaFormat
    fun select(track: Int)
    fun seekTo(us: Long)
    /** The current sample, written into `buffer` from `offset`: its size, or -1 at the end. */
    fun read(buffer: ByteBuffer, offset: Int = 0): Int
    /** The current sample's size in bytes, or -1 at the end. */
    val sampleSize: Long
    val sampleTime: Long
    fun advance()
    fun release()
}

private class PlatformExtractor(val x: MediaExtractor) : SoundExtractor {
    override val trackCount get() = x.trackCount
    override fun format(track: Int): MediaFormat = x.getTrackFormat(track)
    override fun select(track: Int) = x.selectTrack(track)
    override fun seekTo(us: Long) = x.seekTo(us, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
    override fun read(buffer: ByteBuffer, offset: Int) = x.readSampleData(buffer, offset)
    override val sampleSize get() = x.sampleSize
    override val sampleTime get() = x.sampleTime
    override fun advance() { x.advance() }
    override fun release() = x.release()
}

@androidx.annotation.OptIn(markerClass = [UnstableApi::class])
private class Media3Extractor(val x: MediaExtractorCompat) : SoundExtractor {
    override val trackCount get() = x.trackCount
    override fun format(track: Int): MediaFormat = x.getTrackFormat(track)
    override fun select(track: Int) = x.selectTrack(track)
    override fun seekTo(us: Long) = x.seekTo(us, MediaExtractorCompat.SEEK_TO_PREVIOUS_SYNC)
    override fun read(buffer: ByteBuffer, offset: Int) = x.readSampleData(buffer, offset)
    override val sampleSize get() = x.sampleSize
    override val sampleTime get() = x.sampleTime
    override fun advance() { x.advance() }
    override fun release() = x.release()
}
