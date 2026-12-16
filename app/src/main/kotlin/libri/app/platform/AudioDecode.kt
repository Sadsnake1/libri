package libri.app.platform

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import androidx.annotation.RequiresApi
import androidx.media3.common.util.UnstableApi
import androidx.media3.inspector.MediaExtractorCompat
import libri.core.audio.Landing
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * An audiobook's sound as 16 kHz mono samples in memory, for reading and listening at one place: decoded by the
 * platform's extractor and decoder, channels averaged, resampled by straight lines. The decoder runs by its callbacks on
 * its own thread; a stretch may be cut in pieces decoded side by side. A file the platform's extractor finds no sound in
 * goes through Media3's, in one piece, its extractor kept open until [close]. Where the decoder takes many frames a
 * buffer (Android 15's multiple-frames feature), a buffer carries up to [FRAMES]: a round trip costs far more than
 * decoding a frame. Blocks: off the main thread. Opts in to Media3's unstable extractor, its version pinned.
 */
@androidx.annotation.OptIn(markerClass = [UnstableApi::class])
class AudioDecode(private val context: Context) {
    /** A file in which neither the platform's extractor nor Media3's finds a track whose type begins with audio/. */
    class NoSound(tracks: Int) : Exception("No extractor finds sound in the file ($tracks tracks)")

    /**
     * The calls the decoding makes of an extractor, the platform's or Media3's (which reads files the platform's finds no
     * sound in, as an audiobook with its cover kept as a picture track).
     */
    private interface Extractor {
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

    private class Platform(val x: MediaExtractor) : Extractor {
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

    private class Media3(val x: MediaExtractorCompat) : Extractor {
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

    private fun soundTrack(x: Extractor): Int = (0 until x.trackCount).firstOrNull { x.format(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true } ?: -1

    /** Files by address, as the platform's extractor found them: with sound, or without (read through Media3's). */
    private val withSound = HashSet<String>()
    /** Whether each file read is an MP3, by its address (found once, from its sound track's type). */
    private val mp3 = HashMap<String, Boolean>()

    /**
     * An MP3 is decoded in one piece: its seeks land only near the second asked (seconds off at a varying bitrate), so
     * pieces begun at seeks of their own would not join.
     */
    private fun isMp3(uri: String): Boolean {
        synchronized(mp3) { mp3[uri]?.let { return it } }
        val opened = open(uri)
        val found = try { opened.first.format(opened.second).getString(MediaFormat.KEY_MIME) == MediaFormat.MIMETYPE_AUDIO_MPEG }
            finally { if (opened.first is Platform) putBack(uri, opened) }
        synchronized(mp3) { mp3[uri] = found }
        return found
    }
    private val throughMedia3 = HashSet<String>()

    /**
     * Media3's extractor on the last file read through it, kept open for its next stretch: it holds the file's whole
     * sample table (some 90 MB for a 25-hour audiobook), too much to make again or to have several of. Let go by [close].
     */
    private var kept: Kept? = null
    private class Kept(val uri: String, val extractor: Media3, val track: Int)

    /** The platform's extractor on the file and its sound track; null when it finds no sound (or cannot read it). */
    private fun platform(uri: String): Pair<Extractor, Int>? {
        val parsed = Uri.parse(uri)
        val platform = Platform(MediaExtractor())
        try {
            if (parsed.scheme == "file") platform.x.setDataSource(parsed.path ?: uri) else platform.x.setDataSource(context, parsed, null)
            val track = soundTrack(platform)
            if (track >= 0) return platform to track
        } catch (e: IOException) {
            // Not readable by the platform's extractor: Media3's may read it.
        }
        platform.release()
        return null
    }

    /** Whether the file is read through Media3's extractor: the platform's is tried once for each file. */
    private fun byMedia3(uri: String): Boolean {
        synchronized(withSound) { if (uri in withSound) return false; if (uri in throughMedia3) return true }
        val found = platform(uri)
        found?.first?.release()
        synchronized(withSound) { if (found != null) withSound += uri else throughMedia3 += uri }
        return found == null
    }

    /** Media3's extractor on the file and its sound track: the one kept when it is this file's. Throws [NoSound]. */
    @Synchronized
    private fun media3(uri: String): Pair<Extractor, Int> {
        kept?.let { if (it.uri == uri) return it.extractor to it.track }
        close()
        val media3 = Media3(MediaExtractorCompat(context))
        try {
            // By its address, so its own data source opens the file again at each seek (given an opened file, it closes it
            // once it has read the tracks, and the first seek then fails).
            media3.x.setDataSource(Uri.parse(uri), 0L)
        } catch (e: IOException) {
            media3.release()
            throw NoSound(0)
        }
        val track = soundTrack(media3)
        if (track < 0) { media3.release(); throw NoSound(media3.trackCount) }
        media3.select(track)
        kept = Kept(uri, media3, track)
        return media3 to track
    }

    /**
     * The platform's extractors open on a file and not in use, by its address, each with its sound track selected:
     * opening reads the whole sample table again (most of a piece's seek). Let go by [close].
     */
    private val idle = HashMap<String, ArrayDeque<Pair<Extractor, Int>>>()

    /** The file opened for its sound: the platform's extractor, else Media3's (kept). Throws [NoSound] when neither finds any. */
    private fun open(uri: String): Pair<Extractor, Int> {
        if (byMedia3(uri)) return media3(uri)
        synchronized(idle) { idle[uri]?.removeLastOrNull()?.let { return it } }
        val opened = platform(uri) ?: throw NoSound(0)
        opened.first.select(opened.second)
        return opened
    }

    /** A platform extractor a piece is done with, kept for the next. */
    private fun putBack(uri: String, opened: Pair<Extractor, Int>) = synchronized(idle) { idle.getOrPut(uri) { ArrayDeque() }.addLast(opened) }

    /** Lets go of the extractors kept open: call when the decoding is over (a pairing, a jump, a check). */
    @Synchronized
    fun close() {
        kept?.extractor?.release()
        kept = null
        synchronized(idle) {
            for (list in idle.values) for ((x, _) in list) x.release()
            idle.clear()
        }
    }

    /** What one file gave: samples written, the slowest seek, the whole time, its format, and whether Media3's read it. */
    class Part(val samples: Int, val seekMs: Long, val tookMs: Long, val mime: String, val sampleRate: Int, val channels: Int, val media3: Boolean)

    /**
     * Decodes the file at `uri` from `fromS` seconds into `into` from index `at` until `until` or the file's end, in
     * `pieces` stretches side by side (one for a file read through Media3's extractor); `stop` true ends it early. Throws
     * [NoSound] for a file with no sound track, and what the decoder throws for one it cannot decode.
     */
    fun decode(uri: String, fromS: Double, into: ShortArray, at: Int, until: Int = into.size, pieces: Int = 1, stop: () -> Boolean = { false }): Part {
        val start = SystemClock.elapsedRealtime()
        val viaMedia3 = byMedia3(uri)
        val cut = libri.core.audio.pieces(at, until, if (viaMedia3 || isMp3(uri)) 1 else pieces)
        val results = arrayOfNulls<Piece>(cut.size)
        val failure = arrayOfNulls<Throwable>(1)
        val threads = cut.mapIndexed { k, p ->
            Thread({
                try {
                    results[k] = piece(uri, fromS + (p[0] - at).toDouble() / OUT_RATE, into, p[0], p[1], stop)
                } catch (e: Throwable) {
                    // Anything, an error too: on this thread nothing else would catch it, and it would end Libri.
                    synchronized(failure) { if (failure[0] == null) failure[0] = e }
                }
            }, "audio-decode-$k")
        }
        for (t in threads) t.start()
        for (t in threads) t.join()
        failure[0]?.let { throw handed(it) }
        val done = results.filterNotNull()
        val first = done.firstOrNull() ?: return Part(0, 0L, SystemClock.elapsedRealtime() - start, "", 0, 0, viaMedia3)
        return Part(done.sumOf { it.samples }, done.maxOf { it.seekMs }, SystemClock.elapsedRealtime() - start, first.mime, first.rate, first.channels, viaMedia3)
    }

    private class Piece(val samples: Int, val seekMs: Long, val mime: String, val rate: Int, val channels: Int)

    /** What a decoding threw, handed to its caller: an exception or out of memory as it is, any other error in an exception. */
    private fun handed(t: Throwable): Throwable = if (t is Exception || t is OutOfMemoryError) t else IllegalStateException(t)

    /** One stretch: `into[from until to]` from `fromS` seconds, by one extractor and one decoder. */
    private fun piece(uri: String, fromS: Double, into: ShortArray, from: Int, to: Int, stop: () -> Boolean): Piece {
        val start = SystemClock.elapsedRealtime()
        val opened = open(uri)
        val (extractor, track) = opened
        var codec: MediaCodec? = null
        val thread = HandlerThread("audio-decode-calls").apply { start() }
        val calls = Handler(thread.looper)
        try {
            val format = extractor.format(track)
            val mime = format.getString(MediaFormat.KEY_MIME) ?: error("no sound type")
            extractor.seekTo((fromS * 1_000_000).toLong())
            val seekMs = SystemClock.elapsedRealtime() - start
            val state = Sink(into, from, to, fromS, format.getInteger(MediaFormat.KEY_SAMPLE_RATE), format.getInteger(MediaFormat.KEY_CHANNEL_COUNT))
            val over = CountDownLatch(1)
            val decoder = MediaCodec.createDecoderByType(mime).also { codec = it }
            val many = batches(decoder, mime)
            if (many && Build.VERSION.SDK_INT >= 35) {
                val frame = if (format.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE) else FRAME_IN
                val out = FRAMES * FRAME_OUT * maxOf(1, state.channels) * 2
                format.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, FRAMES * frame)
                format.setInteger(MediaFormat.KEY_BUFFER_BATCH_MAX_OUTPUT_SIZE, out)
                format.setInteger(MediaFormat.KEY_BUFFER_BATCH_THRESHOLD_OUTPUT_SIZE, out / 2)
            }
            // Every call comes on the thread's own looper, one at a time.
            val heard = DecoderCalls(extractor, state, many, over, stop)
            decoder.setCallback(heard, calls)
            decoder.configure(format, null, null, 0)
            decoder.start()
            // In quarter-second steps, counted: a stop reaches it at once, and time Android kept Libri frozen is a step,
            // not counted against the decoding.
            var steps = 0L
            while (!over.await(STEP_MS, TimeUnit.MILLISECONDS)) {
                if (stop()) break
                if (++steps >= LIMIT_S * 1000 / STEP_MS) error("the decoder did not finish in $LIMIT_S s")
            }
            heard.error?.let { throw handed(it) }
            return Piece(state.n - from, seekMs, mime, state.rate, state.channels)
        } finally {
            // Stopped on the thread its calls come on, so none is halfway through a buffer while it stops.
            val stopped = CountDownLatch(1)
            calls.post {
                // A codec that failed, or was never started, throws when stopped: it is still released, and the latch
                // counted down, or the decoding's caller would wait out its limit.
                runCatching { codec?.stop() }
                runCatching { codec?.release() }
                stopped.countDown()
            }
            stopped.await(LIMIT_S, TimeUnit.SECONDS)
            thread.quitSafely()
            // Kept for the next stretch (close lets them go): the platform's among the idle ones, Media3's as the one kept.
            if (extractor is Platform) putBack(uri, opened)
        }
    }

    /**
     * The decoder's calls for one piece: frames from `extractor` in, the sound into `state`, and `over` counted down when
     * the stretch is full, the sound ends, `stop` says so, or a call threw. All on one thread's looper, one at a time.
     */
    private class DecoderCalls(
        private val extractor: Extractor,
        private val state: Sink,
        private val many: Boolean,
        private val over: CountDownLatch,
        private val stop: () -> Boolean,
    ) : MediaCodec.Callback() {
        /** What a call threw, or the decoder said went wrong: for the piece to throw once the wait is over. */
        var error: Throwable? = null
        private var inputDone = false

        /** What a call throws is kept for the piece to throw: on the calls' own thread nothing else would catch it. */
        private inline fun kept(body: () -> Unit) {
            try {
                body()
            } catch (e: Throwable) {
                if (error == null) error = e
                over.countDown()
            }
        }

        override fun onInputBufferAvailable(c: MediaCodec, i: Int) = kept { input(c, i) }

        private fun input(c: MediaCodec, i: Int) {
            if (inputDone || state.full) return
            val buffer = c.getInputBuffer(i)!!
            if (many && Build.VERSION.SDK_INT >= 35) { queueMany(c, i, buffer); return }
            val size = extractor.read(buffer)
            if (size < 0) {
                c.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                inputDone = true
            } else {
                c.queueInputBuffer(i, 0, size, extractor.sampleTime, 0)
                extractor.advance()
            }
        }

        /** As many frames as the buffer holds, up to FRAMES, each its own entry; the end marked on the last. */
        @RequiresApi(35)
        private fun queueMany(c: MediaCodec, i: Int, buffer: ByteBuffer) {
            val frames = java.util.ArrayDeque<MediaCodec.BufferInfo>()
            var at = 0
            while (frames.size < FRAMES) {
                val size = extractor.sampleSize
                if (size < 0) { inputDone = true; break }
                if (at + size > buffer.capacity()) break
                val time = extractor.sampleTime
                val n = extractor.read(buffer, at)
                if (n < 0) { inputDone = true; break }
                frames.add(MediaCodec.BufferInfo().apply { set(at, n, time, 0) })
                at += n
                extractor.advance()
            }
            if (frames.isEmpty()) {
                frames.add(MediaCodec.BufferInfo().apply { set(0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM) })
                inputDone = true
            } else if (inputDone) {
                val last = frames.last
                last.set(last.offset, last.size, last.presentationTimeUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            }
            c.queueInputBuffers(i, frames)
        }

        override fun onOutputBufferAvailable(c: MediaCodec, o: Int, info: MediaCodec.BufferInfo) = kept {
            if (!state.full) state.take(c.getOutputBuffer(o)!!.order(ByteOrder.nativeOrder()), info)
            c.releaseOutputBuffer(o, false)
            if (state.full || stop() || info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) over.countDown()
        }

        override fun onOutputBuffersAvailable(c: MediaCodec, o: Int, infos: java.util.ArrayDeque<MediaCodec.BufferInfo>) = kept {
            val buffer = c.getOutputBuffer(o)!!.order(ByteOrder.nativeOrder())
            var end = false
            for (info in infos) {
                if (!state.full) state.take(buffer, info)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) end = true
            }
            c.releaseOutputBuffer(o, false)
            if (state.full || stop() || end) over.countDown()
        }

        override fun onOutputFormatChanged(c: MediaCodec, f: MediaFormat) = kept {
            state.rate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            state.channels = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            state.float = f.containsKey(MediaFormat.KEY_PCM_ENCODING) && f.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
        }

        override fun onError(c: MediaCodec, e: MediaCodec.CodecException) {
            error = e
            over.countDown()
        }
    }

    /**
     * Where one piece's decoded sound goes: the decoder's buffers read as 16-bit samples and handed to the rule that
     * lands them, mono, in `into[from until to]` at 16 kHz from `fromS` seconds (Landing).
     */
    private class Sink(into: ShortArray, from: Int, to: Int, fromS: Double, var rate: Int, var channels: Int) {
        private val landing = Landing(into, from, to, fromS, OUT_RATE)
        val n: Int get() = landing.n
        var float = false
        val full: Boolean get() = landing.full
        private var pcm = ShortArray(0)

        fun take(buffer: ByteBuffer, info: MediaCodec.BufferInfo) {
            // One buffer may hold many frames: each read from its own place in it.
            buffer.limit(buffer.capacity())
            buffer.position(info.offset)
            buffer.limit(info.offset + info.size)
            val values = info.size / (if (float) 4 else 2)
            if (pcm.size < values) pcm = ShortArray(values)
            if (float) {
                val fb = buffer.asFloatBuffer()
                for (k in 0 until values) pcm[k] = (fb.get() * 32767f).toInt().coerceIn(-32768, 32767).toShort()
            } else {
                buffer.asShortBuffer().get(pcm, 0, values)
            }
            landing.take(pcm, values, rate, channels, info.presentationTimeUs)
        }
    }

    /**
     * Whether the decoder takes many frames a buffer (Android 15's multiple-frames feature). A decoder that cannot be
     * asked is fed one frame a buffer, which every decoder takes.
     */
    private fun batches(decoder: MediaCodec, mime: String): Boolean =
        if (Build.VERSION.SDK_INT < 35) false
        else runCatching { decoder.codecInfo.getCapabilitiesForType(mime).isFeatureSupported(MediaCodecInfo.CodecCapabilities.FEATURE_MultipleFrames) }
            .getOrDefault(false)

    companion object {
        /** The samples a second it makes. */
        const val OUT_RATE = 16_000
        /** Frames a buffer carries each way where the decoder takes many. */
        private const val FRAMES = 64
        /** A frame's most bytes in, when the file does not say; a frame's most samples out a channel (AAC's 2,048 with SBR). */
        private const val FRAME_IN = 8192
        private const val FRAME_OUT = 2048
        /** The longest one piece may take. */
        private const val LIMIT_S = 120L
        /** A long wait's step (ms). */
        private const val STEP_MS = 250L
    }
}
