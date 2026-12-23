package libri.app.platform

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaFormat
import libri.core.audio.Landing
import java.nio.ByteBuffer

/* What the two ways of decoding share (PieceDecode, PacketDecode): where the sound lands, and what a decoder is told and kept by. */

/**
 * Where one piece's decoded sound goes: the decoder's buffers read as 16-bit samples and handed to the rule that
 * lands them, mono, in `into[from until to]` at 16 kHz from `fromS` seconds (Landing).
 */
internal class Sink(into: ShortArray, from: Int, to: Int, fromS: Double, var rate: Int, var channels: Int) {
    private val landing = Landing(into, from, to, fromS, AudioDecode.OUT_RATE)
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

/** What decoders are kept by: the type, the setup, and what else a decoder is told of a sound. */
internal fun soundKind(format: MediaFormat, mime: String): String {
    val config = format.getByteBuffer(CONFIG)?.let { c -> ByteArray(c.remaining()).also { c.duplicate().get(it) } }
    fun told(key: String) = if (format.containsKey(key)) format.getInteger(key) else 0
    return mime + (config?.joinToString("") { "%02x".format(it) } ?: "") +
        listOf(MediaFormat.KEY_SAMPLE_RATE, MediaFormat.KEY_CHANNEL_COUNT, MediaFormat.KEY_MAX_INPUT_SIZE, MediaFormat.KEY_ENCODER_DELAY).joinToString("") { " " + told(it) }
}

/** A frame's most bytes as the file says; 0 when it does not. */
internal fun frameSaid(format: MediaFormat): Int = if (format.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE) else 0

/** What a decoding threw, handed to its caller: an exception or out of memory as it is, any other error in an exception. */
internal fun handed(t: Throwable): Throwable = if (t is Exception || t is OutOfMemoryError) t else IllegalStateException(t)

/** The track's AudioSpecificConfig, as the extractor gives it. */
internal const val CONFIG = "csd-0"
/** The longest one piece may take, in seconds. */
internal const val LIMIT_S = 120L
