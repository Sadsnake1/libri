package libri.core.sync

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock

/**
 * The search's sound (SyncSound) over any decoder, keeping what it decoded in `keep` (two bytes a sample at its place on
 * the timeline), so a wider look reads a narrower one's sound back. That holds only because `decode` gives a sample the
 * same however its stretch was cut. Without `keep`, or without room on the disk, the sound is decoded each time. `stop`
 * true ends a stretch early.
 *
 * A stretch given to [prepare] is decoded into the file on this sound's own thread while the voice reads; a read of it
 * waits for that and takes it from the file.
 */
class KeptSound(
    override val samples: Long,
    private val keep: File?,
    private val stop: () -> Boolean,
    private val decode: (from: Long, count: Int) -> ShortArray,
) : SyncSound {
    private var kept: RandomAccessFile? = null
    private var keeping = keep != null
    /** The stretches kept, each [from, to) in samples, in order and apart. */
    private val have = ArrayList<LongArray>()
    /**
     * Held by a read and by a readying: the file, the stretches and the decoder are one at a time. Fair, so a read
     * waiting when a chunk ends has it before the readying takes it back for the next chunk.
     */
    private val busy = ReentrantLock(true)
    private val readying = Executors.newSingleThreadExecutor { task -> Thread(task, "libri-sync-sound").apply { isDaemon = true } }

    override fun prepare(from: Long, to: Long) {
        if (!keeping) return
        readying.execute {
            // A chunk at a time, the (fair) lock let go between, so a waiting read goes on with what is ready.
            var at = from
            val end = minOf(samples, to)
            while (at < end && !stop()) {
                val until = minOf(end, at + CHUNK)
                busy.lock()
                try {
                    val file = file() ?: return@execute
                    for (gap in gaps(at, until)) {
                        if (stop()) return@execute
                        val x = decode(gap[0], (gap[1] - gap[0]).toInt())
                        if (stop()) return@execute
                        write(file, gap[0], x)
                        add(gap[0], gap[0] + x.size)
                    }
                } catch (e: Throwable) {
                    // Readying is a help only: a read decodes what is not kept and says what went wrong. Errors too:
                    // nothing else on this thread would catch them.
                    return@execute
                } finally {
                    busy.unlock()
                }
                at = until
            }
        }
    }

    override fun read(from: Long, count: Int): ShortArray {
        busy.lock()
        try { return readNow(from, count) } finally { busy.unlock() }
    }

    private fun readNow(from: Long, count: Int): ShortArray {
        val to = minOf(samples, from + count)
        if (to <= from) return ShortArray(0)
        val file = file() ?: return decode(from, (to - from).toInt())
        try {
            for (gap in gaps(from, to)) {
                val x = decode(gap[0], (gap[1] - gap[0]).toInt())
                // Called off: what came is not whole, and the search stops before it uses it.
                if (stop()) return ShortArray((to - from).toInt())
                write(file, gap[0], x)
                add(gap[0], gap[0] + x.size)
            }
            return readBack(file, from, (to - from).toInt())
        } catch (e: IOException) {
            // The disk is full or gone: decode from here on.
            dropKept()
            return decode(from, (to - from).toInt())
        }
    }

    private fun file(): RandomAccessFile? {
        if (!keeping) return null
        kept?.let { return it }
        return try {
            RandomAccessFile(keep, "rw").also { it.setLength(0); kept = it }
        } catch (e: IOException) {
            keeping = false
            null
        }
    }

    /** The parts of [from, to) not kept yet. */
    private fun gaps(from: Long, to: Long): List<LongArray> {
        val out = ArrayList<LongArray>()
        var at = from
        for (r in have) {
            if (r[1] <= at) continue
            if (r[0] >= to) break
            if (r[0] > at) out += longArrayOf(at, r[0])
            at = maxOf(at, r[1])
            if (at >= to) break
        }
        if (at < to) out += longArrayOf(at, to)
        return out
    }

    /** Joins [from, to) with the stretches it meets. */
    private fun add(from: Long, to: Long) {
        var a = from
        var b = to
        val i = have.iterator()
        while (i.hasNext()) {
            val r = i.next()
            if (r[1] < a || r[0] > b) continue
            a = minOf(a, r[0])
            b = maxOf(b, r[1])
            i.remove()
        }
        val at = have.indexOfFirst { it[0] > a }.let { if (it < 0) have.size else it }
        have.add(at, longArrayOf(a, b))
    }

    private fun write(file: RandomAccessFile, from: Long, x: ShortArray) {
        val bytes = ByteBuffer.allocate(x.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        bytes.asShortBuffer().put(x)
        val channel = file.channel
        var at = from * 2
        while (bytes.hasRemaining()) at += channel.write(bytes, at)
    }

    private fun readBack(file: RandomAccessFile, from: Long, count: Int): ShortArray {
        val bytes = ByteBuffer.allocate(count * 2).order(ByteOrder.LITTLE_ENDIAN)
        val channel = file.channel
        var at = from * 2
        while (bytes.hasRemaining()) {
            val n = channel.read(bytes, at)
            if (n < 0) throw IOException("the kept sound ends early")
            at += n
        }
        bytes.flip()
        return ShortArray(count).also { bytes.asShortBuffer().get(it) }
    }

    private fun dropKept() {
        keeping = false
        have.clear()
        // A file that fails to close loses nothing: it is deleted next.
        runCatching { kept?.close() }
        kept = null
        keep?.delete()
    }

    /** Ends the readying, then, with no read under way, runs `letGo` (the decoder's) and deletes the kept file. */
    fun close(letGo: () -> Unit) {
        readying.shutdownNow()
        readying.awaitTermination(30, TimeUnit.SECONDS)
        busy.lock()
        try {
            letGo()
            dropKept()
        } finally {
            busy.unlock()
        }
    }

    companion object {
        /** Four minutes. */
        const val CHUNK = 16000L * 240
    }
}
