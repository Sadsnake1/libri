package libri.core

import libri.core.sync.Chapters
import libri.core.sync.Known
import libri.core.sync.Search
import libri.core.sync.SyncCancelled
import libri.core.sync.SyncSound
import libri.core.sync.SyncVoice
import libri.core.sync.VoiceStopped
import libri.core.sync.toAudioBeside
import libri.core.sync.toBookBeside
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt

/*
 * The reference's search_check (docs/sync/reference/search_check.py, its expected output in
 * search_check.txt): a book of 1,500 sentences and its audiobook, both made in code of tones; pairing, seven jumps to
 * the book, six to the sound, the wrong book, pairing with the book cut into sections, pairing stopped at its minute by
 * a made clock, the next try going on from where it stopped, a short book with two places on one sentence, and aiming
 * by chapters (the laying, what a pairing guesses from it, a pairing given marks that are not trusted and one given
 * marks that are), and the moment of the third place told. The bar is 0.6, as the reference's for tones.
 */
class SyncSearchTest {
    /** A voice each sentence of which takes `each` made seconds of [now]: moved as it reads, not as it is told ahead. */
    private class MadeClock(private val each: Double, private val voice: SyncVoice) : SyncVoice {
        @Volatile var now = 0.0
            private set

        override fun read(sentence: String): ShortArray {
            now += each
            return voice.read(sentence)
        }
    }

    private fun h(i: Long): Long {
        var x = (i * 2654435761L) and MASK
        x = x xor (x ushr 15)
        x = (x * 2246822519L) and MASK
        x = x xor (x ushr 13)
        return x
    }

    /** Samples gathered one after another. */
    private class Samples {
        var v = ShortArray(1 shl 16)
        var n = 0
        operator fun plusAssign(x: Short) {
            if (n == v.size) v = v.copyOf(n * 2)
            v[n++] = x
        }
        fun array(): ShortArray = v.copyOf(n)
    }

    private fun syllable(i: Long, tempo: Double, out: Samples, pitch: Double = 1.0) {
        val hi = h(i)
        val f = (150 + 37 * ((hi ushr 8) % 23).toInt()) * pitch
        val n = Math.rint(16000 * (0.12 + 0.02 * ((hi ushr 16) % 7).toInt()) / tempo).toInt()
        val w = 2 * PI * f / 16000
        for (k in 0 until n) {
            val x = k.toDouble()
            out += Math.rint(6000 * sin(PI * x / n) * (sin(w * x) + 0.5 * sin(2 * w * x) + 0.25 * sin(3 * w * x))).toInt().toShort()
        }
        repeat(Math.rint(16000 * 0.04 / tempo).toInt()) { out += 0 }
    }

    private fun sentence(k: Long, tempo: Double, pitch: Double = 1.0): ShortArray {
        val out = Samples()
        for (j in 0 until 4 + ((h(16 * k + 15) ushr 4) % 5).toInt()) syllable(16 * k + j, tempo, out, pitch)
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

    /**
     * THE MAP (search_check.txt): the first pairing with the voice map on, its bar 0.55 for these tones, gives the
     * reference's places and the map it learned (its diagonal and the sum of its numbers); the wrong book is refused and
     * learns none; a jump given the places and the map kept finds sentence 900 where the reference does.
     */
    @Test fun theVoiceMapMatchesTheReferences() {
        val made = MADE
        val sound = sound(made.pcm)
        val voice = SyncVoice { text -> sentence(text.substring(1, 6).toLong(), 1.0) }
        val s = Search(made.sentences, voice, sound, bar = 0.6, mapBar = 0.55)
        val p = s.pair()
        assertTrue(p.accepted)
        assertEquals(5, p.found)
        val m = p.voiceMap!!
        val diagonal = doubleArrayOf(0.9285, 1.0198, 1.0085, 1.0119, 1.0048, 1.0040, 0.9951, 1.0046, 0.9968)
        for (k in 0 until 9) assertEquals("the map's diagonal, $k", diagonal[k], m[k * 9 + k].toDouble(), 0.002)
        assertEquals(9.0729, m.sumOf { it.toDouble() }, 0.01)
        val expected = listOf(3930.0 to 166.83, 11749.0 to 602.70, 19585.0 to 1039.43, 27409.0 to 1475.52, 35231.0 to 1911.97)
        assertEquals(expected.size, s.known.a.size)
        for ((i, e) in expected.withIndex()) {
            assertEquals("place $i, its character", e.first, s.known.a[i].ch, 1.0)
            assertEquals("place $i, its second", e.second, s.known.a[i].t, 0.1)
        }
        val wrong = Search(made.sentences, SyncVoice { text -> sentence(5000 + text.substring(1, 6).toLong(), 1.0) }, sound, bar = 0.6, mapBar = 0.55).pair()
        assertFalse(wrong.accepted)
        assertEquals(0, wrong.found)
        assertNull(wrong.voiceMap)
        val jump = Search(made.sentences, voice, sound, places = s.known.a.toList(), bar = 0.6, mapBar = 0.55, voiceMap = m)
        assertEquals(1251.28, jump.toAudio(900)!!.start, 0.05)
    }

    /**
     * The reference's model_check (its expected output in model_check.txt): the search with a model in front of the laying,
     * made in code ([MadeNet]). The same places, sentences, starts, fits and misses; no voice map and one band number, even
     * given others; the wrong book refused. What a jump kept of a search with no model is not taken by one with it.
     */
    @Test fun withAModelMatchesTheReferences() {
        val made = MADE
        val sound = sound(made.pcm)
        val net = MadeNet.net()
        val voice = SyncVoice { text -> sentence(text.substring(1, 6).toLong(), 1.0) }
        val pool = java.util.concurrent.Executors.newFixedThreadPool(4)
        val parallel = libri.core.sync.SyncParallel { count, task -> (0 until count).map { i -> pool.submit { task(i) } }.forEach { it.get() } }
        val e = libri.core.sync.Features.energies(made.pcm.copyOfRange(600 * 16000, 660 * 16000), libri.core.sync.Features.bank(1.0))
        val frame = doubleArrayOf(0.492, 13.871, -4.948, -11.018, 2.978, -3.988, -11.813, -5.787, 1.247)
        val through = net.through(e)
        for (k in 0 until 9) assertEquals("the frame, number $k", frame[k], through.v[1500 * 9 + k].toDouble(), 0.001)

        assertEquals("its own bar", libri.core.sync.SYNC_MODEL_BAR, Search(made.sentences, voice, sound, model = net, voiceMap = FloatArray(81), alpha = 1.2).bar, 0.0)
        val s = Search(made.sentences, voice, sound, bar = 0.6, model = net, parallel = parallel, alpha = 1.2)
        val p = s.pair(last = 1.2)
        assertTrue(p.accepted)
        assertEquals(5, p.found)
        assertEquals(1.0, p.alpha, 0.0)
        assertEquals("one band number tried", setOf(1.0), p.fits.keys)
        assertNull(p.voiceMap)
        val expected = listOf(3930.0 to 166.83, 11749.0 to 602.70, 19585.0 to 1039.45, 27409.0 to 1475.53, 35231.0 to 1911.96)
        assertEquals(expected.size, s.known.a.size)
        for ((i, x) in expected.withIndex()) {
            assertEquals("place $i, its character", x.first, s.known.a[i].ch, 1.0)
            assertEquals("place $i, its second", x.second, s.known.a[i].t, 0.1)
        }
        val places = s.known.a.toList()
        val toBook = listOf(Triple(20.0, 50 to 19.84, 0.337), Triple(205.0, 177 to 204.70, 0.254), Triple(600.0, 449 to 599.30, 0.260), Triple(1000.0, 724 to 998.42, 0.258),
            Triple(1400.0, 1000 to 1399.72, 0.233), Triple(1800.0, 1279 to 1799.76, 0.276), Triple(s.dur - 40.0, 1471 to 2088.42, 0.251))
        for ((t, x, fit) in toBook) {
            val r = s.toBook(t)
            s.forget()
            assertNotNull("to the book at $t", r)
            assertEquals("to the book at $t", x.first, r!!.sentence)
            assertEquals("to the book at $t, its start", x.second, r.start!!, 0.1)
            assertEquals("to the book at $t, its fit", fit, r.fit, 0.02)
        }
        s.known.a = places
        for ((sentence, x) in listOf(10 to null, 100 to (93.98 to 0.240), 500 to (672.05 to 0.274), 900 to (1251.29 to 0.236), 1300 to (1831.53 to 0.227), 1499 to null)) {
            val r = s.toAudio(sentence)
            s.forget()
            if (x == null) { assertNull("to the sound, sentence $sentence", r); continue }
            assertEquals("to the sound, sentence $sentence", x.first, r!!.start, 0.1)
            assertEquals("to the sound, sentence $sentence, its fit", x.second, r.fit, 0.02)
        }
        assertEquals(1069.6, s.voiceS, 0.05)
        assertEquals(6688.8, s.soundS, 0.05)
        val other = SyncVoice { text -> sentence(5000 + text.substring(1, 6).toLong(), 1.0) }
        val wrong = Search(made.sentences, other, sound, places = places, bar = 0.6, model = net)
        assertNull(wrong.toBook(1000.0))
        assertNull(wrong.toAudio(500))
        val refused = Search(made.sentences, other, sound, bar = 0.6, model = net, parallel = parallel).pair()
        assertFalse(refused.accepted)
        assertEquals(0, refused.found)

        // A jump's work goes on to the next jump through the same model, and to no other.
        val before = Search(made.sentences, voice, sound, places = places, bar = 0.6, model = net)
        val at = before.toAudio(900)!!.start
        val next = Search(made.sentences, voice, sound, places = places, bar = 0.6, model = net, kept = before.work())
        assertEquals(at, next.toAudio(900)!!.start, 0.0)
        assertEquals("nothing read again", 0.0, next.voiceS, 0.0)
        assertEquals("nothing decoded again", 0.0, next.soundS, 0.0)
        val today = Search(made.sentences, voice, sound, places = places, bar = 0.6, mapBar = null, kept = before.work())
        assertEquals(1251.28, today.toAudio(900)!!.start, 0.05)
        assertTrue("read by itself", today.voiceS > 0.0 && today.soundS > 0.0)
        pool.shutdown()
    }

    /** The map's solve is numpy's: A X = B for a made system, A with a small pivot first so the rows must be swapped. */
    @Test fun theVoiceMapsSolveSwapsRows() {
        val a = doubleArrayOf(1e-9, 2.0, 3.0, 4.0)
        val b = doubleArrayOf(8.0, 13.0, 4.0, 10.0)
        val x = libri.core.sync.VoiceMap.solve(a, b, 2)
        // A times X must give B back.
        for (i in 0 until 2) for (k in 0 until 2) assertEquals(b[i * 2 + k], a[i * 2] * x[k] + a[i * 2 + 1] * x[2 + k], 1e-9)
    }

    @Test fun matchesTheReferencesSearch() {
        val made = MADE
        val sound = sound(made.pcm)
        val voice = SyncVoice { text -> sentence(text.substring(1, 6).toLong(), 1.0) }
        // The cheap looks side by side, as on the phone: the result must be the same as one by one.
        val pool = java.util.concurrent.Executors.newFixedThreadPool(4)
        val parallel = libri.core.sync.SyncParallel { count, task -> (0 until count).map { i -> pool.submit { task(i) } }.forEach { it.get() } }
        val s = Search(made.sentences, voice, sound, bar = 0.6, mapBar = null, parallel = parallel)
        assertEquals(39130, s.c.last().toInt())
        assertEquals(34067243, made.pcm.size)
        val p = s.pair()
        assertTrue(p.accepted)
        assertEquals(5, p.found)
        assertEquals(1.0, p.alpha, 0.0)
        val expected = listOf(3930.0 to 166.83, 11749.0 to 602.70, 19585.0 to 1039.43, 27409.0 to 1475.52, 35231.0 to 1911.97)
        assertEquals(expected.size, s.known.a.size)
        for ((i, e) in expected.withIndex()) {
            assertEquals("place $i, its character", e.first, s.known.a[i].ch, 1.0)
            assertEquals("place $i, its second", e.second, s.known.a[i].t, 0.1)
        }
        val places = s.known.a.toList()

        // To the book: second, then the sentence and where it begins.
        val toBook = listOf(20.0 to (50 to 19.82), 205.0 to (177 to 204.68), 600.0 to (449 to 599.28), 1000.0 to (724 to 998.42),
            1400.0 to (1000 to 1399.72), 1800.0 to (1279 to 1799.76), s.dur - 40.0 to (1471 to 2088.40))
        for ((t, e) in toBook) {
            val r = s.toBook(t)
            s.forget()
            assertNotNull("to the book at $t", r)
            assertEquals("to the book at $t", e.first, r!!.sentence)
            assertEquals("to the book at $t, its start", e.second, r.start!!, 0.1)
            assertEquals("to the book at $t, voice minutes", 1, r.voiceMinutes)
        }

        // To the sound: sentence, then where it begins (null: not found).
        s.known.a = places
        val toAudio = listOf(10 to null, 100 to 93.96, 500 to 672.05, 900 to 1251.28, 1300 to 1831.53, 1499 to null)
        for ((sentence, e) in toAudio) {
            val r = s.toAudio(sentence)
            s.forget()
            if (e == null) assertNull("to the sound, sentence $sentence", r)
            else assertEquals("to the sound, sentence $sentence", e, r!!.start, 0.1)
        }

        // The wrong book: a voice reading other sounds.
        val wrong = Search(made.sentences, SyncVoice { text -> sentence(5000 + text.substring(1, 6).toLong(), 1.0) }, sound, places = places, bar = 0.6, mapBar = null)
        assertNull(wrong.toBook(1000.0))
        assertNull(wrong.toAudio(500))
        assertEquals(1069.6, s.voiceS, 0.05)
        assertEquals(6210.0, s.soundS, 0.05)

        // The sections: the same book cut into sections of 300, 170, 270, 300, 60 and 400 sentences, their characters
        // given to a new pairing. Each place moves to the nearest sentence beginning at least 2,000 characters inside its
        // section (the middle's forward, the one at 30% back), or in a section shorter than 4,000 (the one at 70%) to the
        // sentence nearest its middle; those at 10% and 90% stay.
        val cut = listOf(300, 170, 270, 300, 60, 400).runningFold(0) { a, k -> a + k }
        val sections = cut.zipWithNext { a, b -> made.sentences.subList(a, b).sumOf { it.length + 1 } }
        val t = Search(made.sentences, voice, sound, bar = 0.6, mapBar = null, parallel = parallel)
        val q = t.pair(sections)
        pool.shutdown()
        assertEquals(listOf(818, 391, 1070, 150, 1353), listOf(0.5, 0.3, 0.7, 0.1, 0.9).map { t.at(it, sections) })
        assertTrue(q.accepted)
        assertEquals(5, q.found)
        assertEquals(1.0, q.alpha, 0.0)
        val moved = listOf(3930.0 to 166.81, 10193.0 to 516.06, 21281.0 to 1134.00, 27859.0 to 1500.61, 35231.0 to 1911.96)
        assertEquals(moved.size, t.known.a.size)
        for ((i, e) in moved.withIndex()) {
            assertEquals("in sections, place $i, its character", e.first, t.known.a[i].ch, 1.0)
            assertEquals("in sections, place $i, its second", e.second, t.known.a[i].t, 0.1)
        }
    }

    /**
     * The last jump's work kept while the pair is open: a second jump to the same place, given what the first read and
     * decoded, reads no sentence and decodes no sound, and lands where a new search lands; one to the book near it reads
     * no sentence again.
     */
    @Test fun aJumpGivenTheLastJumpsWorkReadsAndDecodesNothingAndLandsTheSame() {
        val made = MADE
        val sound = sound(made.pcm)
        val voice = SyncVoice { text -> sentence(text.substring(1, 6).toLong(), 1.0) }
        val places = listOf(3930.0 to 166.83, 11749.0 to 602.70, 19585.0 to 1039.43, 27409.0 to 1475.52, 35231.0 to 1911.97).map { Known.Place(it.first, it.second) }
        fun search(kept: Search.Work? = null) = Search(made.sentences, voice, sound, places = places, bar = 0.6, mapBar = null, kept = kept)
        val first = search()
        val a = first.toAudio(900)
        val work = first.work()
        first.forget()
        assertNotNull(a)
        val again = search(work)
        val b = again.toAudio(900)
        assertEquals("no sentence read again", 0.0, again.voiceS, 0.0)
        assertEquals("no sound decoded again", 0.0, again.soundS, 0.0)
        assertEquals(a!!.start, b!!.start, 1e-9)
        val near = search(again.work()).also { it.toBook(a.start + 2.0) }
        val fresh = search()
        assertEquals("to the book, given the work: as a new search", fresh.toBook(a.start + 2.0)!!.sentence, search(work).toBook(a.start + 2.0)!!.sentence)
        // The sound is held by the stretches decoded: a look at other seconds decodes its own. The voice's reading is kept:
        // only the sentences of its minute the jump before did not read are read.
        val freshNear = search().also { it.toBook(a.start + 2.0) }
        assertTrue("to the book near the jump: only what the work lacked read, ${near.voiceS} s against ${freshNear.voiceS} s", near.voiceS < freshNear.voiceS / 4)
    }

    /** The made sound with `half` each side of each share (120 s round it in check18.py) covered by noise three times as loud as what it covers. */
    private fun covered(pcm: ShortArray, shares: List<Double>, half: Double = 60.0): ShortArray {
        val c = pcm.copyOf()
        val dur = pcm.size / 16000.0
        val rng = java.util.Random(3)
        for (fr in shares) {
            val a = ((fr * dur - half) * 16000).toInt()
            val b = ((fr * dur + half) * 16000).toInt()
            var sum = 0.0
            for (i in a until b) sum += pcm[i].toDouble() * pcm[i]
            val rms = sqrt(sum / (b - a))
            for (i in a until b) c[i] = maxOf(-32000.0, minOf(32000.0, pcm[i] + rng.nextGaussian() * rms * 3.0)).toInt().toShort()
        }
        return c
    }

    /**
     * Sideways before wide (check18.py): with music or an effect over three of its places, a pairing finds them narrow
     * beside where they were looked for, 5 of 5, none wrong; the wrong book, covered the same, is still refused.
     */
    @Test fun aPairingWithThreePlacesCoveredFindsThemBesideAndTheWrongBookIsStillRefused() {
        val made = MADE
        val voice = SyncVoice { text -> sentence(text.substring(1, 6).toLong(), 1.0) }
        for (shares in listOf(listOf(0.10, 0.50, 0.90), listOf(0.30, 0.50, 0.70))) {
            val s = Search(made.sentences, voice, sound(covered(made.pcm, shares)), bar = 0.6, mapBar = null)
            val p = s.pair()
            val wrong = s.known.a.count { u -> val k = java.util.Arrays.binarySearch(s.c, u.ch).let { i -> if (i >= 0) i else -i - 1 }; made.starts[k]?.let { abs(it - u.t) > 1.0 } == true }
            assertTrue("covered at $shares: accepted, ${p.found} of 5", p.accepted)
            assertEquals("covered at $shares: places found", 5, p.found)
            assertEquals("covered at $shares: places wrong", 0, wrong)
        }
        val wrongBook = SyncVoice { text -> sentence(5000 + text.substring(1, 6).toLong(), 1.0) }
        val w = Search(made.sentences, wrongBook, sound(covered(made.pcm, listOf(0.10, 0.50, 0.90))), bar = 0.6, mapBar = null).pair()
        assertFalse("the wrong book, covered: refused", w.accepted)
        assertEquals(0, w.found)
    }

    /**
     * Land beside (item 16, phone_search's to_audio_beside and to_book_beside): with 20 s of the sound covered round a
     * sentence, neither jump finds it as it stands; beside, each lands on a sentence near it, at that sentence's own
     * second. The wrong book lands nowhere, beside or not.
     */
    @Test fun aJumpToACoveredPlaceLandsBesideItAndTheWrongBookNowhere() {
        val made = MADE
        val voice = SyncVoice { text -> sentence(text.substring(1, 6).toLong(), 1.0) }
        val places = listOf(3930.0 to 166.83, 11749.0 to 602.70, 19585.0 to 1039.43, 27409.0 to 1475.52, 35231.0 to 1911.97).map { Known.Place(it.first, it.second) }
        val dur = made.pcm.size / 16000.0
        val at = made.starts.getValue(900)
        val sound = sound(covered(made.pcm, listOf((at + 2.0) / dur), half = 10.0))
        fun search(v: SyncVoice = voice) = Search(made.sentences, v, sound, places = places, bar = 0.6, mapBar = null)
        assertNull("to the sound as it stands: not found", search().toAudio(900))
        val a = search().toAudioBeside(900)
        assertNotNull("to the sound: beside", a)
        assertTrue(a!!.beside)
        assertTrue("another sentence: ${a.found.sentence}", a.found.sentence != 900)
        assertEquals("at its own second", made.starts.getValue(a.found.sentence), a.found.start, 1.0)
        assertTrue("near it: ${a.found.start - at} s", abs(a.found.start - at) < 90.0)
        assertNull("to the book as it stands: not found", search().toBook(at + 2.0))
        val b = search().toBookBeside(at + 2.0)
        assertNotNull("to the book: beside", b)
        assertTrue(b!!.beside)
        val heard = at + 2.0 + b.offS
        val truth = made.starts.entries.filter { it.value <= heard }.maxBy { it.value }.key
        assertTrue("the sentence spoken ${b.offS} s away: ${b.found.sentence} against $truth", abs(b.found.sentence - truth) <= 1)
        val wrong = SyncVoice { text -> sentence(5000 + text.substring(1, 6).toLong(), 1.0) }
        assertNull("the wrong book, to the sound", search(wrong).toAudioBeside(500))
        assertNull("the wrong book, to the book", search(wrong).toBookBeside(1000.0))
    }

    /**
     * Guess first (phone_search's `at` given the map's own guess): a jump looks at the pair's guess first and lands on the
     * same second as a jump that does not, asking for far less sound.
     */
    @Test fun aJumpThatLooksAtTheGuessFirstLandsTheSameWithLessSound() {
        val made = MADE
        val sound = sound(made.pcm)
        val voice = SyncVoice { text -> sentence(text.substring(1, 6).toLong(), 1.0) }
        val places = listOf(3930.0 to 166.83, 11749.0 to 602.70, 19585.0 to 1039.43, 27409.0 to 1475.52, 35231.0 to 1911.97).map { Known.Place(it.first, it.second) }
        for (k in listOf(100, 500, 900, 1300)) {
            val plain = Search(made.sentences, voice, sound, places = places, bar = 0.6, mapBar = null)
            val guess = Search(made.sentences, voice, sound, places = places, bar = 0.6, mapBar = null)
            val a = plain.toAudio(k)
            val b = guess.toAudio(k, guessFirst = true)
            assertNotNull("sentence $k", a)
            assertEquals("sentence $k: the same second", a!!.start, b!!.start, 1.0)
            assertTrue("sentence $k: less sound, ${guess.soundS} against ${plain.soundS}", guess.soundS < plain.soundS)
        }
    }

    /**
     * The minute (search_check's THE MINUTE): new pairings with a made clock that only the voice moves, each sentence it
     * reads taking the same made seconds. At 60 the search stops at its next check (before a reading, a piece of decoding
     * or a laying). A voice taking 61 s a sentence: out of time after its first sentence, nothing found, none of the first
     * place's looks finished; not refused. A voice taking 0.5 s: three places found by the 60th second, the clock reaching
     * 60 in the fourth's reading: accepted as it stands, by the band number that found them, and nothing kept. The wrong
     * book runs out of time with no place (tellsEveryLook). The third place (search_check's THE THIRD PLACE, in THE
     * MINUTE): the slow voice's pairing is never told one; the quick one's is told once, at made second 56, before its
     * minute, with the three places it is then accepted with.
     */
    @Test fun stopsAtTheMinute() {
        val made = MADE
        val sound = sound(made.pcm)
        val voice = SyncVoice { text -> sentence(text.substring(1, 6).toLong(), 1.0) }
        val pool = java.util.concurrent.Executors.newFixedThreadPool(4)
        val parallel = libri.core.sync.SyncParallel { count, task -> (0 until count).map { i -> pool.submit { task(i) } }.forEach { it.get() } }

        val slow = MadeClock(61.0, voice)
        var slowThirds = 0
        val p = Search(made.sentences, slow, sound, bar = 0.6, mapBar = null, parallel = parallel, outOfTime = { slow.now >= MINUTE }).pair(third = { slowThirds++ })
        assertEquals("no third place told", 0, slowThirds)
        assertTrue("out of time", p.outOfTime)
        assertFalse("not accepted", p.accepted)
        assertEquals(0, p.found)
        assertEquals(1.0, p.alpha, 0.0)
        val kept = p.kept
        assertNotNull("what it found kept for the next try", kept)
        assertEquals("no place", 0, kept!!.places.size)
        assertEquals(1.0, kept.alpha, 0.0)
        assertEquals("none of the first place's looks finished", 0, kept.looks)
        assertEquals("stopped at the check after its first sentence", 61.0, slow.now, 1e-9)

        val quick = MadeClock(0.5, voice)
        val s = Search(made.sentences, quick, sound, bar = 0.6, mapBar = null, parallel = parallel, outOfTime = { quick.now >= MINUTE })
        val thirds = ArrayList<Pair<Double, List<Known.Place>>>()
        val q = s.pair(third = { thirds += quick.now to s.known.a })
        pool.shutdown()
        assertEquals("the third place told once", 1, thirds.size)
        assertEquals("before the minute, at made second", 56.0, thirds[0].first, 1e-9)
        assertEquals("with the places it ended with", s.known.a.map { it.ch to it.t }, thirds[0].second.map { it.ch to it.t })
        assertTrue("out of time", q.outOfTime)
        assertTrue("accepted at the minute", q.accepted)
        assertEquals(3, q.found)
        assertEquals(1.0, q.alpha, 0.0)
        assertNull("nothing kept: it is paired", q.kept)
        assertEquals(60.0, quick.now, 1e-9)
        val three = listOf(3930.0 to 166.83, 11749.0 to 602.70, 19585.0 to 1039.43)
        assertEquals(three.size, s.known.a.size)
        for ((i, e) in three.withIndex()) {
            assertEquals("at the minute, place $i, its character", e.first, s.known.a[i].ch, 1.0)
            assertEquals("at the minute, place $i, its second", e.second, s.known.a[i].t, 0.1)
        }
    }

    /**
     * The next try (search_check's THE NEXT TRY): a pairing stopped at its minute hands back what it found, and a new
     * pairing given that goes on from there. The made book with a voice taking 0.75 made seconds a sentence ends out of
     * time at the 60th second, in the third place's reading: two places found (at 10% and 30%), by 1.0, one of the first
     * place's looks finished. Tried again from that with no clock, the two places kept are known from the start and not
     * looked for again: only the other three are, in their order, and it ends with the five places and the band number
     * of the pairing with no clock, keeping nothing. With no place kept, the first place's looks go on from the first not
     * finished: the wrong book, all but its last look finished (53 of 54: with nothing to aim by, six more at 10% come
     * first), makes that one (45 minutes each side of the middle, by 0.8) and is refused. The third place (search_check's THE THIRD PLACE, in THE NEXT TRY): the try stopped with two
     * places is told none; the try after it is told once, at the first place it finds, with three places known.
     */
    @Test fun goesOnFromWhereItStopped() {
        val made = MADE
        val sound = sound(made.pcm)
        val voice = SyncVoice { text -> sentence(text.substring(1, 6).toLong(), 1.0) }
        val pool = java.util.concurrent.Executors.newFixedThreadPool(4)
        val parallel = libri.core.sync.SyncParallel { count, task -> (0 until count).map { i -> pool.submit { task(i) } }.forEach { it.get() } }

        val clock = MadeClock(0.75, voice)
        var cutThirds = 0
        val cut = Search(made.sentences, clock, sound, bar = 0.6, mapBar = null, parallel = parallel, outOfTime = { clock.now >= MINUTE }).pair(third = { cutThirds++ })
        assertEquals("no third place told", 0, cutThirds)
        assertTrue("out of time", cut.outOfTime)
        assertFalse(cut.accepted)
        assertEquals(2, cut.found)
        assertEquals(1.0, cut.alpha, 0.0)
        assertEquals(60.0, clock.now, 1e-9)
        val kept = cut.kept!!
        assertEquals(listOf(3930.0, 11749.0), kept.places.map { it.ch })
        assertEquals(166.83, kept.places[0].t, 0.1)
        assertEquals(602.70, kept.places[1].t, 0.1)
        assertEquals(1.0, kept.alpha, 0.0)
        assertEquals("one of the first place's looks finished", 1, kept.looks)

        val tries = ArrayList<Search.Try>()
        val again = Search(made.sentences, voice, sound, bar = 0.6, mapBar = null, parallel = parallel, tried = { tries += it })
        val thirds = ArrayList<List<Known.Place>>()
        val p = again.pair(earlier = kept, third = { thirds += again.known.a })
        assertEquals("the third place told once", 1, thirds.size)
        assertEquals("with the two kept and the first it found", listOf(3930.0, 11749.0, 19585.0), thirds[0].map { it.ch })
        assertEquals(1039.43, thirds[0][2].t, 0.1)
        assertTrue("accepted", p.accepted)
        assertFalse(p.outOfTime)
        assertNull("nothing kept: it is paired", p.kept)
        assertEquals(5, p.found)
        assertEquals(1.0, p.alpha, 0.0)
        assertEquals("the places kept first, then the others in their order", listOf(0.3, 0.1, 0.5, 0.7, 0.9), p.rows.map { it.first })
        assertEquals("only the places not kept looked for", listOf(0.5, 0.7, 0.9), tries.map { Math.round(it.asked / again.c.last() * 100) / 100.0 })
        val expected = listOf(3930.0 to 166.81, 11749.0 to 602.70, 19585.0 to 1039.43, 27409.0 to 1475.53, 35231.0 to 1911.96)
        assertEquals(expected.size, again.known.a.size)
        for ((i, e) in expected.withIndex()) {
            assertEquals("tried again, place $i, its character", e.first, again.known.a[i].ch, 1.0)
            assertEquals("tried again, place $i, its second", e.second, again.known.a[i].t, 0.1)
        }

        val wrongTries = ArrayList<Search.Try>()
        val wrong = Search(made.sentences, SyncVoice { text -> sentence(5000 + text.substring(1, 6).toLong(), 1.0) }, sound, bar = 0.6, mapBar = null,
            parallel = parallel, tried = { wrongTries += it })
        val w = wrong.pair(earlier = Search.Kept(emptyList(), 1.0, 53))
        pool.shutdown()
        assertFalse(w.accepted)
        assertFalse("refused, not out of time", w.outOfTime)
        assertNull(w.kept)
        assertEquals("only the last look", listOf(Triple(0.5, 2700.0, 0.8)),
            wrongTries.map { Triple(Math.round(it.asked / wrong.c.last() * 100) / 100.0, it.span, it.alpha) })
    }

    /**
     * The short book (search_check's THE SHORT BOOK): the made book's first 600 sentences and the audiobook to where
     * sentence 600 begins, in sections of 285, 145 and 170 sentences. The middle's place and the one at 70% both move to
     * the middle of the second section, one sentence, and the place found there stands for one of the five only: the one
     * at 70% is looked for as the others are, its narrow find on that sentence refused (out of order), and its next step,
     * 180 s of reading on, finds a place of its own (the review of 20 December, 1.4: an out-of-order find goes on to the
     * next step). Accepted with five places, each 60 s or more from the others. With a voice taking 0.75 made seconds a
     * sentence it ends out of time with two places (at 10% and 30%); tried again from what it kept, with no clock, it ends
     * with the same five.
     */
    @Test fun countsEachPlaceOnce() {
        val made = MADE
        val short = made.sentences.subList(0, 600)
        val sound = sound(made.pcm.copyOfRange(0, Math.round(made.starts.getValue(600) * 16000).toInt()))
        val voice = SyncVoice { text -> sentence(text.substring(1, 6).toLong(), 1.0) }
        val cut = listOf(285, 145, 170).runningFold(0) { a, k -> a + k }
        val sections = cut.zipWithNext { a, b -> short.subList(a, b).sumOf { it.length + 1 } }
        val pool = java.util.concurrent.Executors.newFixedThreadPool(4)
        val parallel = libri.core.sync.SyncParallel { count, task -> (0 until count).map { i -> pool.submit { task(i) } }.forEach { it.get() } }
        val four = listOf(2009.0 to 59.81, 4699.0 to 209.61, 9332.0 to 468.13, 12155.0 to 625.19, 13580.0 to 704.57)
        // Found from 10% outward; tried again, the two kept first.
        val rows = listOf(0.1 to true, 0.3 to true, 0.5 to true, 0.7 to true, 0.9 to true)
        val rowsAgain = listOf(0.3 to true, 0.1 to true, 0.5 to true, 0.7 to true, 0.9 to true)

        val s = Search(short, voice, sound, bar = 0.6, mapBar = null, parallel = parallel)
        assertEquals(15594, s.c.last().toInt())
        assertEquals("the middle's place and the one at 70% on one sentence", listOf(357, 181, 357, 77, 522),
            listOf(0.5, 0.3, 0.7, 0.1, 0.9).map { s.at(it, sections) })
        val p = s.pair(sections)
        assertEquals("each place found counted once", s.known.a.size, p.found)
        assertTrue(p.accepted)
        assertEquals(5, p.found)
        assertEquals(1.0, p.alpha, 0.0)
        assertEquals(rows, p.rows)
        assertEquals("its narrow find refused, then found on its step aside", 1, p.unordered.size)
        for (u in p.unordered) {
            assertEquals(0.7, u.share, 0.0)
            assertEquals(9332.0, u.ch, 0.0)
            assertEquals(468.13, u.t, 0.1)
        }
        assertEquals(four.map { it.first }, s.known.a.map { it.ch })
        for ((i, e) in four.withIndex()) assertEquals("place $i, its second", e.second, s.known.a[i].t, 0.1)

        val clock = MadeClock(0.75, voice)
        val m = Search(short, clock, sound, bar = 0.6, mapBar = null, parallel = parallel, outOfTime = { clock.now >= MINUTE }).pair(sections)
        assertTrue("out of time", m.outOfTime)
        assertFalse(m.accepted)
        assertEquals(2, m.found)
        assertEquals(1.0, m.alpha, 0.0)
        assertEquals(60.0, clock.now, 1e-9)
        val kept = m.kept!!
        assertEquals(listOf(2009.0, 4699.0), kept.places.map { it.ch })
        assertEquals(59.81, kept.places[0].t, 0.1)
        assertEquals(209.61, kept.places[1].t, 0.1)
        assertEquals(1.0, kept.alpha, 0.0)
        assertEquals("one of the first place's looks finished", 1, kept.looks)

        val again = Search(short, voice, sound, bar = 0.6, mapBar = null, parallel = parallel)
        val n = again.pair(sections, kept)
        pool.shutdown()
        assertEquals("tried again, each place found counted once", again.known.a.size, n.found)
        assertTrue(n.accepted)
        assertEquals(5, n.found)
        assertEquals(1.0, n.alpha, 0.0)
        assertEquals(rowsAgain, n.rows)
        assertEquals(four.map { it.first }, again.known.a.map { it.ch })
        for ((i, e) in four.withIndex()) assertEquals("tried again, place $i, its second", e.second, again.known.a[i].t, 0.1)
    }

    /**
     * The third place (search_check's THE THIRD PLACE). A pair is accepted when three of its five places are found, and
     * once the third is found nothing later refuses it; pair() tells that moment, once, so an answer can be given then.
     * The made book: told once, among the other places, with three places known and the band number that found them,
     * after 183.2 s of voice and 1,170 s of sound. It then goes on as a pairing told nothing does: it ends with the five
     * places and the band number of the first pairing, after 308.5 s of voice and 1,950 s of sound.
     */
    @Test fun tellsTheThirdPlace() {
        val made = MADE
        val voice = SyncVoice { text -> sentence(text.substring(1, 6).toLong(), 1.0) }
        val pool = java.util.concurrent.Executors.newFixedThreadPool(4)
        val parallel = libri.core.sync.SyncParallel { count, task -> (0 until count).map { i -> pool.submit { task(i) } }.forEach { it.get() } }
        val s = Search(made.sentences, voice, sound(made.pcm), bar = 0.6, mapBar = null, parallel = parallel)
        class At(val places: List<Known.Place>, val alpha: Double, val voiceS: Double, val soundS: Double)
        val at = ArrayList<At>()
        val p = s.pair(third = { at += At(s.known.a, s.alpha, s.voiceS, s.soundS) })
        pool.shutdown()
        assertEquals("told once", 1, at.size)
        val three = listOf(3930.0 to 166.83, 11749.0 to 602.70, 19585.0 to 1039.43)
        assertEquals("three places known", three.map { it.first }, at[0].places.map { it.ch })
        for ((i, e) in three.withIndex()) assertEquals("at the third place, place $i, its second", e.second, at[0].places[i].t, 0.1)
        assertEquals("the band number that found them", 1.0, at[0].alpha, 0.0)
        assertEquals(183.2, at[0].voiceS, 0.05)
        assertEquals(1170.0, at[0].soundS, 0.05)
        assertTrue(p.accepted)
        assertFalse(p.outOfTime)
        assertEquals(5, p.found)
        assertEquals(1.0, p.alpha, 0.0)
        assertEquals(308.5, s.voiceS, 0.05)
        assertEquals(1950.0, s.soundS, 0.05)
        val five = listOf(3930.0 to 166.83, 11749.0 to 602.70, 19585.0 to 1039.43, 27409.0 to 1475.52, 35231.0 to 1911.97)
        assertEquals("at its end, the places of the first pairing", five.map { it.first }, s.known.a.map { it.ch })
        for ((i, e) in five.withIndex()) assertEquals("at its end, place $i, its second", e.second, s.known.a[i].t, 0.1)
    }

    /**
     * The third place at the one more try (search_check's last line, THE THIRD PLACE AT THE ONE MORE TRY): a try that
     * goes on from two places kept (those at 50% and 30%, at the seconds they were made) with the band number 1.3, which
     * does not fit this voice: by it none of the other three places is found, so the third place is not told among them.
     * The band number then taken is 1.0, and at the missed places' one more try the first of them found is the third
     * place: told once, there, with three places known and bands 1.0. It ends accepted with five.
     */
    @Test fun tellsTheThirdPlaceAtTheOneMoreTry() {
        val made = MADE
        val voice = SyncVoice { text -> sentence(text.substring(1, 6).toLong(), 1.0) }
        val s = Search(made.sentences, voice, sound(made.pcm), bar = 0.6, mapBar = null)
        val kept = listOf(0.5, 0.3).map { fr -> s.at(fr).let { k -> Known.Place(s.c[k], made.starts.getValue(k)) } }
        class At(val places: List<Known.Place>, val alpha: Double)
        val at = ArrayList<At>()
        val p = s.pair(earlier = Search.Kept(kept, 1.3, 0), third = { at += At(s.known.a, s.alpha) })
        assertTrue(p.accepted)
        assertFalse(p.outOfTime)
        assertEquals(5, p.found)
        assertEquals(1.0, p.alpha, 0.0)
        assertEquals("told once", 1, at.size)
        assertEquals("by the band number then taken", 1.0, at[0].alpha, 0.0)
        val three = listOf(11749.0 to 602.73, 19585.0 to 1039.46, 27409.0 to 1475.51)
        assertEquals("three places known when told", three.map { it.first }, at[0].places.map { it.ch })
        for ((i, e) in three.withIndex()) assertEquals("when told, place $i, its second", e.second, at[0].places[i].t, 0.1)
    }

    /**
     * Aiming by chapters, lengths only (search_check's THE CHAPTERS and THE AIM). A book of 900 characters of front
     * matter, ten chapters and 5,200 characters of back matter never read, against an audiobook's marks: 40 s of credits,
     * the chapters (the third in two marks, the sixth and seventh in one), 75 s of credits and a bonus of 1,500 s: trusted,
     * and the second it guesses for six characters beside the share of the whole's. The same book against files of 20
     * minutes: not trusted. Then what a pairing guesses from that laying (Known.tOf): with no place known the laying's own
     * second; with one place, moved by how far that place stands from it; with two, by the line between their distances
     * and the nearest's beyond them; and how wide it looks (Known.span): a quarter of an hour with no place, 3 minutes
     * while every place known stands within that of the aim, and with a third place more than that from it, as wide as
     * with no aim.
     */
    @Test fun aimsByChapters() {
        val sections = listOf(900, 14000, 22000, 30000, 12000, 26000, 18000, 16000, 24000, 20000, 28000, 5200).map { it.toDouble() }
        val marks = listOf(40, 1071, 1632, 905, 1370, 921, 1930, 2583, 1764, 1533, 2079, 75, 1500).map { it.toDouble() }
        val c = Chapters(sections, marks)
        assertTrue(c.trusted)
        assertEquals(9, c.runs.size)
        assertEquals(1.887, c.laid, 0.0005)
        assertEquals(1.196, c.rival, 0.0005)
        assertEquals(0.077390, c.pace, 0.0000005)
        val guesses = listOf(Triple(500, 75.94, 40.27), Triple(7900, 607.85, 636.20), Triple(51900, 3880.50, 4179.62),
            Triple(124900, 9388.41, 10058.47), Triple(200000, 15064.48, 16106.43), Triple(215000, 16220.30, 17314.41))
        for ((ch, byChapters, byShare) in guesses) {
            assertEquals("character $ch by chapters", byChapters, c.second(ch.toDouble()), 0.005)
            assertEquals("character $ch by the share of the whole", byShare, ch * marks.sum() / sections.sum(), 0.005)
        }
        val files = List(marks.sum().toInt() / 1200) { 1200.0 } + (marks.sum().toInt() % 1200).toDouble()
        val cut = Chapters(sections, files)
        assertEquals(15, files.size)
        assertFalse(cut.trusted)
        assertEquals(4, cut.runs.size)
        assertEquals(0.670, cut.laid, 0.0005)
        assertEquals(0.670, cut.rival, 0.0005)
        assertEquals(0.095375, cut.pace, 0.0000005)

        // The aim: three characters' seconds, and how wide a look round the second of them is.
        val k = Known(sections.sum(), marks.sum(), aim = c::second)
        fun told(what: String, seconds: List<Double>, span: Double) {
            for ((i, ch) in listOf(7900.0, 124900.0, 200000.0).withIndex()) assertEquals("$what: character $ch", seconds[i], k.tOf(ch), 0.005)
            assertEquals("$what: looked for", span, k.span(k.tOf(124900.0)), 0.5)
        }
        told("no place known", listOf(607.85, 9388.41, 15064.48), 900.0)
        k.add(51900.0, 3990.0)
        told("one place", listOf(717.35, 9497.91, 15173.98), 180.0)
        k.add(175000.0, 13080.0)
        told("two places", listOf(717.35, 9395.34, 15001.01), 180.0)
        k.add(100000.0, 7000.0)
        told("a third, more than a narrow look from the aim", listOf(717.35, 9029.82, 15001.01), 203.0)
    }

    /**
     * A pairing given the audiobook's marks (search_check's THE CHAPTERS, the made book). The made book's six sections
     * against the seconds each takes in the audiobook: its chapters are too short to tell one pace from another, so the
     * laying is not trusted, the pairing is not aimed, and it is the pairing of the sections alone.
     */
    @Test fun marksNotTrustedLeaveThePairingAsItWas() {
        val made = MADE
        val voice = SyncVoice { text -> sentence(text.substring(1, 6).toLong(), 1.0) }
        val cut = listOf(300, 170, 270, 300, 60, 400).runningFold(0) { a, k -> a + k }
        val sections = cut.zipWithNext { a, b -> made.sentences.subList(a, b).sumOf { it.length + 1 } }
        val edges = listOf(0.0) + cut.subList(1, cut.size - 1).map { made.starts.getValue(it) } + made.pcm.size / 16000.0
        val marks = edges.zipWithNext { a, b -> b - a }
        val c = Chapters(sections.map { it.toDouble() }, marks)
        assertEquals(6, marks.size)
        assertFalse(c.trusted)
        assertEquals(6, c.runs.size)
        assertEquals(2.000, c.laid, 0.0005)
        assertEquals(1.692, c.rival, 0.0005)
        assertEquals(0.054414, c.pace, 0.0000005)
        val pool = java.util.concurrent.Executors.newFixedThreadPool(4)
        val parallel = libri.core.sync.SyncParallel { count, task -> (0 until count).map { i -> pool.submit { task(i) } }.forEach { it.get() } }
        val s = Search(made.sentences, voice, sound(made.pcm), bar = 0.6, mapBar = null, parallel = parallel)
        val p = s.pair(sections, marks = marks)
        pool.shutdown()
        assertFalse("not aimed", p.aimed)
        assertTrue(p.accepted)
        assertFalse(p.outOfTime)
        assertNull(p.kept)
        assertEquals(5, p.found)
        assertEquals(1.0, p.alpha, 0.0)
        val ofTheSections = listOf(3930.0 to 166.81, 10193.0 to 516.06, 21281.0 to 1134.00, 27859.0 to 1500.61, 35231.0 to 1911.96)
        assertEquals(ofTheSections.map { it.first }, s.known.a.map { it.ch })
        for ((i, e) in ofTheSections.withIndex()) assertEquals("place $i, its second", e.second, s.known.a[i].t, 0.1)
    }

    /**
     * An aimed pairing (search_check's THE AIM IN A PAIRING). The made book in three sections of 400, 600 and 500
     * sentences against the seconds each takes: long enough to tell one pace from another, so the laying is trusted and
     * the pairing is aimed. Each look's guess (the second it looks round) is the laying's, moved through the places found,
     * and not the guess of the same pairing given no marks; both end with the same places. With a voice taking 0.75 made
     * seconds a sentence the aimed pairing ends out of time with two places; tried again from what it kept, given the
     * marks again and no clock, its looks are aimed again, through the two places kept, and it ends with the places of
     * the aimed pairing. The aim is the pairing's only: it is gone from the places known when the pairing ends.
     */
    @Test fun aimsAPairingByChapters() {
        val made = MADE
        val sound = sound(made.pcm)
        val voice = SyncVoice { text -> sentence(text.substring(1, 6).toLong(), 1.0) }
        val cut = listOf(400, 600, 500).runningFold(0) { a, k -> a + k }
        val sections = cut.zipWithNext { a, b -> made.sentences.subList(a, b).sumOf { it.length + 1 } }
        val edges = listOf(0.0) + cut.subList(1, cut.size - 1).map { made.starts.getValue(it) } + made.pcm.size / 16000.0
        val marks = edges.zipWithNext { a, b -> b - a }
        val c = Chapters(sections.map { it.toDouble() }, marks)
        assertTrue(c.trusted)
        assertEquals(3, c.runs.size)
        assertEquals(2.000, c.laid, 0.0005)
        assertEquals(0.848, c.rival, 0.0005)
        assertEquals(0.054414, c.pace, 0.0000005)
        val pool = java.util.concurrent.Executors.newFixedThreadPool(4)
        val parallel = libri.core.sync.SyncParallel { count, task -> (0 until count).map { i -> pool.submit { task(i) } }.forEach { it.get() } }
        // Each look as told: its sentence, the second it looked round, how wide each side. The first look's guess is the
        // laying's alone; the others' pass through places found, which may stand 0.1 s from the reference's.
        fun looks(what: String, s: Search, tries: List<Search.Try>, expected: List<Pair<Int, Double>>, first: Boolean) {
            assertEquals("$what: its looks", expected.map { it.first }, tries.map { t -> s.c.indexOfFirst { it == t.asked } })
            for ((i, e) in expected.withIndex()) {
                assertEquals("$what: look $i, the second it looks round", e.second, tries[i].guess, if (first && i == 0) 0.006 else 0.11)
                assertEquals("$what: look $i, how wide", 180.0, tries[i].span, 0.0)
            }
        }
        fun places(what: String, s: Search, expected: List<Pair<Double, Double>>) {
            assertEquals("$what: its places", expected.map { it.first }, s.known.a.map { it.ch })
            for ((i, e) in expected.withIndex()) assertEquals("$what: place $i, its second", e.second, s.known.a[i].t, 0.1)
            assertNull("$what: the aim is gone with the pairing", s.known.aim)
        }
        val five = listOf(3930.0 to 166.82, 12451.0 to 641.64, 19585.0 to 1039.43, 28062.0 to 1511.98, 35231.0 to 1911.96)

        val aimedTries = ArrayList<Search.Try>()
        val s = Search(made.sentences, voice, sound, bar = 0.6, mapBar = null, parallel = parallel, tried = { aimedTries += it })
        val p = s.pair(sections, marks = marks)
        assertTrue("aimed", p.aimed)
        assertTrue(p.accepted)
        assertEquals(5, p.found)
        assertEquals(1.0, p.alpha, 0.0)
        looks("aimed", s, aimedTries, listOf(752 to 1039.51, 480 to 641.86, 1077 to 1511.92, 150 to 199.14, 1353 to 1911.76), first = true)
        places("aimed", s, five)

        val plainTries = ArrayList<Search.Try>()
        val plain = Search(made.sentences, voice, sound, bar = 0.6, mapBar = null, parallel = parallel, tried = { plainTries += it })
        val q = plain.pair(sections)
        assertFalse("given no marks, not aimed", q.aimed)
        assertTrue(q.accepted)
        assertEquals(5, q.found)
        assertEquals(1.0, q.alpha, 0.0)
        looks("given no marks", plain, plainTries, listOf(150 to 213.85, 480 to 630.48, 752 to 1039.17, 1077 to 1511.94, 1353 to 1911.59), first = true)
        places("given no marks", plain, five)

        val clock = MadeClock(0.75, voice)
        val cutShort = Search(made.sentences, clock, sound, bar = 0.6, mapBar = null, parallel = parallel, outOfTime = { clock.now >= MINUTE })
        val m = cutShort.pair(sections, marks = marks)
        assertTrue("aimed", m.aimed)
        assertTrue("out of time", m.outOfTime)
        assertFalse(m.accepted)
        assertEquals(2, m.found)
        assertEquals(1.0, m.alpha, 0.0)
        assertEquals(60.0, clock.now, 1e-9)
        val kept = m.kept!!
        assertEquals(1.0, kept.alpha, 0.0)
        assertEquals("one of the first place's looks finished", 1, kept.looks)
        places("stopped at the minute", cutShort, listOf(12451.0 to 641.64, 19585.0 to 1039.43))
        assertEquals(cutShort.known.a.map { it.ch to it.t }, kept.places.map { it.ch to it.t })

        val againTries = ArrayList<Search.Try>()
        val again = Search(made.sentences, voice, sound, bar = 0.6, mapBar = null, parallel = parallel, tried = { againTries += it })
        val n = again.pair(sections, kept, marks)
        pool.shutdown()
        assertTrue("tried again, aimed again", n.aimed)
        assertTrue(n.accepted)
        assertFalse(n.outOfTime)
        assertNull(n.kept)
        assertEquals(5, n.found)
        assertEquals(1.0, n.alpha, 0.0)
        looks("tried again", again, againTries, listOf(1077 to 1511.92, 150 to 199.14, 1353 to 1911.76), first = false)
        places("tried again", again, five)
    }

    /**
     * An aimed pairing that ends by a throw, called off or its voice stopped, once its first place is known: the places
     * it leaves known carry no aim either, as at every other ending.
     */
    @Test fun aPairingEndedByAThrowLeavesNoAim() {
        val made = MADE
        val sound = sound(made.pcm)
        val cut = listOf(400, 600, 500).runningFold(0) { a, k -> a + k }
        val sections = cut.zipWithNext { a, b -> made.sentences.subList(a, b).sumOf { it.length + 1 } }
        val edges = listOf(0.0) + cut.subList(1, cut.size - 1).map { made.starts.getValue(it) } + made.pcm.size / 16000.0
        val marks = edges.zipWithNext { a, b -> b - a }
        assertTrue(Chapters(sections.map { it.toDouble() }, marks).trusted)

        var off = false
        val calledOff = Search(made.sentences, { text -> sentence(text.substring(1, 6).toLong(), 1.0) }, sound, bar = 0.6, mapBar = null, cancelled = { off })
        var thrown: Throwable? = null
        try { calledOff.pair(sections, marks = marks) { n -> if (n == 2) off = true } } catch (e: SyncCancelled) { thrown = e }
        assertNotNull("called off at its second place", thrown)
        assertEquals("the first place is known", 1, calledOff.known.a.size)
        assertNull("called off: the aim is gone with the pairing", calledOff.known.aim)

        var stop = false
        val voice = SyncVoice { text -> if (stop) throw VoiceStopped() else sentence(text.substring(1, 6).toLong(), 1.0) }
        val stopped = Search(made.sentences, voice, sound, bar = 0.6, mapBar = null)
        thrown = null
        try { stopped.pair(sections, marks = marks) { n -> if (n == 2) stop = true } } catch (e: VoiceStopped) { thrown = e }
        assertNotNull("its voice stopped at its second place", thrown)
        assertEquals("the first place is known", 1, stopped.known.a.size)
        assertNull("the voice stopped: the aim is gone with the pairing", stopped.known.aim)
    }

    /**
     * The phone's other voices at pairing's first place (search_check.py, THE VOICES): with a voice pitched 8% higher
     * first and the book's voice the other, the first place is found by the pitched voice, the place's window is laid
     * over each voice's reading of its minute by every band number, and the pairing goes on with the book's voice, which
     * fits best (0.465 and 0.385 by the reference): the five places of the first pairing. The other way round, the
     * book's voice is kept, reading nothing again.
     */
    @Test fun choosesTheVoiceAtTheFirstPlace() {
        val made = MADE
        val sound = sound(made.pcm)
        val book = SyncVoice { text -> sentence(text.substring(1, 6).toLong(), 1.0) }
        val pitched = SyncVoice { text -> sentence(text.substring(1, 6).toLong(), 1.0, pitch = 1.08) }
        val expected = listOf(3930.0 to 166.83, 11749.0 to 602.70, 19585.0 to 1039.43, 27409.0 to 1475.52, 35231.0 to 1911.97)
        for ((first, other, kept, fits) in listOf(
            Quad(pitched, book, 1, listOf(0.465, 0.385)),
            Quad(book, pitched, 0, listOf(0.385, 0.465)),
        )) {
            // The voice the pairing did not keep reads nothing after the choice: each sentence it reads is counted.
            var otherReads = 0
            var choiceMade = false
            val counted = SyncVoice { text -> if (choiceMade) otherReads++; other.read(text) }
            val s = Search(made.sentences, first, sound, bar = 0.6, mapBar = null, others = listOf(counted))
            val p = s.pair { n -> if (n == 2) choiceMade = true }
            assertTrue(p.accepted)
            assertEquals(5, p.found)
            assertEquals(1.0, p.alpha, 0.0)
            assertEquals("the voice kept", kept, s.chosen)
            assertEquals(2, s.voiceFits.size)
            for (k in 0..1) assertEquals("voice $k's best fit", fits[k], s.voiceFits[k], 0.0015)
            for ((i, e) in expected.withIndex()) {
                assertEquals("place $i, its character", e.first, s.known.a[i].ch, 1.0)
                assertEquals("place $i, its second", e.second, s.known.a[i].t, 0.1)
            }
            if (kept == 0) assertEquals("the voice not kept reads nothing after the first place", 0, otherReads)
        }
    }

    /**
     * search_check's THE FRONT MATTER IN A PAIRING: the made book's first 40 sentences are never read (the audiobook opens
     * on sentence 40), so their characters are front matter. Given them, with nothing to aim by, the guesses lay the
     * book's body over the sound: the first look, at 10%, is 5 s from where its sentence is read (the share of the whole
     * guesses 47 s late). It ends with the places of the first pairing.
     */
    @Test fun laysTheBodyOverTheSound() {
        val made = MADE
        val voice = SyncVoice { text -> sentence(text.substring(1, 6).toLong(), 1.0) }
        val pool = java.util.concurrent.Executors.newFixedThreadPool(4)
        val parallel = libri.core.sync.SyncParallel { count, task -> (0 until count).map { i -> pool.submit { task(i) } }.forEach { it.get() } }
        val tries = ArrayList<Search.Try>()
        val s = Search(made.sentences, voice, sound(made.pcm), bar = 0.6, mapBar = null, parallel = parallel, tried = { tries += it })
        assertEquals(1036.0, s.c[40], 0.0)
        val p = s.pair(front = s.c[40])
        pool.shutdown()
        assertTrue(p.accepted)
        assertEquals(5, p.found)
        assertEquals(1.0, p.alpha, 0.0)
        val looks = listOf(150 to 161.76, 451 to 603.85, 752 to 1039.54, 1052 to 1475.56, 1353 to 1911.52)
        assertEquals("its looks", looks.map { it.first }, tries.map { t -> s.c.indexOfFirst { it == t.asked } })
        for ((i, e) in looks.withIndex()) {
            assertEquals("look $i, the second it looks round", e.second, tries[i].guess, if (i == 0) 0.006 else 0.11)
            assertEquals("look $i, how wide", 180.0, tries[i].span, 0.0)
        }
        val five = listOf(3930.0 to 166.82, 11749.0 to 602.71, 19585.0 to 1039.44, 27409.0 to 1475.52, 35231.0 to 1911.96)
        assertEquals(five.map { it.first }, s.known.a.map { it.ch })
        for ((i, e) in five.withIndex()) assertEquals("place $i, its second", e.second, s.known.a[i].t, 0.1)
    }

    /**
     * Another voice that stops answering at the first place (VoiceStopped) is passed over: the pairing goes on with the
     * voice given, as with no other.
     */
    @Test fun passesOverAnotherVoiceThatStops() {
        val made = MADE
        val book = SyncVoice { text -> sentence(text.substring(1, 6).toLong(), 1.0) }
        val stops = SyncVoice { throw VoiceStopped() }
        val s = Search(made.sentences, book, sound(made.pcm), bar = 0.6, mapBar = null, others = listOf(stops))
        val p = s.pair()
        assertTrue(p.accepted)
        assertEquals(5, p.found)
        assertEquals("the voice given kept", 0, s.chosen)
        assertTrue("the voice that stopped has no fit: ${s.voiceFits}", s.voiceFits[1].isNaN())
    }

    private data class Quad<A, B, C, D>(val a: A, val b: B, val c: C, val d: D)

    /**
     * A voice pitched 8% higher than the narrator fits only with the bands moved (at 1.1: 0.40, at 1.0: 1.29, by the
     * reference's code): with nothing to aim by, pairing makes the 3-minute look at 10% by every band number first, then
     * the 3-minute look at the middle, 30% and 70% by the first band number, then tries every other band number at a
     * place's 3-minute look before its 15-minute look, and at the three places before it looks 45 minutes each side, so
     * the first place is found by 10%'s narrow look by 1.1 with only its stretch decoded (here the guesses are good).
     */
    @Test fun triesEveryBandNumberBeforeTheWidestLook() {
        val made = MADE
        val voice = SyncVoice { text -> sentence(text.substring(1, 6).toLong(), 1.0, pitch = 1.08) }
        // Each stretch held, as one run of reads.
        val held = ArrayList<LongArray>()
        val sound = object : SyncSound {
            override val samples: Long = made.pcm.size.toLong()
            override fun read(from: Long, count: Int): ShortArray {
                val last = held.lastOrNull()
                if (last != null && last[1] == from) last[1] = from + count else held += longArrayOf(from, from + count)
                return made.pcm.copyOfRange(from.toInt(), minOf(made.pcm.size, from.toInt() + count))
            }
        }
        val pool = java.util.concurrent.Executors.newFixedThreadPool(4)
        val parallel = libri.core.sync.SyncParallel { count, task -> (0 until count).map { i -> pool.submit { task(i) } }.forEach { it.get() } }
        val s = Search(made.sentences, voice, sound, bar = 0.6, mapBar = null, parallel = parallel)
        var soundAtSecond = -1.0
        val p = s.pair { n -> if (n == 2) soundAtSecond = s.soundS }
        pool.shutdown()
        assertTrue("one 3-minute stretch decoded before the second place, no more: $soundAtSecond s", soundAtSecond in 195.0..(2 * 195.0 + 1))
        assertTrue("accepted: ${p.found} found, bands ${p.alpha}, fits ${p.fits}", p.accepted)
        assertTrue("the bands moved: ${p.alpha}", p.alpha != 1.0)
        val widest = held.maxOf { it[1] - it[0] } / 16000.0
        assertTrue("a stretch of $widest s held: wider than 15 minutes each side", widest <= 2 * 915.0)
    }

    /**
     * The voice is told at once every sentence pairing's five places will read, so it can read them while the search decodes
     * and lays; the sound is told each 3-minute stretch before it is read, so it can decode while the voice reads, and
     * the first place's four 3-minute stretches (10%, the middle, 30% and 70%: nothing aims) at once, before any is read.
     * Neither changes what is found.
     */
    @Test fun tellsTheVoiceAndTheSoundAhead() {
        val made = MADE
        val calls = ArrayList<String>()
        val ahead = ArrayList<String>()
        val voice = object : SyncVoice {
            override fun read(sentence: String): ShortArray {
                calls += "read"
                return sentence(sentence.substring(1, 6).toLong(), 1.0)
            }
            override fun ahead(sentences: List<String>) {
                calls += "ahead"
                ahead += sentences
            }
        }
        val readied = ArrayList<LongArray>()
        var readiedFirst: List<LongArray>? = null
        val sound = object : SyncSound {
            override val samples: Long = made.pcm.size.toLong()
            override fun read(from: Long, count: Int): ShortArray {
                if (readiedFirst == null) readiedFirst = readied.toList()
                if (readied.none { it[0] <= from && from < it[1] }) calls += "unready read at $from"
                return made.pcm.copyOfRange(from.toInt(), minOf(made.pcm.size, from.toInt() + count))
            }
            override fun prepare(from: Long, to: Long) { readied += longArrayOf(from, to) }
        }
        val s = Search(made.sentences, voice, sound, bar = 0.6, mapBar = null)
        val p = s.pair()
        assertTrue(p.accepted)
        assertEquals("ahead", calls.first())
        for (fr in listOf(0.5, 0.3, 0.7, 0.1, 0.9)) {
            val i = s.c.indexOfFirst { it >= fr * s.c.last() }
            assertTrue("the sentence at ${fr * 100}% told ahead", made.sentences[i] in ahead)
        }
        for (fr in listOf(0.1, 0.5, 0.3, 0.7)) {
            val guess = (s.c.first { it >= fr * s.c.last() } / s.c.last() * made.pcm.size).toLong()
            assertTrue("the 3-minute stretch at ${fr * 100}% readied before the first read",
                readiedFirst!!.any { it[0] + 180 * 16000 <= guess && guess <= it[1] - 180 * 16000 })
        }
        assertEquals("every stretch first read was readied", emptyList<String>(), calls.filter { it.startsWith("unready") }.take(3))
        assertEquals(5, p.found)
    }

    /**
     * search_check's THE ANCHOR: the book with a voice that reads sentences 744 to 747 as sentences 5744 to 5747, some
     * 20 s of other sound ending 10 s before the middle's place (sentence 752). No window on that sentence fits; one window
     * of its look does, and the sentence beginning nearest that window's middle (759) is believed with the minute round it
     * read, its own window under the bar and a window beside it agreeing: the middle's place is that sentence's, and its
     * look says so. Accepted with five places, in order.
     */
    @Test fun takesAPlaceOnAnotherSentenceOfItsMinute() {
        val made = MADE
        val off = SyncVoice { text -> text.substring(1, 6).toLong().let { k -> sentence(if (k in 744L..747L) 5000 + k else k, 1.0) } }
        val tries = ArrayList<Search.Try>()
        val s = Search(made.sentences, off, sound(made.pcm), bar = 0.6, mapBar = null, tried = { tries += it })
        assertEquals(listOf(752, 451, 1052, 150, 1353), listOf(0.5, 0.3, 0.7, 0.1, 0.9).map { s.at(it) })
        val p = s.pair()
        assertTrue(p.accepted)
        assertFalse(p.outOfTime)
        assertEquals(5, p.found)
        assertEquals(1.0, p.alpha, 0.0)
        val expected = listOf(150 to 166.83, 451 to 602.70, 759 to 1049.31, 1052 to 1475.52, 1353 to 1911.96)
        assertEquals(listOf(3930.0, 11749.0, 19761.0, 27409.0, 35231.0), expected.map { s.c[it.first] })
        assertEquals(expected.size, s.known.a.size)
        for ((i, e) in expected.withIndex()) {
            assertEquals("place $i, its sentence", s.c[e.first], s.known.a[i].ch, 0.0)
            assertEquals("place $i, its second", e.second, s.known.a[i].t, 0.1)
        }
        assertTrue(s.known.inOrder())
        val taken = tries.filter { !it.other.isNaN() }
        assertEquals("one look found its place on another sentence", 1, taken.size)
        assertNull(taken[0].why)
        assertEquals("asked for the middle's sentence", s.c[752], taken[0].asked, 0.0)
        assertEquals("found on sentence 759", s.c[759], taken[0].other, 0.0)
        assertTrue("every other look that found, found its own sentence", tries.count { it.why == null } == 5)
    }

    /**
     * search_check's THE LAST BAND NUMBER: the book paired with 1.2 given as the number this voice last ended with. The
     * first place's looks try 1.2 first, then 1.0, 1.1, 0.9, 1.3, 0.8; the places and the number chosen are those of the
     * first pairing. With a voice taking 0.75 s a sentence it ends out of time with two places (at 10% and 30%, by 1.0,
     * found at the second look), keeping them; tried again from that with nothing else given, it ends with the places of
     * the first pairing. A try given what a try that found no place kept (by 1.2, two looks finished) goes on down the
     * same list: its first look is the third of it, at 10% by 1.1.
     */
    @Test fun triesTheVoicesLastBandNumberFirst() {
        val made = MADE
        val sound = sound(made.pcm)
        val voice = SyncVoice { text -> sentence(text.substring(1, 6).toLong(), 1.0) }
        val pool = java.util.concurrent.Executors.newFixedThreadPool(4)
        val parallel = libri.core.sync.SyncParallel { count, task -> (0 until count).map { i -> pool.submit { task(i) } }.forEach { it.get() } }
        val expected = listOf(3930.0 to 166.83, 11749.0 to 602.70, 19585.0 to 1039.43, 27409.0 to 1475.52, 35231.0 to 1911.97)
        fun places(what: String, s: Search) {
            assertEquals(what, expected.size, s.known.a.size)
            for ((i, e) in expected.withIndex()) {
                assertEquals("$what, place $i, its character", e.first, s.known.a[i].ch, 1.0)
                assertEquals("$what, place $i, its second", e.second, s.known.a[i].t, 0.1)
            }
        }

        val tries = ArrayList<Search.Try>()
        val s = Search(made.sentences, voice, sound, bar = 0.6, mapBar = null, parallel = parallel, tried = { tries += it })
        val p = s.pair(last = 1.2)
        assertTrue(p.accepted)
        assertEquals(5, p.found)
        assertEquals(1.0, p.alpha, 0.0)
        places("1.2 tried first", s)
        assertEquals("the first look by the voice's last number", 1.2, tries.first().alpha, 0.0)

        val clock = MadeClock(0.75, voice)
        val cut = Search(made.sentences, clock, sound, bar = 0.6, mapBar = null, parallel = parallel, outOfTime = { clock.now >= MINUTE }).pair(last = 1.2)
        assertTrue("out of time", cut.outOfTime)
        assertFalse(cut.accepted)
        assertEquals(2, cut.found)
        assertEquals(1.0, cut.alpha, 0.0)
        assertEquals(60.0, clock.now, 1e-9)
        val kept = cut.kept!!
        assertEquals(listOf(3930.0, 11749.0), kept.places.map { it.ch })
        assertEquals(166.83, kept.places[0].t, 0.1)
        assertEquals(602.70, kept.places[1].t, 0.1)
        assertEquals(1.0, kept.alpha, 0.0)
        assertEquals("two of the first place's looks finished", 2, kept.looks)

        val again = Search(made.sentences, voice, sound, bar = 0.6, mapBar = null, parallel = parallel)
        val n = again.pair(earlier = kept)
        assertTrue(n.accepted)
        assertFalse(n.outOfTime)
        assertEquals(5, n.found)
        assertEquals(1.0, n.alpha, 0.0)
        places("tried again", again)

        val noneTries = ArrayList<Search.Try>()
        val none = Search(made.sentences, voice, sound, bar = 0.6, mapBar = null, parallel = parallel, tried = { noneTries += it })
        val z = none.pair(earlier = Search.Kept(emptyList(), 1.2, 2))
        pool.shutdown()
        assertTrue(z.accepted)
        assertEquals(5, z.found)
        assertEquals(1.0, z.alpha, 0.0)
        assertEquals("its first look is the third of the list that began with 1.2", 1.1, noneTries.first().alpha, 0.0)
        assertEquals("at 10%", none.c[none.at(0.1)], noneTries.first().asked, 0.0)
        assertEquals("round its guess", 213.85, noneTries.first().guess, 0.006)
        assertEquals(180.0, noneTries.first().span, 0.0)
    }

    /**
     * The neighbor rule's mirror, through a jump to the audiobook (search_check's THE MIRROR asks the rule directly; the
     * reference run on this same sound gives these numbers). The 12 s of sound from 10 s after sentence 900 begins are
     * another sound, and the places known stand 1.5 s early, so the look's windows stand 1.3 and 11.3 s before the
     * sentence (the guess is the places' line between them). Both fit (the bar at 0.66 here); the window laid on the
     * sentence itself, a third of it the other sound, does not. The sentence's start is read from the window 1.3 s before
     * it, which holds it 16.3 s inside, the one 10 s before that agreeing: found at 1251.28, and said to be read so.
     */
    @Test fun readsASentenceFromAWindowBesideItsOwn() {
        val made = MADE
        val pcm = made.pcm.copyOf()
        val other = (0 until 12).map { sentence(9000L + it, 1.15) }.reduce { a, b -> a + b }
        val from = Math.round((made.starts.getValue(900) + 10.0) * 16000).toInt()
        for (i in 0 until 12 * 16000) pcm[from + i] = other[i]
        val places = listOf(3930.0 to 166.81, 11749.0 to 602.70, 19585.0 to 1039.43, 27409.0 to 1475.53, 35231.0 to 1911.96)
            .map { Known.Place(it.first, it.second - 1.5) }
        val s = Search(made.sentences, SyncVoice { text -> sentence(text.substring(1, 6).toLong(), 1.0) }, sound(pcm), places = places, bar = 0.66, mapBar = null)
        val r = s.toAudio(900)
        assertNotNull("found from a window beside its own", r)
        assertTrue(r!!.mirrored)
        assertEquals(900, r.sentence)
        assertEquals(1251.28, r.start, 0.1)
        assertEquals(1, r.agree)
        assertEquals(0.622, r.fit, 0.02)
        assertFalse(r.wide)
        // The same sound unspoiled: the sentence's own window fits, and nothing is read from beside it.
        val plain = Search(made.sentences, SyncVoice { text -> sentence(text.substring(1, 6).toLong(), 1.0) }, sound(made.pcm), places = places, bar = 0.66, mapBar = null)
        val q = plain.toAudio(900)
        assertNotNull(q)
        assertFalse(q!!.mirrored)
        assertEquals(1251.28, q.start, 0.1)
    }

    /**
     * A jump reads a window of the book, but guesses at the whole book's pace: with one place known, a character 2,000
     * after it is guessed 2,000 characters of the whole book's seconds later, not of the window's.
     */
    @Test fun aJumpGuessesAtTheWholeBooksPace() {
        val made = MADE
        val sound = sound(made.pcm)
        val window = made.sentences.subList(600, 900)
        val whole = made.sentences.sumOf { it.length + 1 }.toDouble()
        val s = Search(window, SyncVoice { text -> sentence(text.substring(1, 6).toLong(), 1.0) }, sound, places = listOf(Known.Place(1000.0, 900.0)),
            bar = 0.6, mapBar = null, wholeChars = whole)
        assertEquals(900.0 + 2000.0 * s.dur / whole, s.known.tOf(3000.0), 0.01)
    }

    /**
     * A jump to the book reads only a window of it: a second whose place, as guessed, lies past the window's sentences
     * misses with its own reason, and reads nothing at the window's edge as if it were there.
     */
    @Test fun aGuessOutsideTheWindowSaysSo() {
        val made = MADE
        val sound = sound(made.pcm)
        val base = made.sentences.subList(0, 600).sumOf { it.length + 1 }.toDouble()
        val whole = made.sentences.sumOf { it.length + 1 }.toDouble()
        val places = listOf(3930.0 to 166.81, 11749.0 to 602.70, 19585.0 to 1039.43, 27409.0 to 1475.53, 35231.0 to 1911.96)
            .map { Known.Place(it.first - base, it.second) }
        val read = ArrayList<String>()
        val s = Search(made.sentences.subList(600, 900), SyncVoice { text -> read += text; sentence(text.substring(1, 6).toLong(), 1.0) }, sound,
            places = places, bar = 0.6, mapBar = null, wholeChars = whole)
        assertNull(s.toBook(1800.0))
        assertEquals(Search.Miss.PAST_TEXT, s.missed!!.why)
        assertEquals("nothing read", 0, read.size)
    }

    /** A place later in the book but earlier in the sound breaks the order of the places known, and is said to. */
    @Test fun tellsAPlaceOutOfOrder() {
        val k = Known(40000.0, 2100.0, listOf(Known.Place(3930.0, 166.81), Known.Place(19585.0, 1039.43), Known.Place(35231.0, 1911.96)))
        assertTrue(k.inOrder())
        k.add(11749.0, 602.70)
        assertTrue(k.inOrder())
        k.add(27409.0, 900.0)
        assertFalse(k.inOrder())
    }

    /**
     * At pairing, a place whose character and second run against the order of the places found before it is not kept.
     * A stand-in audiobook read out of order: 80 sentences round the book's 70%, then 80 round its middle, about four
     * minutes in all. The middle is found first, in the sound's second half; the look at 70%, guessed just after it,
     * reaches the sound's first half and finds the place there, before the middle. It is refused at its look among the
     * other places and again at the last try; within each, a step that finds it out of order goes on to the next step
     * (the review of 20 December, 1.4), which finds the same place again: told four times, always that place.
     */
    @Test fun refusesAPlaceOutOfOrderAtPairing() {
        val made = MADE
        val c = made.sentences.runningFold(0) { a, x -> a + x.length + 1 }
        fun sentenceAt(fr: Double) = c.indexOfFirst { it >= fr * c.last() }
        fun passage(k: Int) = made.pcm.copyOfRange(Math.round(made.starts.getValue(k - 40) * 16000).toInt(), Math.round(made.starts.getValue(k + 40) * 16000).toInt())
        val middle = sentenceAt(0.5)
        val late = sentenceAt(0.7)
        val first = passage(late)
        val s = Search(made.sentences, SyncVoice { text -> sentence(text.substring(1, 6).toLong(), 1.0) }, sound(first + passage(middle)), bar = 0.6, mapBar = null)
        val p = s.pair()
        assertTrue("the places found run in order: ${s.known.a.map { "${it.ch} at ${it.t}" }}", s.known.inOrder())
        assertTrue("the place at 70% is not kept", s.known.a.none { abs(it.ch - c[late]) < 0.5 })
        val middleAt = first.size / 16000.0 + made.starts.getValue(middle) - made.starts.getValue(middle - 40)
        assertEquals("the middle, kept", listOf(c[middle].toDouble()), s.known.a.map { it.ch })
        assertEquals("the middle, where the sound has it", middleAt, s.known.a[0].t, 0.5)
        assertFalse(p.accepted)
        assertEquals("told at each step that finds it, twice a try, at both tries", 4, p.unordered.size)
        for (u in p.unordered) {
            assertEquals(0.7, u.share, 0.0)
            assertEquals(c[late].toDouble(), u.ch, 0.0)
            assertEquals("where the sound has it", made.starts.getValue(late) - made.starts.getValue(late - 40), u.t, 0.5)
        }
    }

    /**
     * Every look is told, in the order pairing makes them. A wrong book, with nothing to aim by: the 3-minute look at 10%
     * by every band number; the 3-minute look at the middle, 30% and 70% by the first band number; then at each of the
     * three, the 3-minute look by the other five, then the 15-minute look by the six; then the 45-minute look at the
     * middle by the six. Each says why it found nothing, the best fit it laid, and how far that window stood from the
     * second guessed: refused. A look that finds its place says so, with its window near the guess. With the minute
     * (search_check's THE MINUTE, the wrong book), a voice taking 0.5 made seconds a sentence: the clock reaches 60 before
     * its looks run out, eight of them finished: out of time, with no place. It never reaches a third place
     * (search_check's THE THIRD PLACE, THE WRONG BOOK): none is told.
     */
    @Test fun tellsEveryLook() {
        val made = MADE
        val sound = sound(made.pcm)
        val other = SyncVoice { text -> sentence(5000 + text.substring(1, 6).toLong(), 1.0) }
        val tries = ArrayList<Search.Try>()
        val wrong = Search(made.sentences, other, sound, bar = 0.6, mapBar = null, tried = { tries += it })
        val p = wrong.pair()
        assertFalse(p.accepted)
        assertFalse("refused, not out of time", p.outOfTime)
        assertNull(p.kept)
        val bands = listOf(1.0, 1.1, 0.9, 1.2, 1.3, 0.8)
        val three = listOf(0.5, 0.3, 0.7)
        // Sideways before wide (item 18): after the first three, those three narrow by the first band number 180 s of
        // reading on and back, before any look of 15 or 45 minutes (10% and 90% where the other places are, 3.1 of the
        // review of 20 December).
        val aside = listOf(0.57, 0.43, 0.37, 0.23, 0.77, 0.63).map { Triple(it, 180.0, 1.0) }
        val order = bands.map { Triple(0.1, 180.0, it) } + three.map { Triple(it, 180.0, 1.0) } + aside +
            three.flatMap { at -> bands.drop(1).map { Triple(at, 180.0, it) } + bands.map { Triple(at, 900.0, it) } } +
            bands.map { Triple(0.5, 2700.0, it) }
        assertEquals(order, tries.map { Triple(Math.round(it.asked / wrong.c.last() * 100) / 100.0, it.span, it.alpha) })
        for (t in tries) {
            assertEquals(Search.Miss.NO_FIT, t.why)
            assertTrue("its best fit, ${t.best}, is over the bar", t.best >= 0.6)
            assertTrue("how far its best window stood: ${t.off}", abs(t.off) <= t.span)
        }

        val clock = MadeClock(0.5, other)
        var thirds = 0
        val timed = Search(made.sentences, clock, sound, bar = 0.6, mapBar = null, outOfTime = { clock.now >= MINUTE }).pair(third = { thirds++ })
        assertEquals("the wrong book never reaches a third place", 0, thirds)
        assertTrue("out of time", timed.outOfTime)
        assertFalse(timed.accepted)
        assertEquals(0, timed.found)
        val kept = timed.kept!!
        assertTrue("no place", kept.places.isEmpty())
        assertEquals(1.0, kept.alpha, 0.0)
        assertEquals("eight of the first place's looks finished", 8, kept.looks)
        assertEquals(60.0, clock.now, 1e-9)

        val places = listOf(3930.0 to 166.81, 11749.0 to 602.70, 19585.0 to 1039.43, 27409.0 to 1475.53, 35231.0 to 1911.96)
            .map { Known.Place(it.first, it.second) }
        val found = ArrayList<Search.Try>()
        val right = Search(made.sentences, SyncVoice { text -> sentence(text.substring(1, 6).toLong(), 1.0) }, sound, places = places, bar = 0.6, mapBar = null,
            tried = { found += it })
        assertNotNull(right.toAudio(500))
        assertEquals(1, found.size)
        assertNull(found[0].why)
        assertTrue("found ${found[0].off} s from the guess", abs(found[0].off) < 15.0)
    }

    /**
     * A jump that finds nothing says why, for the Sync log: which step refused it, the place it guessed (a second going
     * to the sound, a character going to the book), and the best fit any window gave. A jump that finds a place leaves
     * nothing missed.
     */
    @Test fun saysWhyAJumpFoundNothing() {
        val made = MADE
        val sound = sound(made.pcm)
        val places = listOf(3930.0 to 166.81, 11749.0 to 602.70, 19585.0 to 1039.43, 27409.0 to 1475.53, 35231.0 to 1911.96)
            .map { Known.Place(it.first, it.second) }
        val wrong = Search(made.sentences, SyncVoice { text -> sentence(5000 + text.substring(1, 6).toLong(), 1.0) }, sound, places = places, bar = 0.6, mapBar = null)
        assertNull(wrong.toAudio(500))
        val a = wrong.missed!!
        assertEquals(Search.Miss.NO_FIT, a.why)
        assertEquals(wrong.known.tOf(wrong.c[500]), a.guess, 0.01)
        assertTrue("its best fit, ${a.best}, is over the bar", a.best >= 0.6)
        assertNull(wrong.toBook(1000.0))
        val b = wrong.missed!!
        assertEquals(Search.Miss.NO_FIT, b.why)
        assertEquals(wrong.known.chOf(1000.0), b.guess, 0.5)
        assertTrue(b.best >= 0.6)

        val right = Search(made.sentences, SyncVoice { text -> sentence(text.substring(1, 6).toLong(), 1.0) }, sound, places = places, bar = 0.6, mapBar = null)
        assertNull(right.toAudio(1499))
        assertNotNull("a sentence the sound does not reach says why", right.missed)
        assertNotNull(right.toAudio(500))
        assertNull("a place found leaves nothing missed", right.missed)
    }

    /**
     * A jump to the book at a second whose own window does not fit (from 5 s after it, twelve seconds of another
     * recording, and the pair's guess 15 s early, so the voice's minute ends inside that window) reads that second from
     * the window 10 s before it, which holds it well inside and fits, when another window agrees: the sentence spoken
     * there, as the clean sound gives it (1,000 s: sentence 724, from 998.42 s). The reference's code, so changed, gives
     * the same; as it was, nothing.
     */
    @Test fun readsASecondFromTheWindowBesideIt() {
        val made = MADE
        val pcm = made.pcm.copyOf()
        val other = sentence(9000, 1.15) + sentence(9001, 1.15) + sentence(9002, 1.15)
        val from = 1005 * 16000
        for (i in from until 1017 * 16000) pcm[i] = other[(i - from) % other.size]
        val places = listOf(3930.0 to 166.81, 11749.0 to 602.70, 19585.0 to 1039.43, 27409.0 to 1475.53, 35231.0 to 1911.96)
            .map { Known.Place(it.first, it.second + 15.0) }
        val s = Search(made.sentences, SyncVoice { text -> sentence(text.substring(1, 6).toLong(), 1.0) }, sound(pcm), places = places, bar = 0.6, mapBar = null)
        val r = s.toBook(1000.0)
        assertNotNull("found from the window beside it", r)
        assertEquals(724, r!!.sentence)
        assertEquals(998.42, r.start!!, 0.2)
        assertTrue("another window agrees", r.agree >= 1)
    }

    /**
     * A jump to the sound that has settled lays the two windows 10 s each side of its place to see whether they agree.
     * The two layings are handed to the phone's cores together, as a look's are: after the look's cheap layings and its
     * full ones, one more run of two.
     */
    @Test fun laysTheTwoAgreeingWindowsSideBySide() {
        val made = MADE
        val places = listOf(3930.0 to 166.81, 11749.0 to 602.70, 19585.0 to 1039.43, 27409.0 to 1475.53, 35231.0 to 1911.96).map { Known.Place(it.first, it.second) }
        val runs = ArrayList<Int>()
        val parallel = libri.core.sync.SyncParallel { count, task -> runs += count; for (i in 0 until count) task(i) }
        val s = Search(made.sentences, SyncVoice { text -> sentence(text.substring(1, 6).toLong(), 1.0) }, sound(made.pcm), places = places, bar = 0.6, mapBar = null, parallel = parallel)
        val r = s.toAudio(500)
        assertNotNull(r)
        assertEquals(672.05, r!!.start, 0.1)
        assertEquals("both agree", 2, r.agree)
        assertEquals("the look's cheap layings, its full ones, then the two agreeing", 3, runs.size)
        assertEquals(37, runs[0])
        assertEquals(2, runs[2])
    }

    /**
     * When no narrow or wide look finds a first place, the one look 45 minutes each side of the middle is tried by every
     * band number, the sound held once. Here the audiobook runs 4,000 s of other tones past the book's end, so every guess
     * is early by more than a quarter of an hour, and the voice is pitched 8% higher, so it fits only with the bands moved
     * (at 1.1): the pair is still made, every place where the clean sound has it.
     */
    @Test fun triesTheWidestLookByEveryBandNumber() {
        val made = MADE
        val tail = sentence(9100, 1.15) + sentence(9101, 1.15) + sentence(9102, 1.15)
        val sound = object : SyncSound {
            override val samples: Long = made.pcm.size + 4000L * 16000
            override fun read(from: Long, count: Int): ShortArray {
                val to = minOf(samples, from + count)
                return ShortArray(maxOf(0L, to - from).toInt()) { k ->
                    val i = from + k
                    if (i < made.pcm.size) made.pcm[i.toInt()] else tail[((i - made.pcm.size) % tail.size).toInt()]
                }
            }
        }
        val voice = SyncVoice { text -> sentence(text.substring(1, 6).toLong(), 1.0, pitch = 1.08) }
        val pool = java.util.concurrent.Executors.newFixedThreadPool(4)
        val parallel = libri.core.sync.SyncParallel { count, task -> (0 until count).map { i -> pool.submit { task(i) } }.forEach { it.get() } }
        val s = Search(made.sentences, voice, sound, bar = 0.6, mapBar = null, parallel = parallel)
        val p = s.pair()
        pool.shutdown()
        assertTrue("paired", p.accepted)
        assertEquals(1.1, p.alpha, 1e-9)
        for (place in s.known.a) {
            val k = s.c.indexOfFirst { abs(it - place.ch) < 0.5 }
            assertEquals("the place at sentence $k", made.starts.getValue(k), place.t, 0.5)
        }
    }

    /**
     * After a jump, forget() lets go of everything big the search made: the voice's reading, the sound held, and every
     * laying's buffers, the search's own among them (a byte a cell, megabytes for a full laying). What stays is small: the
     * sentences' places and the plain bands.
     */
    @Test fun forgetLetsGoOfTheLayingsBuffers() {
        val made = MADE
        val places = listOf(3930.0 to 166.81, 11749.0 to 602.70, 19585.0 to 1039.43, 27409.0 to 1475.53, 35231.0 to 1911.96).map { Known.Place(it.first, it.second) }
        val s = Search(made.sentences, SyncVoice { text -> sentence(text.substring(1, 6).toLong(), 1.0) }, sound(made.pcm), places = places, bar = 0.6, mapBar = null)
        assertNotNull(s.toAudio(500))
        assertTrue("a jump holds megabytes", heldBytes(s) > 4_000_000)
        s.forget()
        assertTrue("forgotten, it holds ${heldBytes(s)} bytes", heldBytes(s) < 500_000)
    }

    /** The bytes of every array of numbers the search holds in its own classes (not the sentences, the voice or the sound given to it). */
    private fun heldBytes(root: Any): Long {
        val seen = java.util.IdentityHashMap<Any, Boolean>()
        fun of(x: Any?): Long {
            if (x == null || seen.put(x, true) != null) return 0
            return when (x) {
                is ByteArray -> x.size.toLong()
                is ShortArray -> 2L * x.size
                is IntArray -> 4L * x.size
                is FloatArray -> 4L * x.size
                is DoubleArray -> 8L * x.size
                is BooleanArray -> x.size.toLong()
                is Array<*> -> x.sumOf { of(it) }
                is Map<*, *> -> x.values.sumOf { of(it) }
                is Iterable<*> -> if (x === (root as Search).sentences) 0 else x.sumOf { of(it) }
                else -> {
                    var sum = 0L
                    var k: Class<*>? = x.javaClass
                    while (k != null && k.name.startsWith("libri.core.sync.")) {
                        for (f in k.declaredFields) {
                            if (java.lang.reflect.Modifier.isStatic(f.modifiers) || f.type.isPrimitive) continue
                            f.isAccessible = true
                            sum += of(f.get(x))
                        }
                        k = k.superclass
                    }
                    sum
                }
            }
        }
        return of(root)
    }

    private companion object {
        val MADE by lazy { SyncSearchTest().make() }
        const val N = 1500
        const val MASK = 0xFFFFFFFFL
        /** The reference's minute (phone_search.py's MINUTE): its made clocks stop the search at 60 of their seconds. */
        const val MINUTE = 60.0
    }
}
