package libri.core.sync.beads

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * A pair's map: what [BeadSearch] found, with the bead every sentence of the book begins on, so a jump and the spoken
 * word are looked up and nothing is heard or searched again. `sections`: how many sentences each section of the book has.
 * No word of the book is in it. Kept as a file, [write] and [read]; `made` is the pair's own;
 * not `whole`: made from part of the sound ([PartSearch]), and the rest is still to be heard.
 */
class BeadMap(val made: Long, val path: BeadPath, private val starts: IntArray, private val sections: IntArray, val whole: Boolean = true) {
    /** The first sentence of each section, counted over the book; one more at the end. */
    private val firsts = IntArray(sections.size + 1).also { for (i in sections.indices) it[i + 1] = it[i] + sections[i] }
    private val moments by lazy { path.moments(starts) }
    val sentences: Int get() = starts.size - 1

    /** Sentence `k` of section `section`, counted over the book; -1 when the section has not that many. */
    fun sentence(section: Int, k: Int): Int = if (section in sections.indices && k in 0 until sections[section]) firsts[section] + k else -1

    fun sentencesOf(section: Int): Int = if (section in sections.indices) sections[section] else 0

    /** A sentence's section, and its number in it. */
    fun placeOf(sentence: Int): Pair<Int, Int> {
        // The last section that begins at or before it; one with no sentence begins where the next does.
        val s = lastAtOrBefore(firsts, sections.size, sentence)
        return s to sentence - firsts[s]
    }

    /**
     * Where the sound of `sentence` begins. `beside`: the sentence asked is not believed, and this is the nearest one that
     * is, about `awayS` seconds of reading from it (negative: before).
     */
    class Start(val sentence: Int, val second: Double, val beside: Boolean, val awayS: Double = 0.0)

    /** The seconds a bead takes, on the whole. */
    private val beadS = if (path.beads == 0) 0.0 else path.frames / Hearing.FPS / path.beads

    /** Sentence `s` in the audiobook, else the nearest believed one within [NEAR] beads of it; null when there is none. */
    fun start(s: Int): Start? {
        if (s !in 0 until sentences) return null
        if (moments.believed(s)) return Start(s, moments.second(s), false)
        var a = s - 1
        var b = s + 1
        while (true) {
            val before = if (a >= 0) starts[s] - starts[a] else Int.MAX_VALUE
            val after = if (b < sentences) starts[b] - starts[s] else Int.MAX_VALUE
            if (minOf(before, after) > NEAR) return null
            if (after <= before) { if (moments.believed(b)) return Start(b, moments.second(b), true, after * beadS); b++ }
            else { if (moments.believed(a)) return Start(a, moments.second(a), true, -before * beadS); a-- }
        }
    }

    /**
     * The sentence before (`way` -1) or after (1) what is read at `second`. Back goes to the beginning of the sentence itself
     * once more than [AGAIN_S] of it is read. `last`: where the last step went; the voice still being there, the next goes on
     * from it, however short the sentence. In music it is the nearest sentence that way. Null: none is known near.
     */
    fun step(second: Double, way: Int, last: Start?): Start? {
        val from = last?.takeIf { second > it.second - AGAIN_S && second < it.second + AGAIN_S }
        var k = if (from != null) from.sentence + way else {
            val (here, off) = near(second, GAP_S) ?: return null
            val began = here.sentence.takeIf { moments.believed(it) }?.let(moments::second)
            when {
                off != 0.0 -> if (off > 0 == way > 0) here.sentence else here.sentence + way
                way < 0 && (began == null || second - began > AGAIN_S) -> here.sentence
                else -> here.sentence + way
            }
        }
        val now = from?.second ?: second
        repeat(FAR) {
            if (k !in 0 until sentences) return null
            if (moments.believed(k) && (moments.second(k) - now) * way > 0) return Start(k, moments.second(k), false)
            k += way
        }
        return null
    }

    /** The bead `sentence` begins on. */
    fun beadOf(sentence: Int): Int = starts[sentence]

    /** What is read at `second`: the sentence, and the bead counted from its first. Null where nothing is believed (music, credits, a part the book has not). */
    fun at(second: Double): Reading? {
        if (second < 0 || second * BeadPath.STEPS >= path.size || !path.believedAt(second)) return null
        val bead = path.beadAt(second)
        val s = lastAtOrBefore(starts, sentences, bead)
        return Reading(s, bead - starts[s], starts[s + 1] - starts[s])
    }

    /** [at], or what is read at the nearest believed moment within `within` seconds, and how far that is (negative: before). */
    fun near(second: Double, within: Double): Pair<Reading, Double>? {
        at(second)?.let { return it to 0.0 }
        var d = 1
        while (d / 2.0 <= within) {
            at(second + d / 2.0)?.let { return it to d / 2.0 }
            at(second - d / 2.0)?.let { return it to -d / 2.0 }
            d++
        }
        return null
    }

    /** `bead` of the sentence's `of`. */
    class Reading(val sentence: Int, val bead: Int, val of: Int)

    /** When the reading next stands `beads` past where sentence `s` begins, at or after `from` seconds: -1 when it does not within a minute. */
    fun reaches(s: Int, from: Double): Double {
        var i = (from * BeadPath.STEPS).toInt().coerceAtLeast(0)
        val end = minOf(path.size, i + (60 * BeadPath.STEPS).toInt())
        while (i < end) { if (path.bead(i) >= starts[s] && path.bead(i) < starts[s + 1]) return i / BeadPath.STEPS; i++ }
        return -1.0
    }

    fun write(to: OutputStream) {
        val zip = GZIPOutputStream(to)
        val out = DataOutputStream(BufferedOutputStream(zip))
        out.writeInt(if (whole) MARK else MARK_PART)
        out.writeLong(made)
        out.writeInt(path.frames)
        out.writeInt(path.beads)
        out.writeInt(sections.size)
        for (n in sections) out.writeInt(n)
        for (k in 0 until sentences) out.writeInt(starts[k + 1] - starts[k])
        out.writeInt(path.size)
        // The path goes on by 0, 1 or 2 beads nearly always; anything else is written whole after a mark. 4 more: inside.
        var last = 0
        for (i in 0 until path.size) {
            val d = path.bead(i) - last
            val on = if (path.inside(i)) 4 else 0
            if (d in 0..2) out.writeByte(d + on) else { out.writeByte(3 + on); out.writeInt(d) }
            last = path.bead(i)
        }
        out.flush()
        // Left open: the caller sees that it reaches the disk.
        zip.finish()
    }

    companion object {
        /** How far from a sentence that is not believed another is taken in its place: about a minute and a half of reading. */
        private const val NEAR = 1100
        /** A step back within so many seconds of a sentence's beginning goes to the one before. */
        private const val AGAIN_S = 1.5
        /** The longest music a step goes over, in seconds each way, and the most sentences not believed. */
        private const val GAP_S = 120.0
        private const val FAR = 40
        private const val MARK = 0x4C424D31
        private const val MARK_PART = 0x4C424D50

        fun of(made: Long, path: BeadPath, text: BeadText, sections: List<Int>, whole: Boolean = true) = BeadMap(made, path, text.starts, sections.toIntArray(), whole)

        /** What a map says of itself first: whose it is, and whether it is whole. */
        class Head(val made: Long, val whole: Boolean)

        /** As [read], its beginning alone. */
        fun head(from: InputStream): Head = DataInputStream(GZIPInputStream(from)).let { b ->
            val mark = b.readInt()
            if (mark != MARK && mark != MARK_PART) throw IOException("not a map")
            Head(b.readLong(), mark == MARK)
        }

        /** Moments of the longest map read, some 190 hours: a damaged file's count takes no more memory than that. */
        private const val LONGEST = 1 shl 24

        /** A map as written; raises [IOException] when it is not one, cut short, or a byte of it changed. */
        fun read(from: InputStream): BeadMap = try {
            DataInputStream(BufferedInputStream(GZIPInputStream(from))).use { b ->
                val mark = b.readInt()
                if (mark != MARK && mark != MARK_PART) throw IOException("not a map")
                val made = b.readLong()
                val frames = b.readInt()
                val beads = b.readInt()
                fun count(most: Int): Int = b.readInt().also { if (it < 0 || it > most) throw IOException("a map of an impossible size") }
                val sections = IntArray(count(1 shl 20)) { count(1 shl 24) }
                val total = sections.sumOf { it.toLong() }
                if (total > 1 shl 24) throw IOException("a map of an impossible size")
                val starts = IntArray(total.toInt() + 1)
                for (k in 0 until total.toInt()) starts[k + 1] = starts[k] + b.readInt()
                val n = count(LONGEST)
                if (n > frames / 2 + 1) throw IOException("a map longer than its sound")
                val path = IntArray(n)
                val inside = BooleanArray(n)
                var last = 0
                for (i in 0 until n) {
                    val c = b.readUnsignedByte()
                    last += if (c and 3 == 3) b.readInt() else c and 3
                    if (last < 0 || last >= maxOf(1, beads)) throw IOException("a map that leaves its text")
                    path[i] = last
                    inside[i] = c >= 4
                }
                // The file's own sum of itself is looked at only as its end is read.
                if (b.read() >= 0) throw IOException("a map with something after it")
                BeadMap(made, BeadPath(path, inside, frames, beads), starts, sections, mark == MARK)
            }
        } catch (e: java.io.EOFException) {
            throw IOException("a map cut short", e)
        }
    }
}
