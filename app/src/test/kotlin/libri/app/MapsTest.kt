package libri.app

import libri.app.audio.HeardFile
import libri.app.audio.Maps
import libri.core.platform.Storage
import libri.core.sync.Pairing
import libri.core.sync.Pairings
import libri.core.sync.beads.BeadMap
import libri.core.sync.beads.BeadPath
import libri.core.sync.beads.BeadText
import libri.core.sync.beads.Beads
import libri.core.sync.beads.Hearing
import libri.core.sync.beads.Letters
import libri.core.sync.beads.PartSearch
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** What a pair matched by the sound keeps (audio/Maps): its map, by its own making, and what a pairing cut off had heard. */
class MapsTest {
    @get:Rule val temp = TemporaryFolder()

    private fun pair(made: Long, audio: String = "a1") = Pairing(audio, "b1", made, 1.0, "", "en", 15.0, emptyList(), listOf(100), "book", "audio", mapped = true)

    private fun map(made: Long, whole: Boolean = true) = BeadMap(made, BeadPath(IntArray(50) { it }, BooleanArray(50) { true }, 100, 60), intArrayOf(0, 20, 60), intArrayOf(2), whole)

    @Test fun aMapIsKeptForItsOwnPairingAlone() {
        val folder = temp.newFolder()
        Maps(folder).write(pair(5), map(5))
        val again = Maps(folder)
        assertNull(again.ready(pair(5)))
        assertEquals(1, again.of(pair(5))!!.at(1.0)!!.sentence)
        assertNotNull(again.ready(pair(5)))
        // Matched anew since, or another audiobook's: match again.
        assertNull(again.of(pair(6)))
        assertNull(again.of(pair(5, "a2")))
    }

    @Test fun aMapNotInUseIsLetGoWhenThePhoneIsShortOfMemoryAndReadAgain() {
        val maps = Maps(temp.newFolder())
        maps.write(pair(5), map(5))
        maps.letGo { it == "a1" }
        assertNotNull(maps.ready(pair(5)))
        maps.letGo { false }
        assertNull(maps.ready(pair(5)))
        assertNotNull(maps.of(pair(5)))
    }

    @Test fun theMapsOfAudiobooksUnpairedGoAndTheOthersStay() {
        val folder = temp.newFolder()
        val maps = Maps(folder)
        maps.write(pair(5), map(5))
        maps.write(pair(6, "a2"), map(6))
        maps.keepOnly(listOf(pair(6, "a2")))
        assertNull(maps.of(pair(5)))
        assertNotNull(Maps(folder).of(pair(6, "a2")))
    }

    @Test fun whatWasHeardOfAnAudiobookRemovedGoesAndOfAnotherStays() {
        val maps = Maps(temp.newFolder())
        maps.heardFile("a1").writeText("heard")
        maps.heardFile("a2").writeText("heard")
        maps.keepOnly(emptyList())
        maps.forget("a1")
        assertFalse(maps.heardFile("a1").exists())
        assertTrue(maps.heardFile("a2").exists())
    }

    @Test fun whatAPairingFoundGoesWithItsPairAndOnceAllIsHeard() {
        val folder = temp.newFolder()
        val maps = Maps(folder)
        val part = PartSearch(ByteArray(600_000 * Beads.KINDS), BeadText(List(400) { "one two three four five six" }, Letters.ENGLISH), { n, task -> for (i in 0 until n) task(i) })
        fun kept() = folder.listFiles()!!.count { it.extension == "found" }
        assertFalse(maps.goOn(pair(5), part))
        maps.keepFound(pair(5), part)
        maps.keepFound(pair(6, "a2"), part)
        maps.write(pair(5), map(5, whole = false))
        assertEquals(2, kept())
        maps.write(pair(5), map(5))
        assertEquals(1, kept())
        maps.keepOnly(listOf(pair(5)))
        assertEquals(0, kept())
    }

    /** The review's finding 7: Libri ended after the new map is written and before its pair is kept; another book unpaired between them. */
    @Test fun aPairMatchedAgainHasAMapAtEveryMoment() {
        val folder = temp.newFolder()
        val maps = Maps(folder)
        maps.write(pair(5), map(5))
        val done = maps.keep(pair(8), map(8)) {
            assertNotNull("ended here, the pair kept is the old one", Maps(folder).of(pair(5)))
            maps.keepOnly(listOf(pair(5)))
            assertNotNull("its map is there before it is", Maps(folder).of(pair(8)))
            true
        }
        assertTrue(done)
        assertNull(Maps(folder).of(pair(5)))
        assertNotNull(Maps(folder).of(pair(8)))
        // The pair could not be kept: the old one stands.
        assertFalse(maps.keep(pair(9), map(9)) { false })
        assertEquals(1, folder.listFiles()!!.size)
        assertNotNull(maps.of(pair(8)))
    }

    /** The phone is full: the map cannot be written, and no pair is kept without one. */
    @Test fun aPairIsNeverKeptWithoutItsMap() {
        val folder = temp.newFolder()
        val maps = Maps(folder)
        maps.write(pair(5), map(5))
        File(folder, "${libri.core.util.Hash.of("a1")}-8.map.new").let { it.mkdir(); File(it, "x").writeText("") }
        var saved = false
        try { maps.keep(pair(8), map(8)) { saved = true; true }; throw AssertionError("a map was written over a folder") } catch (e: java.io.IOException) { /* as it should */ }
        assertFalse(saved)
        assertNull(maps.of(pair(8)))
        assertNotNull(maps.of(pair(5)))
    }

    /** The first map of a pair looked for the one before it, and wrote down that it was not there (the report of 23 December 2026). */
    @Test fun theFirstMapOfAPairIsNoFault() {
        val before = Thread.getDefaultUncaughtExceptionHandler()
        try {
            val steps = libri.app.shell.CrashLog(temp.newFolder()).also { it.install() }
            assertTrue(Maps(temp.newFolder()).keep(pair(5), map(5)) { true })
            assertEquals("", steps.recent())
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(before)
        }
    }

    /** Kept by the release before, under the audiobook's name alone. */
    @Test fun aMapFromBeforeIsReadAndGivesWayToTheNext() {
        val folder = temp.newFolder()
        Maps(folder).write(pair(5), map(5, whole = false))
        folder.listFiles()!!.single().renameTo(File(folder, "${libri.core.util.Hash.of("a1")}.map"))
        val maps = Maps(folder)
        maps.keepOnly(listOf(pair(5)))
        assertFalse(maps.of(pair(5))!!.whole)
        assertTrue(Maps(folder).unfinished(pair(5)))
        maps.write(pair(5), map(5))
        assertEquals(1, folder.listFiles()!!.size)
        assertTrue(Maps(folder).of(pair(5))!!.whole)
        maps.keepOnly(emptyList())
        assertEquals(0, folder.listFiles()!!.size)
    }

    @Test fun whatWasHeardForNoPairGoesAfterAMonth() {
        val maps = Maps(temp.newFolder())
        for (id in listOf("a1", "a2")) maps.heardFile(id).writeText("heard")
        maps.tidy(listOf(pair(6, "a2")), System.currentTimeMillis() + 29L * 86_400_000)
        assertTrue(maps.heardFile("a1").exists())
        maps.tidy(listOf(pair(6, "a2")), System.currentTimeMillis() + 31L * 86_400_000)
        assertFalse(maps.heardFile("a1").exists())
        assertTrue(maps.heardFile("a2").exists())
    }

    @Test fun aDamagedMapIsNone() {
        val folder = temp.newFolder()
        Maps(folder).write(pair(5), map(5))
        folder.listFiles()!!.single().writeBytes(ByteArray(40) { 7 })
        assertNull(Maps(folder).of(pair(5)))
    }

    private val block = Hearing.BLOCK * Beads.KINDS
    private fun sound(n: Int, seed: Int) = ByteArray(n) { (it * 31 + seed).toByte() }

    @Test fun aPairingCutOffGoesOnFromItsLastWholeStretch() {
        val frames = 2 * Hearing.BLOCK + 100
        val file = File(temp.newFolder(), "x.heard")
        HeardFile(file, "k", listOf(9L), frames).let { h -> assertEquals(emptyList<IntRange>(), h.read(ByteArray(frames * Beads.KINDS))); h.add(Hearing.BLOCK, sound(block, 1)); h.close() }
        // Ended in the middle of writing the second.
        file.appendBytes(byteArrayOf(0, 0, 0, 0, 0, 0, 3, 0) + ByteArray(999))
        val scores = ByteArray(frames * Beads.KINDS)
        val h = HeardFile(file, "k", listOf(9L), frames)
        assertEquals(listOf(Hearing.BLOCK until 2 * Hearing.BLOCK), h.read(scores))
        assertArrayEquals(sound(block, 1), scores.copyOfRange(block, 2 * block))
        h.add(2 * Hearing.BLOCK, sound(100 * Beads.KINDS, 3)); h.add(0, sound(block, 2)); h.close()
        val whole = ByteArray(frames * Beads.KINDS)
        HeardFile(file, "k", listOf(9L), frames).let { again ->
            assertEquals(listOf(Hearing.BLOCK until 2 * Hearing.BLOCK, 2 * Hearing.BLOCK until frames, 0 until Hearing.BLOCK), again.read(whole))
            again.close()
        }
        assertArrayEquals(sound(block, 2), whole.copyOf(block))
        assertArrayEquals(sound(100 * Beads.KINDS, 3), whole.copyOfRange(2 * block, whole.size))
    }

    /** The release before kept the files and their lengths as one key; the lengths are now read from the file itself. */
    @Test fun whatTheReleaseBeforeHeardIsGoneOnFromAndANewOneTellsItsLengths() {
        val file = File(temp.newFolder(), "x.heard")
        val frames = Hearing.BLOCK + 100
        /** As it was written once: two bytes a score, under `head`; the second stretch cut short. */
        fun kept(head: String) = java.io.DataOutputStream(file.outputStream()).use { o ->
            o.writeInt(head.length); o.writeBytes(head); o.writeInt(0); o.writeInt(Hearing.BLOCK)
            for (i in 0 until block) o.writeShort(i % 32768)
            o.writeInt(Hearing.BLOCK); o.writeInt(100); o.writeShort(5)
        }
        for (head in listOf("LHRD2|old|$frames|${Hearing.MARK}", "LHRD3|new|5|$frames|${Hearing.MARK}")) {
            kept(head)
            val scores = ByteArray(frames * Beads.KINDS)
            HeardFile(file, "new", listOf(5L), frames, "old").let { h -> assertEquals(listOf(0 until Hearing.BLOCK), h.read(scores)); h.add(Hearing.BLOCK, sound(100 * Beads.KINDS, 1)); h.close() }
            for (i in 0 until block step 777) assertEquals(i % 32768 / 32767f, Hearing.score(scores, i), 0.5f / Hearing.ONE + 1e-6f)
            assertTrue("a byte a score from then on", file.length() < 2 * block)
            assertEquals(listOf(5L), HeardFile.lengths(file, "new"))
            val again = ByteArray(frames * Beads.KINDS)
            HeardFile(file, "new", listOf(5L), frames, "old").let { h -> assertEquals(listOf(0 until Hearing.BLOCK, Hearing.BLOCK until frames), h.read(again)); h.close() }
            assertArrayEquals(scores.copyOf(block), again.copyOf(block))
        }
        kept("LHRD2|old|$frames|${Hearing.MARK}")
        assertEquals(emptyList<IntRange>(), HeardFile(file, "new", listOf(5L), frames, "another").let { h -> h.read(ByteArray(frames * Beads.KINDS)).also { h.close() } })
        assertEquals(listOf(5L), HeardFile.lengths(file, "new"))
        assertNull(HeardFile.lengths(file, "another"))
        assertNull(HeardFile.lengths(File(file.path + "x"), "new"))
    }

    @Test fun whatAnotherAudiobookHeardIsNotGoneOnFrom() {
        val file = File(temp.newFolder(), "x.heard")
        HeardFile(file, "k", listOf(9L), Hearing.BLOCK).let { h -> h.read(ByteArray(block)); h.add(0, sound(block, 1)); h.close() }
        assertEquals(emptyList<IntRange>(), HeardFile(file, "other", listOf(9L), Hearing.BLOCK).let { h -> h.read(ByteArray(block)).also { h.drop() } })
        assertTrue(!file.exists())
    }

    @Test fun aPairFromPartOfItsSoundIsUnfinishedTillWhatItHeardGoes() {
        val folder = temp.newFolder()
        val maps = Maps(folder)
        maps.heardFile("a1").writeText("heard")
        // Its map lost: made again from what was heard.
        assertTrue(maps.unfinished(pair(5)))
        maps.write(pair(5), map(5, whole = false))
        assertTrue(maps.unfinished(pair(5)))
        assertTrue(Maps(folder).unfinished(pair(5)))
        // The map as it grows is the one looked in, and the kept one stays till it is written.
        maps.put(pair(5), map(5))
        assertTrue(maps.ready(pair(5))!!.whole)
        assertTrue(Maps(folder).unfinished(pair(5)))
        maps.write(pair(5), map(5))
        // What another pairing of the audiobook heard and was called off says nothing of this one.
        assertTrue(maps.heardFile("a1").exists())
        assertFalse(maps.unfinished(pair(5)))
        assertFalse(Maps(folder).unfinished(pair(5)))
    }

    @Test fun aMapIsNeverPutInThePlaceOfOneThatKnowsMore() {
        val folder = temp.newFolder()
        val maps = Maps(folder)
        maps.write(pair(5), map(5))
        maps.write(pair(5), map(5, whole = false))
        maps.put(pair(5), map(5, whole = false))
        assertTrue(maps.ready(pair(5))!!.whole)
        assertTrue(Maps(folder).of(pair(5))!!.whole)
        // Another pairing's is its own.
        maps.write(pair(6), map(6, whole = false))
        assertFalse(Maps(folder).of(pair(6))!!.whole)
        val less = BeadMap(6, BeadPath(IntArray(50) { it }, BooleanArray(50) { it < 10 }, 100, 60), intArrayOf(0, 20, 60), intArrayOf(2), whole = false)
        maps.put(pair(6), less)
        assertEquals(1.0, maps.ready(pair(6))!!.path.share, 0.0)
    }

    @Test fun aPairWithAMapIsKeptWithNoVoiceAndOneWithNeitherIsNotRead() {
        val rows = HashMap<String, Any?>()
        val storage = object : Storage {
            override fun get(store: String, key: String) = rows["$store/$key"]
            override fun put(store: String, key: String, value: Any?) { rows["$store/$key"] = value }
            override fun putMany(store: String, entries: List<Pair<String, Any?>>) = entries.forEach { put(store, it.first, it.second) }
            override fun delete(store: String, key: String) { rows.remove("$store/$key") }
            override fun deletePrefix(store: String, prefix: String) { rows.keys.removeAll { it.startsWith("$store/$prefix") } }
            override fun all(store: String, prefix: String) = rows.filterKeys { it.startsWith("$store/$prefix") }.values.toList()
            override fun entries(store: String) = rows.filterKeys { it.startsWith("$store/") }.map { it.key.substringAfter('/') to it.value }
            override fun keys(store: String) = entries(store).map { it.first }
        }
        val store = Pairings(storage)
        store.save(pair(9))
        val back = Pairings(storage).of("a1")!!
        assertTrue(back.mapped)
        assertEquals("", back.voice)
        // The same record without its mark: neither a voice nor a map.
        val (key, value) = rows.entries.single { "a1" in it.value.toString() }
        rows[key] = unmarked(value)
        assertNull(Pairings(storage).of("a1"))
    }

    private fun unmarked(v: Any?): Any? = when (v) {
        is Map<*, *> -> v.filterKeys { it != "mapped" }.mapValues { unmarked(it.value) }
        is List<*> -> v.map { unmarked(it) }
        else -> v
    }
}
