package libri.app.platform

import android.content.Context
import android.os.Bundle
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The phone's own text-to-speech, for reading and listening at one place: its offline voices for a language, and one
 * sentence read into memory ([speak]). Only a voice that needs no network and has its data installed is used, so text
 * never leaves the phone; nothing is played aloud. Made on the main thread; `ready` is told there.
 */
class OfflineVoice(context: Context, ready: (Boolean) -> Unit) {
    private val tts: TextToSpeech = TextToSpeech(context.applicationContext) { status -> ready(status == TextToSpeech.SUCCESS) }

    private fun phoneVoices(language: String): List<Voice> = (tts.voices ?: emptySet()).filter { it.locale.language == language }

    /** Whether text may be given to `v`: no network, its data on the phone. */
    private fun offline(v: Voice): Boolean =
        !v.isNetworkConnectionRequired && TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in (v.features ?: emptySet())

    /** The offline voices for `language`, best first: quality, then latency. */
    fun offlineVoices(language: String): List<Voice> = phoneVoices(language).filter { offline(it) }
        .sortedWith(compareByDescending<Voice> { it.quality }.thenBy { it.latency }.thenBy { it.name })

    /** Set by [stop]: a wait for a sentence ends at its next step. */
    @Volatile private var halted = false

    /** The voice the last [speak] set, so it is set again only when another is asked for. */
    private var spokenWith: String? = null
    /** Sentences given to the engine so far: each one's utterance id and file are numbered by it. */
    private var asked = 0

    /** How the sentences given to [speak] went, for the Sync log; the characters read and the ms they took. */
    class Said(val read: Int, val blank: Int, val tooLong: Int, val failed: Int, val timedOut: Int, val chars: Long, val ms: Long)

    private var read = 0
    private var blank = 0
    private var tooLong = 0
    private var failed = 0
    private var timedOut = 0
    private var readChars = 0L
    private var readMs = 0L

    fun said(): Said = synchronized(this) { Said(read, blank, tooLong, failed, timedOut, readChars, readMs) }

    private fun count(text: String, samples: ShortArray?, waited: Boolean, startedMs: Long): ShortArray? = synchronized(this) {
        when {
            samples != null && samples.isNotEmpty() -> { read++; readChars += text.length; readMs += SystemClock.elapsedRealtime() - startedMs }
            !waited -> timedOut++
            else -> failed++
        }
        samples?.takeIf { it.isNotEmpty() }
    }

    /**
     * One sentence read by `voice` into memory at 16 kHz mono (through a file in `folder`, deleted at once). Empty when
     * there was nothing to read (blank, too long for the engine); null when the engine failed, [stop] came first, or it
     * did not answer in time, and then the engine is stopped so the hung sentence does not stay queued. Blocks; never on
     * the main thread.
     */
    fun speak(voice: Voice, text: String, folder: File): ShortArray? {
        if (text.isBlank()) { synchronized(this) { blank++ }; return ShortArray(0) }
        if (text.length > TextToSpeech.getMaxSpeechInputLength()) { synchronized(this) { tooLong++ }; return ShortArray(0) }
        val startedMs = SystemClock.elapsedRealtime()
        folder.mkdirs()
        val id = "say ${++asked}"
        val file = File(folder, "say-$asked.wav")
        val over = CountDownLatch(1)
        val ok = AtomicBoolean(false)
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(u: String) {}
            override fun onDone(u: String) { if (u == id) { ok.set(true); over.countDown() } }
            @Deprecated("Deprecated in Java")
            override fun onError(u: String) { if (u == id) over.countDown() }
            override fun onError(u: String, errorCode: Int) { if (u == id) over.countDown() }
            override fun onStop(u: String, interrupted: Boolean) { if (u == id) over.countDown() }
        })
        if (spokenWith != voice.name) { tts.voice = voice; spokenWith = voice.name }
        tts.setSpeechRate(1f)
        tts.setPitch(1f)
        try {
            if (tts.synthesizeToFile(text, Bundle(), file, id) != TextToSpeech.SUCCESS) return count(text, null, true, startedMs)
            // In quarter-second steps, counted: a stop reaches it at once, and time Android kept Libri frozen is a step,
            // not counted against the sentence.
            var answered = false
            var steps = 0L
            while (!answered && !halted && steps < SPEAK_LIMIT_MS / STEP_MS) {
                answered = over.await(STEP_MS, TimeUnit.MILLISECONDS)
                steps++
            }
            // Not answered in time: the engine still holds it, and the next sentence would wait behind it.
            if (!answered) tts.stop()
            if (!ok.get()) return count(text, null, answered || halted, startedMs)
            return count(text, readSamples(file), true, startedMs)
        } finally {
            file.delete()
        }
    }

    /** Ends what the voice is reading now: a [speak] waiting on it returns empty. */
    fun stop() {
        halted = true
        tts.stop()
    }

    /** A 16-bit WAV file's samples, its channels averaged, at 16 kHz by straight lines; null when it is not one. */
    private fun readSamples(f: File): ShortArray? {
        if (!f.exists() || f.length() < 44) return null
        val bytes = f.readBytes()
        fun int(at: Int) =
            (bytes[at].toInt() and 255) or ((bytes[at + 1].toInt() and 255) shl 8) or ((bytes[at + 2].toInt() and 255) shl 16) or ((bytes[at + 3].toInt() and 255) shl 24)
        fun short(at: Int) = (bytes[at].toInt() and 255) or ((bytes[at + 1].toInt() and 255) shl 8)
        if (String(bytes, 0, 4, Charsets.US_ASCII) != "RIFF") return null
        val channels = maxOf(1, short(22))
        val rate = int(24)
        if (short(34) != 16 || rate <= 0) return null
        var at = 12
        while (at + 8 <= bytes.size) {
            val size = int(at + 4)
            if (String(bytes, at, 4, Charsets.US_ASCII) == "data") {
                // The data's own length; to the file's end when the engine wrote one for a stream it could not size.
                val length = if (size <= 0 || size > bytes.size - at - 8) bytes.size - at - 8 else size
                val frames = length / (2 * channels)
                val mono = FloatArray(frames)
                var p = at + 8
                for (i in 0 until frames) {
                    var sum = 0f
                    for (c in 0 until channels) { sum += (short(p).toShort()).toFloat(); p += 2 }
                    mono[i] = sum / channels
                }
                return resample(mono, rate)
            }
            if (size < 0) return null
            at += 8 + size + (size and 1)
        }
        return null
    }

    fun close() {
        tts.stop()
        tts.shutdown()
    }

    companion object {
        /** The longest one sentence may take to read before it is given up as failed. */
        private const val SPEAK_LIMIT_MS = 30_000L
        /** A long wait's step (ms). */
        private const val STEP_MS = 250L

        /** `x` at `rate` brought to 16 kHz by straight lines between its samples, as numpy's interp does. */
        fun resample(x: FloatArray, rate: Int): ShortArray {
            val n = (x.size.toDouble() * 16000 / rate).toInt()
            if (x.isEmpty()) return ShortArray(0)
            return ShortArray(n) { k ->
                val pos = k.toDouble() * rate / 16000
                val j = pos.toInt()
                val v = if (j >= x.size - 1) x[x.size - 1].toDouble() else x[j] + (pos - j) * (x[j + 1] - x[j])
                Math.rint(v).toInt().coerceIn(-32768, 32767).toShort()
            }
        }
    }
}
