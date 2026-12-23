package libri.core

import libri.core.sync.SyncParallel
import libri.core.sync.SyncText
import libri.core.sync.beads.BeadMap
import libri.core.sync.beads.BeadPath
import libri.core.sync.beads.BeadSearch
import libri.core.sync.beads.BeadText
import libri.core.sync.beads.Beads
import libri.core.sync.beads.Hearing
import libri.core.sync.beads.Letters
import libri.core.sync.beads.PartSearch
import libri.core.sync.beads.PlainRows
import libri.core.sync.beads.Threading
import libri.core.sync.beads.Spoken
import libri.engine.place.Place
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.Random
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs

/** Pairing by the sound (core's beads): letters to beads, a made reading found in a made book, and its map. */
class BeadsTest {
    /** Four threads, as a phone's pairing has. */
    private val beside = object : SyncParallel {
        override fun run(count: Int, task: (Int) -> Unit) {
            val next = AtomicInteger()
            val failed = AtomicReference<Throwable>()
            List(4) { Thread { try { while (failed.get() == null) { val i = next.getAndIncrement(); if (i >= count) break; task(i) } } catch (e: Throwable) { failed.set(e) } }.also { it.start() } }.forEach { it.join() }
            failed.get()?.let { throw it }
        }
    }

    private fun kinds(s: String, letters: Letters = Letters.ENGLISH) = ArrayList<Int>().also { out -> Beads.of(s, letters) { k, _ -> out += k } }

    @Test fun lettersBecomeTheBeadsOfTheirSounds() {
        assertEquals(listOf(Beads.STOP, Beads.VOWEL, Beads.PAUSE), kinds("the"))
        assertEquals(listOf(Beads.HISS, Beads.VOWEL, Beads.VOWEL, Beads.PAUSE), kinds("sea."))
        assertEquals(kinds("dont"), kinds("don't"))
        assertEquals(kinds("SHIP"), kinds("ship"))
    }

    @Test fun aWordKnowsItsFirstBeadAndItsNumber() {
        val w = Beads.words("The — cat, sat.", Letters.ENGLISH)
        assertEquals(listOf("The", "—", "cat,", "sat."), w.map { "The — cat, sat.".substring(it.start, it.end) })
        assertEquals(listOf(0, 2, 3, 7), w.map { it.bead })
        assertEquals(listOf(0, 1, 2, 3), w.map { it.nth })
        // No sound of its own: it has no bead, and the ones after it keep their numbers.
        assertEquals(listOf(0, 2), Beads.words("cat 12 sat", Letters.ENGLISH).map { it.nth })
    }

    @Test fun aLanguageHasItsOwnLettersOrTheGeneralOnes() {
        assertEquals(listOf(Letters.ENGLISH, Letters.ROMANIAN, Letters.SPANISH, Letters.GENERAL, Letters.GENERAL),
            listOf("en-GB", "ro", "ES", "de", "").map { Letters.of(it) })
        // The kinds the reference's letters.py gives.
        fun row(s: String, letters: Letters) = kinds(s, letters).joinToString("")
        assertEquals("2020143013030103001230104", row("Che ghem, ger și cenușă în țară.", Letters.ROMANIAN))
        assertEquals("020420201104002010201204", row("Hijo, ¿qué guerra? Llegó la gente.", Letters.SPANISH))
        assertEquals("201233010321033014310200320201400304", row("Fünf schöne Straßen, žluťoučký kůň — où ça?", Letters.GENERAL))
        assertEquals("303030020210220220102420202220124", row("Съешь ещё этих мягких булок, ходить вверх.", Letters.GENERAL))
    }

    /** Some books write a letter and its mark apart: read as the letter they are. */
    @Test fun aMarkWrittenApartIsReadWithItsLetter() {
        for ((text, letters) in listOf("Che ghem, ger și cenușă în țară." to Letters.ROMANIAN, "Žluťoučký kůň, où ça, ế?" to Letters.GENERAL)) {
            val apart = java.text.Normalizer.normalize(text, java.text.Normalizer.Form.NFD)
            assertTrue(apart.length > text.length)
            assertEquals(kinds(text, letters), kinds(apart, letters))
        }
    }

    @Test fun aWordOfAnotherSpellingKnowsItsPlaceInTheText() {
        val text = "Țară, ger și “Straße”."
        val w = Beads.words(text, Letters.ROMANIAN)
        assertEquals(listOf("Țară,", "ger", "și", "“Straße”."), w.map { text.substring(it.start, it.end) })
        val at = ArrayList<Int>().also { out -> Beads.of(text, Letters.ROMANIAN) { _, i -> out += i } }
        assertEquals(listOf(0, 0, 1, 2, 3, 4), at.take(6))
        assertTrue(w.all { at[it.bead] in it.start until it.end })
        assertEquals(at.sorted(), at)
    }

    @Test fun aTextInAnotherAlphabetIsNotRead() {
        fun read(s: String) = BeadText(listOf(s), Letters.GENERAL).readable
        assertTrue(read("Это была чудная ночь.")); assertTrue(read("Es war einmal ein König."))
        assertFalse(read("Ήταν μια όμορφη νύχτα.")); assertFalse(read("那是一个美好的夜晚。"))
    }

    // ---- a made book read by a made voice ----

    private fun book(sentences: Int, seed: Long): List<String> {
        val r = Random(seed)
        val parts = listOf("ba", "ren", "sho", "tik", "mal", "usi", "the", "gor", "an", "ple", "cho", "wist", "ado", "zem", "ik", "lun", "fra", "est", "ov", "jin")
        return List(sentences) { (0 until 5 + r.nextInt(12)).joinToString(" ") { (0..r.nextInt(3)).joinToString("") { parts[r.nextInt(parts.size)] } } + "." }
    }

    /** What a hearing of `beads` gives: each held some frames, its own kind scored high and the rest low, none cleanly. `at`: each bead's first frame. */
    private class Read(val scores: ByteArray, val at: IntArray)

    private fun read(kind: ByteArray, seed: Long): Read {
        val r = Random(seed)
        val held = IntArray(kind.size) { 2 + r.nextInt(5) }
        val at = IntArray(kind.size)
        for (i in 1 until kind.size) at[i] = at[i - 1] + held[i - 1]
        val out = ByteArray((at.last() + held.last()) * Beads.KINDS)
        for (b in kind.indices) for (f in at[b] until at[b] + held[b]) {
            val heard = if (r.nextInt(100) < 70) kind[b].toInt() else r.nextInt(Beads.KINDS)
            for (k in 0 until Beads.KINDS) out[f * Beads.KINDS + k] = Hearing.kept((if (k == heard) 0.45 + 0.4 * r.nextDouble() else 0.15 * r.nextDouble()).toFloat())
        }
        return Read(out, at)
    }

    @Test fun aReadingIsFoundInItsBookAndEverySentenceOfIt() {
        val text = BeadText(book(420, 1), Letters.ENGLISH)
        val read = read(text.kind, 2)
        val path = BeadSearch(read.scores, text, beside).run()
        assertNotNull(path)
        val map = BeadMap.of(7L, path!!, text, listOf(200, 0, 220))
        var near = 0
        for (s in 0 until map.sentences) {
            val start = map.start(s) ?: continue
            if (!start.beside && abs(start.second - read.at[text.starts[s]] / 50.0) < 0.5) near++
        }
        assertTrue("$near of ${map.sentences} within half a second", near >= map.sentences * 97 / 100)
        // And back: what is read at a second is the sentence whose sound is there.
        var right = 0
        val seconds = (5 until (read.scores.size / Beads.KINDS / 50) - 5)
        for (t in seconds) {
            val bead = read.at.indexOfLast { it <= t * 50 }
            val r = map.at(t.toDouble())
            if (r != null && abs(text.starts[r.sentence] + r.bead - bead) < 8) right++
        }
        assertTrue("$right of ${seconds.count()}", right >= seconds.count() * 97 / 100)
    }

    /** The app's way: samples first, then the sound round one sentence, then all of it in any order. */
    @Test fun aReadingIsFoundFromPartOfItsSoundAndAPlaceByTheSoundRoundIt() {
        val text = BeadText(book(1000, 11), Letters.ENGLISH)
        val read = read(text.kind, 12)
        val got = ByteArray(read.scores.size)
        val part = PartSearch(got, text, beside, start = read.scores.size / Beads.KINDS / 2)
        fun hear(r: IntRange) { val a = r.first * Beads.KINDS; val b = (r.last + 1) * Beads.KINDS; read.scores.copyInto(got, a, a, b); part.hear(r) }
        assertTrue(part.worth)
        while (true) hear(part.nextSample() ?: break)
        val heardS = part.heardS
        val all = read.scores.size / Beads.KINDS / 50.0
        assertTrue("$heardS s heard of $all", heardS < 0.4 * all)
        assertTrue(part.told)
        // Six samples there are; a clean voice tells by fewer, and after it has none is asked for.
        assertTrue("${part.samples} samples", part.samples in 3..5)
        assertNull(part.nextSample())
        val s = 432
        var map = BeadMap.of(7L, part.lay(), text, listOf(1000), whole = false)
        assertTrue("believed only where it is heard", map.path.share < 1.1 * heardS / all)
        for (n in 0 until 3) {
            if (map.start(s)?.beside == false) break
            hear(part.round(part.frameOf(map.beadOf(s))) ?: break)
            map = BeadMap.of(7L, part.lay(), text, listOf(1000), whole = false)
        }
        val start = map.start(s)!!
        assertFalse(start.beside)
        assertEquals(read.at[text.starts[s]] / 50.0, start.second, 0.5)
        // The rest, from there on and round to it; nothing is asked for twice.
        var more = 0.0
        while (true) { val r = part.next((start.second * 50).toInt(), 10_000) ?: break; more += (r.last + 1 - r.first) / 50.0; hear(r) }
        assertTrue(part.whole)
        assertTrue(more < all - heardS + 1)
        assertArrayEquals(read.scores, got)
        // The parts' own map, and the whole searched from what they told.
        for (path in listOf(part.lay(), part.finish()!!)) {
            val end = BeadMap.of(7L, path, text, listOf(1000))
            assertTrue("${end.path.share} believed", end.path.share > 0.95)
            val near = (0 until 1000).count { k -> end.start(k)?.let { !it.beside && abs(it.second - read.at[text.starts[k]] / 50.0) < 0.5 } == true }
            assertTrue("$near of 1000", near >= 1000 * 97 / 100)
        }
    }

    /** Libri ended while the rest was heard: the next day goes on from what was found, and no sample is asked again. */
    @Test fun aSearchOfPartOfTheSoundGoesOnAnotherDay() {
        val text = BeadText(book(1000, 21), Letters.ENGLISH)
        val read = read(text.kind, 22)
        val said = ArrayList<IntRange>()
        fun hear(part: PartSearch, got: ByteArray, r: IntRange) { val a = r.first * Beads.KINDS; read.scores.copyInto(got, a, a, (r.last + 1) * Beads.KINDS); part.hear(r); said += r }
        val got = ByteArray(read.scores.size)
        val first = PartSearch(got, text, beside)
        while (true) hear(first, got, first.nextSample() ?: break)
        assertTrue(first.told)
        first.lay()
        hear(first, got, first.next(20_000, 5000)!!)
        val before = first.lay()
        val file = ByteArrayOutputStream().also { first.write(it) }.toByteArray()

        val after = ByteArray(read.scores.size)
        val second = PartSearch(after, text, beside)
        for (r in said.toList()) hear(second, after, r)
        assertTrue(second.goOn(ByteArrayInputStream(file)))
        assertEquals(first.sureSamples, second.sureSamples)
        val on = second.lay()
        val was = BeadMap.of(7L, before, text, listOf(1000), whole = false); val now = BeadMap.of(7L, on, text, listOf(1000), whole = false)
        for (t in 0 until read.scores.size / Beads.KINDS / 50) { val a = was.at(t.toDouble()); val b = now.at(t.toDouble()); assertEquals(a?.sentence, b?.sentence); assertEquals(a?.bead, b?.bead) }
        while (true) hear(second, after, second.next(0, 10_000) ?: break)
        val end = BeadMap.of(7L, second.lay(), text, listOf(1000))
        val near = (0 until 1000).count { k -> end.start(k)?.let { !it.beside && abs(it.second - read.at[text.starts[k]] / 50.0) < 0.5 } == true }
        assertTrue("$near of 1000", near >= 1000 * 97 / 100)

        // A place whose sound is asked for and not heard yet is waited for, not given up.
        val third = PartSearch(ByteArray(read.scores.size), text, beside)
        assertFalse(third.awaited(30_000))
        val out = third.next(0, read.scores.size / Beads.KINDS)!!
        assertNull(third.round(30_000))
        assertTrue(third.awaited(30_000))
        third.hear(out)
        assertFalse(third.awaited(30_000))

        // Another book's, or cut short: begun again.
        assertFalse(PartSearch(after, BeadText(book(1000, 23), Letters.ENGLISH), beside).goOn(ByteArrayInputStream(file)))
        assertFalse(PartSearch(after, text, beside).goOn(ByteArrayInputStream(file.copyOf(file.size - 9))))
    }

    /** Sound kept from an earlier pairing: no more of it is asked for, or laid, than of sound not heard yet, and the end is the same. */
    @Test fun soundKeptFromBeforeIsAsFastAsNoneAndTheMapIsTheSame() {
        val text = BeadText(book(1000, 41), Letters.ENGLISH)
        val read = read(text.kind, 42)
        val frames = read.scores.size / Beads.KINDS
        class Tried(share: Double) {
            val got = ByteArray(read.scores.size)
            val part = PartSearch(got, text, beside)
            val asked = ArrayList<IntRange>()
            val kept = (frames * share).toInt() / PartSearch.UNIT * PartSearch.UNIT
            init {
                if (kept > 0) { read.scores.copyInto(got, 0, 0, kept * Beads.KINDS); part.keep(0 until kept) }
                while (true) hear(part.nextSample() ?: break)
            }
            fun hear(r: IntRange) { val a = r.first * Beads.KINDS; read.scores.copyInto(got, a, a, (r.last + 1) * Beads.KINDS); part.hear(r); asked += r }
            val used = part.usedS
            val first = part.lay()
            /** What was kept laid first, as Filling does, then the rest. */
            fun end(): BeadMap {
                while (true) { val r = part.nextKept(0, 10_000) ?: break; assertTrue(part.has(r)); part.hear(r); part.place() }
                while (true) { val r = part.next(0, 10_000) ?: break; assertFalse("$r is kept", part.has(r)); hear(r) }
                assertTrue(part.whole)
                part.lay()
                return BeadMap.of(7L, part.finish()!!, text, listOf(1000))
            }
        }
        val fresh = Tried(0.0)
        val some = Tried(0.6)
        val all = Tried(1.0)
        for (t in listOf(some, all)) {
            assertTrue(t.part.told)
            assertEquals("samples judged", fresh.part.samples, t.part.samples)
            assertEquals("sound laid before it is a pair", fresh.used, t.used, 0.0)
            assertEquals("the first map", 0, (0 until frames / 2).count { fresh.first.bead(it) != t.first.bead(it) || fresh.first.inside(it) != t.first.inside(it) })
        }
        assertEquals(0, all.asked.size)
        assertTrue(some.asked.size <= fresh.asked.size)
        val was = fresh.end()
        for (t in listOf(some, all)) {
            val now = t.end()
            assertEquals("the same places", 0, (0 until 1000).count { k -> val a = was.start(k)!!; val b = now.start(k)!!; a.beside != b.beside || abs(a.second - b.second) > 0.05 })
        }
        assertEquals("nothing kept was asked for", 0, some.asked.count { it.first < some.kept })
    }

    @Test fun soundKeptOfAnotherBookIsRefusedAsSoundHeardIs() {
        val got = read(BeadText(book(1000, 13), Letters.ENGLISH).kind, 14).scores
        val part = PartSearch(got, BeadText(book(1000, 15), Letters.ENGLISH), beside)
        part.keep(0 until got.size / Beads.KINDS)
        assertNull(part.nextSample())
        assertFalse(part.told)
        assertTrue(part.samples >= 6)
    }

    @Test fun samplesOfAnotherBooksSoundAreRefused() {
        val got = read(BeadText(book(1000, 13), Letters.ENGLISH).kind, 14).scores
        val part = PartSearch(got, BeadText(book(1000, 15), Letters.ENGLISH), beside)
        while (true) part.hear(part.nextSample() ?: break)
        assertFalse(part.told)
        // Each was heard longer before it was given up.
        assertTrue(part.samples >= 6)
    }

    /** The first sample is where the reader is, the next as far from it as there is. */
    @Test fun samplesBeginWhereTheReaderIs() {
        val frames = 10 * 3600 * 50
        val text = BeadText(book(1000, 11), Letters.ENGLISH)
        val part = PartSearch(ByteArray(frames * Beads.KINDS), text, beside, start = 7 * 3600 * 50)
        val first = part.nextSample()!!
        assertTrue("$first", abs(first.first - 7 * 3600 * 50) < 3600 * 50 / 2)
        assertTrue(first.count() < 120 * 50)
        assertTrue(part.nextSample()!!.first < 2 * BeadSearch.ON)
        assertTrue(part.nextSample()!!.last > frames - 60 * 50 - 2 * PartSearch.UNIT)
    }

    /** Every way through a small piece, looked at one by one: [PlainRows] gives the least of them, and its beads at the marks. */
    @Test fun theRowsGiveTheLeastOfEveryWay() {
        val made = Random(9)
        val half = 3
        repeat(40) {
            val n = 4 + made.nextInt(4)
            val kind = ByteArray(2 * half + made.nextInt(4)) { made.nextInt(Beads.KINDS).toByte() }
            val cost = ShortArray(n * Beads.KINDS) { made.nextInt(1000).toShort() }
            val pass = ShortArray(Beads.KINDS) { made.nextInt(600).toShort() }
            val out = IntArray(4)
            val last = (kind.size - half + half - 1) / half - 1
            PlainRows.lay(cost, n, kind, pass, half, intArrayOf(last), out)
            val from = last * half
            var least = Int.MAX_VALUE
            var ways = HashSet<List<Int>>()
            fun go(i: Int, j: Int, sum: Int, way: List<Int>) {
                val all = sum + cost[i * Beads.KINDS + kind[from + j]]
                val on = way + j
                if (i == n - 1) {
                    if (all < least) { least = all; ways = HashSet() }
                    if (all == least) ways += listOf(on[n / 4], on[n / 2], on[n / 2 + n / 4])
                    return
                }
                for (s in 0..2) if (from + j + s < kind.size && j + s < 2 * half) go(i + 1, j + s, all + if (s == 2) pass[kind[from + j + 1].toInt()].toInt() else 0, on)
            }
            for (j in 0 until minOf(2 * half, kind.size - from)) go(0, j, 0, emptyList())
            assertEquals(least, out[0])
            assertTrue(listOf(out[1], out[2], out[3]) in ways)
            assertEquals(least, IntArray(last + 1).also { PlainRows.fits(cost, n, kind, pass, half, it) }[last])
        }
    }

    @Test fun theSoundOfAnotherBookIsNotFound() {
        val path = BeadSearch(read(BeadText(book(180, 3), Letters.ENGLISH).kind, 4).scores, BeadText(book(180, 5), Letters.ENGLISH), beside).run()
        assertTrue((path?.share ?: 0.0) < 0.3)
    }

    @Test fun aMapIsReadBackAsItWasWrittenAndACutOneIsRefused() {
        val text = BeadText(book(180, 6), Letters.ENGLISH)
        val map = BeadMap.of(42L, BeadSearch(read(text.kind, 7).scores, text, beside).run()!!, text, listOf(80, 100))
        val bytes = ByteArrayOutputStream().also { map.write(it) }.toByteArray()
        val back = BeadMap.read(ByteArrayInputStream(bytes))
        assertEquals(42L, back.made)
        assertEquals(1 to 5, back.placeOf(back.sentence(1, 5)))
        assertEquals(-1, back.sentence(0, 80))
        for (s in 0 until map.sentences) assertEquals(map.start(s)?.second, back.start(s)?.second)
        for (t in 0..600) { assertEquals(map.at(t.toDouble())?.sentence, back.at(t.toDouble())?.sentence); assertEquals(map.at(t.toDouble())?.bead, back.at(t.toDouble())?.bead) }
        for (cut in listOf(0, 10, bytes.size / 2, bytes.size - 60)) {
            try { BeadMap.read(ByteArrayInputStream(bytes, 0, cut)); throw AssertionError("a map cut at $cut was read") } catch (e: IOException) { /* as it should */ }
        }
        assertNull(map.at(1e6))
    }

    @Test fun aMapWithAByteOfItChangedIsRefused() {
        val text = BeadText(book(60, 6), Letters.ENGLISH)
        val path = BeadPath(IntArray(2000) { it * (text.size - 1) / 2000 }, BooleanArray(2000) { it > 100 }, 4000, text.size)
        val bytes = ByteArrayOutputStream().also { BeadMap.of(42L, path, text, listOf(60)).write(it) }.toByteArray()
        val seed = Random(5)
        var other = 0
        repeat(3000) {
            // A few bytes of a gzip file (its head, the last bits of what is packed) say nothing of what is in it.
            val at = seed.nextInt(bytes.size)
            val wrong = bytes.copyOf().also { it[at] = (it[at] + 1 + seed.nextInt(255)).toByte() }
            try {
                val read = ByteArrayOutputStream().also { BeadMap.read(ByteArrayInputStream(wrong)).write(it) }.toByteArray()
                if (!read.contentEquals(bytes)) other++
            } catch (e: IOException) { /* as it should */ }
        }
        assertEquals("maps read as another map", 0, other)
    }

    /** The reading followed from the last sure place: between two of them it is done for every gap of a long book. */
    @Test fun followingTheSoundTakesNoMoreMemoryInALongBook() {
        val kind = ByteArray(1_000_000) { (it * 7 % 5).toByte() }
        val out = IntArray(1000)
        val beans = java.lang.management.ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean
        val before = beans.getThreadAllocatedBytes(Thread.currentThread().id)
        Threading.walk({ f, into -> for (k in into.indices) into[k] = if (k == kind[500_000 + f / 2].toInt()) 0f else 1f }, 0, 999, 500_000, back = false, kind, out)
        val took = beans.getThreadAllocatedBytes(Thread.currentThread().id) - before
        assertEquals(500_000 + 999 / 2, out[999])
        assertTrue("$took bytes", took < 1_000_000)
    }

    // ---- where the voice stands on the page ----

    @Test fun aPathMadeFromAnotherSharesWhatIsTheSame() {
        // Two hours: eleven pieces of half frames.
        val n = 2 * 3600 * 25
        val was = BeadPath(IntArray(n) { it / 2 }, BooleanArray(n) { it < n / 2 }, 2 * n, n)
        val next = BeadPath.Next(was, n, 2 * n, n)
        for (i in 0 until n) next.set(i, i / 2, i < n / 2)
        val same = next.done()
        assertEquals(0, same.apart(was))
        val other = BeadPath.Next(same, n, 2 * n, n).also { for (i in 30_000 until 31_000) it.set(i, 7, true) }.done()
        assertEquals(1, other.apart(same))
        for (i in listOf(0, 29_999, 30_000, 30_999, 31_000, n - 1)) {
            val there = i in 30_000 until 31_000
            assertEquals(if (there) 7 else i / 2, other.bead(i))
            assertEquals(there || i < n / 2, other.inside(i))
            assertEquals("the one shown stays as it was", i / 2, same.bead(i))
        }
        assertEquals(0.5, was.share, 1e-9)
        assertEquals(n - 1, BeadPath(IntArray(n) { it }, BooleanArray(n), 2 * n, n).beadAt(1e9))
    }

    /** A sentence between two stretches believed: the nearest one that is, and how far it is in reading. */
    @Test fun aPlaceBesideTheOneAskedSaysHowFarItIs() {
        // A bead every 0.08 s; sentences of 50 beads, the third to the fifth of them not believed.
        val path = BeadPath(IntArray(1000) { it / 2 }, BooleanArray(1000) { it / 2 !in 100 until 250 }, 2000, 500)
        val map = BeadMap(1, path, IntArray(11) { it * 50 }, intArrayOf(10))
        assertEquals(0.0, map.start(1)!!.awayS, 0.0)
        val before = map.start(2)!!
        assertTrue(before.beside); assertEquals(1, before.sentence); assertEquals(-4.0, before.awayS, 0.01)
        val after = map.start(4)!!
        assertTrue(after.beside); assertEquals(5, after.sentence); assertEquals(4.0, after.awayS, 0.01)
        assertEquals("as far as the map says itself", map.start(5)!!.second - 16.0, after.awayS, 0.1)
    }

    @Test fun aStepGoesToTheSentenceBeforeOrAfter() {
        // A sentence every 4 s; the third to the fifth are music.
        val path = BeadPath(IntArray(1000) { it / 2 }, BooleanArray(1000) { it / 2 !in 100 until 250 }, 2000, 500)
        val map = BeadMap(1, path, IntArray(11) { it * 50 }, intArrayOf(10))
        fun step(second: Double, way: Int, last: BeadMap.Start? = null) = map.step(second, way, last)?.sentence
        assertEquals(7, step(26.0, 1))
        assertEquals("back: this sentence again", 6, step(26.0, -1))
        assertEquals("at its beginning: the one before", 5, step(24.5, -1))
        assertEquals("on over the music", 5, step(6.0, 1))
        assertEquals("out of the music", 5, step(12.0, 1))
        assertEquals(1, step(12.0, -1))
        assertEquals("back over the music", 1, step(20.5, -1))
        assertEquals(null, step(38.0, 1))
        // One press after another, the voice still a little before the sentence it was sent to.
        val one = map.step(26.0, 1, null)!!
        val two = map.step(one.second - 0.12, 1, one)!!
        assertEquals(8, two.sentence)
        val back = map.step(two.second - 0.12, -1, two)!!
        assertEquals(7, back.sentence)
        assertEquals("a last step far from the voice says nothing", 7, step(26.0, 1, map.start(1)))
    }

    @Test fun aSentencesWordsStandAtTheirPlacesInTheText() {
        val text = "One small  step.  Then 12 more, slowly."
        val pieces = SyncText.sentences(text)
        val s = Spoken.of(3, text, pieces, Letters.ENGLISH, { Place(3, 0, it) }, { Place(3, 0, it + 1) })
        val first = s.sentences[0]
        assertEquals(Place(3, 0, 0), first.from)
        assertEquals(-1, first.wordAt(-1, 0))
        assertEquals("step.", text.substring(first.fromOf(2).offset, first.toOf(2).offset))
        val small = Beads.words(pieces[0].text, Letters.ENGLISH)[1].bead + 1
        val of = Beads.sizeOf(pieces[0].text, Letters.ENGLISH)
        assertEquals(1, first.wordAt(small, of))
        // A map made by other letters' rules, which gave the sentence twice as many: as far along.
        assertEquals(1, first.wordAt(2 * small, 2 * of))
        val last = s.sentences.last()
        assertEquals("slowly.", text.substring(last.fromOf(last.words - 1).offset, last.toOf(last.words - 1).offset))
        assertEquals(0, s.at(Place(3, 0, 4)))
        assertEquals(s.sentences.size - 1, s.from(Place(3, 0, 4)).coerceAtMost(s.sentences.size - 1))
        assertArrayEquals(intArrayOf(0, 3, 4, 9), SyncText.words(text, pieces[0]).copyOf(4))
    }

    @Test fun aPlaceIsOnThePageItBeginsOnAndNoOther() {
        val page = Place(2, 5, 0)
        val next = Place(2, 9, 0)
        assertTrue(Spoken.onPage(page, next, Place(2, 5, 0)))
        assertTrue(Spoken.onPage(page, next, Place(2, 8, 99)))
        assertFalse(Spoken.onPage(page, next, next))
        assertFalse(Spoken.onPage(page, next, Place(3, 0, 0)))
        // The chapter's last page: the next one is another chapter's.
        assertTrue(Spoken.onPage(page, Place(3, 0, 0), Place(2, 50, 0)))
    }
}
