package libri.app.platform

import android.media.MediaCodec
import android.media.MediaFormat
import android.os.SystemClock
import libri.core.audio.Adts
import libri.core.audio.DecoderRoom
import libri.core.audio.Landing
import libri.core.audio.PacketSlices
import libri.core.audio.Pool
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future

/**
 * The decoding where a decoder takes one frame a buffer: on Android 13 and 14. A stretch's frames are read in one pass and
 * its pieces decoded side by side by pooled decoders, the frames packed many to a buffer where that gives the same sound
 * ([packerFor]).
 */
internal class PacketDecode(private val files: SoundFiles) {
    /**
     * How frames go to the decoder on the one-frame path, by the kind of sound (its type, and an AAC track's config):
     * many to a buffer where the first frames read of that kind gave the same sound that way as one to a buffer
     * ([packerFor]), else null.
     */
    private val packers = HashMap<String, Packer?>()

    /** Many frames to a buffer: MP3's as they come, AAC's each behind its ADTS header ([adts]), the decoder told so ([format]). */
    private class Packer(val adts: Adts?, val format: MediaFormat)

    /**
     * Decoders kept between stretches, flushed, by the kind of sound they were set up for ([soundKind]) and not by file: an
     * audiobook's files are nearly always of one kind. Let go when the reading turns to another kind twice, and by [close].
     */
    private val pooledCodecs = Pool<PooledCodec>(MAX_WORKERS) { it.release() }
    /** The kinds read last: decoders of those before the last two go. */
    private val last = LastTwo()
    private var workerPool: ExecutorService? = null

    private class PooledCodec(
        val codec: MediaCodec,
        var rate: Int,
        var channels: Int,
        var floatPcm: Boolean = false,
        var readyToFlush: Boolean = false,
    ) {
        /** One that failed throws when stopped: it is released all the same. */
        fun release() {
            runCatching { codec.stop() }
            runCatching { codec.release() }
        }
    }

    /**
     * AudioDecode.decode on Android 13 and 14, and where the decoder takes one frame a buffer: windows of up to two minutes, each
     * read in one pass ([PacketSlab]) and cut into pieces with their pre-roll and tail ([PacketSlices]).
     */
    fun decode(
        uri: String,
        fromS: Double,
        into: ShortArray,
        at: Int,
        until: Int,
        pieces: Int,
        stop: () -> Boolean,
    ): AudioDecode.Part {
        val viaMedia3 = files.byMedia3(uri)
        if (until <= at) return AudioDecode.Part(0, 0L, "", 0, 0, viaMedia3)
        val opened = files.open(uri)
        val (extractor, track) = opened
        try {
            val format = extractor.format(track)
            format.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, DecoderRoom.input(frameSaid(format), 1))
            val mime = format.getString(MediaFormat.KEY_MIME) ?: error("no sound type")
            val kind = soundKind(format, mime)
            files.turnTo(uri)
            val keep = last.now(kind)
            pooledCodecs.keepOnly(keep + keep.map { "$it packed" })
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
                val packer = packerFor(kind, format, mime, slab)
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
                    val res = decodeSlice(kind, packer, packer?.format ?: format, mime, baseRate, baseChannels, slab, slices[0], into, stop)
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
                                results[k] = decodeSlice(kind, packer, packer?.format ?: format, mime, baseRate, baseChannels, slab, slice, into, stop)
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
            return AudioDecode.Part(totalSamples, seekMs, mime, outRateSeen, outChannelsSeen, viaMedia3)
        } finally {
            files.putBack(uri, opened)
        }
    }

    private class SliceDone(val samples: Int, val rate: Int, val channels: Int)

    @Synchronized
    private fun workersFor(): ExecutorService = workerPool ?: Executors.newFixedThreadPool(MAX_WORKERS) { task ->
        Thread(task, "audio-decode-fast").apply { isDaemon = true }
    }.also { workerPool = it }

    private fun takeCodec(kind: String, format: MediaFormat, mime: String, rate: Int, channels: Int): PooledCodec {
        pooledCodecs.take(kind)?.let { pooled ->
            try {
                pooled.codec.flush()
                return pooled
            } catch (_: Throwable) {
                pooled.release()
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

    private fun returnCodec(kind: String, pooled: PooledCodec, reusable: Boolean) { if (reusable && pooled.readyToFlush) pooledCodecs.putBack(kind, pooled) else pooled.release() }

    private fun decodeSlice(
        kind: String,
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
        val pool = if (packer == null) kind else "$kind packed"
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
    private fun packerFor(kind: String, format: MediaFormat, mime: String, slab: PacketSlab): Packer? {
        val config = format.getByteBuffer(CONFIG)?.let { c -> ByteArray(c.remaining()).also { c.duplicate().get(it) } }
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

    @Synchronized
    fun close() {
        pooledCodecs.close()
        workerPool?.shutdownNow()
        workerPool = null
    }

    private companion object {
        const val OUT_RATE = AudioDecode.OUT_RATE
        /** The most decoders side by side for frames one to a buffer. */
        const val MAX_WORKERS = 6
        /** A window of frames read in one pass: two minutes of sound. */
        const val WINDOW_SAMPLES = OUT_RATE * 120
        /** Frames decoded before a piece's start, to warm the decoder. */
        const val PREROLL_PACKETS = 8
        /** Frames a buffer carries on the one-frame path where they pack ([packerFor]), and the frames that check it. */
        const val PACKED = 32
        const val CHECKED = 2 * PACKED
        /** The check's longest time, and its wait for a buffer. */
        const val CHECK_LIMIT_MS = 10_000L
        const val CHECK_WAIT_US = 2_000L
    }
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
    fun fillUntil(extractor: SoundExtractor, wantEndUs: Long, stop: () -> Boolean) {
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

/** The most bytes of frames a slab holds at once, and the frames kept past a piece's end, to land its last samples. */
private const val MAX_SLAB_BYTES = 8 * 1024 * 1024
private const val TAIL_PACKETS = 4
