package libri.core

import libri.core.platform.MemoryStorage
import libri.core.platform.Storage
import libri.core.sync.Known
import libri.core.sync.Pairing
import libri.core.sync.Pairings
import libri.core.sync.SyncText
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/* The book's sentences as the voice trial split them (docs/sync/reference/real.py sentences_of), and the pairs as kept. */
class SyncTextTest {
    private fun split(text: String) = SyncText.sentences(text).map { it.text }

    @Test fun splitsAsTheTrialDid() { // each expected list printed by the trial's own code
        assertEquals(listOf("‘Got you.", "She nodded, turning away."), split("‘Got you.’ She nodded, turning away."))
        assertEquals(listOf("Wait...", "what?", "Yes!"), split("Wait... what? Yes!"))
        assertEquals(listOf("Mr.", "Smith went (to town.", "Then home;", "quickly:", "done…", "end"), split("Mr. Smith went (to town.) Then home; quickly: done… end"))
        assertEquals(listOf("A line"), split("* * *\nA line"))
        assertEquals(listOf("a b c.", "d"), split("  a  b \t c.  d "))
        assertEquals(listOf("He said \"Fine.\"", "Next line"), split("He said \"Fine.\"\nNext line"))
        assertEquals(listOf("12.5 percent.", "Next"), split("12.5 percent. Next"))
        assertEquals(listOf("Hello.", "World."), split("Hello. 123. World."))
        assertEquals(listOf("Really?!", "Yes.", "No"), split("Really?! Yes.] No"))
        assertEquals(listOf("One.", "Two"), split("One. Two"))
    }

    @Test fun leavesNotesOut() { // a narrator reads no note: an element marked as one is not text to match
        assertTrue(SyncText.isNote("footnote", null))
        assertTrue(SyncText.isNote("footnotes", null))
        assertTrue(SyncText.isNote("rearnote endnote", null))
        assertTrue(SyncText.isNote("noteref", null))
        assertTrue(SyncText.isNote(null, "doc-endnotes"))
        assertTrue(SyncText.isNote("  endnotes ", null))
        assertFalse(SyncText.isNote(null, null))
        assertFalse(SyncText.isNote("chapter", "doc-chapter"))
        assertFalse(SyncText.isNote("bodymatter", null))
        assertFalse(SyncText.isNote("notebook", null))
    }

    @Test fun saysWhereEachSentenceBegins() {
        val text = "  First one.  Second\none.\n\nThird."
        assertEquals(listOf(2, 14, 21, 27), SyncText.sentences(text).map { it.start })
    }

    @Test fun saysWhereEachSentenceEnds() { // just past its last character: a jump's sentence outlined whole
        val text = "  First one.  Second\none.\n\nThird."
        assertEquals(listOf(12, 20, 25, 33), SyncText.sentences(text).map { it.end })
    }

    @Test fun keepsOnePairForABookAndForAnAudiobook() {
        val pairs = Pairings(MemoryStorage())
        fun pair(audio: String, book: String) = Pairing(audio, book, 1L, 1.1, "en-us-x-voice", "en", 14.5, listOf(Known.Place(10.0, 20.0)), listOf(100, 200), "b", "a")
        pairs.save(pair("a1", "b1"))
        pairs.save(pair("a2", "b1"))
        assertNull(pairs.of("a1"))
        assertEquals("a2", pairs.forBook("b1")!!.audioId)
        val kept = pairs.of("a2")!!
        assertEquals(1.1, kept.alpha, 0.0)
        assertEquals(14.5, kept.cps, 0.0)
        assertEquals(listOf(100, 200), kept.sections)
        assertEquals(20.0, kept.places.single().t, 0.0)
        pairs.places("a2", listOf(Known.Place(1.0, 2.0), Known.Place(3.0, 4.0)))
        assertEquals(2, pairs.of("a2")!!.places.size)
        pairs.relinked("b1", "b1-2048-77", "b9", "b9-2048-77")
        assertEquals("a2", pairs.forBook("b9")!!.audioId)
        pairs.removed(null, "a2")
        assertNull(pairs.forBook("b9"))
    }

    // A pair keeps the voice map its pairing learned, through new places, a renamed book and its end; one kept before maps
    // were learned, or with a map cut short, reads as having none.
    @Test fun aPairKeepsItsVoiceMap() {
        val storage = MemoryStorage()
        val pairs = Pairings(storage)
        val map = FloatArray(81) { if (it % 10 == 0) 0.9f else 0.01f * it }
        pairs.save(Pairing("a1", "b1", 1L, 1.1, "v", "en", 14.5, listOf(Known.Place(10.0, 20.0)), listOf(100), "b1-k", "a", map))
        assertArrayEquals(map, pairs.of("a1")!!.voiceMap, 0f)
        pairs.places("a1", listOf(Known.Place(1.0, 2.0), Known.Place(3.0, 4.0)))
        pairs.relinked("b1", "b1-k", "b2", "b2-k")
        assertArrayEquals(map, pairs.forBook("b2")!!.voiceMap, 0f)
        pairs.save(Pairing("a2", "b3", 1L, 1.0, "v", "en", 14.5, listOf(Known.Place(10.0, 20.0)), listOf(100), "b3", "a"))
        assertNull(pairs.of("a2")!!.voiceMap)
        // Kept with a map of other than 81 numbers: none.
        @Suppress("UNCHECKED_CAST")
        val kept = (storage.get(libri.core.platform.Storage.SETTINGS, "pairs") as List<Map<String, Any?>>).map {
            if (it["audioId"] == "a1") it + ("voiceMap" to listOf(1.0, 2.0)) else it
        }
        storage.put(libri.core.platform.Storage.SETTINGS, "pairs", kept)
        assertNull(pairs.of("a1")!!.voiceMap)
    }

    // A pairing answered at its third place keeps the pair then, and again at its end with all it found: the band number,
    // the voice's pace and the places of the end, in place of the answer's. A book renamed between the two keeps its new
    // id and key; a pair unpaired, or made anew, since the answer is not brought back or written over.
    @Test fun theEndOfAnAnsweredPairingTakesThePairKeptAtItsAnswer() {
        val pairs = Pairings(MemoryStorage())
        val three = listOf(Known.Place(10.0, 20.0), Known.Place(30.0, 40.0), Known.Place(50.0, 60.0))
        val five = three + Known.Place(70.0, 80.0) + Known.Place(90.0, 100.0)
        fun answer(made: Long) = Pairing("a1", "b1", made, 1.0, "en-us-x-voice", "en", 14.5, three, listOf(100, 200), "b1-2048-77", "a")
        fun end(made: Long) = Pairing("a1", "b1", made, 1.2, "en-us-x-voice", "en", 15.5, five, listOf(100, 200), "b1-2048-77", "a")
        pairs.save(Pairing("a2", "b2", 1L, 1.1, "en-us-x-voice", "en", 14.0, three, listOf(50), "b2-1-1", "a2"))

        pairs.save(answer(100L))
        assertTrue(pairs.ended(100L, end(130L)))
        val kept = pairs.of("a1")!!
        assertEquals(130L, kept.made)
        assertEquals(1.2, kept.alpha, 0.0)
        assertEquals(15.5, kept.cps, 0.0)
        assertEquals(five.map { it.ch to it.t }, kept.places.map { it.ch to it.t })
        assertEquals("the other pair as it was", 1.1, pairs.of("a2")!!.alpha, 0.0)
        assertEquals(2, pairs.list().size)

        pairs.save(answer(200L))
        pairs.relinked("b1", "b1-2048-77", "b9", "b9-2048-77")
        assertTrue(pairs.ended(200L, end(230L)))
        assertEquals("the renamed book's id kept", "a1", pairs.forBook("b9")!!.audioId)
        assertEquals("and its key", "b9-2048-77", pairs.forBook("b9")!!.bookKey)
        assertEquals(5, pairs.forBook("b9")!!.places.size)
        assertNull(pairs.forBook("b1"))

        pairs.save(answer(300L))
        pairs.unpair("a1")
        assertFalse("unpaired since the answer: not brought back", pairs.ended(300L, end(330L)))
        assertNull(pairs.of("a1"))

        pairs.save(answer(400L))
        pairs.save(answer(450L))
        assertFalse("made anew since the answer: not written over", pairs.ended(400L, end(430L)))
        assertEquals(450L, pairs.of("a1")!!.made)
        assertEquals(3, pairs.of("a1")!!.places.size)
    }

    // A pair by the voice from before the sound was tried first is offered to be paired again, until the sound was tried and
    // could not place the book; whatever else changes in the pair, that is remembered. One by the sound is never offered.
    @Test fun aPairByTheVoiceIsOlderUntilTheSoundWasTried() {
        val storage = MemoryStorage()
        val pairs = Pairings(storage)
        fun pair(audio: String, made: Long, voice: String = "en-us-x-voice", mapped: Boolean = false, tried: Boolean = false) =
            Pairing(audio, "b$audio", made, 1.0, voice, "en", 14.5, emptyList(), listOf(100, 200), "b$audio-1", "k", mapped = mapped, soundTried = tried)
        pairs.save(pair("a1", 1L))
        pairs.save(pair("a2", 2L, voice = "", mapped = true))
        pairs.save(pair("a3", 3L, tried = true))
        assertEquals(listOf(true, false, false), listOf("a1", "a2", "a3").map { pairs.of(it)!!.older })
        pairs.soundTried("a1", 9L)
        assertTrue("another pairing's by now", pairs.of("a1")!!.older)
        pairs.soundTried("a1", 1L)
        pairs.places("a1", listOf(Known.Place(10.0, 20.0)))
        pairs.healed(pairs.of("a1")!!.withLengths("k2", listOf(5L)))
        pairs.relinked("ba1", "ba1-1", "b9", "b9-1")
        val kept = Pairings(storage).forBook("b9")!!
        assertFalse(kept.older)
        assertEquals("the rest of it as it was", listOf("en-us-x-voice", "k2", 1), listOf(kept.voice, kept.audioKey, kept.places.size))
        assertTrue(pairs.ended(3L, pair("a3", 4L, tried = true)))
        assertFalse(pairs.of("a3")!!.older)
        pairs.save(pair("a1", 5L))
        assertTrue("paired anew", pairs.of("a1")!!.older)
    }

    // The band number a voice's last pair was kept with outlives the pair, by the voice's name: the next pairing with that
    // voice tries it first. A pairing answered at its third place and then ended leaves the number it ended with.
    @Test fun keepsEachVoicesLastBandNumber() {
        val storage = MemoryStorage()
        val pairs = Pairings(storage)
        fun pair(audio: String, book: String, alpha: Double, voice: String, made: Long = 1L) =
            Pairing(audio, book, made, alpha, voice, "en", 14.5, listOf(Known.Place(10.0, 20.0)), listOf(100, 200), "b", "a")
        assertNull(pairs.lastBand("en-us-x-voice"))
        pairs.save(pair("a1", "b1", 1.3, "en-us-x-voice"))
        pairs.save(pair("a2", "b2", 0.9, "en-gb-x-other"))
        assertEquals(1.3, pairs.lastBand("en-us-x-voice")!!, 0.0)
        assertEquals(0.9, pairs.lastBand("en-gb-x-other")!!, 0.0)
        pairs.unpair("a1")
        assertEquals("the number outlives its pair", 1.3, pairs.lastBand("en-us-x-voice")!!, 0.0)
        assertEquals("and Libri's restart", 1.3, Pairings(storage).lastBand("en-us-x-voice")!!, 0.0)
        pairs.save(pair("a3", "b3", 1.0, "en-us-x-voice", made = 7L))
        assertTrue(pairs.ended(7L, pair("a3", "b3", 1.2, "en-us-x-voice", made = 9L)))
        assertEquals("the number the pairing ended with", 1.2, pairs.lastBand("en-us-x-voice")!!, 0.0)
        assertNull(pairs.lastBand("a voice never paired with"))
    }

    // The band number is only a help to the next pairing. A store that cannot take it must not make save() or ended() say
    // the pair was not kept when it was: their callers take a throw for "not kept" (the card ends as failed) or "the end
    // not saved" (the log says so).
    @Test fun aPairKeptIsSaidKeptWhenItsBandNumberCannotBeWritten() {
        val inner = MemoryStorage()
        val storage = object : Storage by inner {
            override fun put(store: String, key: String, value: Any?) {
                if (store == Storage.SETTINGS && key == "pairBands") throw IllegalStateException("the store is full")
                inner.put(store, key, value)
            }
        }
        val pairs = Pairings(storage)
        fun pair(alpha: Double, made: Long) = Pairing("a1", "b1", made, alpha, "en-us-x-voice", "en", 14.5, listOf(Known.Place(10.0, 20.0)), listOf(100, 200), "b", "a")
        val saving = runCatching { pairs.save(pair(1.3, 7L)) }.exceptionOrNull()
        assertEquals("the pair is kept", 1.3, pairs.of("a1")!!.alpha, 0.0)
        assertNull("and save() says it was", saving)
        val ending = runCatching { pairs.ended(7L, pair(1.2, 9L)) }
        assertEquals("the pair as the search left it is kept", 1.2, pairs.of("a1")!!.alpha, 0.0)
        assertTrue("and ended() says it was", ending.getOrNull() == true)
    }

    // A book renamed or moved gets a new id, and its file key (BookRecord.fileKey: id, size, time) with it: the pair's key
    // follows, so a jump does not ask to match again.
    @Test fun aRenamedBookKeepsAPairItCanUse() {
        val pairs = Pairings(MemoryStorage())
        pairs.save(Pairing("a1", "b1", 1L, 1.1, "en-us-x-voice", "en", 14.5, listOf(Known.Place(10.0, 20.0)), listOf(100, 200), "b1-2048-77", "a"))
        // The mover gave the file a new time: the library knows it is the same one.
        pairs.relinked("b1", "b1-2048-77", "b9", "b9-2048-99")
        assertEquals("b9-2048-99", pairs.forBook("b9")!!.bookKey)
        // Come loose before the move: still loose after it.
        pairs.relinked("b9", "b9-3000-5", "b4", "b4-3000-6")
        assertEquals("b4-2048-99", pairs.forBook("b4")!!.bookKey)
        // The same text written anew.
        pairs.sameText(pairs.forBook("b4")!!, "b4-3000-6")
        assertEquals("b4-3000-6", pairs.forBook("b4")!!.bookKey)
    }
}
