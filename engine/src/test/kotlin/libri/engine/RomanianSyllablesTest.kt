package libri.engine

import libri.engine.text.RomanianSyllables
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Libri's own Romanian hyphenation: the breaks shown as hyphens. */
class RomanianSyllablesTest {
    private fun cut(word: String): String {
        val at = RomanianSyllables.points(word)
        val out = StringBuilder()
        var from = 0
        for (p in at) { out.append(word, from, p).append('-'); from = p }
        return out.append(word, from, word.length).toString()
    }

    @Test fun oneConsonantGoesWithTheNextVowel() {
        assertEquals("ca-să", cut("casă"))
        assertEquals("fru-moa-să", cut("frumoasă"))
    }

    @Test fun twoConsonantsSplitUnlessAStopBeforeLOrR() {
        assertEquals("car-te", cut("carte"))
        assertEquals("ta-blă", cut("tablă"))
        assertEquals("co-dru", cut("codru"))
    }

    @Test fun threeConsonantsKeepTheFirstUnlessAKnownGroup() {
        assertEquals("as-tru", cut("astru"))
        assertEquals("punc-tul", cut("punctul"))
    }

    @Test fun chAndGhBeforeEOrIAreOneConsonant() {
        assertEquals("ve-che", cut("veche"))
        assertEquals("un-ghiu", cut("unghiu"))
    }

    @Test fun leavesTwoLettersAtEachEndAndNeverSplitsVowels() {
        assertEquals("exa-men", cut("examen"))
        assertEquals("poe-zie", cut("poezie"))
        assertEquals("Car-te", cut("Carte"))
    }

    @Test fun aWordWithAHyphenOrTooShortHasNone() {
        assertEquals(0, RomanianSyllables.points("într-o").size)
        assertEquals(0, RomanianSyllables.points("are").size)
    }

    // ---- a final i after consonants ----

    /** A final "chi" or "ghi" is one sound with what stands before it: no point there. */
    @Test fun romanianDoesNotBreakBeforeAFinalChiOrGhi() {
        for (w in listOf("vechi", "urechi", "perechi", "unchi", "unghi", "triunghi", "mu\u0219chi", "genunchi")) {
            assertFalse("$w: a point before its last three letters", RomanianSyllables.points(w).contains(w.length - 3))
        }
    }

    /** Guard: a final consonant, l or r, and i still parts from the syllable before. */
    @Test fun romanianStillBreaksBeforeAFinalGroupWithLOrR() {
        for (w in listOf("socri", "no\u0219tri", "mini\u0219tri")) {
            assertTrue("$w: a point before its last three letters", RomanianSyllables.points(w).contains(w.length - 3))
        }
    }
}
