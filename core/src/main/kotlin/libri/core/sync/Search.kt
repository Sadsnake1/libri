package libri.core.sync

import kotlin.math.abs
/*
 * Reading and listening at one place: a port of docs/sync/reference/phone_search.py; every number is the trial's.
 *
 *   PAIRING        Search.pair()          five places; the pair is accepted when three are found
 *   BOOK TO SOUND  Search.toAudio(s)      the second where sentence s begins, or null
 *   SOUND TO BOOK  Search.toBook(t)       the sentence spoken at second t, or null
 *   BESIDE         toAudioBeside, toBookBeside (SearchBeside.kt)   a jump that lands beside a place it cannot hear
 *
 * A place is believed only when the 30 seconds of sound centered on it, laid over the voice's reading, fit under the
 * bar. Every search first looks 3 minutes each side of its guess and only then as wide as the guess is unsure. Text
 * places are in characters, sound places in seconds. Calls block; nothing here makes a thread.
 */

private const val FPS = Features.FPS
const val SYNC_BAR = 2.80                    // a fit under this is believed
/** With a model in front of the laying ([Net]) a fit under this is believed; it goes with that model's weights (phone_search's MODEL_BAR). */
const val SYNC_MODEL_BAR = 2.285
/** Seconds of sound more, each side of a stretch, that go through the model with it, for the half minute its mean is taken over. */
private const val MODEL_SIDE = 15.0
private const val HOP_S = 10.0               // windows of sound stand 10 s apart
private const val BEST = 6                   // full layings after the cheap first look
internal const val NARROW = 180.0             // every search starts 3 minutes each side
internal const val NEAR_GUESS = 30.0          // a jump given guessFirst looks this far each side of the pair's own guess first (phone_search's at, NEAR_EAR)
internal const val WIDE = 900.0               // and goes at most 15 minutes each side
internal const val BESIDE_STEP_S = 30.0       // a jump not found looks beside it by steps of 30 s (phone_search's step_s)
internal const val APART = 60.0              // pairing: a place counts only this many seconds of sound or more from every place counted
internal const val SIDE = 180.0               // pairing: a place not found narrow is looked for narrow this many seconds of reading on and back first
private const val WIDEST = 2700.0            // once, at pairing, when nothing is known: 45 minutes each side
internal const val SHARE = 0.10               // how unsure a guess is: a tenth of the distance to the nearest known place
private const val PROBES = 3                 // voice minutes a jump to the book may read
private val PLACES = doubleArrayOf(0.5, 0.3, 0.7, 0.1, 0.9)
/** The place looked at first where nothing aims (the fourth of the five): the guess is surest there. */
private const val TENTH = 0.1
val SYNC_PLACES: Int = PLACES.size
private const val NEED = 3
private const val EDGE = 2000.0              // pairing's places stand at least this many characters inside their section
private val ALPHAS = doubleArrayOf(1.0, 1.1, 0.9, 1.2, 1.3, 0.8)
const val SYNC_CPS = 15.0                    // characters a second of the voice, until it has been measured
const val SYNC_PAIRING_S = 180.0             // a pairing stops at its next check once its clock reads this many seconds
private const val INSIDE = 5.0               // a window holds a sentence that begins at least this many seconds inside it
/** Samples decoded and measured at a time, with a stop check before each (the result is the same as all at once). */
private const val PIECE = 16000 * 120

/**
 * The search for one pair over the book's sentences (SyncText.sentences). `cancelled` and `outOfTime` are asked between
 * any two layings and before each reading and decoding, and stop it with [SyncCancelled] or [SyncOutOfTime] (which
 * pair() catches; the reference's checks count 60 s, the phone's [SYNC_PAIRING_S]). its parts are timed for the
 * Sync log; `doing` is told on the search's thread each time it turns to another part.
 */
class Search(
    val sentences: List<String>,
    private var voice: SyncVoice,
    private val sound: SyncSound,
    places: List<Known.Place> = emptyList(),
    alpha: Double = 1.0,
    var cps: Double = SYNC_CPS,
    /** The model both sides pass through; null: today's nine numbers. With one there is no voice map and one band number, 1. */
    private val model: Net? = null,
    bar: Double = if (model == null) SYNC_BAR else SYNC_MODEL_BAR,
    private val cancelled: () -> Boolean = { false },
    private val parallel: SyncParallel = SyncParallel.ONE_BY_ONE,
    private val doing: (SyncPart) -> Unit = {},
    private val tried: (Try) -> Unit = {},
    wholeChars: Double? = null,
    private val outOfTime: () -> Boolean = { false },
    private val others: List<SyncVoice> = emptyList(),
    mapBar: Double? = SYNC_MAP_BAR,
    voiceMap: FloatArray? = null,
    /** What the jump before read and decoded, for a jump of the same pair ([work]); null: nothing held. */
    private val kept: Work? = null,
) {
    /** The band number the voice is read by; always 1 with a model. */
    var alpha: Double = if (model == null) alpha else 1.0
    /** The band numbers tried for a narrator: with a model, none but 1. */
    private val alphas = if (model == null) ALPHAS else doubleArrayOf(1.0)
    private val mapBar: Double? = if (model == null) mapBar else null
    /** Learned at pairing's first place or given for a jump (phone_search's voice_map); always null with no `mapBar`. */
    var voiceMap: FloatArray? = if (this.mapBar != null) voiceMap else null
        private set(v) { field = v; layings.clear() }
    /** `mapBar` once a voice map is known, else the one given. */
    var bar: Double = if (this.voiceMap != null && mapBar != null) mapBar else bar
        private set

    val dur: Double = sound.samples / 16000.0
    /** Where each sentence begins, in characters; the last, the whole text's length. */
    val c: DoubleArray = DoubleArray(sentences.size + 1).also { for (i in sentences.indices) it[i + 1] = it[i] + sentences[i].length + 1 }
    /** The book's length is `wholeChars` when given (a jump's sentences are a window of it). */
    var known = Known(wholeChars ?: c.last(), dur, places)

    // Seconds of voice made and of sound decoded, characters read; and the time in each part, ns.
    var voiceS = 0.0
    var soundS = 0.0
    private var readChars = 0.0
    var voiceNs = 0L
    var soundNs = 0L
    var layNs = 0L
    /** Of [layNs], the time the model took, and the seconds of sound and voice that went through it. */
    var modelNs = 0L
        private set
    var modelS = 0.0
        private set

    /** A sentence read: its features by band number (with a model its band energies, what the model is given), and its samples while another band number may be asked for. */
    internal class Spoken(var x: ShortArray?) {
        val f = HashMap<Double, Frames>()
    }
    private var spoken = HashMap<Int, Spoken>()

    /** The voice pairing went on with ([choose]): 0 the one given, k the k-th of `others`. */
    var chosen = 0
        private set

    /** Each voice's best fit at the first place ([choose]), the given one first; NaN for one passed over. */
    var voiceFits: List<Double> = emptyList()
        private set
    /** While pairing: a sentence's features are made by every band number at once, from one transform of its sound. */
    private var everyBand = false
    /** A stretch of sound, seconds lo to hi: its band energies, or with a model the nine numbers it gave, from second lo. */
    internal class Held(val lo: Double, val hi: Double, val e: Frames)

    /** A reading of the voice: which voice, its sentences [i0, i1), and the band number its features were made by. */
    private data class Read(val voice: SyncVoice, val i0: Int, val i1: Int, val alpha: Double)
    /** A laying of the window centered on second `c`, from stretch `h`, over a reading: the cheap first look or in full. */
    private data class LaidKey(val h: Held, val c: Double, val read: Read, val cheap: Boolean)
    /**
     * Every laying this search made, by what it was made from, so none is made twice (the review of 20 December, 3.4: a
     * jump's first step beside repeated its plain look, the guess first part of the narrow look, pairing a place's
     * narrow look before its wide one). A laying is the same made twice, so the search's results are the same; a path
     * is kept only under the bar, where a look reads it. Let go with the voice map's change and at [forget].
     */
    private val layings = HashMap<LaidKey, Laying.Result>()
    private val held = ArrayList<Held>().also { h -> kept?.takeIf { it.model === model }?.let { h += it.held } }
    /** The stretches handed on by [kept], and those of them this search used: only those used are handed on again. */
    private val inherited: Set<Held> = held.toHashSet()
    private val used = HashSet<Held>()

    /**
     * What a jump read and decoded, kept for the next jump of the same pair while it is open: each sentence the voice
     * read, by its words (the next jump's window may begin elsewhere), as its features by band number `alpha` (a search
     * by another, or through another model, takes none of them), and the stretch of sound its narrow look decoded, by its seconds. A jump given it
     * reads and decodes only what it lacks, and lands where a new search lands. Its review of 20 December (3.5): about
     * 14 MB after a jump that found nothing, when it kept the voice's samples and every stretch; under 2 MB now.
     */
    class Work internal constructor(internal val spoken: Map<String, Spoken>, internal val held: List<Held>, internal val alpha: Double, internal val model: Net?)

    /** The second the search's first look stood round, for [work]: NaN before it. */
    private var firstAt = Double.NaN

    /**
     * For the next jump; before [forget]: this search's sentences read, features only, and the stretches no wider than a
     * narrow look's that hold its first look's second (one held in another dropped), those it was handed and used
     * included.
     */
    fun work(): Work {
        val byWords = HashMap<String, Spoken>()
        for ((i, s) in spoken) s.f[alpha]?.let { f -> byWords[sentences[i]] = Spoken(null).also { it.f[alpha] = f } }
        val near = held.filter { (it !in inherited || it in used) && it.lo <= firstAt && firstAt <= it.hi && it.hi - it.lo <= 2 * (NARROW + 15.0) + 1e-6 }
        return Work(byWords, near.filter { h -> near.none { o -> o !== h && o.lo <= h.lo && h.hi <= o.hi } }, alpha, model)
    }
    private val plain = Features.bank(1.0)
    /** The search thread's own laying, kept for its buffers until [forget]. */
    private var laying = Laying()
    private val spare = ArrayList<Laying>()
    private var part: SyncPart? = null

    /** Drops the sound, the voice and the layings' buffers held in memory. */
    fun forget() {
        spoken.clear()
        layings.clear()
        everyBand = false
        held.clear()
        laying = Laying()
        synchronized(spare) { spare.clear() }
    }

    private fun check() {
        if (cancelled()) throw SyncCancelled()
        if (outOfTime()) throw SyncOutOfTime()
    }

    /** A laying side by side should not begin; the check after them says why. */
    private fun stopped() = cancelled() || outOfTime()

    private fun turnTo(p: SyncPart) {
        if (p != part) { part = p; doing(p) }
    }

    private fun layApart(q: Frames, r: Frames): Laying.Result {
        val l = synchronized(spare) { spare.removeLastOrNull() } ?: Laying()
        try { return l.lay(q, r, map = voiceMap) } finally { synchronized(spare) { spare += l } }
    }

    private fun lay(q: Frames, r: Frames): Laying.Result {
        check()
        turnTo(SyncPart.LAYING)
        val t0 = System.nanoTime()
        try { return laying.lay(q, r, map = voiceMap) } finally { layNs += System.nanoTime() - t0 }
    }

    // ---- the voice

    private class Minute(val r: Frames, val i0: Int, val starts: IntArray, val read: Read)

    /** The voice reads half a minute each side of character `ch`: the features, the first sentence, each one's first frame. */
    private fun minute(ch: Double): Minute {
        val half = 30.0 * cps
        val n = sentences.size
        val i0 = maxOf(0, searchRight(c, ch - half) - 1)
        val i1 = minOf(n, maxOf(i0 + 1, searchLeft(c, ch + half)))
        val out = ArrayList<Frames>()
        val starts = IntArray(i1 - i0)
        var at = 0
        for (i in i0 until i1) {
            val x = spoken[i] ?: kept?.takeIf { it.alpha == alpha && it.model === model }?.spoken?.get(sentences[i])?.also { spoken[i] = it } ?: run {
                check()
                turnTo(SyncPart.VOICE)
                val t0 = System.nanoTime()
                val made = try { voice.read(sentences[i]) } finally { voiceNs += System.nanoTime() - t0 }
                voiceS += made.size / 16000.0
                readChars += sentences[i].length + 1
                Spoken(made).also { spoken[i] = it }
            }
            val t0 = System.nanoTime()
            val f = x.f[alpha] ?: features(x)
            layNs += System.nanoTime() - t0
            starts[i - i0] = at
            at += f.n
            out += f
        }
        if (voiceS > 20.0) cps = readChars / voiceS
        // The model sees the reading as one stretch, so a sentence's first frames are seen with the last of the one before.
        val r = if (model == null) Frames.join(out, Features.NCEP) else through(Frames.join(out, Features.NMEL))
        return Minute(r, i0, starts, Read(voice, i0, i1, alpha))
    }

    /** Through the model, its time with the layings'. */
    private fun through(e: Frames): Frames {
        check()
        turnTo(SyncPart.LAYING)
        val t0 = System.nanoTime()
        try { return model!!.through(e, parallel) } finally {
            val took = System.nanoTime() - t0
            layNs += took
            modelNs += took
            modelS += e.n.toDouble() / FPS
        }
    }

    /**
     * A sentence's features by the band number now. A jump asks by one band number and keeps the samples; pairing asks
     * by each of the six, so all six are made from one transform (each as it would be made alone) and the samples go.
     */
    private fun features(s: Spoken): Frames {
        val x = s.x ?: throw IllegalStateException("a band number pairing does not use")
        val none = x.size < Features.WIN
        if (model != null) {
            val e = Features.energies(x, plain)
            s.f[alpha] = e
            if (everyBand) s.x = null
            return e
        }
        if (!everyBand) {
            val f = if (none) Frames(0, Features.NCEP, FloatArray(0)) else Features.feats(Features.energies(x, Features.bank(alpha)))
            s.f[alpha] = f
            return f
        }
        val by = (alphas.toList() + alpha).distinct()
        val e = if (none) null else Features.energies(x, by.map { Features.bank(it) })
        for ((k, a) in by.withIndex()) s.f[a] = if (e != null) Features.feats(e[k]) else Frames(0, Features.NCEP, FloatArray(0))
        s.x = null
        return s.f.getValue(alpha)
    }

    // ---- the sound

    /**
     * The sound from lo to hi seconds, decoding only what is not held yet: its band energies, or with a model its nine
     * numbers, [MODEL_SIDE] more decoded each side and the stretch passed through once, every window cut from that.
     */
    private fun hold(lo0: Double, hi0: Double): Held {
        val lo = maxOf(0.0, lo0)
        val hi = minOf(dur, hi0)
        for (h in held) if (h.lo <= lo && hi <= h.hi) { if (h in inherited) used += h; return h }
        val side = if (model == null) 0.0 else MODEL_SIDE
        val lo1 = maxOf(0.0, lo - side)
        val hi1 = minOf(dur, hi + side)
        val from = (lo1 * 16000).toLong()
        val to = (hi1 * 16000).toLong()
        // Readied as a whole, so the sound can decode ahead while the stretch is measured piece by piece.
        sound.prepare(from, to)
        val stream = Features.Stream(plain)
        var at = from
        while (at < to) {
            check()
            turnTo(SyncPart.SOUND)
            val count = minOf(PIECE.toLong(), to - at).toInt()
            val t0 = System.nanoTime()
            val x = try { sound.read(at, count) } finally { soundNs += System.nanoTime() - t0 }
            val t1 = System.nanoTime()
            stream.add(x, 0, x.size)
            layNs += System.nanoTime() - t1
            if (x.size < count) break
            at += count
        }
        soundS += hi1 - lo1
        val e = stream.result()
        val h = Held(lo, hi, if (model == null) e else through(e).part(Math.rint((lo - lo1) * FPS).toInt(), e.n))
        held += h
        return h
    }

    /** Readies the sound of a 3-minute look (or one `half` each side) round second t while the voice reads. */
    private fun prepareNarrow(t: Double, half: Double = NARROW) {
        val side = 15.0 + if (model == null) 0.0 else MODEL_SIDE
        val lo = maxOf(0.0, t - half - side)
        val hi = minOf(dur, t + half + side)
        if (hi > lo) sound.prepare((lo * 16000).toLong(), (hi * 16000).toLong())
    }

    /** Tells the voice sentences `ids` (of [sentences]) will be asked for soon, in that order ([SyncVoice.ahead]). */
    internal fun tellVoice(ids: Collection<Int>) = voice.ahead(ids.map { sentences[it] })

    /** The sentences the voice reads for a minute round character `ch`, a third more each side, the pace unsure yet. */
    internal fun aheadOf(ch: Double, out: LinkedHashSet<Int>) {
        val half = 30.0 * cps * 4.0 / 3.0
        val i0 = maxOf(0, searchRight(c, ch - half) - 1)
        val i1 = minOf(sentences.size, maxOf(i0 + 1, searchLeft(c, ch + half)))
        for (i in i0 until i1) if (i !in spoken) out += i
    }

    /** The features of the 30 s of sound centered on second `c`. */
    private fun window(c: Double): Frames {
        val h = hold(c - 15.0, c + 15.0)
        val t0 = System.nanoTime()
        try { return window(h, c) } finally { layNs += System.nanoTime() - t0 }
    }

    /** As window(c), from the stretch [hold] gave; touches nothing of the search, so it may run side by side. */
    private fun window(h: Held, c: Double): Frames {
        val f0 = Math.rint((c - 15.0 - h.lo) * FPS).toInt()
        val f1 = f0 + 30 * FPS - 2
        return if (model == null) Features.feats(h.e, f0, f1) else h.e.part(f0, f1)
    }

    private class Hit(val fit: Double, val c: Double, val path: IntArray)

    /** Why a jump found nothing, for the Sync log. */
    enum class Miss {
        /** The guess lies within the sound's first or last 15 seconds, where no window stands. */
        OUTSIDE,
        NO_FIT,
        /** The sentence lay outside the window that fit, and the window laid on it did not fit or hold it. */
        MOVED_OFF,
        /** Laid again three times, the sentence's start never settled within 5 seconds. */
        UNSETTLED,
        /** Found far from the guess, and neither window 10 seconds each side said the same. */
        FAR_ALONE,
        /** To the book: the window at the second asked did not fit, and following the best one led nowhere. */
        ADRIFT,
        /** To the book: the guess lies outside the sentences given (a jump's window of the book). */
        PAST_TEXT,
    }

    /** A jump that found nothing: why, its guess, the best full fit, and the fit where it stopped (NaN when none). */
    class Missed(val why: Miss, val guess: Double, val best: Double, val last: Double)

    /**
     * One look, for the Sync log. `off`: the best full fit's window from the second looked round (s, later positive; NaN
     * when none was laid). `other`: at pairing, the character of the sentence found when not the one asked ([anchored]).
     */
    class Try(val asked: Double, val guess: Double, val span: Double, val alpha: Double, val why: Miss?, val best: Double, val off: Double,
        val other: Double = Double.NaN)

    /** Set when a jump finds nothing; cleared when one finds a place. */
    var missed: Missed? = null
        internal set

    /** The best full fit in the look under way, and its window's middle (s). */
    private var bestLaid = Double.NaN
    private var bestAt = Double.NaN

    private var askedNow = 0.0
    private var guessNow = 0.0
    private var roundNow = 0.0
    private var spanNow = 0.0

    private fun begin(asked: Double, guess: Double, round: Double, span: Double) {
        if (firstAt.isNaN()) firstAt = round
        bestLaid = Double.NaN
        bestAt = Double.NaN
        missed = null
        askedNow = asked
        guessNow = guess
        roundNow = round
        spanNow = span
    }

    private fun laidFit(fit: Double, at: Double) { if (bestLaid.isNaN() || fit < bestLaid) { bestLaid = fit; bestAt = at } }

    private fun told(why: Miss?, found: ToAudio? = null) = tried(Try(askedNow, guessNow, spanNow, alpha, why, bestLaid, bestAt - roundNow,
        other = if (found != null && c[found.sentence] != askedNow) c[found.sentence] else Double.NaN))

    private fun miss(why: Miss, guess: Double, last: Double = Double.NaN): Nothing? {
        missed = Missed(why, guess, bestLaid, last)
        told(why)
        return null
    }

    /**
     * Windows every 10 s within `span` of t, each looked at cheaply; the best six and t's own laid in full; those under the
     * bar. A laying made already in this search is taken as it was ([layings]).
     */
    private fun hits(m: Minute, t: Double, span: Double): List<Hit> {
        val r = m.r
        val n = (span / HOP_S).toInt()
        val cs = (-n..n).map { t + it * HOP_S }.filter { it in 15.0..(dur - 15.0) }
        if (cs.isEmpty() || r.n < 3) return emptyList()
        hold(cs.first() - 15.0, cs.last() + 15.0)
        // The windows are made where they are laid and let go there: a wide look has hundreds.
        val from = cs.map { hold(it - 15.0, it + 15.0) }
        // Side by side, nothing shared but what is read: the cheap looks, then the full layings of those kept.
        val rough = DoubleArray(cs.size)
        val roughOf = cs.indices.map { LaidKey(from[it], cs[it], m.read, cheap = true) }
        val cheap = cs.indices.filter { i -> layings[roughOf[i]]?.also { rough[i] = it.fit } == null }
        check()
        turnTo(SyncPart.LAYING)
        if (cheap.isNotEmpty()) {
            val r3 = Features.thirds(r)
            val t0 = System.nanoTime()
            parallel.run(cheap.size) { j ->
                val i = cheap[j]
                if (!stopped()) rough[i] = window(from[i], cs[i]).let { w -> if (w.n >= 1400) layApart(Features.thirds(w), r3).fit else 9.0 }
            }
            layNs += System.nanoTime() - t0
        }
        check()
        for (i in cheap) layings[roughOf[i]] = Laying.Result(NO_PATH, rough[i])
        val keep = cs.indices.sortedBy { rough[it] }.take(BEST).toMutableList()
        if (t in 15.0..(dur - 15.0) && keep.none { abs(cs[it] - t) < 0.01 }) keep += cs.indexOf(t)
        val full = arrayOfNulls<Laying.Result>(keep.size)
        val fullOf = keep.map { LaidKey(from[it], cs[it], m.read, cheap = false) }
        val laid = keep.indices.filter { k -> layings[fullOf[k]]?.also { full[k] = it } == null }
        if (laid.isNotEmpty()) {
            val t1 = System.nanoTime()
            parallel.run(laid.size) { j -> val k = laid[j]; if (!stopped()) full[k] = layApart(window(from[keep[k]], cs[keep[k]]), r) }
            layNs += System.nanoTime() - t1
        }
        check()
        for (k in laid) layings[fullOf[k]] = keepOf(full[k]!!)
        val out = ArrayList<Hit>()
        for (k in keep.indices) {
            val laid = full[k]!!
            laidFit(laid.fit, cs[keep[k]])
            if (laid.fit < bar) out += Hit(laid.fit, cs[keep[k]], laid.path)
        }
        return out
    }

    /** 3 minutes each side first; only if nothing there fits, as wide as asked. */
    private fun ladder(m: Minute, t: Double, span: Double): List<Hit> {
        val h = hits(m, t, minOf(span, NARROW))
        return if (h.isNotEmpty() || span <= NARROW) h else hits(m, t, span)
    }

    /** The window centered on second `c` laid over reading `m` in full, once in a search ([layings]). */
    private fun layOnce(c: Double, m: Minute): Laying.Result = layOnce(hold(c - 15.0, c + 15.0), c, m)

    private fun layOnce(h: Held, c: Double, m: Minute): Laying.Result {
        val key = LaidKey(h, c, m.read, cheap = false)
        layings[key]?.let { check(); turnTo(SyncPart.LAYING); return it }
        val t0 = System.nanoTime()
        val w = try { window(h, c) } finally { layNs += System.nanoTime() - t0 }
        val laid = lay(w, m.r)
        layings[key] = keepOf(laid)
        return laid
    }

    /** What [layings] keeps of a laying: its path only under the bar, where a look reads it. */
    private fun keepOf(l: Laying.Result) = if (l.fit < bar) l else Laying.Result(NO_PATH, l.fit)

    // ---- book to sound

    /**
     * Where a sentence begins in the sound. `sentence` is the one found: the one asked, or at pairing another of the
     * minute read round it ([anchored]). `mirrored`: a jump read the start from a window beside the sentence's own.
     */
    class ToAudio(val start: Double, val fit: Double, val agree: Int, val wide: Boolean, val sentence: Int, val mirrored: Boolean = false)

    /**
     * `guessFirst` (a jump, phone_search's `at` given the map's own guess): the windows [NEAR_GUESS] each side of the
     * pair's guess are looked at first, judged as every window is; a place believed there is the answer, and none
     * believed, the search goes on as if not asked (the same place every time: the four pairs, 2026-12-19, 92 jumps).
     */
    fun toAudio(s: Int, span0: Double? = null, guessFirst: Boolean = false): ToAudio? =
        toAudio(s, span0, narrowFirst = true, at = if (guessFirst) known.tOf(c[s]) else null)

    /** `narrowFirst` false: the narrow look was made already. `anchor` (pairing only): see [anchored]. `at`: see above. */
    internal fun toAudio(s: Int, span0: Double?, narrowFirst: Boolean, anchor: Boolean = false, at: Double? = null): ToAudio? {
        val tg = minOf(maxOf(known.tOf(c[s]), 15.0), dur - 15.0)
        val span = span0 ?: known.span(tg)
        begin(c[s], tg, tg, span)
        val ta = at?.let { minOf(maxOf(it, 15.0), dur - 15.0) }
        // The sound of the first look readied while the voice reads.
        if (ta != null) prepareNarrow(ta, NEAR_GUESS) else if (narrowFirst) prepareNarrow(tg)
        val m = minute(c[s])
        val local = m.starts[s - m.i0]
        if (ta != null) {
            val near = hits(m, ta, NEAR_GUESS)
            val r = if (near.isEmpty()) null else settled(s, m, local, ta, near, mirror = !anchor)
            if (r != null) { told(null, r); return r }
            if (narrowFirst) prepareNarrow(tg)
        }
        val h = if (narrowFirst) ladder(m, tg, span) else hits(m, tg, span)
        if (h.isEmpty()) return miss(Miss.NO_FIT, tg)
        var r = settled(s, m, local, tg, h, mirror = !anchor)
        if (r == null) {
            // The look's miss is its own sentence's, whatever becomes of the anchor's.
            val why = whyNot
            val last = lastFit
            r = (if (anchor) anchored(m, tg, h) else null) ?: return miss(why, tg, last)
        }
        told(null, r)
        return r
    }

    /** Why [believed] did not believe the sentence, and the fit where it stopped, for toAudio to tell. */
    private var whyNot = Miss.NO_FIT
    private var lastFit = Double.NaN

    private fun unfound(why: Miss, last: Double = Double.NaN): ToAudio? {
        whyNot = why
        lastFit = last
        return null
    }

    /** Where sentence `s` begins, from a look's windows under the bar; `mirror` false: on its own window only. */
    private fun settled(s: Int, m: Minute, local: Int, tg: Double, h: List<Hit>, mirror: Boolean): ToAudio? {
        val best = h.minBy { it.fit }
        val path = best.path
        val slope = minOf(1.2, maxOf(0.4, (path.last() - path.first()).toDouble() / path.size))
        val est = if (path.first() < local && local < path.last()) best.c - 15 + firstAtLeast(path, local).toDouble() / FPS
            else best.c + (local - path[path.size / 2]).toDouble() / FPS / slope
        return believed(s, m, local, tg, est, h = if (mirror) h else emptyList())
    }

    /**
     * Sentence `s` believed to begin near second `est0`, or not: the window there is laid and moved onto the sentence,
     * three times at most, then the windows 10 s either side asked whether they agree. Far from the guess `tg` (or with
     * `alone` false) one must. When the window on the sentence does not fit, `h` (a jump's only) may still give the
     * start ([mirrored]).
     */
    private fun believed(s: Int, m: Minute, local: Int, tg: Double, est0: Double, alone: Boolean = true, h: List<Hit> = emptyList()): ToAudio? {
        var est = est0
        val wide = abs(est - tg) > NARROW
        var st = 0.0
        var fit = 0.0
        var settled = false
        for (k in 0 until 3) {
            if (est !in 15.0..(dur - 15.0)) return unfound(Miss.OUTSIDE)
            val laid = layOnce(est, m)
            val path = laid.path
            fit = laid.fit
            laidFit(fit, est)
            if (fit >= bar || !(path.first() < local && local < path.last())) { unfound(Miss.MOVED_OFF, fit); return mirrored(s, m, local, tg, h) }
            st = est - 15 + firstAtLeast(path, local).toDouble() / FPS
            if (abs(st - est) <= 5.0) { settled = true; break }
            est = st
        }
        if (!settled) { unfound(Miss.UNSETTLED, fit); return mirrored(s, m, local, tg, h) }
        // The windows 10 s each side, laid side by side.
        val sides = doubleArrayOf(-10.0, 10.0).map { est + it }.filter { it in 15.0..(dur - 15.0) }
        val sideOf = sides.map { LaidKey(hold(it - 15.0, it + 15.0), it, m.read, cheap = false) }
        val both = arrayOfNulls<Laying.Result>(sides.size)
        val lay = sides.indices.filter { k -> layings[sideOf[k]]?.also { both[k] = it } == null }
        val beside = lay.associateWith { k -> val t1 = System.nanoTime(); try { window(sideOf[k].h, sides[k]) } finally { layNs += System.nanoTime() - t1 } }
        check()
        turnTo(SyncPart.LAYING)
        val t0 = System.nanoTime()
        parallel.run(lay.size) { j -> val k = lay[j]; if (!stopped()) both[k] = layApart(beside.getValue(k), m.r) }
        layNs += System.nanoTime() - t0
        check()
        for (k in lay) layings[sideOf[k]] = keepOf(both[k]!!)
        var agree = 0
        for ((k, c2) in sides.withIndex()) {
            val laid = both[k]!!
            val p2 = laid.path
            laidFit(laid.fit, c2)
            if (laid.fit < bar && p2.first() < local && local < p2.last() && abs(c2 - 15 + firstAtLeast(p2, local).toDouble() / FPS - st) <= 1.0) agree++
        }
        if ((wide || !alone) && agree == 0) return unfound(Miss.FAR_ALONE, fit)
        known.add(c[s], st)
        return ToAudio(st, fit, agree, wide, s)
    }

    /**
     * The window laid on sentence `s` did not fit: a look's window under the bar that holds the sentence at least
     * [INSIDE] seconds inside gives its start, when a window 10 s beside it agrees within a second (toBook's neighbor
     * rule, the other way). Best fit first.
     */
    private fun mirrored(s: Int, m: Minute, local: Int, tg: Double, h: List<Hit>): ToAudio? {
        for (hit in h.sortedBy { it.fit }) {
            val path = hit.path
            val at = firstAtLeast(path, local)
            if (!(path.first() < local && local < path.last()) || at < INSIDE * FPS || at > path.size - INSIDE * FPS) continue
            val st = hit.c - 15 + at.toDouble() / FPS
            var agree = 0
            for (c2 in doubleArrayOf(hit.c - 10.0, hit.c + 10.0)) {
                if (c2 !in 15.0..(dur - 15.0)) continue
                val laid = layOnce(c2, m)
                val p2 = laid.path
                laidFit(laid.fit, c2)
                if (laid.fit < bar && p2.first() < local && local < p2.last() && abs(c2 - 15 + firstAtLeast(p2, local).toDouble() / FPS - st) <= 1.0) agree++
            }
            if (agree == 0) continue
            known.add(c[s], st)
            return ToAudio(st, hit.fit, agree, abs(st - tg) > NARROW, s, mirrored = true)
        }
        return null
    }

    /**
     * Pairing's place when its own sentence was not found: for each window under the bar, best fit first, the sentence
     * beginning nearest its middle (at least [INSIDE] seconds inside) is believed as any sentence is, and only when a
     * window beside it agrees. The place found is that sentence's.
     */
    private fun anchored(m: Minute, tg: Double, h: List<Hit>): ToAudio? {
        for (hit in h.sortedBy { it.fit }) {
            val path = hit.path
            val n = path.size
            // The first of equals.
            var k = -1
            var at = 0
            for (i in m.starts.indices) {
                val begins = m.starts[i]
                if (!(path.first() < begins && begins < path.last())) continue
                val a = firstAtLeast(path, begins)
                if (a < INSIDE * FPS || a > n - INSIDE * FPS) continue
                if (k < 0 || abs(a - n / 2) < abs(at - n / 2)) { k = i; at = a }
            }
            if (k < 0) continue
            val s = m.i0 + k
            val m2 = minute(c[s])
            believed(s, m2, m2.starts[s - m2.i0], tg, hit.c - 15 + at.toDouble() / FPS, alone = false)?.let { return it }
        }
        return null
    }

    // ---- sound to book

    /** The sentence spoken at second t; `start` is the second it begins (null when it began before the window). */
    class ToBook(val sentence: Int, val start: Double?, val fit: Double, val voiceMinutes: Int, val agree: Int)

    fun toBook(t: Double): ToBook? {
        val g0 = known.chOf(t)
        val span = known.span(t)
        begin(t, g0, t, span)
        if (t !in 15.0..(dur - 15.0)) return miss(Miss.OUTSIDE, g0)
        prepareNarrow(t)
        var g = g0
        val perS = minOf(30.0, maxOf(6.0, 1.0 / maxOf(1e-9, known.pace())))   // characters a second of sound
        for (probe in 1..PROBES) {
            // Farther outside the sentences given than minute()'s half minute: nothing to read. Within it the edge
            // sentences are read, as the reference's minute() reads them.
            if (g < -30.0 * cps || g > c.last() + 30.0 * cps) return miss(Miss.PAST_TEXT, g0)
            val m = minute(g)
            val h = ladder(m, t, span)
            if (h.isEmpty()) return miss(Miss.NO_FIT, g0)
            val mine = h.firstOrNull { abs(it.c - t) < 0.01 }
            if (mine != null) {
                val path = mine.path
                val mid = path[path.size / 2]
                val k = searchRight(m.starts, mid) - 1
                val s = m.i0 + k
                val agree = h.count { abs(it.c - t) > 0.01 && ((it.path[it.path.size / 2] - mid).toDouble() / FPS / (it.c - t)).let { v -> v in 0.3..1.5 } }
                val local = m.starts[k]
                val st = if (path.first() < local) t - 15 + firstAtLeast(path, local).toDouble() / FPS else null
                known.add(place(m, mid), t)
                told(null)
                return ToBook(s, st, mine.fit, probe, agree)
            }
            // The window at t did not fit: t's frame read from a fitting one 10 s off, when another window agrees.
            for (near in h.filter { abs(it.c - t) <= HOP_S + 0.01 }.sortedBy { it.fit }) {
                val path = near.path
                val vf = path[minOf(path.size - 1, maxOf(0, Math.round((t - (near.c - 15.0)) * FPS).toInt()))]
                val agree = h.count { abs(it.c - near.c) > 0.01 && abs(it.c - t) > 0.01 &&
                    ((it.path[it.path.size / 2] - vf).toDouble() / FPS / (it.c - t)).let { v -> v in 0.3..1.5 } }
                if (agree == 0) continue
                val k = searchRight(m.starts, vf) - 1
                val local = m.starts[k]
                val st = if (path.first() < local) near.c - 15 + firstAtLeast(path, local).toDouble() / FPS else null
                known.add(place(m, vf), t)
                told(null)
                return ToBook(m.i0 + k, st, near.fit, probe, agree)
            }
            val best = h.minBy { it.fit }
            val g2 = place(m, best.path[best.path.size / 2]) + (t - best.c) * perS
            if (abs(g2 - g) < 5.0 * cps) return miss(Miss.ADRIFT, g0)
            g = g2
        }
        return miss(Miss.ADRIFT, g0)
    }

    /** The character the voice was at when it stood at `frame` of its reading. */
    private fun place(m: Minute, frame: Int): Double {
        val k = searchRight(m.starts, frame) - 1
        val end = if (k + 1 < m.starts.size) m.starts[k + 1] else m.r.n
        return c[m.i0 + k] + (c[m.i0 + k + 1] - c[m.i0 + k]) * (frame - m.starts[k]) / maxOf(1, end - m.starts[k])
    }

    // ---- pairing

    /**
     * How pairing went: accepted with three places of five; the band number taken; each place tried; the places found
     * out of order. `outOfTime`: stopped at its minute, accepted as it stood with three places; with fewer it is not a
     * refusal, and `kept` holds what the next try of the same book, audiobook and voice begins from (else null). `aimed`:
     * its guesses were aimed by trusted chapter marks.
     */
    class Paired(val accepted: Boolean, val found: Int, val alpha: Double, val rows: List<Pair<Double, Boolean>>, val fits: Map<Double, Double>,
        val unordered: List<Unordered> = emptyList(), val outOfTime: Boolean = false, val kept: Kept? = null, val aimed: Boolean = false,
        val voiceMap: FloatArray? = null)

    /** What a pairing stopped at its minute hands on: places, band number, first-place looks finished, the voice map. */
    class Kept(val places: List<Known.Place>, val alpha: Double, val looks: Int, val voiceMap: FloatArray? = null)

    /** A first-place look: its share, how wide, narrow first, its band number, and how many [SIDE] steps of reading aside. */
    private class Look(val fr: Double, val span: Double, val narrowFirst: Boolean, val alpha: Double, val k: Int = 0)

    /** A place found against the order of those before it, and not kept: its share of the book, character and second. */
    class Unordered(val share: Double, val ch: Double, val t: Double)

    /**
     * The sentence pairing's place at share `fr` stands on. Given the sections' characters, it moves to the nearest
     * sentence at least [EDGE] characters inside its section (in a short section, to its middle): a chapter's opening is
     * where a narrator adds music or a heading, or an epigraph sits. With no sections, or not this text's, nothing moves.
     */
    fun at(fr: Double, sections: List<Int> = emptyList()): Int {
        val n = sentences.size
        val s = minOf(n - 2, maxOf(1, searchLeft(c, fr * c.last())))
        if (sections.isEmpty() || abs(sections.sumOf { it.toDouble() } - c.last()) > 0.5) return s
        val b = DoubleArray(sections.size + 1).also { for (i in sections.indices) it[i + 1] = it[i] + sections[i] }
        val k = searchRight(b, c[s]) - 1
        val wide = b[k + 1] - b[k] >= 2 * EDGE
        val lo = if (wide) b[k] + EDGE else (b[k] + b[k + 1]) / 2
        val hi = if (wide) b[k + 1] - EDGE else (b[k] + b[k + 1]) / 2
        if (c[s] in lo..hi) return s
        // Of the section's sentences: the nearest inside lo to hi, else the one least outside.
        val inside = maxOf(1, searchLeft(c, b[k])) until minOf(n - 1, searchLeft(c, b[k + 1]))
        if (inside.isEmpty()) return s
        return inside.minWith(compareBy<Int>({ maxOf(0.0, lo - c[it], c[it] - hi) }, { abs(c[it] - c[s]) }))
    }

    /**
     * Five places, each moved off its section's edges ([at]); those found are in [known]. `place` is told each place as
     * it is tried (1 to 5). A place stands on its own sentence, or else on another of the minute read round it ([anchored]).
     * Once outOfTime, the search stops at its next check and pairing ends as it stands ([Paired]).
     *
     * `earlier`: what a try of the same book, audiobook and voice stopped at its minute kept. With places, they are known
     * from the start and its band number is taken; with none, the first place's looks go on from the first unfinished.
     *
     * `marks`: the seconds of the audiobook's chapter marks, or of its files. When the sections' laying against them
     * ([Chapters]) is trusted, every guess is aimed by it ([Known.aim]); the first place's looks stay as wide and in the
     * same order, so a wrong aim still has every look an unaimed pairing has. Otherwise the share of the book's body
     * stands (`front` taken off, [Known.front]), and the first place is looked for at 10% first, where that guess is
     * surest, the others outward from it (TRIAL-guesses.md). The aim is the pairing's only and is cleared when it ends.
     *
     * `third` is called once, on the search's thread, when the third place is found: from then on nothing refuses the
     * pair, so a caller may answer then while pairing goes on; [known] and [alpha] at that moment are what a pairing
     * stopped there would keep.
     *
     * `last`: the band number this voice's last accepted pairing ended with; the first place's looks try it first. A try
     * going on from an earlier one with no place takes the number that one began with, so its count of looks matches.
     */
    fun pair(sections: List<Int> = emptyList(), earlier: Kept? = null, marks: List<Double> = emptyList(), third: () -> Unit = {},
        last: Double? = null, front: Double = 0.0, place: (Int) -> Unit = {}): Paired {
        fun sent(fr: Double) = at(fr, sections)
        /** The sentence k steps of [SIDE] seconds of reading on (k < 0: back) from the place at share fr. */
        fun aside(fr: Double, k: Int) = minOf(sentences.size - 2, maxOf(1, searchLeft(c, c[sent(fr)] + k * SIDE * cps)))
        everyBand = true
        val mine = sections.isNotEmpty() && marks.isNotEmpty() && abs(sections.sumOf { it.toDouble() } - c.last()) <= 0.5
        val lined = if (mine) Chapters(sections.map { it.toDouble() }, marks) else null
        val aim: ((Double) -> Double)? = if (lined != null && lined.trusted) lined::second else null
        val aimed = aim != null
        // The front matter counts only where nothing aims.
        val body = if (aim == null) front else 0.0
        // For the minute: the first place's looks finished, and the band number that found the places (until step 3
        // chooses one); an earlier try's, to begin with.
        val lead = if (earlier != null && earlier.places.isEmpty()) earlier.alpha else last
        val order = if (lead != null && alphas.any { it == lead }) doubleArrayOf(lead) + alphas.filter { it != lead } else alphas
        var done = earlier?.looks ?: 0
        var by = earlier?.alpha ?: order[0]
        // 1. a first place. Breadth first: the 3-minute look at 50%, 30%, 70% by the first band number only, so a place
        //    bad in itself (music, an effect) costs one look. Sideways before wide: then those three narrow by the first
        //    band number SIDE seconds of reading on and back (10% and 90% are looked for so where the other places are).
        //    Then by place: its 3-minute look by the other band numbers, then 15 minutes each side by every one; then once
        //    much wider at the middle. One list of 48 looks that `done` counts into; with nothing to aim by, 6 more at its
        //    head: 10% by every band number.
        val three = PLACES.take(3)
        val looks = (if (aim == null) order.map { Look(TENTH, NARROW, true, it) } else emptyList()) +
            three.map { Look(it, NARROW, true, order[0]) } +
            three.flatMap { fr -> listOf(1, -1).map { k -> Look(fr, NARROW, true, order[0], k) } } +
            three.flatMap { fr -> listOf(false, true).flatMap { wide -> order.filter { wide || it != order[0] }.map { Look(fr, if (wide) WIDE else NARROW, !wide, it) } } } +
            order.map { Look(PLACES[0], WIDEST, true, it) }
        val firstPlace = earlier == null || earlier.places.isEmpty()
        val left = if (firstPlace) looks.drop(done) else emptyList()
        // All five places' sentences told to the voice at once, the first first (10% first with no marks); after the
        // three, the first place's sideways looks still to come, so the voice reads them while the narrow looks lay
        // (the review of 20 December, 3.2). Those not read are dropped once a first place is found.
        val wanted = LinkedHashSet<Int>()
        for (fr in if (marks.isEmpty()) listOf(TENTH) + PLACES.filter { it != TENTH } else PLACES.toList()) {
            aheadOf(c[sent(fr)], wanted)
            if (fr == three.last()) for (l in left) if (l.k != 0) aheadOf(c[aside(l.fr, l.k)], wanted)
        }
        voice.ahead(wanted.map { sentences[it] })
        // A place is kept only when its character and second both run in order with every place found before it (Known
        // assumes order); one out of order is taken back out and told in `unordered`.
        val unordered = ArrayList<Unordered>()
        val on = LinkedHashMap<Double, Int>()
        // Sideways before wide (the review of 19 December, item 18): not found narrow, a place is looked for narrow at the
        // sentence SIDE seconds of reading on, then back, and only then as wide as before. A find out of order, or nearer
        // than APART seconds of sound to a place counted, is taken back and the next step tried (its review of 20
        // December, 1.4: on a short audiobook a step aside reached the next place, and three places could be two).
        fun kept(fr: Double): Boolean {
            val before = known.a
            fun fits(r: ToAudio?): Boolean {
                if (r == null) return false
                val ch = c[r.sentence]
                if (before.all { ((it.ch < ch && it.t < r.start) || (it.ch > ch && it.t > r.start)) && abs(it.t - r.start) >= APART }) {
                    on[fr] = r.sentence
                    return true
                }
                known.a = before
                unordered += Unordered(fr, ch, r.start)
                return false
            }
            for (k in intArrayOf(0, 1, -1)) {
                if (fits(toAudio(aside(fr, k), NARROW, narrowFirst = true, anchor = true))) return true
                if (k != 0) continue
                // Not found narrow: the sideways looks' sentences told to the voice, and the wide look's sound readied
                // while they are read and laid (3.2).
                val ahead = LinkedHashSet<Int>()
                for (j in intArrayOf(1, -1)) aheadOf(c[aside(fr, j)], ahead)
                voice.ahead(ahead.map { sentences[it] })
                val tg = minOf(maxOf(known.tOf(c[sent(fr)]), 15.0), dur - 15.0)
                val span = known.span(tg)
                if (span > NARROW) prepareNarrow(tg, span)
            }
            return fits(toAudio(sent(fr), null, narrowFirst = true, anchor = true))
        }
        val rows = ArrayList<Pair<Double, Boolean>>()
        val med = LinkedHashMap<Double, Double>()
        var told = false
        fun tell() {
            if (!told && rows.count { it.second } >= NEED) { told = true; third() }
        }
        if (earlier?.voiceMap != null && mapBar != null) { voiceMap = earlier.voiceMap; bar = mapBar }
        try {
            var first: Double? = null
            if (earlier != null && earlier.places.isNotEmpty()) {
                alpha = by
                known = Known(c.last(), dur, earlier.places, aim, body)
            } else {
                // 1. a first place, by `looks` (above).
                place(1)
                val none = Known(c.last(), dur, aim = aim, front = body)
                for (fr in (if (aim == null) listOf(TENTH) else emptyList()) + three) {
                    if (left.any { it.fr == fr && it.narrowFirst }) prepareNarrow(minOf(maxOf(none.tOf(c[sent(fr)]), 15.0), dur - 15.0))
                }
                known = none
                val widened = HashSet<Double>()
                for (l in left) {
                    alpha = l.alpha
                    known = Known(c.last(), dur, aim = aim, front = body)
                    // A place's first sideways look: the sound of its wide looks readied while the voice reads (3.2).
                    if (l.k != 0 && widened.add(l.fr)) prepareNarrow(minOf(maxOf(known.tOf(c[sent(l.fr)]), 15.0), dur - 15.0), WIDE)
                    val r = toAudio(if (l.k != 0) aside(l.fr, l.k) else sent(l.fr), l.span, l.narrowFirst, anchor = true)
                    done++
                    if (r != null) {
                        first = l.fr
                        by = l.alpha
                        // The first place's sideways readings told ahead are no longer wanted.
                        voice.notAhead()
                        if (others.isNotEmpty()) by = choose(r.sentence, r.start, by)
                        if (mapBar != null) {
                            alpha = by
                            learnMap(window(minOf(maxOf(r.start, 15.0), dur - 15.0)), minute(c[r.sentence]).r, mapBar)
                        }
                        // The other places' readings told again, to the voice chosen, in the order step 2 asks for them.
                        val rest = LinkedHashSet<Int>()
                        for (fr in if (first == TENTH) PLACES.sorted() else PLACES.toList()) if (fr != first) aheadOf(c[sent(fr)], rest)
                        voice.ahead(rest.map { sentences[it] })
                        break
                    }
                }
            }
            if (known.a.isEmpty()) { forget(); return Paired(false, 0, 1.0, emptyList(), emptyMap(), aimed = aimed) }
            // 2. the other places, each guessed from those found and kept only in order with them. Each place known
            //    stands for one of the five: the first for its own, an earlier try's for the one whose sentence is
            //    nearest. Where two of the five stand on one sentence, the second is looked for and the order refuses it.
            val had = ArrayList<Double>()
            for (u in known.a) {
                val fr = first ?: PLACES.filter { it !in had }.minByOrNull { abs(c[sent(it)] - u.ch) } ?: continue
                had += fr
                on[fr] = searchLeft(c, u.ch)
            }
            for (fr in PLACES.sortedBy { it != first }) if (fr in had) rows += fr to true
            var tried = had.size
            // A first place found at 10%: the others outward from it, 30%, 50%, 70%, 90%; otherwise the middle first.
            for (fr in if (first == TENTH) PLACES.sorted() else PLACES.toList()) if (fr !in had) { place(++tried); rows += fr to kept(fr); tell() }
            // 3. the number for this narrator: the median fit over the places found, by every number (nothing new read or
            //    decoded), laid side by side.
            val found = rows.filter { it.second }.map { on.getValue(it.first) }
            val pairs = ArrayList<Pair<Frames, Frames>>()
            for (a in alphas) {
                alpha = a
                for (s in found) {
                    val st = known.tOf(c[s])
                    val m = minute(c[s])
                    pairs += window(minOf(maxOf(st, 15.0), dur - 15.0)) to m.r
                }
            }
            val laid = DoubleArray(pairs.size)
            check()
            turnTo(SyncPart.LAYING)
            val t0 = System.nanoTime()
            parallel.run(pairs.size) { k -> if (!stopped()) laid[k] = layApart(pairs[k].first, pairs[k].second).fit }
            layNs += System.nanoTime() - t0
            check()
            for ((i, a) in alphas.withIndex()) med[a] = median((0 until found.size).map { laid[i * found.size + it] })
            val best = med.entries.minBy { it.value }.key
            alpha = best
            by = best
            // 4. with the number taken, the places not found get one more try, kept only in order as in 2
            for (i in rows.indices) if (!rows[i].second && kept(rows[i].first)) { rows[i] = rows[i].first to true; tell() }
        } catch (e: SyncOutOfTime) {
            // With three places accepted as it stands; with fewer, what was found is kept for the next try.
            val count = rows.count { it.second }
            forget()
            val ok = count >= NEED
            return Paired(ok, count, by, rows, med, unordered, outOfTime = true, kept = if (ok) null else Kept(known.a, by, done, voiceMap), aimed = aimed,
                voiceMap = voiceMap)
        } finally {
            // However the pairing ends, a throw included: the places known keep no aim.
            known.aim = null
        }
        val count = rows.count { it.second }
        forget()
        return Paired(count >= NEED, count, by, rows, med, unordered, aimed = aimed, voiceMap = voiceMap)
    }

    /** phone_search learn_map: from then on every laying goes through the map, under `mapBar`. */
    private fun learnMap(q: Frames, r: Frames, mapBar: Double) {
        val laid = lay(q, r)
        val m = VoiceMap.learn(q, r, laid.path) ?: return
        voiceMap = m
        bar = mapBar
    }

    /**
     * At pairing's first place (second `start`, sentence `s`), the voice (the reference's choose, TRIAL-four-ideas.md):
     * the window laid over each voice's minute by every band number; the pairing goes on with the best voice and band
     * number, the first on a tie. A voice that reads nothing or stops answering is passed over. Returns the band number,
     * `by` when none fit; called off or out of time on the way, the voice given stands.
     */
    private fun choose(s: Int, start: Double, by: Double): Double {
        val voices = listOf(voice) + others
        val heard = ArrayList<HashMap<Int, Spoken>>(voices.size).apply {
            add(spoken)
            repeat(others.size) { add(HashMap()) }
        }
        val wc = minOf(maxOf(start, 15.0), dur - 15.0)
        val wh = hold(wc - 15.0, wc + 15.0)
        val fits = DoubleArray(voices.size) { Double.NaN }
        var best = Double.NaN
        var at = 0
        var band = by
        val keep = alpha
        try {
            for ((k, v) in voices.withIndex()) {
                voice = v
                spoken = heard[k]
                try {
                    for (a in alphas) {
                        alpha = a
                        val m = minute(c[s])
                        if (m.r.n == 0) break
                        val f = layOnce(wh, wc, m).fit
                        if (fits[k].isNaN() || f < fits[k]) fits[k] = f
                        if (best.isNaN() || f < best) { best = f; at = k; band = a }
                    }
                } catch (e: VoiceStopped) {
                    // The given voice stopping ends the pairing; another is passed over.
                    if (k == 0) throw e
                }
            }
        } catch (e: Throwable) {
            voice = voices[0]
            spoken = heard[0]
            alpha = keep
            throw e
        }
        voice = voices[at]
        spoken = heard[at]
        alpha = band
        chosen = at
        voiceFits = fits.toList()
        return band
    }

    internal companion object {
        /** A laying's path [layings] does not keep. */
        val NO_PATH = IntArray(0)

        /** numpy's searchsorted, side 'right': the first index whose value is above x. */
        fun searchRight(a: DoubleArray, x: Double): Int {
            var lo = 0
            var hi = a.size
            while (lo < hi) { val mid = (lo + hi) ushr 1; if (a[mid] <= x) lo = mid + 1 else hi = mid }
            return lo
        }

        /** numpy's searchsorted, side 'left': the first index whose value is x or above. */
        fun searchLeft(a: DoubleArray, x: Double): Int {
            var lo = 0
            var hi = a.size
            while (lo < hi) { val mid = (lo + hi) ushr 1; if (a[mid] < x) lo = mid + 1 else hi = mid }
            return lo
        }

        fun searchRight(a: IntArray, x: Int): Int {
            var lo = 0
            var hi = a.size
            while (lo < hi) { val mid = (lo + hi) ushr 1; if (a[mid] <= x) lo = mid + 1 else hi = mid }
            return lo
        }

        /** numpy's argmax of path >= x: the first frame at or past x (0 when none, as argmax of all false). */
        fun firstAtLeast(path: IntArray, x: Int): Int {
            for (i in path.indices) if (path[i] >= x) return i
            return 0
        }

        /** numpy's median. */
        fun median(v: List<Double>): Double {
            if (v.isEmpty()) return Double.NaN
            val s = v.sorted()
            return if (s.size % 2 == 1) s[s.size / 2] else (s[s.size / 2 - 1] + s[s.size / 2]) / 2
        }
    }
}
