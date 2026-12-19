package libri.core

import libri.core.sync.Known
import libri.core.sync.Search
import libri.core.sync.SyncSound
import libri.core.sync.SyncVoice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Method
import kotlin.math.PI
import kotlin.math.sin

/*
 * The search's rules asked on SyncSearchTest's made book (made again here, its helpers being private there), where
 * search_check's own cases do not reach them: THE MIRROR as the reference asks it, the rule called directly (reached by
 * reflection, as minute, hits and mirrored are private), and the agreeing window that a place taken on another sentence
 * (pairing) and a start read from a window beside the sentence's own (a jump) each need.
 */
class SyncMadeRulesTest {
    private fun h(i: Long): Long {
        var x = (i * 2654435761L) and MASK
        x = x xor (x ushr 15)
        x = (x * 2246822519L) and MASK
        x = x xor (x ushr 13)
        return x
    }

    private class Samples {
        var v = ShortArray(1 shl 16)
        var n = 0
        operator fun plusAssign(x: Short) {
            if (n == v.size) v = v.copyOf(n * 2)
            v[n++] = x
        }
        fun array(): ShortArray = v.copyOf(n)
    }

    private fun syllable(i: Long, tempo: Double, out: Samples) {
        val hi = h(i)
        val f = (150 + 37 * ((hi ushr 8) % 23).toInt()).toDouble()
        val n = Math.rint(16000 * (0.12 + 0.02 * ((hi ushr 16) % 7).toInt()) / tempo).toInt()
        val w = 2 * PI * f / 16000
        for (k in 0 until n) {
            val x = k.toDouble()
            out += Math.rint(6000 * sin(PI * x / n) * (sin(w * x) + 0.5 * sin(2 * w * x) + 0.25 * sin(3 * w * x))).toInt().toShort()
        }
        repeat(Math.rint(16000 * 0.04 / tempo).toInt()) { out += 0 }
    }

    private fun sentence(k: Long, tempo: Double): ShortArray {
        val out = Samples()
        for (j in 0 until 4 + ((h(16 * k + 15) ushr 4) % 5).toInt()) syllable(16 * k + j, tempo, out)
        repeat(Math.rint(16000 * 0.35 / tempo).toInt()) { out += 0 }
        return out.array()
    }

    private class Made(val sentences: List<String>, val pcm: ShortArray, val starts: Map<Int, Double>)

    private fun make(): Made {
        val sentences = (0 until N).map { k ->
            val want = maxOf(7, Math.rint(15 * sentence(k.toLong(), 1.0).size / 16000.0).toInt())
            "s%05d ".format(k).padEnd(want, 'a')
        }
        val parts = Samples()
        for (j in 0 until 30) syllable(10000000L + j, 1.15, parts)
        val starts = HashMap<Int, Double>()
        for (k in 40 until N) {
            starts[k] = parts.n / 16000.0
            for (v in sentence(k.toLong(), 1.15)) parts += v
        }
        return Made(sentences, parts.array(), starts)
    }

    private fun sound(pcm: ShortArray) = object : SyncSound {
        override val samples: Long = pcm.size.toLong()
        override fun read(from: Long, count: Int): ShortArray = pcm.copyOfRange(from.toInt(), minOf(pcm.size, from.toInt() + count))
    }

    /** Made seconds `a` to `b` of the sound replaced by other sound (made sentences 9000 on, as SyncSearchTest's mirror case). */
    private fun spoil(pcm: ShortArray, a: Double, b: Double) {
        val other = (0 until 20).map { sentence(9000L + it, 1.15) }.reduce { x, y -> x + y }
        val from = Math.round(a * 16000).toInt()
        for (i in 0 until Math.round((b - a) * 16000).toInt()) pcm[from + i] = other[i]
    }

    private val voice = SyncVoice { text -> sentence(text.substring(1, 6).toLong(), 1.0) }

    /** The first pairing's places (search_check.txt's PAIRING), each `early` seconds early. */
    private fun places(early: Double) = listOf(3930.0 to 166.81, 11749.0 to 602.70, 19585.0 to 1039.43, 27409.0 to 1475.53, 35231.0 to 1911.96)
        .map { Known.Place(it.first, it.second - early) }

    private fun hidden(name: String): Method =
        Search::class.java.declaredMethods.single { it.name == name && !it.isSynthetic }.also { it.isAccessible = true }

    private fun field(of: Any, name: String): Any? =
        of.javaClass.getDeclaredMethod("get" + name.replaceFirstChar { it.uppercase() }).also { it.isAccessible = true }.invoke(of)

    /** What the rule gives for sentence 900: the windows under the bar of its 3-minute look, and its answer. */
    private fun mirror(sentences: List<String>, voice: SyncVoice, pcm: ShortArray, places: List<Known.Place>): Pair<Int, Search.ToAudio?> {
        val q = Search(sentences, voice, sound(pcm), places = places, bar = 0.6, mapBar = null)
        val tg = q.known.tOf(q.c[900])
        val m = hidden("minute").invoke(q, q.c[900])!!
        val local = (field(m, "starts") as IntArray)[900 - field(m, "i0") as Int]
        val under = hidden("hits").invoke(q, field(m, "r"), tg, 180.0) as List<*>
        return under.size to hidden("mirrored").invoke(q, 900, m, local, tg, under) as Search.ToAudio?
    }

    /** search_check's THE MIRROR: the book's first pairing, then the rule asked for sentence 900 with its places. */
    @Test fun rebuildsTheReferencesMirrorLine() {
        val made = MADE
        val s = Search(made.sentences, voice, sound(made.pcm), bar = 0.6, mapBar = null)
        assertTrue(s.pair().accepted)
        val places = s.known.a.toList()
        // THE MIRROR: the book, sentence 900, 3 windows under the bar: begins at second 1251.28, read from a window of fit
        // 0.333, 2 agreeing
        val (n, r) = mirror(made.sentences, voice, made.pcm, places)
        assertEquals("windows under the bar", 3, n)
        assertNotNull(r)
        assertTrue(r!!.mirrored)
        assertEquals(900, r.sentence)
        assertEquals(1251.28, r.start, 0.1)
        assertEquals(0.333, r.fit, 0.005)
        assertEquals(2, r.agree)
        // THE MIRROR: THE WRONG BOOK, sentence 900, 0 windows under the bar: nothing
        val (w, none) = mirror(made.sentences, SyncVoice { text -> sentence(5000 + text.substring(1, 6).toLong(), 1.0) }, made.pcm, places)
        assertEquals("the wrong book's windows under the bar", 0, w)
        assertNull(none)
    }

    /**
     * A place taken on another sentence needs a window beside that sentence's own agreeing. search_check's THE ANCHOR
     * (a voice reading sentences 744 to 747 as other sounds), with made seconds 1061 to 1070 another sound too: the window
     * 10 s after sentence 756's own no longer fits, and the one 10 s before it never did. So the middle's look (sentence
     * 752, 3 minutes each side, guessed from the places at 10% and 30%) takes nothing on 756, whose own window still fits
     * (0.586): it misses on its own sentence's window, and no place is taken on another sentence of its minute. Sideways
     * before wide (the review of 19 December, item 18): it is looked for next at the sentence 180 s of reading on, 861,
     * found there at its own second, so the pairing is accepted with five places. The reference with item 18 gives the
     * same on this sound (861 at 1195.89, its true start 1195.91); before it, four places, the middle's not found; with
     * the agreeing window not asked for, its look takes 756 at second 1045.41 with none agreeing.
     */
    @Test fun aPlaceOnAnotherSentenceNeedsAWindowBesideItAgreeing() {
        val made = MADE
        val pcm = made.pcm.copyOf()
        spoil(pcm, 1061.0, 1070.0)
        val off = SyncVoice { text -> text.substring(1, 6).toLong().let { k -> sentence(if (k in 744L..747L) 5000 + k else k, 1.0) } }
        val tries = ArrayList<Search.Try>()
        val s = Search(made.sentences, off, sound(pcm), bar = 0.6, mapBar = null, tried = { tries += it })
        val p = s.pair()
        val middle = tries.filter { it.asked == s.c[752] }
        assertEquals("the middle's place looked for once on its own sentence", 1, middle.size)
        assertEquals("it misses on its own sentence's window", Search.Miss.MOVED_OFF, middle[0].why)
        assertTrue("no place is taken on another sentence of a look", tries.all { it.other.isNaN() })
        assertTrue(p.accepted)
        assertEquals(5, p.found)
        assertEquals("the middle's found 180 s of reading on", listOf(150, 451, 861, 1052, 1353).map { s.c[it] }, s.known.a.map { it.ch })
        assertEquals(made.starts.getValue(861), s.known.a[2].t, 0.1)
    }

    /**
     * A jump's start read from a window beside the sentence's own needs a window 10 s beside that one agreeing.
     * SyncSearchTest's mirror case (12 s of other sound from 10 s after sentence 900, the places 1.5 s early, the bar at
     * 0.66), with made seconds 1225 to 1234.5 another sound too: the window 10 s before the one the start was read from
     * no longer fits, and the one 10 s after it never did. The jump finds nothing. The reference gives the same; with the
     * agreeing window not asked for, it reads 1251.28 with none agreeing.
     */
    @Test fun aStartReadFromAWindowBesideItsOwnNeedsANeighborAgreeing() {
        val made = MADE
        val pcm = made.pcm.copyOf()
        val t = made.starts.getValue(900)
        spoil(pcm, t + 10.0, t + 22.0)
        spoil(pcm, 1225.0, 1234.5)
        val s = Search(made.sentences, voice, sound(pcm), places = places(1.5), bar = 0.66, mapBar = null)
        assertNull("not found", s.toAudio(900))
        assertEquals(Search.Miss.MOVED_OFF, s.missed!!.why)
    }

    private companion object {
        val MADE by lazy { SyncMadeRulesTest().make() }
        const val N = 1500
        const val MASK = 0xFFFFFFFFL
    }
}
