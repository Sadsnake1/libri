package libri.app.audio

import android.os.Build
import android.os.SystemClock
import libri.app.platform.AudioDecode
import libri.app.shell.App
import libri.core.audio.KeptWays
import libri.core.model.AudiobookRecord
import libri.core.sync.SyncParallel
import libri.core.sync.Timeline
import libri.core.sync.beads.Beads
import libri.core.sync.beads.Hearing
import libri.core.sync.filesKey
import libri.core.sync.lengthsKey
import java.io.File

/**
 * An audiobook heard for a pairing, stretch by stretch in any order: `scores` holds what is heard (core's Hearing), and a
 * file keeps it as it comes, so a pairing cut off goes on from there. One thread at a time; [close] when done.
 */
interface HeardSound {
    val scores: ByteArray
    /** The stretches an earlier try heard. */
    val before: List<IntRange>
    /** For the Sync log: seconds spent unpacking and hearing, the search asked between them not counted, and the decoders side by side. */
    val unpackS: Double
    val hearS: Double
    val decoders: Int
    /** Of the stretch heard last: seconds waited for its sound, and seconds hearing it. */
    val lastWaitS: Double
    val lastHearS: Double
    /**
     * Hears what `next` names until it names nothing; `heard` is told of each stretch once its scores are in. As soon as
     * `givesWay` says so what is being read is dropped, and true answered: what was named and not told of is to be named again.
     */
    fun hear(parallel: SyncParallel, next: () -> IntRange?, heard: (IntRange) -> Unit, givesWay: () -> Boolean = { false }): Boolean
    fun close()
    /** Nothing more to go on from. */
    fun drop()
}

/** [HeardSound] of an audiobook on the phone, by the shipped model. */
class SoundHeard(app: App, record: AudiobookRecord, private val timeline: Timeline, private val stop: () -> Boolean) : HeardSound {
    private val frames = Hearing.framesOf(timeline.samples)
    override val scores = ByteArray(frames * Beads.KINDS)
    private val kept = record.tracks.map { it.durationMs }.let { HeardFile(app.sync.maps.heardFile(record.id), filesKey(record), it, frames, lengthsKey(record)) }
    override val before: List<IntRange> = kept.read(scores)
    private val sound = AudiobookSound(AudioDecode(app), record.tracks, null, KeptWays(File(app.filesDir, "decoders.txt"), Build.FINGERPRINT), ::quits)
    @Volatile private var givesWay: () -> Boolean = { false }
    /** It gave way: whatever is being read is not whole. */
    @Volatile private var gave = false
    private fun quits(): Boolean { if (!gave && givesWay()) gave = true; return gave || stop() }

    @Volatile override var unpackS = 0.0; private set
    override var hearS = 0.0; private set
    override val decoders: Int get() = sound.pieces
    override var lastWaitS = 0.0; private set
    override var lastHearS = 0.0; private set

    /** The last sound read: a stretch that follows it needs its end again, and does not unpack it twice. */
    private var last = ShortArray(0)
    private var lastAt = 0L

    private fun read(at: Long, count: Int): ShortArray {
        val t = SystemClock.elapsedRealtime()
        val have = if (at >= lastAt && at < lastAt + last.size) minOf(count, (lastAt + last.size - at).toInt()) else 0
        val out = ShortArray(count)
        if (have > 0) System.arraycopy(last, (at - lastAt).toInt(), out, 0, have)
        if (have < count) sound.unkept(at + have, count - have).copyInto(out, have)
        // Cut short, its end is silence.
        last = if (quits()) ShortArray(0) else out
        lastAt = at
        unpackS += (SystemClock.elapsedRealtime() - t) / 1000.0
        return out
    }

    override fun hear(parallel: SyncParallel, next: () -> IntRange?, heard: (IntRange) -> Unit, givesWay: () -> Boolean): Boolean {
        gave = false
        this.givesWay = givesWay
        try {
            stretches(parallel, next, heard)
        } catch (e: Exception) {
            // Cut short, a decoder may have had nothing yet and say so. What is truly wrong with a file is met again.
            if (!gave || stop()) throw e
        }
        return gave
    }

    private fun stretches(parallel: SyncParallel, next: () -> IntRange?, heard: (IntRange) -> Unit) {
        // A stretch is heard between the asking for the one after it and the telling of it.
        var since = SystemClock.elapsedRealtime()
        fun lap(): Double { val was = since; since = SystemClock.elapsedRealtime(); return (since - was) / 1000.0 }
        val asked = { lastWaitS = lap(); next().also { lap() } }
        Hearing.SHIPPED.stretches(timeline.samples, parallel, asked, ::read, ::quits, FastHearing.orPlain) { r, got ->
            lastHearS = lap()
            hearS += lastHearS
            // Called off, the sound ends early: its scores are of silence, and are not kept.
            if (stop()) return@stretches
            got.copyInto(scores, r.first * Beads.KINDS)
            kept.add(r.first, got)
            heard(r)
            lap()
        }
    }

    override fun close() { kept.close(); sound.close() }

    override fun drop() = kept.drop()
}
