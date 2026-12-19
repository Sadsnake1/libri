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
import libri.core.audio.Adts
import libri.core.audio.Landing
import libri.core.audio.PacketSlices
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit

/**
 * An audiobook's sound as 16 kHz mono samples in memory, for reading and listening at one place: decoded by the
 * platform's extractor and decoder, channels averaged, resampled by straight lines. On Android 15 and up each piece of
 * a stretch has its own extractor, and where the decoder takes many frames a buffer a buffer carries up to [FRAMES]. On
 * Android 13 and 14 a stretch's frames are read in one pass and its pieces decoded side by side by pooled decoders, the
 * frames packed many to a buffer where that gives the same sound ([packerFor]).
 * Blocks: off the main thread. Opts in to Media3's unstable extractor, its version pinned.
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
     * An MP3 sought by several extractors at once lands only near each second asked (seconds off at a varying bitrate);
     * Android 15's per-extractor path decodes an MP3 in one piece, while the packet-slab path seeks once and splits frames.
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

    /**
     * How frames go to the decoder on the one-frame path, by the kind of sound (its type, and an AAC track's config):
     * many to a buffer where the first frames read of that kind gave the same sound that way as one to a buffer
     * ([packerFor]), else null.
     */
    private val packers = HashMap<String, Packer?>()

    /** Many frames to a buffer: MP3's as they come, AAC's each behind its ADTS header ([adts]), the decoder told so ([format]). */
    private class Packer(val adts: Adts?, val format: MediaFormat)

    /**
     * Reusable synchronous MediaCodec instances by file URI (" packed" after it for those set up for packed frames),
     * flushed between stretches and released by [close].
     */
    private val pooledCodecs = HashMap<String, ArrayDeque<PooledCodec>>()
    private var workerPool: ExecutorService? = null

    private class PooledCodec(
        val codec: MediaCodec,
        var rate: Int,
        var channels: Int,
        var floatPcm: Boolean = false,
        var readyToFlush: Boolean = false,
    )

    /** The platform's extractor on the file and its sound track; null when it finds no sound (or cannot read it). */
    private fun platform(uri: String): Pair<Extractor, Int>? {
        val parsed = Uri.parse(uri)
        val platform = Platform(MediaExtractor())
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
        releaseKeptAndIdle()
        val media3 = Media3(MediaExtractorCompat(context))
        try {
            // By its address, so its own data source opens the file again at each seek (given an opened file, it closes it
            // once it has read the tracks, and the first seek then fails).
            media3.x.setDataSource(Uri.parse(uri), 0L)
        } catch (_: IOException) {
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

    private fun releaseKeptAndIdle() {
        kept?.extractor?.release()
        kept = null
        synchronized(idle) {
            for (list in idle.values) for ((x, _) in list) x.release()
            idle.clear()
        }
    }

    /** Lets go of the extractors, pooled decoders and worker threads kept open: call when the decoding is over. */
    @Synchronized
    fun close() {
        releaseKeptAndIdle()
        synchronized(pooledCodecs) {
            for (queue in pooledCodecs.values) {
                for (p in queue) {
                    runCatching { p.codec.stop() }
                    runCatching { p.codec.release() }
                }
            }
            pooledCodecs.clear()
        }
        workerPool?.shutdownNow()
        workerPool = null
    }

    /** What one file gave: samples written, the slowest seek, its format, and whether Media3's read it. */
    class Part(val samples: Int, val seekMs: Long, val mime: String, val sampleRate: Int, val channels: Int, val media3: Boolean)

    /**
     * Decodes the file at `uri` from `fromS` seconds into `into` from index `at` until `until` or the file's end, in
     * `pieces` stretches side by side; `stop` true ends it early. Throws [NoSound] for a file with no sound track, and
     * what the decoder throws for one it cannot decode.
     */
    fun decode(uri: String, fromS: Double, into: ShortArray, at: Int, until: Int = into.size, pieces: Int = 1, stop: () -> Boolean = { false }): Part {
        val viaMedia3 = byMedia3(uri)
        if (!ownWay) {
            return decodeFast(uri, fromS, into, at, until, pieces, stop, viaMedia3)
        }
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
        val first = done.firstOrNull() ?: return Part(0, 0L, "", 0, 0, viaMedia3)
        return Part(done.sumOf { it.samples }, done.maxOf { it.seekMs }, first.mime, first.rate, first.channels, viaMedia3)
    }

    /**
     * A stretch's compressed frames, read in one pass of the extractor: their bytes end to end, and each frame's place,
     * size and time. [carryTail] keeps the last few for the next window.
     */
    private class PacketSlab {
        var data = ByteArray(512 * 1024)
        var offsets = IntArray(2048)
        var sizes = IntArray(2048)
        var timesUs = LongArray(2048)
        var count = 0
        var bytesUsed = 0
        var eof = false
        private var scratch: ByteBuffer = ByteBuffer.allocateDirect(65536)

        /** Keeps the last `keepCount` frames, moved to the front, and lets the rest go. */
        fun carryTail(keepCount: Int) {
            if (keepCount <= 0 || count <= 0) {
                count = 0
                bytesUsed = 0
                return
            }
            val n = minOf(keepCount, count)
            val first = count - n
            var writeAt = 0
            for (i in 0 until n) {
                val sz = sizes[first + i]
                System.arraycopy(data, offsets[first + i], data, writeAt, sz)
                offsets[i] = writeAt
                sizes[i] = sz
                timesUs[i] = timesUs[first + i]
                writeAt += sz
            }
            count = n
            bytesUsed = writeAt
        }

        /**
         * Reads frames on until [TAIL_PACKETS] of them stand past `wantEndUs`, the file ends, the slab holds
         * [MAX_SLAB_BYTES], or `stop` says so.
         */
        fun fillUntil(extractor: Extractor, wantEndUs: Long, stop: () -> Boolean) {
            var afterEnd = 0
            for (i in 0 until count) if (timesUs[i] > wantEndUs) afterEnd++
            while (!eof && afterEnd < TAIL_PACKETS && bytesUsed < MAX_SLAB_BYTES && !stop()) {
                val hint = extractor.sampleSize
                if (hint < 0L) {
                    eof = true
                    break
                }
                val needScratch = maxOf(65536, hint.toInt() + 1024)
                if (scratch.capacity() < needScratch) scratch = ByteBuffer.allocateDirect(needScratch)
                scratch.clear()
                val time = extractor.sampleTime
                val n = extractor.read(scratch, 0)
                if (n < 0) {
                    eof = true
                    break
                }
                if (count == offsets.size) {
                    val nextCap = offsets.size * 2
                    offsets = offsets.copyOf(nextCap)
                    sizes = sizes.copyOf(nextCap)
                    timesUs = timesUs.copyOf(nextCap)
                }
                if (bytesUsed + n > data.size) {
                    var nextBytes = maxOf(data.size * 2, bytesUsed + n)
                    if (nextBytes > MAX_SLAB_BYTES + n) nextBytes = MAX_SLAB_BYTES + n
                    data = data.copyOf(nextBytes)
                }
                scratch.position(0)
                scratch.limit(n)
                scratch.get(data, bytesUsed, n)
                offsets[count] = bytesUsed
                sizes[count] = n
                timesUs[count] = time
                bytesUsed += n
                count++
                extractor.advance()
                if (time > wantEndUs) afterEnd++
            }
        }
    }

    /**
     * [decode] on Android 13 and 14, and where the decoder takes one frame a buffer: windows of up to two minutes, each
     * read in one pass ([PacketSlab]) and cut into pieces with their pre-roll and tail ([PacketSlices]).
     */
    private fun decodeFast(
        uri: String,
        fromS: Double,
        into: ShortArray,
        at: Int,
        until: Int,
        pieces: Int,
        stop: () -> Boolean,
        viaMedia3: Boolean,
    ): Part {
        if (until <= at) return Part(0, 0L, "", 0, 0, viaMedia3)
        val opened = open(uri)
        val (extractor, track) = opened
        try {
            val format = extractor.format(track)
            if (!format.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE) || format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE) < MIN_INPUT_BYTES) {
                format.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, MIN_INPUT_BYTES)
            }
            val mime = format.getString(MediaFormat.KEY_MIME) ?: error("no sound type")
            val baseRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            val baseChannels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            val seekStart = SystemClock.elapsedRealtime()
            extractor.seekTo((fromS * 1_000_000).toLong())
            val seekMs = SystemClock.elapsedRealtime() - seekStart
            val slab = PacketSlab()
            var curAt = at
            var totalSamples = 0
            var outRateSeen = baseRate
            var outChannelsSeen = baseChannels
            while (curAt < until && !stop()) {
                val wantUntil = minOf(until, curAt + WINDOW_SAMPLES)
                val wantEndUs = Math.round((fromS + (wantUntil - at).toDouble() / OUT_RATE) * 1_000_000.0)
                if (curAt > at) slab.carryTail(PREROLL_PACKETS + TAIL_PACKETS)
                slab.fillUntil(extractor, wantEndUs, stop)
                if (slab.count == 0 || stop()) break
                // Whole once the fill holds its tail past the window's end; else as far as the packets read reach, and
                // the next pass reads on from there.
                val actualUntil = if (PacketSlices.reach(slab.timesUs, slab.count, wantEndUs, slab.eof, TAIL_PACKETS)) {
                    wantUntil
                } else {
                    val safeIdx = maxOf(0, slab.count - 1 - TAIL_PACKETS)
                    val reachedS = slab.timesUs[safeIdx] / 1_000_000.0
                    (at + Math.floor((reachedS - fromS) * OUT_RATE).toInt()).coerceIn(curAt + 1, wantUntil)
                }
                val packer = packerFor(format, mime, slab)
                // Packed, as many decoders as Android 15's way runs side by side; one frame to a buffer, enough more to
                // keep the cores busy while each waits on its decoder.
                val workers = if (pieces <= 1 || actualUntil - curAt < OUT_RATE * 4) 1
                else if (packer != null) pieces
                else maxOf(pieces, minOf(MAX_WORKERS, Runtime.getRuntime().availableProcessors()))
                val slices = PacketSlices.cut(
                    outFrom = curAt,
                    outTo = actualUntil,
                    baseAt = at,
                    baseFromS = fromS,
                    outRate = OUT_RATE,
                    workers = workers,
                    timesUs = slab.timesUs,
                    packetCount = slab.count,
                    eof = slab.eof && actualUntil == wantUntil,
                    preroll = PREROLL_PACKETS,
                    tail = TAIL_PACKETS,
                )
                if (slices.isEmpty()) break
                if (slices.size == 1) {
                    val res = decodeSlice(uri, packer, packer?.format ?: format, mime, baseRate, baseChannels, slab, slices[0], into, stop)
                    totalSamples += res.samples
                    outRateSeen = res.rate
                    outChannelsSeen = res.channels
                } else {
                    val pool = workersFor()
                    val results = arrayOfNulls<SliceDone>(slices.size)
                    val failure = arrayOfNulls<Throwable>(1)
                    val futures = ArrayList<Future<*>>(slices.size)
                    for ((k, slice) in slices.withIndex()) {
                        futures += pool.submit {
                            try {
                                results[k] = decodeSlice(uri, packer, packer?.format ?: format, mime, baseRate, baseChannels, slab, slice, into, stop)
                            } catch (e: Throwable) {
                                synchronized(failure) { if (failure[0] == null) failure[0] = e }
                            }
                        }
                    }
                    for (f in futures) f.get()
                    failure[0]?.let { throw handed(it) }
                    for (r in results) if (r != null) {
                        totalSamples += r.samples
                        outRateSeen = r.rate
                        outChannelsSeen = r.channels
                    }
                }
                curAt = actualUntil
                if (slab.eof && actualUntil == wantUntil) break
            }
            return Part(totalSamples, seekMs, mime, outRateSeen, outChannelsSeen, viaMedia3)
        } finally {
            if (extractor is Platform) putBack(uri, opened)
        }
    }

    private class SliceDone(val samples: Int, val rate: Int, val channels: Int)

    @Synchronized
    private fun workersFor(): ExecutorService = workerPool ?: Executors.newFixedThreadPool(MAX_WORKERS) { task ->
        Thread(task, "audio-decode-fast").apply { isDaemon = true }
    }.also { workerPool = it }

    private fun takeCodec(uri: String, format: MediaFormat, mime: String, rate: Int, channels: Int): PooledCodec {
        synchronized(pooledCodecs) { pooledCodecs[uri]?.removeLastOrNull() }?.let { pooled ->
            try {
                pooled.codec.flush()
                return pooled
            } catch (_: Throwable) {
                runCatching { pooled.codec.stop() }
                runCatching { pooled.codec.release() }
            }
        }
        val decoder = MediaCodec.createDecoderByType(mime)
        try {
            decoder.configure(format, null, null, 0)
            decoder.start()
            return PooledCodec(decoder, rate, channels)
        } catch (e: Throwable) {
            runCatching { decoder.release() }
            throw e
        }
    }

    private fun returnCodec(uri: String, pooled: PooledCodec, reusable: Boolean) {
        if (!reusable || !pooled.readyToFlush) {
            runCatching { pooled.codec.stop() }
            runCatching { pooled.codec.release() }
            return
        }
        var drop = false
        synchronized(pooledCodecs) {
            val queue = pooledCodecs.getOrPut(uri) { ArrayDeque() }
            if (queue.size < MAX_WORKERS) queue.addLast(pooled) else drop = true
        }
        if (drop) {
            runCatching { pooled.codec.stop() }
            runCatching { pooled.codec.release() }
        }
    }

    private fun decodeSlice(
        uri: String,
        packer: Packer?,
        format: MediaFormat,
        mime: String,
        baseRate: Int,
        baseChannels: Int,
        slab: PacketSlab,
        slice: PacketSlices.Slice,
        into: ShortArray,
        stop: () -> Boolean,
    ): SliceDone {
        // Decoders set up for packed frames are kept apart: one set up for a frame at a time may already wait in the pool.
        val pool = if (packer == null) uri else "$uri packed"
        val pooled = takeCodec(pool, format, mime, baseRate, baseChannels)
        val codec = pooled.codec
        val state = Sink(into, slice.outFrom, slice.outTo, slice.fromS, pooled.rate, pooled.channels).also { it.float = pooled.floatPcm }
        val info = MediaCodec.BufferInfo()
        val header = ByteArray(Adts.SIZE)
        var nextPkt = slice.packetFrom
        var inputDone = false
        var outputDone = false
        var clean = false
        val deadline = SystemClock.elapsedRealtime() + LIMIT_S * 1000L
        try {
            while (!outputDone && !state.full && !stop()) {
                while (!inputDone) {
                    val inIdx = codec.dequeueInputBuffer(0L)
                    if (inIdx < 0) break
                    val inBuf = codec.getInputBuffer(inIdx)!!
                    inBuf.clear()
                    if (nextPkt >= slice.packetTo) {
                        codec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inputDone = true
                    } else {
                        val time = slab.timesUs[nextPkt]
                        // The pre-roll goes one frame to a buffer: a decoder starting afresh trims its delay from its first
                        // sound, and only a buffer's own time puts what follows back in place.
                        val most = if (nextPkt - slice.packetFrom < PREROLL_PACKETS) 1 else PACKED
                        nextPkt = fill(inBuf, slab, nextPkt, slice.packetTo, packer, header, most)
                        codec.queueInputBuffer(inIdx, 0, inBuf.position(), time, 0)
                    }
                }
                var waitUs = if (inputDone) 8_000L else 3_000L
                while (!outputDone && !state.full) {
                    val outIdx = codec.dequeueOutputBuffer(info, waitUs)
                    waitUs = 0L
                    if (outIdx >= 0) {
                        pooled.readyToFlush = true
                        if (info.size > 0 && !state.full) {
                            state.take(codec.getOutputBuffer(outIdx)!!.order(ByteOrder.nativeOrder()), info)
                        }
                        codec.releaseOutputBuffer(outIdx, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                    } else if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        state.follow(codec.outputFormat)
                        pooled.rate = state.rate
                        pooled.channels = state.channels
                        pooled.floatPcm = state.float
                        pooled.readyToFlush = true
                    } else {
                        break
                    }
                }
                if (SystemClock.elapsedRealtime() > deadline) error("the decoder did not finish in $LIMIT_S s")
            }
            clean = true
            return SliceDone(state.n - slice.outFrom, state.rate, state.channels)
        } finally {
            returnCodec(pool, pooled, clean)
        }
    }

    /**
     * Puts packets from `from` into `buffer`: one, or with a packer as many as fit, up to `most`; gives the packet
     * after the last one put. A packet too large for the buffer is passed over, the buffer left empty.
     */
    private fun fill(buffer: ByteBuffer, slab: PacketSlab, from: Int, to: Int, packer: Packer?, header: ByteArray, most: Int = PACKED): Int {
        val adts = packer?.adts
        var p = from
        while (p < to && p - from < (if (packer == null) 1 else most)) {
            val size = slab.sizes[p]
            val need = if (adts != null) size + Adts.SIZE else size
            if (need > buffer.remaining() || (adts != null && need > Adts.MOST)) {
                if (p == from) p++
                break
            }
            if (adts != null) {
                adts.header(size, header)
                buffer.put(header)
            }
            buffer.put(slab.data, slab.offsets[p], size)
            p++
        }
        return p
    }

    /**
     * How frames of this kind go to the decoder: many to a buffer when the first [CHECKED] frames decoded that way give
     * exactly the sound they give one to a buffer, else one (null). Found once for each kind, from the first window
     * that holds that many frames; a smaller one decodes a frame to a buffer and leaves it unfound.
     */
    private fun packerFor(format: MediaFormat, mime: String, slab: PacketSlab): Packer? {
        val config = format.getByteBuffer(CONFIG)?.let { c -> ByteArray(c.remaining()).also { c.duplicate().get(it) } }
        val kind = if (config == null) mime else mime + config.joinToString("") { "%02x".format(it) }
        synchronized(packers) { if (packers.containsKey(kind)) return packers[kind] }
        if (slab.count < CHECKED) return null
        val adts = if (mime == MediaFormat.MIMETYPE_AUDIO_AAC && config != null) Adts.of(config) else null
        val packer = if (mime != MediaFormat.MIMETYPE_AUDIO_MPEG && adts == null) {
            null
        } else {
            val told = MediaFormat(format)
            // The config stays: the decoder reads the frames' headers and still sets itself up from it.
            if (adts != null) told.setInteger(MediaFormat.KEY_IS_ADTS, 1)
            Packer(adts, told).takeIf { sameSound(format, mime, slab, it) }
        }
        synchronized(packers) { packers[kind] = packer }
        return packer
    }

    /**
     * Whether the slab's first [CHECKED] frames, packed, give the same sound as one to a buffer where it lands: each way's
     * buffers are placed by their own times, as the search reads them ([Landing]), and the two compared sample for sample.
     * A decoder that throws on packed frames, or gives nothing in time, answers no: the frames then go one to a buffer.
     */
    private fun sameSound(format: MediaFormat, mime: String, slab: PacketSlab, packer: Packer): Boolean {
        val one = runCatching { soundOf(format, mime, slab, null) }.getOrNull() ?: return false
        val many = runCatching { soundOf(packer.format, mime, slab, packer) }.getOrNull() ?: return false
        return one.isNotEmpty() && one.contentEquals(many)
    }

    /**
     * The slab's first [CHECKED] frames decoded by a decoder of their own and landed as the search lands them, 16 kHz mono
     * from the first frame's time to the last's; null if it gave no end in time.
     */
    private fun soundOf(format: MediaFormat, mime: String, slab: PacketSlab, packer: Packer?): ShortArray? {
        val codec = MediaCodec.createDecoderByType(mime)
        try {
            codec.configure(format, null, null, 0)
            codec.start()
            val fromUs = slab.timesUs[0]
            val landed = ShortArray(maxOf(1, ((slab.timesUs[CHECKED - 1] - fromUs) * OUT_RATE / 1_000_000L).toInt()))
            val sink = Sink(landed, 0, landed.size, fromUs / 1e6, format.getInteger(MediaFormat.KEY_SAMPLE_RATE), format.getInteger(MediaFormat.KEY_CHANNEL_COUNT))
            val info = MediaCodec.BufferInfo()
            val header = ByteArray(Adts.SIZE)
            var next = 0
            var inputDone = false
            val deadline = SystemClock.elapsedRealtime() + CHECK_LIMIT_MS
            while (SystemClock.elapsedRealtime() < deadline) {
                while (!inputDone) {
                    val i = codec.dequeueInputBuffer(0L)
                    if (i < 0) break
                    val buffer = codec.getInputBuffer(i)!!
                    buffer.clear()
                    if (next >= CHECKED) {
                        codec.queueInputBuffer(i, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inputDone = true
                    } else {
                        val time = slab.timesUs[next]
                        next = fill(buffer, slab, next, CHECKED, packer, header)
                        codec.queueInputBuffer(i, 0, buffer.position(), time, 0)
                    }
                }
                val o = codec.dequeueOutputBuffer(info, CHECK_WAIT_US)
                if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    sink.follow(codec.outputFormat)
                } else if (o >= 0) {
                    if (info.size > 0 && !sink.full) sink.take(codec.getOutputBuffer(o)!!.order(ByteOrder.nativeOrder()), info)
                    codec.releaseOutputBuffer(o, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return landed.copyOf(sink.n)
                }
            }
            return null
        } finally {
            // A decoder the check ends early may throw on stop: it is released all the same.
            runCatching { codec.stop() }
            runCatching { codec.release() }
        }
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
            if (!format.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE) || format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE) < MIN_INPUT_BYTES) {
                format.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, MIN_INPUT_BYTES)
            }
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

        override fun onOutputFormatChanged(c: MediaCodec, f: MediaFormat) = kept { state.follow(f) }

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

        /** The decoder's output format, once it says it: its rate, its channels, and whether its samples are floats. */
        fun follow(f: MediaFormat) {
            rate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            channels = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            float = f.containsKey(MediaFormat.KEY_PCM_ENCODING) && f.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
        }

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
        /** Whether this phone decodes a stretch a piece to an extractor (Android 15 and up), not by one pass of pooled decoders. */
        val ownWay: Boolean get() = Build.VERSION.SDK_INT >= 35

        /** The samples a second it makes. */
        const val OUT_RATE = 16_000
        /** Frames a buffer carries each way where the decoder takes many. */
        private const val FRAMES = 64
        /** A frame's most bytes in, when the file does not say; a frame's most samples out a channel (AAC's 2,048 with SBR). */
        private const val FRAME_IN = 8192
        private const val FRAME_OUT = 2048
        /** The most decoders side by side for frames one to a buffer. */
        private const val MAX_WORKERS = 6
        /** A window of frames read in one pass: two minutes of sound, at most 8 MB of frames. */
        private const val WINDOW_SAMPLES = OUT_RATE * 120
        private const val MAX_SLAB_BYTES = 8 * 1024 * 1024
        /** Frames decoded before a piece's start, to warm the decoder, and past its end, to land its last samples. */
        private const val PREROLL_PACKETS = 8
        private const val TAIL_PACKETS = 4
        /** The least room a decoder's input buffer is asked to have. */
        private const val MIN_INPUT_BYTES = 65_536
        /** Frames a buffer carries on the one-frame path where they pack ([packerFor]), and the frames that check it. */
        private const val PACKED = 32
        private const val CHECKED = 2 * PACKED
        /** The check's longest time, and its wait for a buffer. */
        private const val CHECK_LIMIT_MS = 10_000L
        private const val CHECK_WAIT_US = 2_000L
        /** The track's AudioSpecificConfig, as the extractor gives it. */
        private const val CONFIG = "csd-0"
        /** The longest one piece may take. */
        private const val LIMIT_S = 120L
        /** A long wait's step (ms). */
        private const val STEP_MS = 250L
    }
}
