package libri.app

import libri.app.audio.BookText
import libri.app.audio.Filling
import libri.app.audio.HeardFile
import libri.app.audio.HeardSound
import libri.app.audio.Maps
import libri.app.audio.SyncLog
import libri.core.sync.Pairing
import libri.core.sync.SyncParallel
import libri.core.sync.beads.BeadMap
import libri.core.sync.beads.BeadText
import libri.core.sync.beads.Beads
import libri.core.sync.beads.Hearing
import libri.core.sync.beads.Letters
import libri.core.sync.beads.PartSearch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.Random
import java.util.concurrent.CopyOnWriteArrayList
import java.util.stream.IntStream

/** The rest of a pair heard behind the reader's back (audio/Filling), over real maps and files, with a made book and a made voice. */
class FillingTest {
    @get:Rule val temp = TemporaryFolder()

    private val beside = SyncParallel { count, task -> IntStream.range(0, count).parallel().forEach { task(it) } }

    class Book(sentences: Int, seed: Long, page: Int = -1) {
        val text: BookText
        val scores: ByteArray

        init {
            val r = Random(seed)
            val parts = listOf("ba", "ren", "sho", "tik", "mal", "usi", "the", "gor", "an", "ple", "cho", "wist", "ado", "zem", "ik", "lun", "fra", "est", "ov", "jin")
            val lines = List(sentences) { (0 until 5 + r.nextInt(12)).joinToString(" ") { (0..r.nextInt(3)).joinToString("") { parts[r.nextInt(parts.size)] } } + "." }
            text = BookText("en", BeadText(lines, Letters.ENGLISH), listOf(sentences), listOf(lines.sumOf { it.length + 1 }), page)
            val kind = text.beads.kind
            val held = IntArray(kind.size) { 2 + r.nextInt(5) }
            scores = ByteArray(held.sum() * Beads.KINDS)
            var f = 0
            for (b in kind.indices) repeat(held[b]) {
                val heard = if (r.nextInt(100) < 80) kind[b].toInt() else r.nextInt(Beads.KINDS)
                for (k in 0 until Beads.KINDS) scores[f * Beads.KINDS + k] = Hearing.kept((if (k == heard) 0.45 + 0.4 * r.nextDouble() else 0.15 * r.nextDouble()).toFloat())
                f++
            }
        }
        val frames get() = scores.size / Beads.KINDS
    }

    /** The made voice, heard as the phone's is: kept in the pair's file as it comes. `until`: ends the hearing after so many stretches. */
    private inner class Sound(val home: Home, val pair: Pairing, val book: Book, val stop: () -> Boolean) : HeardSound {
        override val scores = ByteArray(book.scores.size)
        private val kept = HeardFile(home.maps.heardFile(pair.audioId), "k", listOf(9L), book.frames, older = "k")
        override val before = kept.read(scores)
        override val unpackS = 0.0
        override val hearS = 0.0
        override val decoders = 1
        override val lastWaitS = 0.0
        override val lastHearS = 0.0
        override fun hear(parallel: SyncParallel, next: () -> IntRange?, heard: (IntRange) -> Unit, givesWay: () -> Boolean): Boolean {
            while (true) {
                val r = next() ?: return false
                val end = System.nanoTime() + home.reads * 1_000_000L
                while (System.nanoTime() < end) { if (stop()) return false; if (givesWay()) return true; Thread.sleep(5) }
                if (stop()) return false
                val got = book.scores.copyOfRange(r.first * Beads.KINDS, (r.last + 1) * Beads.KINDS)
                got.copyInto(scores, r.first * Beads.KINDS)
                kept.add(r.first, got)
                home.heard += pair.made to r
                home.between()
                heard(r)
            }
        }
        override fun close() = kept.close()
        override fun drop() = kept.drop()
    }

    /** Libri as the rest sees it; a new one over the same folder is Libri started again. */
    private inner class Home(val folder: File, val books: Map<Long, Book>, mapMs: Long = 10_000, keptMs: Long = 60_000) : Filling.Home {
        override val maps = Maps(folder)
        override val parallel = beside
        override val parallelAll = beside
        val heard = CopyOnWriteArrayList<Pair<Long, IntRange>>()
        val log = CopyOnWriteArrayList<SyncLog.Entry>()
        /** Milliseconds a stretch takes to read. */
        @Volatile var reads = 0L
        /** Done after each stretch heard. */
        @Volatile var between: () -> Unit = {}
        val filling = Filling(this, mapMs, keptMs)
        @Volatile var stands = true
        override fun stands(pair: Pairing) = stands
        override fun open(pair: Pairing, stop: () -> Boolean): Pair<BookText, HeardSound> = books.getValue(pair.made).let { it.text to Sound(this, pair, it, stop) }
        override fun leftAt(pair: Pairing) = 0.0
        @Volatile override var seen = false
        private val bells = CopyOnWriteArrayList<() -> Unit>()
        /** How often it was looked at, to see that waiting is no work. */
        val looks = java.util.concurrent.atomic.AtomicInteger()
        override var waits: Filling.Wait? = null
            get() { looks.incrementAndGet(); return field }
            set(value) { field = value; bells.forEach { it() } }
        override val batteryMah = 3000
        val watched get() = bells.size
        override fun watch(bell: () -> Unit): () -> Unit { bells += bell; return { bells -= bell } }
        override fun told(entry: SyncLog.Entry) { log += entry }
        override fun background(task: () -> Unit) { Thread(task).start() }

        fun frames(made: Long) = books.getValue(made).frames

        /** Until no more is heard. */
        fun ended(pair: Pairing) { until { log.any { it.found } && !maps.heardFile(pair.audioId).exists() } }
    }

    private fun until(minutes: Int = 1, what: () -> Boolean) {
        val end = System.nanoTime() + minutes * 60_000_000_000
        while (!what()) { assertTrue("not within $minutes min", System.nanoTime() < end); Thread.sleep(5) }
    }

    private fun pair(made: Long, audio: String = "a1") = Pairing(audio, "b$made", made, 1.0, "", "en", 15.0, emptyList(), listOf(100), "book", "audio", mapped = true)

    /** The files of a library where [one] is paired by its samples, and where all of it is heard: made once, as they take the time. */
    private fun library(whole: Boolean): File {
        val files = made.getOrPut(whole) {
            val home = Home(if (whole) library(false) else temp.newFolder(), mapOf(1L to one))
            if (!whole) paired(home, pair(1), one) else { home.filling.goOn(pair(1)); home.ended(pair(1)) }
            home.folder.listFiles()!!.associate { it.name to it.readBytes() }
        }
        return temp.newFolder().also { f -> for ((name, bytes) in files) File(f, name).writeBytes(bytes) }
    }

    /** `pair` made from its samples, as MapPairing leaves it. */
    private fun paired(home: Home, pair: Pairing, book: Book) {
        val sound = Sound(home, pair, book) { false }
        val part = PartSearch(sound.scores, book.text.beads, beside)
        for (r in sound.before) part.keep(r)
        sound.hear(beside, part::nextSample, part::hear)
        assertTrue(part.told)
        home.maps.write(pair, BeadMap.of(pair.made, part.lay(), book.text.beads, book.text.counts, whole = false))
        home.maps.keepFound(pair, part)
        sound.close()
    }

    @Test fun theRestIsHeardAndTheMapIsWhole() {
        val folder = library(whole = true)
        assertTrue(Maps(folder).of(pair(1))!!.whole)
        assertFalse(Maps(folder).unfinished(pair(1)))
        assertTrue(Maps(folder).of(pair(1))!!.path.share > 0.95)
    }

    /** The review's finding 2: a second pairing of the audiobook called off after a stretch, then the first one's book opened. */
    @Test fun aPairingCalledOffLeavesAnotherPairsWholeMapAlone() {
        val folder = library(whole = true)
        val home = Home(folder, mapOf(1L to one))
        // Heard for another book, and called off.
        Sound(home, pair(2), one) { false }.let { s -> var once = true; s.hear(beside, { if (once) { once = false; 0 until 1000 } else null }, {}); s.close() }
        val again = Home(folder, mapOf(1L to one))
        again.filling.goOn(pair(1))
        again.filling.stop()
        assertEquals(0, again.heard.size)
        assertTrue(Maps(folder).of(pair(1))!!.whole)
        assertTrue(Maps(folder).of(pair(1))!!.path.share > 0.95)
    }

    @Test fun aMapLostIsMadeAgainFromWhatWasHeard() {
        val folder = library(whole = false)
        folder.listFiles()!!.filter { it.extension != "heard" }.forEach { it.delete() }
        val again = Home(folder, mapOf(1L to one))
        again.filling.goOn(pair(1))
        again.ended(pair(1))
        assertTrue(Maps(folder).of(pair(1))!!.path.share > 0.95)
        assertFalse(again.maps.unfinished(pair(1)))
    }

    /** The review's finding 4: the phone full as the whole map comes, then opened again with room. */
    @Test fun aWholeMapThatCouldNotBeWrittenIsHadNowAndMadeAgainLater() {
        val folder = library(whole = false)
        val home = Home(folder, mapOf(1L to one))
        // The map's new file cannot be made: a folder stands in its place.
        val map = folder.listFiles()!!.single { it.extension == "map" }
        val inTheWay = File(map.path + ".new").also { it.mkdir(); File(it, "x").writeText("") }
        home.filling.goOn(pair(1))
        until { home.maps.ready(pair(1))?.whole == true && home.log.isNotEmpty() }
        home.filling.stop()
        assertTrue(home.maps.heardFile("a1").exists())
        assertFalse(Maps(folder).of(pair(1))!!.whole)
        inTheWay.deleteRecursively()
        val again = Home(folder, mapOf(1L to one))
        assertTrue(again.maps.unfinished(pair(1)))
        again.filling.goOn(pair(1))
        again.ended(pair(1))
        assertEquals("nothing heard twice", 0, again.heard.size)
        assertTrue(Maps(folder).of(pair(1))!!.path.share > 0.95)
    }

    /** Paired once, most of it heard, then taken apart and paired again: [Home] with what was kept, and the new pair. */
    private fun pairedAgain(): Home {
        val folder = temp.newFolder()
        val first = Home(folder, mapOf(1L to one))
        Sound(first, pair(1), one) { false }.let { s ->
            var at = 0
            s.hear(beside, { if (at >= one.frames * 7 / 10) null else (at until minOf(one.frames, at + 1000)).also { at += 1000 } }, {})
            s.close()
        }
        return Home(folder, mapOf(3L to one))
    }

    /** Sound kept from before: the pair is made from the samples alone, and the rest of it is laid behind, unpacked and heard once. */
    @Test fun soundKeptFromBeforeIsLaidAfterThePairIsMade() {
        val home = pairedAgain()
        paired(home, pair(3), one)
        val first = home.maps.of(pair(3))!!
        assertTrue("${first.path.share} believed at first", first.path.share < 0.5)
        home.heard.clear()
        home.filling.goOn(pair(3))
        until { home.maps.ready(pair(3))!!.path.share > 0.6 }
        home.ended(pair(3))
        assertTrue("${home.heard}", home.heard.all { it.second.first >= one.frames * 7 / 10 - PartSearch.UNIT })
        val whole = Maps(home.folder).of(pair(3))!!
        assertTrue(whole.whole)
        val fresh = Maps(library(whole = true)).of(pair(1))!!
        assertEquals("the same places", 0, (0 until whole.sentences).count { k -> fresh.start(k)!!.let { it.beside != whole.start(k)!!.beside || kotlin.math.abs(it.second - whole.start(k)!!.second) > 0.05 } })
    }

    /** A place kept from before and not laid yet, asked for: laid first, and nothing is heard for it. */
    @Test fun aPlaceKeptAndNotLaidYetIsLaidFirst() {
        val home = pairedAgain()
        paired(home, pair(3), one)
        home.heard.clear()
        // Warm, so nothing is laid by itself.
        home.waits = Filling.Wait.WARM
        home.filling.goOn(pair(3))
        val known = home.maps.of(pair(3))!!
        val truth = Maps(library(whole = true)).of(pair(1))!!
        val far = (0 until known.sentences).first { k -> known.start(k)?.beside != false && truth.start(k)!!.let { !it.beside && it.second in 60.0..(one.frames / 100.0) } }
        val start = home.filling.start(pair(3), far) { false }!!
        assertFalse(start.beside)
        assertEquals(truth.start(far)!!.second, start.second, 0.1)
        assertEquals("nothing is heard for it", 0, home.heard.size)
        home.filling.stop()
    }

    /** The map alone is gone: it is made again under the question, and the pair is still a pair. */
    @Test fun aMapGoneIsMadeAgainForThePlaceAskedFor() {
        val folder = library(whole = false)
        folder.listFiles()!!.filter { it.extension != "heard" }.forEach { it.delete() }
        val home = Home(folder, mapOf(1L to one))
        assertEquals(null, home.maps.of(pair(1)))
        val again = home.filling.again(pair(1)) { false }
        assertTrue("${again?.path?.share}", (again?.path?.share ?: 0.0) > 0.05)
        home.filling.stop()
        // With what was heard gone too there is nothing to make it from.
        assertEquals(null, Home(temp.newFolder(), mapOf(1L to one)).filling.again(pair(1)) { false })
    }

    /** The review's finding 6: nothing of another pair is heard while one is made, and the one listened to comes back. */
    @Test fun aPairingUnderWayHoldsTheOthersAndTheOneListenedToComesBack() {
        val home = Home(library(whole = false), mapOf(1L to one, 2L to two))
        home.filling.hold()
        home.heard.clear()
        home.filling.goOn(pair(1))
        home.filling.towards(pair(1), 60.0)
        Thread.sleep(100)
        assertEquals(0, home.heard.size)
        paired(home, pair(2, "a2"), two)
        home.heard.clear()
        home.filling.letGo()
        home.between = { Thread.sleep(20) }
        home.filling.goOn(pair(2, "a2"))
        until { home.heard.any { it.first == 2L } }
        // The voice of the first is at a place not heard: it is heard from there.
        val at = (home.frames(1) * 3 / 5) / 50.0
        home.filling.towards(pair(1), at)
        until { home.heard.any { it.first == 1L } }
        val first = home.heard.first { it.first == 1L }.second
        assertTrue("$first for ${at * 50}", first.first <= at * 50 + PartSearch.UNIT * 60 && first.first >= at * 50 - PartSearch.UNIT)
        home.filling.stop()
    }

    /** The review's finding 12: a warm phone hears what comes next to the voice and no more, till it has cooled. */
    @Test fun aWarmPhoneHearsOnlyWhatComesNext() {
        val home = Home(library(whole = false), mapOf(1L to one))
        home.waits = Filling.Wait.WARM
        home.filling.goOn(pair(1))
        Thread.sleep(300)
        assertEquals("nothing plays", 0, home.heard.size)
        // A place asked for is heard all the same.
        home.filling.hear(pair(1), home.frames(1) / 2 / 50.0) { false }
        assertTrue(home.heard.isNotEmpty())
        val asked = home.heard.size
        home.filling.towards(pair(1), 0.0)
        until { home.heard.size > asked }
        Thread.sleep(500)
        assertTrue("${home.heard}", home.heard.drop(asked).all { it.second.first <= 2 * Filling.STRETCH })
        assertFalse(Maps(home.folder).of(pair(1))!!.whole)
        home.waits = null
        home.ended(pair(1))
        assertTrue(Maps(home.folder).of(pair(1))!!.whole)
    }

    /** A place asked for while something else is read: that is dropped, comes again later, and nothing is lost. */
    @Test fun aPlaceAskedForDoesNotWaitForWhatIsReadForNobody() {
        // Made first: it takes longer than what is timed here.
        val truth = Maps(library(whole = true)).of(pair(1))!!
        val home = Home(library(whole = false), mapOf(1L to one))
        home.reads = 4000
        home.filling.goOn(pair(1))
        val known = Maps(home.folder).of(pair(1))!!
        Thread.sleep(1500)
        assertEquals("the first is still being read", 0, home.heard.size)
        val far = (known.sentences - 1 downTo 0).first { k -> known.start(k)?.beside != false && !truth.start(k)!!.beside }
        val asker = kotlin.concurrent.thread { home.filling.start(pair(1), far) { false } }
        // Its own is named at once: with nothing else to read first, it is there after its own four seconds.
        until { home.heard.size == 1 }
        val near = (truth.start(far)!!.second * 50).toInt()
        assertTrue("${home.heard.first().second} for $near", kotlin.math.abs(home.heard.first().second.first - near) < 8000)
        home.reads = 0
        asker.join()
        home.ended(pair(1))
        assertTrue(Maps(home.folder).of(pair(1))!!.path.share > 0.95)
        assertTrue("${home.log.map { it.note }}", home.log.any { "waiting" in it.note && "searching" in it.note })
    }

    /** Held back it sleeps till the phone tells it of a change, and the Sync log says from where to where, and why it waited. */
    @Test fun waitingIsNoWorkAndTheLogSaysWhatItWaitedFor() {
        val home = Home(library(whole = false), mapOf(1L to one))
        home.waits = Filling.Wait.LOW
        home.filling.goOn(pair(1))
        until { home.watched == 1 }
        Thread.sleep(200)
        val looks = home.looks.get()
        Thread.sleep(1500)
        assertEquals("looked at while it waits", looks, home.looks.get())
        assertEquals(0, home.heard.size)
        home.waits = null
        home.ended(pair(1))
        assertEquals("no longer told of the phone", 0, home.watched)
        val note = home.log.single { it.way == "The rest of a pairing" }.note
        assertTrue(note, Regex("from \\d+ minutes heard to \\d+, all of it; .*; waited [12] s, as the battery was low; the battery from 3000 to 3000 mAh").matches(note))
    }

    /**
     * A phone low on battery hears nothing by itself, but what the first place asked for would wait for is made, and what was
     * kept from before is laid: a map of its samples alone gives poor places. A warm one waits with both.
     */
    @Test fun aPhoneLowOnBatteryUsesAllItHas() {
        val long = Book(3000, 21)
        for (why in listOf(Filling.Wait.WARM, Filling.Wait.LOW)) {
            val home = Home(temp.newFolder(), mapOf(1L to long))
            home.waits = why
            val sound = Sound(home, pair(1), long) { false }
            val half = long.frames / 1000 * 500
            long.scores.copyInto(sound.scores, 0, 0, half * Beads.KINDS)
            val part = PartSearch(sound.scores, long.text.beads, beside)
            part.keep(0 until half)
            sound.hear(beside, part::nextSample, part::hear)
            assertTrue(part.told)
            val used = part.usedS
            val heard = home.heard.size
            home.filling.begin(Filling.Parts(pair(1), long.text, sound, part), Filling.Stop())
            until(minutes = 4) { home.watched == 1 }
            home.filling.hold()
            if (why == Filling.Wait.WARM) {
                assertEquals(used, part.usedS, 0.0)
                assertTrue("nothing left to make: the book is too short for this", part.prepare())
            } else {
                assertFalse(part.keptLeft)
                assertTrue(part.usedS > 0.45 * long.frames / 50)
                assertFalse(part.prepare())
                assertTrue(home.maps.of(pair(1))!!.path.share > 0.4)
            }
            assertEquals("heard anew", heard, home.heard.size)
        }
    }

    @Test fun stoppedWhileItWaitsItSaysSoAndEndsAtOnce() {
        val home = Home(library(whole = false), mapOf(1L to one, 2L to two))
        home.waits = Filling.Wait.WARM
        home.filling.goOn(pair(1))
        until { home.watched == 1 }
        // Told of the phone first, it looks once more and only then waits.
        Thread.sleep(200)
        val since = System.nanoTime()
        home.filling.hold()
        assertTrue((System.nanoTime() - since) / 1e9 < 5)
        val note = home.log.single().note
        assertTrue(note, "stopped: another pairing was begun" in note && "as the phone was warm" in note)
        assertEquals(0, home.watched)
    }

    @Test fun onlyWhatThePhoneCanSpareIsHeardForNobody() {
        fun waits(warm: Boolean = false, charging: Boolean = false, seen: Boolean = true, percent: Int = 80) = Filling.waits(warm, charging, seen, percent)
        assertEquals(null, waits())
        assertEquals("the heat before all else", Filling.Wait.WARM, waits(warm = true, charging = true))
        assertEquals(Filling.Wait.WARM, waits(warm = true, seen = false, percent = 5))
        assertEquals(null, waits(charging = true, seen = false, percent = 5))
        assertEquals(Filling.Wait.AWAY, waits(seen = false))
        assertEquals(Filling.Wait.LOW, waits(percent = Filling.LOW_PERCENT - 1))
        assertEquals(null, waits(percent = Filling.LOW_PERCENT))
        assertEquals("a phone that does not say", null, waits(percent = Int.MIN_VALUE))
    }

    /** The second review's finding 6: a place asked for, then the voice from there; it came to the end of what was known, and nothing was lit. */
    @Test fun whatComesNextToTheVoiceIsHeardBeforeItIsThere() {
        for (why in listOf(Filling.Wait.LOW, Filling.Wait.WARM)) {
            val home = Home(library(whole = false), mapOf(1L to one))
            home.waits = why
            home.filling.goOn(pair(1))
            val at = home.frames(1) / 2
            home.filling.hear(pair(1), at / 50.0) { false }
            until { home.watched == 1 }
            // It sleeps: the voice alone wakes it, still on sound that is known.
            Thread.sleep(200)
            fun ahead(): Boolean { val got = home.heard.map { it.second }; return (at until at + Filling.STRETCH - PartSearch.UNIT step PartSearch.UNIT).all { f -> got.any { f in it } || f in kept(home) } }
            assertFalse("not by itself", ahead())
            home.filling.towards(pair(1), at / 50.0)
            until { ahead() }
            Thread.sleep(300)
            assertTrue("and no more: ${home.heard}", home.heard.all { it.second.first < at + 2 * Filling.STRETCH })
            home.filling.stop()
        }
    }

    /** What the samples of [library] had heard. */
    private fun kept(home: Home): Set<Int> = samples.getOrPut(1L) {
        val s = Sound(Home(library(whole = false), home.books), pair(1), one) { false }
        s.close()
        s.before.flatMapTo(HashSet()) { it }
    }

    /** A place asked for far behind the voice: only its own sound is heard for it, not all that lies between. */
    @Test fun aPlaceBehindTheVoiceIsAllThatIsHeardForIt() {
        val home = Home(library(whole = false), mapOf(1L to one))
        home.waits = Filling.Wait.WARM
        home.filling.goOn(pair(1))
        val voice = home.frames(1) * 3 / 5
        home.filling.towards(pair(1), voice / 50.0)
        // All that is the voice's own, to its last frame.
        until { home.heard.any { voice + Filling.STRETCH - 1 in it.second } }
        val before = home.heard.size
        val map = home.maps.ready(pair(1))!!
        val at = (4000 until voice / 2 step 1000).first { map.at(it / 50.0) == null }
        home.filling.hear(pair(1), at / 50.0) { false }
        Thread.sleep(500)
        val more = home.heard.drop(before).map { it.second }
        assertTrue("$more for $at, voice $voice", more.isNotEmpty() && more.all { it.first < at + 8000 })
        home.filling.stop()
    }

    /** Killed at any moment, with no word of it: what was found by then is there, whether it waits or works. */
    @Test fun killedItGoesOnFromWhatWasFound() {
        for (waiting in listOf(true, false)) {
            val home = Home(library(whole = false), mapOf(1L to one), mapMs = 0, keptMs = if (waiting) 1_000_000 else 0)
            val first = Maps(home.folder).of(pair(1))!!.path.share
            val held = java.util.concurrent.CountDownLatch(1)
            home.between = { if (home.heard.size == 3) if (waiting) home.waits = Filling.Wait.WARM else held.await() }
            home.filling.goOn(pair(1))
            until { home.heard.size >= 3 && (!waiting || home.watched == 1) }
            Thread.sleep(200)
            val left = temp.newFolder()
            for (f in home.folder.listFiles()!!) File(left, f.name).writeBytes(f.readBytes())
            val known = home.maps.ready(pair(1))!!.path.share
            assertTrue("$first, then $known", known > first)
            assertEquals("waiting: $waiting", known, Maps(left).of(pair(1))!!.path.share, 1e-9)
            held.countDown()
            home.filling.stop()
        }
    }

    /** The two taken apart while the rest is heard: it ends, and puts no map back. */
    @Test fun aPairTakenApartEndsIt() {
        val home = Home(library(whole = false), mapOf(1L to one), mapMs = 0)
        home.between = { if (home.heard.size == 2) home.stands = false }
        home.filling.goOn(pair(1))
        until { home.log.isNotEmpty() }
        assertTrue(home.log.single().note, "the two are no pair any more" in home.log.single().note)
        assertTrue("${home.heard}", home.heard.size <= 3)
    }

    /** A place in noise: all there is to try is tried before it is said not to be found. */
    @Test fun aHardPlaceIsTriedToTheEnd() {
        val clear = Book(520, 1)
        val at = clear.frames / 2
        clear.scores.fill(clear.scores[0], (at - 9000) * Beads.KINDS, (at + 9000) * Beads.KINDS)
        val home = Home(library(whole = false), mapOf(1L to clear))
        home.waits = Filling.Wait.WARM
        home.filling.goOn(pair(1))
        home.filling.hear(pair(1), at / 50.0) { false }
        until { home.log.isNotEmpty() }
        val note = home.log.first().note
        val tries = Regex("stretches: (\\d+)").find(note)!!.groupValues[1].toInt()
        assertTrue(note, tries >= 3)
        home.filling.stop()
    }

    /** Files made by the build before the review (23 December 2026, its own code): what is on a phone already is gone on from. */
    @Test fun mapsAndSoundKeptByAnEarlierLibriAreGoneOnFrom() {
        val folder = temp.newFolder()
        for (audio in listOf("a1", "a3")) for (kind in listOf("map", "found", "heard")) {
            val name = "${libri.core.util.Hash.of(audio)}.$kind"
            javaClass.getResourceAsStream("/before/$name")?.use { File(folder, name).writeBytes(it.readBytes()) }
        }
        val kept = folder.listFiles()!!.map { it.extension }.sorted()
        assertEquals(listOf("found", "heard", "map", "map"), kept)
        val whole = Maps(folder).of(pair(3, "a3"))!!
        assertTrue(whole.whole && whole.path.share > 0.95)
        val home = Home(folder, mapOf(1L to one, 3L to one))
        assertTrue(home.maps.unfinished(pair(1)))
        val part = home.maps.of(pair(1))!!
        assertTrue(!part.whole && part.path.share > 0.1)
        val before = Sound(home, pair(1), one) { false }.let { s -> s.close(); s.before.sumOf { it.count() } }
        assertTrue("what was heard is read", before > one.frames / 10)
        home.filling.goOn(pair(1))
        home.ended(pair(1))
        assertTrue("nothing is heard twice", home.heard.sumOf { it.second.count() } <= one.frames - before + PartSearch.UNIT)
        val now = Maps(folder).of(pair(1))!!
        assertTrue(now.whole)
        assertEquals("the same places", 0, (0 until now.sentences).count { k -> whole.start(k)!!.let { !it.beside && kotlin.math.abs(it.second - now.start(k)!!.second) > 1.0 } })
    }

    /** The sound round the page last read is heard first, and in short stretches while Libri is on the screen. */
    @Test fun thePageIsHeardFirst() {
        val book = Book(520, 1, page = 260)
        val folder = library(whole = false)
        val home = Home(folder, mapOf(1L to book))
        home.seen = true
        home.filling.goOn(pair(1))
        home.ended(pair(1))
        val whole = Maps(folder).of(pair(1))!!
        val at = (whole.start(260)!!.second * 50).toInt()
        assertTrue("${home.heard.first().second} for $at", kotlin.math.abs(home.heard.first().second.first - at) < 6000)
        assertTrue(home.heard.drop(1).all { it.second.count() <= Filling.SHORT })
        assertTrue(home.heard.size > 4)
    }

    private companion object {
        val one by lazy { Book(520, 1) }
        val two by lazy { Book(520, 2) }
        val made = HashMap<Boolean, Map<String, ByteArray>>()
        val samples = HashMap<Long, Set<Int>>()
    }
}
