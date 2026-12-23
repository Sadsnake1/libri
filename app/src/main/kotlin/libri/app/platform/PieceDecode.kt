package libri.app.platform

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import androidx.annotation.RequiresApi
import libri.core.audio.DecoderRoom
import libri.core.audio.Pool
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * The decoding on Android 15 and up: each piece of a stretch has its own extractor and its own decoder, and where the
 * decoder takes many frames a buffer a buffer carries up to [FRAMES].
 */
internal class PieceDecode(private val files: SoundFiles) {
    /** Decoders kept between stretches, flushed, by the kind of sound they were set up for; of the last two kinds only. */
    private val ownCodecs = Pool<OwnCodec>(MAX_OWN) { it.release() }
    private val last = LastTwo()

    /** AudioDecode.decode. */
    fun decode(uri: String, fromS: Double, into: ShortArray, at: Int, until: Int, pieces: Int, stop: () -> Boolean): AudioDecode.Part {
        val viaMedia3 = files.byMedia3(uri)
        val cut = libri.core.audio.pieces(at, until, if (viaMedia3 || files.isMp3(uri)) 1 else pieces)
        val results = arrayOfNulls<Piece>(cut.size)
        val failure = arrayOfNulls<Throwable>(1)
        val threads = cut.mapIndexed { k, p ->
            Thread({
                try {
                    results[k] = piece(uri, fromS + (p[0] - at).toDouble() / AudioDecode.OUT_RATE, into, p[0], p[1], stop)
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
        val first = done.firstOrNull() ?: return AudioDecode.Part(0, 0L, "", 0, 0, viaMedia3)
        return AudioDecode.Part(done.sumOf { it.samples }, done.maxOf { it.seekMs }, first.mime, first.rate, first.channels, viaMedia3)
    }

    private class Piece(val samples: Int, val seekMs: Long, val mime: String, val rate: Int, val channels: Int)

    /**
     * A decoder whose calls come on a thread of its own, one at a time, kept between pieces: making and setting one up was
     * much of a piece's time. Between them it is flushed and answers to nobody.
     */
    private class OwnCodec(mime: String) {
        private val thread = HandlerThread("audio-decode-calls").apply { start() }
        private val calls = Handler(thread.looper)
        val codec: MediaCodec = try { MediaCodec.createDecoderByType(mime) } catch (e: Exception) { thread.quitSafely(); throw e }
        /** The last format it said, for the next piece: flushed and begun again it says it no more. */
        var said: MediaFormat? = null
            private set
        @Volatile private var now: DecoderCalls? = null
        @Volatile private var failed = false

        fun setUp(format: MediaFormat) {
            codec.setCallback(object : MediaCodec.Callback() {
                override fun onInputBufferAvailable(c: MediaCodec, i: Int) { now?.onInputBufferAvailable(c, i) }
                override fun onOutputBufferAvailable(c: MediaCodec, o: Int, info: MediaCodec.BufferInfo) { now?.onOutputBufferAvailable(c, o, info) }
                override fun onOutputBuffersAvailable(c: MediaCodec, o: Int, infos: java.util.ArrayDeque<MediaCodec.BufferInfo>) { now?.onOutputBuffersAvailable(c, o, infos) }
                override fun onOutputFormatChanged(c: MediaCodec, f: MediaFormat) { said = f; now?.onOutputFormatChanged(c, f) }
                override fun onError(c: MediaCodec, e: MediaCodec.CodecException) { failed = true; now?.onError(c, e) }
            }, calls)
            codec.configure(format, null, null, 0)
        }

        fun begin(piece: DecoderCalls) { now = piece; codec.start() }

        /** Does `task` on the calls' own thread, so no call is halfway through a buffer meanwhile; whether it went well. */
        private fun there(task: () -> Unit): Boolean {
            val done = CountDownLatch(1)
            var well = false
            val sent = calls.post { well = runCatching(task).isSuccess; done.countDown() }
            return sent && done.await(LIMIT_S, TimeUnit.SECONDS) && well
        }

        /** The piece is over; whether the decoder may be kept. What it still had to say is passed over before this returns. */
        fun rest(): Boolean {
            now = null
            return there { codec.flush() } && there { } && !failed
        }

        /** One that failed, or was never begun, throws when stopped: it is released all the same. */
        fun release() {
            now = null
            there { runCatching { codec.stop() }; codec.release() }
            thread.quitSafely()
        }
    }

    /** One stretch: `into[from until to]` from `fromS` seconds, by one extractor and one decoder. */
    private fun piece(uri: String, fromS: Double, into: ShortArray, from: Int, to: Int, stop: () -> Boolean): Piece {
        val start = SystemClock.elapsedRealtime()
        val opened = files.open(uri)
        val (extractor, track) = opened
        var codec: OwnCodec? = null
        var kind = ""
        var well = false
        try {
            val format = extractor.format(track)
            val mime = format.getString(MediaFormat.KEY_MIME) ?: error("no sound type")
            extractor.seekTo((fromS * 1_000_000).toLong())
            val seekMs = SystemClock.elapsedRealtime() - start
            kind = soundKind(format, mime)
            files.turnTo(uri)
            ownCodecs.keepOnly(last.now(kind))
            val decoder = (ownCodecs.take(kind) ?: OwnCodec(mime)).also { codec = it }
            val many = batches(decoder.codec, mime)
            val state = Sink(into, from, to, fromS, format.getInteger(MediaFormat.KEY_SAMPLE_RATE), format.getInteger(MediaFormat.KEY_CHANNEL_COUNT))
            val heard = DecoderCalls(extractor, state, many, CountDownLatch(1), stop)
            val said = decoder.said
            if (said != null) state.follow(said) else {
                format.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, DecoderRoom.input(frameSaid(format), if (many) FRAMES else 1))
                if (many && Build.VERSION.SDK_INT >= 35) {
                    val out = FRAMES * FRAME_OUT * maxOf(1, state.channels) * 2
                    format.setInteger(MediaFormat.KEY_BUFFER_BATCH_MAX_OUTPUT_SIZE, out)
                    format.setInteger(MediaFormat.KEY_BUFFER_BATCH_THRESHOLD_OUTPUT_SIZE, out / 2)
                }
                decoder.setUp(format)
            }
            decoder.begin(heard)
            // In quarter-second steps, counted: a stop reaches it at once, and time Android kept Libri frozen is a step,
            // not counted against the decoding.
            var steps = 0L
            while (!heard.over.await(STEP_MS, TimeUnit.MILLISECONDS)) {
                if (stop()) break
                if (++steps >= LIMIT_S * 1000 / STEP_MS) error("the decoder did not finish in $LIMIT_S s")
            }
            heard.error?.let { throw handed(it) }
            well = true
            return Piece(state.n - from, seekMs, mime, state.rate, state.channels)
        } finally {
            // Kept for the next stretch (close lets them go), the decoder at rest before the extractor it reads from is.
            codec?.let { if (well && it.said != null && it.rest()) ownCodecs.putBack(kind, it) else it.release() }
            files.putBack(uri, opened)
        }
    }

    /**
     * The decoder's calls for one piece: frames from `extractor` in, the sound into `state`, and `over` counted down when
     * the stretch is full, the sound ends, `stop` says so, or a call threw. All on one thread's looper, one at a time.
     */
    private class DecoderCalls(
        private val extractor: SoundExtractor,
        private val state: Sink,
        private val many: Boolean,
        val over: CountDownLatch,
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
     * Whether the decoder takes many frames a buffer (Android 15's multiple-frames feature). A decoder that cannot be
     * asked is fed one frame a buffer, which every decoder takes.
     */
    private fun batches(decoder: MediaCodec, mime: String): Boolean =
        if (Build.VERSION.SDK_INT < 35) false
        else runCatching { decoder.codecInfo.getCapabilitiesForType(mime).isFeatureSupported(MediaCodecInfo.CodecCapabilities.FEATURE_MultipleFrames) }
            .getOrDefault(false)

    fun close() = ownCodecs.close()

    private companion object {
        /** Frames a buffer carries each way where the decoder takes many. */
        const val FRAMES = 64
        /** A frame's most samples out a channel (AAC's 2,048 with SBR). */
        const val FRAME_OUT = 2048
        /** The most decoders kept of a kind. */
        const val MAX_OWN = 8
        /** A long wait's step (ms). */
        const val STEP_MS = 250L
    }
}
