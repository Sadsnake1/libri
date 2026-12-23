package libri.core

import libri.core.audio.Audiobooks
import libri.core.model.AudiobookRecord
import libri.core.platform.MemoryStorage
import libri.core.platform.Storage
import libri.core.sync.Pairing
import libri.core.sync.Pairings
import libri.core.sync.Timeline
import libri.core.sync.asMatched
import libri.core.sync.filesKey
import libri.core.sync.healed
import libri.core.sync.lengthsKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** A pair keeps the lengths its files were matched with, so what the player learns after moves none of its places. */
class PairLengthsTest {
    @get:Rule val tmp = TemporaryFolder()

    private val storage = MemoryStorage()
    private val audiobooks by lazy { Audiobooks(FakeLibraryFiles(tmp.newFolder()), storage) }
    private val measured = listOf(1_800_000L, 1_750_000L, 900_000L)

    private fun put(lengths: List<Long>): AudiobookRecord {
        storage.put(Storage.AUDIOBOOKS, "a1", mapOf("id" to "a1", "title" to "Made", "source" to mapOf("kind" to "folder"),
            "tracks" to lengths.mapIndexed { i, ms -> mapOf("uri" to "content://a/$i.mp3", "name" to "$i.mp3", "title" to "$i", "durationMs" to ms) }))
        return audiobooks.get("a1")!!
    }

    private fun pair(key: String, lengths: List<Long>) =
        Pairing("a1", "b1", 7, 1.0, "", "en", 15.0, emptyList(), listOf(100), "book", key, mapped = true, lengths = lengths)

    @Test fun aLengthThePlayerLearnsMovesNoPlaceOfThePair() {
        val a = put(measured)
        val store = Pairings(storage)
        store.save(pair(filesKey(a), measured))
        val before = Timeline(asMatched(store.of("a1")!!, a)!!.tracks.map { it.durationMs }).at(2_000_000)
        audiobooks.saveProgress("a1", 0, 5000, 1_801_400)
        val now = audiobooks.get("a1")!!
        assertEquals("the player's own is kept too", 1_801_400L, now.tracks[0].durationMs)
        val pair = store.of("a1")!!
        val after = Timeline(asMatched(pair, now)!!.tracks.map { it.durationMs }).at(2_000_000)
        assertEquals(before.index to before.ms, after.index to after.ms)
        // A book renamed keeps them.
        store.relinked("b1", "b1-k", "b2", "b2-k")
        assertEquals(measured, store.of("a1")!!.lengths)
    }

    /** Libri put back to an older version, or a newer one's library file brought in: what it cannot read is not lost at its next save. */
    @Test fun whatALaterVersionWroteOfThePairsIsKept() {
        val store = Pairings(storage)
        store.save(pair("k", measured))
        val mine = (storage.get(Storage.SETTINGS, Pairings.KEY) as List<*>).first() as Map<*, *>
        val later = mapOf("audioId" to "a9", "bookId" to "b9", "threads" to listOf("one", "two"))
        fun put() = storage.put(Storage.SETTINGS, Pairings.KEY, listOf(mine + ("later" to 5), later))
        fun kept() = (storage.get(Storage.SETTINGS, Pairings.KEY) as List<*>).map { it as Map<*, *> }.associateBy { it["audioId"] }
        put()
        store.relinked("b1", "b1-k", "b2", "b2-k")
        assertEquals("b2", kept()["a1"]!!["bookId"])
        assertEquals("a field it does not know", 5, (kept()["a1"]!!["later"] as Number).toInt())
        assertEquals("a pair it cannot read", later["threads"], kept()["a9"]?.get("threads"))
        // Matched anew, the pair is another one; and the pair not read goes with its book, or for the pair made in its place.
        store.save(Pairing("a1", "b2", 8, 1.0, "", "en", 15.0, emptyList(), listOf(100), "book", "k", mapped = true, lengths = measured))
        assertNull(kept()["a1"]!!["later"])
        assertNotNull(kept()["a9"])
        store.removed("b9", null)
        assertNull(kept()["a9"])
        put()
        store.save(Pairing("a8", "b9", 9, 1.0, "", "en", 15.0, emptyList(), listOf(100), "book", "k", mapped = true, lengths = measured))
        assertNull(kept()["a9"])
        assertEquals(setOf<Any?>("a1", "a8"), kept().keys)
    }

    @Test fun otherFilesAreNotTheOnesMatched() {
        val a = put(measured)
        val p = pair(filesKey(a), measured)
        assertNotNull(asMatched(p, a))
        assertNull(asMatched(p, put(measured + 5000L)))
        storage.put(Storage.AUDIOBOOKS, "a2", mapOf("id" to "a2", "title" to "Made", "source" to mapOf("kind" to "folder"),
            "tracks" to measured.map { mapOf("uri" to "content://other/$it.mp3", "durationMs" to it) }))
        assertNull(asMatched(p, audiobooks.get("a2")!!))
    }

    @Test fun aPairFromBeforeIsGivenItsLengths() {
        val a = put(measured)
        val old = pair(lengthsKey(a), emptyList())
        assertNotNull(asMatched(old, a))
        val now = healed(old, a, 0) { fail(it) }!!
        assertEquals(measured, now.lengths)
        val store = Pairings(storage).apply { save(old); healed(now) }
        assertEquals(measured, store.of("a1")!!.lengths)
        assertEquals(filesKey(a), store.of("a1")!!.audioKey)
        assertEquals(7L, store.of("a1")!!.made)
    }

    @Test fun aPairThePlayerBrokeFindsItsLengthsAgain() {
        val old = pair(lengthsKey(put(measured)), emptyList())
        // It learned another length for the first file and the last.
        val broken = put(listOf(1_801_400L, measured[1], 902_000L))
        assertNull(asMatched(old, broken))
        val again = healed(old, broken, 0) { uri -> measured[uri.substringAfterLast('/').substringBefore('.').toInt()] }!!
        assertEquals(measured, again.lengths)
        assertNotNull(asMatched(again, broken))
        // Nothing to measure them by now: its map tells near enough how long it all was, or that these are other files.
        assertEquals(broken.tracks.map { it.durationMs }, healed(old, broken, measured.sum() + 1000) { -1L }!!.lengths)
        assertNull(healed(old, broken, measured.sum() + 60_000) { -1L })
        assertNull(healed(old, broken, 0) { -1L })
    }

    @Test fun anAudiobookOfOneFileIsAsLongAsItsMap() {
        val old = pair(lengthsKey(put(listOf(36_000_000L))), emptyList())
        val broken = put(listOf(36_002_000L))
        assertEquals(listOf(36_000_005L), healed(old, broken, 36_000_005L) { -1L }!!.lengths)
        assertNull(healed(old, broken, 35_000_000L) { -1L })
    }

    @Test fun theOldKeyIsTheOnePairsWereKeptWith() {
        // As the release before wrote it: a change here would break every pair on a phone.
        assertEquals(libri.core.util.Hash.of("content://a/0.mp3:1800000|content://a/1.mp3:1750000|content://a/2.mp3:900000"), lengthsKey(put(measured)))
        assertNotEquals(lengthsKey(put(measured)), filesKey(put(measured)))
        assertTrue(Pairings(storage).list().isEmpty())
    }

    private fun fail(uri: String): Long = throw AssertionError("measured $uri")
}
