package libri.core.sync.beads

import libri.core.sync.SyncParallel
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * A reading laid on its text from part of its sound (docs/sync/BEADS.md, "From part of the sound"): samples, each a chain
 * of three of [BeadSearch]'s clips asked over the whole text, are heard one after another till they tell ([tells]), and give
 * a line from the sound to the text; what is heard after, in any order, is laid only near that line. Between what is heard the
 * line is a guess, and not believed. Once all is heard the whole is searched from that line ([finish]).
 *
 * `scores` is filled in by the caller, who says what is heard ([hear]). What an earlier pairing heard is in them from the
 * beginning ([keep]): it is named like any other and costs no hearing, but it is work to lay, so it is not laid sooner than
 * asked for. One thread at a time.
 */
class PartSearch(scores: ByteArray, private val text: BeadText, parallel: SyncParallel, rows: BeadRows = PlainRows, start: Int = 0, stop: () -> Boolean = { false }) {
    private val frames = scores.size / Beads.KINDS
    private val search = BeadSearch(scores, text, parallel, rows, stop)
    private val clips = search.clips
    private val pace = search.pace
    private val heard = BooleanArray((frames + UNIT - 1) / UNIT)
    private val taken = BooleanArray(heard.size)
    /** Its scores were in before this search began. */
    private val kept = BooleanArray(heard.size)

    private val laid = BooleanArray(clips)
    private val places = arrayOfNulls<BeadSearch.Place>(clips)
    /** Clips placed another day ([goOn]): their places stand, for how they were laid is not kept. */
    private val stands = BooleanArray(clips)
    /** Sure moments along the sound, by clip. */
    private var line = emptyList<BeadSearch.Nail>()
    /** What [lay] made last. */
    private var path: BeadPath? = null
    private var isles = emptyList<List<BeadSearch.Nail>>()
    /** The nails threaded between last time, each with the next: their path stands. */
    private var threaded = HashSet<List<Int>>()

    /**
     * The samples' middle clips, at one an hour, or [MOST] in all; [LEAST] at the least. In the order they are heard: the one
     * nearest frame `start`, where the reader is, then always the one furthest from all before it.
     */
    private val mids: List<Int> = run {
        val last = clips - 3
        if (last < 2) emptyList() else {
            val many = (frames.toDouble() / HOUR).toInt().coerceIn(LEAST - 1, MOST - 1)
            val left = (0..many).map { 2 + ((last - 2).toLong() * it / many).toInt() }.distinct().toMutableList()
            val out = ArrayList<Int>()
            while (left.isNotEmpty()) {
                val next = if (out.isEmpty()) left.minByOrNull { abs(it * BeadSearch.ON + BeadSearch.CLIP / 2 - start) }!! else left.maxByOrNull { m -> out.minOf { abs(it - m) } }!!
                left -= next
                out += next
            }
            out
        }
    }
    /** Clips each side of a sample's middle: three clips in all, five once all in threes were heard and did not tell. */
    private var side = 1
    /** Samples heard when they were last asked whether they tell, by [side]. */
    private var askedOf = 0

    /** The samples put the sound on this text ([tells]). */
    var told = false; private set
    /** Of them, how many were heard and how many were sure, for the log. */
    var samples = 0; private set
    var sureSamples = 0; private set
    val sureClips: Int get() = search.sureClips
    val clipCount: Int get() = clips

    /** Whether part is worth asking for: the samples are a small share of the sound. */
    val worth: Boolean get() = text.size >= 4 * BeadSearch.HALF && mids.size >= LEAST && mids.size.toLong() * CHAIN < frames * LARGEST

    val whole: Boolean get() = heard.all { it }
    /** Seconds of sound whose scores are in; of them, those that were in before ([keep]), and those the map is made from. */
    val heardS: Double get() = heard.indices.count { heard[it] || kept[it] } * UNIT / Hearing.FPS
    val keptS: Double get() = kept.count { it } * UNIT / Hearing.FPS
    val usedS: Double get() = heard.count { it } * UNIT / Hearing.FPS
    /** Seconds spent finding what the text's pieces cost any clip, of all this took. */
    val magnetS: Double get() = search.magnetS

    // ---------- what to hear

    /** Frames `r` are heard: their scores are in. Whole units, but for the last. */
    fun hear(r: IntRange) { for (u in r.first / UNIT..r.last / UNIT) { heard[u] = true; taken[u] = true } }

    /** What was named and is not heard will not come: it may be named again. */
    fun giveUp() { for (u in taken.indices) if (!heard[u]) taken[u] = false }

    /** The scores of frames `r` were in before: nothing of them is heard, or laid, until they are asked for. */
    fun keep(r: IntRange) { for (u in r.first / UNIT..r.last / UNIT) kept[u] = true }

    /** Whether the scores of `r`, as one of these named it, are in: only [hear] is to be told. */
    fun has(r: IntRange): Boolean = kept[r.first / UNIT]

    private fun units(from: Int, end: Int) = max(0, from) / UNIT..(min(frames, end) - 1) / UNIT

    /** The first run of what is not asked for yet among `u`, no longer than `most` units and all [kept] or none (`only`: kept alone): as frames; asked for from now on. */
    private fun take(u: IntRange, most: Int = heard.size, only: Boolean = false): IntRange? {
        val a = u.firstOrNull { !taken[it] && (!only || kept[it]) } ?: return null
        var b = a
        while (b + 1 <= u.last && !taken[b + 1] && kept[b + 1] == kept[a] && b + 1 - a < most) b++
        for (i in a..b) taken[i] = true
        return a * UNIT until min(frames, (b + 1) * UNIT)
    }

    private fun chain(mid: Int, side: Int): IntRange { val c = mid.coerceIn(2, max(2, clips - 3)); return units((c - side) * BeadSearch.ON, (c + side) * BeadSearch.ON + BeadSearch.CLIP) }

    /**
     * The next sample to hear; null when they tell ([told]), or all are asked for. The order and the asking are the same with
     * sound kept from before as without: a sample of it is only had for nothing.
     */
    fun nextSample(): IntRange? {
        while (!tells()) {
            val r = mids.firstNotNullOfOrNull { take(chain(it, side)) } ?: return null
            if (!has(r)) return r
            hear(r)
        }
        return null
    }

    /** On from frame `from` to the end, then from the beginning: up to `most` frames not heard yet; null when none are left. */
    fun next(from: Int, most: Int): IntRange? {
        val u = from.coerceIn(0, max(0, frames - 1)) / UNIT
        return take(u until heard.size, most / UNIT) ?: take(0 until u, most / UNIT)
    }

    /** As [next], of what was kept from before alone: what is left of that to lay. */
    fun nextKept(from: Int, most: Int): IntRange? {
        val u = from.coerceIn(0, max(0, frames - 1)) / UNIT
        return take(u until heard.size, most / UNIT, only = true) ?: take(0 until u, most / UNIT, only = true)
    }

    val keptLeft: Boolean get() = kept.indices.any { kept[it] && !taken[it] }

    /** As [next], of what is still to be heard alone: what was kept from before is heard with it at once. For a search of the whole. */
    fun nextUnheard(from: Int, most: Int): IntRange? {
        while (true) { val r = next(from, most) ?: return null; if (!has(r)) return r; hear(r) }
    }

    /** The first frame from `from` on whose sound is not asked for yet; null when it all is, to the end. */
    fun firstLeft(from: Int): Int? = (from.coerceIn(0, max(0, frames - 1)) / UNIT until taken.size).firstOrNull { !taken[it] }?.let { it * UNIT }

    /** What to hear to know the reading at `frame`: three clips round it, then five, then as many beside them; null when those are heard. */
    fun round(frame: Int): IntRange? {
        for ((d, side) in BESIDE) take(chain((frame - BeadSearch.CLIP / 2) / BeadSearch.ON + d, side))?.let { return it }
        return null
    }

    /** Whether sound that [round] would name for `frame` is asked for and still to come: what it tells is not known yet. */
    fun awaited(frame: Int): Boolean = BESIDE.any { (d, side) -> chain((frame - BeadSearch.CLIP / 2) / BeadSearch.ON + d, side).any { taken[it] && !heard[it] } }

    // ---------- the line

    /**
     * Whether the samples heard put the sound on this text: asked from the third on, after each one more. When all are heard
     * in threes and do not tell, each is wanted two clips longer ([nextSample]) and they are asked once more. Else all must be
     * heard to tell.
     */
    private fun tells(): Boolean {
        while (!told) {
            val got = mids.filter { m -> chain(m, side).all { heard[it] } }
            val all = got.size == mids.size
            if (got.size > askedOf && (all || side == 1 && got.size >= SURE)) {
                askedOf = got.size
                judge()
                line = search.first(got.sorted(), side)
                samples = got.size
                sureSamples = line.size
                val steps = line.zipWithNext()
                told = line.size >= SURE && 2 * line.size >= got.size && 4 * steps.count { (a, b) -> fits(a, b) } >= 3 * steps.size
            }
            if (told || !all || side == 2) break
            side = 2
            askedOf = 0
        }
        return told
    }

    /** How high each kind scores, by what is heard: anew once that is twice what it was. */
    private fun judge() {
        val now = heard.count { it }
        if (now < 2 * judgedOf) return
        judgedOf = now
        search.judge { heard[it / UNIT] }
    }
    private var judgedOf = 0

    /** What was found so far, for [goOn]: some hundred thousand bytes, no word of the book. */
    fun write(to: OutputStream) {
        val out = DataOutputStream(BufferedOutputStream(to))
        out.writeInt(MARK)
        out.writeInt(frames)
        out.writeInt(text.size)
        out.writeInt(samples)
        out.writeInt(sureSamples)
        search.writeJudged(out)
        out.writeInt(line.size)
        for (n in line) { out.writeInt(n.at); out.writeInt(n.bead) }
        val placed = (0 until clips).filter { places[it] != null }
        out.writeInt(placed.size)
        for (c in placed) { out.writeInt(c); out.writeInt(places[c]!!.bead); out.writeBoolean(places[c]!!.sure) }
        out.flush()
    }

    /**
     * In place of [tells], with all that was heard before said to be ([keep]): goes on from what [write] kept, and asks the
     * whole text nothing. What had its place then is heard; what had none is still to be laid. False when it is of another sound or text, or damaged: then the samples tell.
     */
    fun goOn(from: InputStream): Boolean = try {
        val b = DataInputStream(BufferedInputStream(from))
        val mark = b.readInt()
        if (mark != MARK && mark != MARK_OLDER || b.readInt() != frames || b.readInt() != text.size) false else {
            val of = if (mark == MARK) b.readInt() else mids.size
            val sure = b.readInt()
            search.readJudged(b, older = mark == MARK_OLDER, ::clipIn)
            fun bead() = b.readInt().also { if (it !in 0 until text.size) throw IOException("a place outside the text") }
            fun clip() = b.readInt().also { if (it !in 0 until clips) throw IOException("a clip outside the sound") }
            fun count() = b.readInt().also { if (it !in 0..clips) throw IOException("an impossible count") }
            val kept = List(count()) { BeadSearch.Nail(clip(), bead()) }
            val placed = List(count()) { clip() to BeadSearch.Place(bead(), b.readBoolean()) }
            line = kept
            samples = of
            sureSamples = sure
            told = true
            // One whose sound is not among what was heard is laid when it is.
            for ((c, p) in placed) if (clipIn(c)) { places[c] = p; laid[c] = true; stands[c] = true; for (u in clipUnits(c)) { heard[u] = true; taken[u] = true } }
            judgedOf = heard.count { it }
            line.isNotEmpty()
        }
    } catch (e: IOException) {
        false
    }

    private val per = pace * BeadSearch.ON
    private fun fits(a: BeadSearch.Nail, b: BeadSearch.Nail): Boolean { val d = (b.bead - a.bead) / (per * max(1, b.at - a.at)); return d > 0.5 && d < 2 }

    /** The bead under clip `c` by the line; null between two moments that do not fit each other. */
    private fun beadOf(c: Int): Double? {
        val before = line.lastOrNull { it.at <= c }
        val after = line.firstOrNull { it.at >= c }
        if (before == null || after == null) { val one = before ?: after ?: return null; return one.bead + per * (c - one.at) }
        if (before.at == after.at) return before.bead.toDouble()
        if (!fits(before, after)) return null
        return before.bead + (after.bead - before.bead).toDouble() * (c - before.at) / (after.at - before.at)
    }

    /** About where in the sound `bead` is read, by the line: a frame. */
    fun frameOf(bead: Int): Int {
        val pair = line.zipWithNext().firstOrNull { (a, b) -> bead >= a.bead && bead <= b.bead && fits(a, b) }
        val clip = if (pair != null) pair.first.at + (bead - pair.first.bead).toDouble() * (pair.second.at - pair.first.at) / (pair.second.bead - pair.first.bead)
            else line.minByOrNull { abs(it.bead - bead) }?.let { it.at + (bead - it.bead) / per } ?: 0.0
        return (clip * BeadSearch.ON + BeadSearch.CLIP / 2).toInt().coerceIn(0, max(0, frames - 1))
    }

    /** Whether a sure moment is within [CLOSE] clips of clip `c`. */
    private fun close(c: Int): Boolean = line.binarySearchBy(c) { it.at }.let { i -> if (i >= 0) return true else -i - 1 }.let { i ->
        i < line.size && line[i].at - c <= CLOSE || i > 0 && c - line[i - 1].at <= CLOSE
    }
    /** Whether [lay] ran: before, the line is the samples' alone. */
    private var laidOnce = false

    /** All is heard: the map of the whole, searched from the line; null when nothing in it is an island. [lay] is not called after. */
    fun finish(): BeadPath? = search.from(line)

    private fun clipUnits(c: Int) = units(c * BeadSearch.ON, c * BeadSearch.ON + BeadSearch.CLIP)
    private fun clipHeard(c: Int) = clipUnits(c).all { heard[it] }
    private fun clipIn(c: Int) = clipUnits(c).all { heard[it] || kept[it] }

    /** The pieces within `beside` of the line under clip `c`; of the whole text where the line does not say. */
    private fun near(c: Int, beside: Int): IntArray = beadOf(c)?.let { search.round(it, beside) }?.takeIf { it.isNotEmpty() } ?: search.few(c)

    /**
     * The map so far, what was heard since the last time laid on the text near the line: close to a sure clip on a few pieces, in
     * the whole [BeadSearch.BAND] when it is not sure there. `asked`: a place is waited for, so one not sure in the band is
     * laid on the likeliest pieces of the whole text too: far from a sample the line may be off by more than the band.
     */
    fun lay(asked: Boolean = false): BeadPath { place(asked); return thread(isles) }

    /**
     * A little of what every place asked for and the end need, made while nobody waits: what the text's pieces cost any clip. False
     * when all of it is made.
     */
    fun prepare(): Boolean = search.prepare(PIECES)

    /** The first part of [lay], which takes nearly all of its time: a place for each clip heard since, and no map made of them yet. */
    fun place(asked: Boolean = false) {
        judge()
        val fresh = (0 until clips).filter { !laid[it] && clipHeard(it) }
        if (fresh.isEmpty() && laidOnce) return
        val slim = fresh.filter { laidOnce && beadOf(it) != null && close(it) }
        search.layAll(slim) { near(it, NARROW) }
        search.layAll(fresh - slim.toSet()) { near(it, BeadSearch.BAND) }
        fun unsure(cs: List<Int>) = cs.zip(search.places(cs)).filter { !it.second.sure }.map { it.first }
        search.layAll(unsure(slim)) { near(it, BeadSearch.BAND) }
        if (asked) search.layAll(unsure(fresh)) { c -> (search.few(c) + search.laidOn(c)).distinct().sorted().toIntArray() }
        laidOnce = true
        for (c in fresh) laid[c] = true
        // A clip is judged in its chain, so those round the new ones are judged again.
        val again = fresh.flatMap { max(0, it - 4)..min(clips - 1, it + 4) }.distinct().filter { laid[it] && !stands[it] }
        for ((c, p) in again.zip(search.places(again))) places[c] = p
        val sure = (0 until clips).filter { places[it]?.sure == true }
        val nails = sure.map { BeadSearch.Nail((it * BeadSearch.ON + BeadSearch.CLIP / 2) / 2, places[it]!!.bead) }
        val strung = BeadSearch.strung(nails, 2 * pace)
        if (strung.isNotEmpty()) line = strung.flatten().map { BeadSearch.Nail(sure[it], nails[it].bead) }
        isles = strung.map { i -> i.map { nails[it] } }
    }

    /** Threaded between sure moments whose sound between is heard; elsewhere a straight line, not believed. */
    private fun thread(isles: List<List<BeadSearch.Nail>>): BeadPath {
        val n = frames / 2
        val next = BeadPath.Next(path, n, frames, text.size)
        fun made() = next.done().also { path = it }
        val all = isles.flatten()
        val now = HashSet<List<Int>>()
        if (all.isEmpty()) {
            val from = line.firstOrNull()?.let { BeadSearch.Nail((it.at * BeadSearch.ON + BeadSearch.CLIP / 2) / 2, it.bead) } ?: BeadSearch.Nail(0, 0)
            for (f in 0 until n) next.set(f, on(from, f), false)
            return made()
        }
        for (f in 0 until all.first().at) next.set(f, on(all.first(), f), false)
        for (f in all.last().at until n) next.set(f, on(all.last(), f), false)
        for (i in isles) for ((a, b) in i.zipWithNext()) {
            if (units(2 * a.at, 2 * b.at + 2).all { heard[it] }) {
                val key = listOf(a.at, a.bead, b.at, b.bead)
                if (key in threaded) for (f in a.at..b.at) next.set(f, next.bead(f), true)
                else {
                    val own = IntArray(b.at - a.at + 1)
                    if (Threading.nail({ f, into -> search.halves.at(a.at + f, into) }, 0, a.bead, own.size - 1, b.bead, text.kind, own)) for (f in own.indices) next.set(a.at + f, own[f], true)
                    else straight(a, b, next, true)
                }
                now += key
            } else straight(a, b, next, false)
        }
        for ((a, b) in isles.zipWithNext()) straight(a.last(), b.first(), next, false)
        threaded = now
        return made()
    }

    /** At the book's pace from `nail`, inside the text. */
    private fun on(nail: BeadSearch.Nail, f: Int): Int = (nail.bead + 2 * pace * (f - nail.at)).toInt().coerceIn(0, max(0, text.size - 1))

    private fun straight(a: BeadSearch.Nail, b: BeadSearch.Nail, next: BeadPath.Next, inside: Boolean) {
        for (f in a.at..b.at) next.set(f, a.bead + ((b.bead - a.bead).toLong() * (f - a.at) / max(1, b.at - a.at)).toInt(), inside)
    }

    companion object {
        /** What is heard is counted in units of so many frames: ten seconds. */
        const val UNIT = 500
        private const val MARK = 0x4C505432
        /** As it was written before: every sample of five clips heard, every piece asked. */
        private const val MARK_OLDER = 0x4C505431
        /** A clip so many from a sure one, some ten minutes, is laid on so many pieces each side of the line. */
        private const val CLOSE = 27
        private const val NARROW = 3
        /** Pieces of the text [prepare] asks at a time: a place asked for waits for them. */
        private const val PIECES = 20
        /** Frames of a sample and of an hour. */
        private const val CHAIN = 4 * BeadSearch.ON + BeadSearch.CLIP
        private const val HOUR = 3600 * 50
        private const val LEAST = 6
        private const val MOST = 14
        /** Seconds of sound that mostly tell: five samples. */
        const val USUAL_S = 5 * (2 * BeadSearch.ON + BeadSearch.CLIP) / Hearing.FPS
        /** The samples may be this share of the sound at the most. */
        private const val LARGEST = 0.35
        /** Sure samples at the least, which must also be half of them; and three in four steps between them must fit the book's pace. */
        private const val SURE = 3
        /** The chains heard for a place asked: clips from it, and clips each side. */
        private val BESIDE = listOf(0 to 1, 0 to 2, 3 to 2, -3 to 2)
    }
}
