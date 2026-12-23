package libri.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The search's numbers against the reference's, read from both sources: every number that believes a place, guesses one
 * or reads the sound is the trial's (docs/sync), so one changed in the Kotlin alone fails here. The pairing's time is the
 * one allowed to differ: the phone's is three minutes, the reference's own checks keep their minute.
 */
class SyncNumbersTest {
    private val root: File = listOf(File("."), File("..")).first { File(it, "app/src/main").isDirectory }
    private val sync = File(root, "core/src/main/kotlin/libri/core/sync")
    private val reference = File(root, "docs/sync/reference")

    /** `const val NAME = number` (an expression of numbers too) and `val NAME = doubleArrayOf(...)`, by name. */
    private fun kotlin(file: String): Map<String, List<Double>> {
        val out = HashMap<String, List<Double>>()
        for (line in File(sync, file).readLines()) {
            Regex("""const val (\w+) = ([0-9.e+\-* f]+?)\s*(//.*)?$""").find(line.trim())?.let { m ->
                out[m.groupValues[1]] = listOf(m.groupValues[2].trim().removeSuffix("f").split('*').map { it.trim().toDouble() }.reduce { a, b -> a * b })
            }
            Regex("""val (\w+) = doubleArrayOf\(([^)]*)\)""").find(line)?.let { m ->
                out[m.groupValues[1]] = m.groupValues[2].split(',').map { it.trim().toDouble() }
            }
        }
        return out
    }

    /** `NAME = number` or `NAME = (numbers, ...)` at the top of a Python file, several to a line between `;`. */
    private fun python(file: String): Map<String, List<Double>> {
        val out = HashMap<String, List<Double>>()
        for (line in File(reference, file).readLines()) {
            if (line.startsWith(" ") || line.startsWith("def ") || line.startsWith("class ")) continue
            for (part in line.substringBefore('#').split(';')) {
                val m = Regex("""^\s*([A-Z][A-Z0-9_]*) = \(?([0-9., e+\-]+?)\)?\s*$""").find(part) ?: continue
                out[m.groupValues[1]] = m.groupValues[2].split(',').filter { it.isNotBlank() }.map { it.trim().toDouble() }
            }
        }
        return out
    }

    @Test fun theSearchsNumbersAreTheReferences() {
        val search = kotlin("Search.kt")
        val features = kotlin("Features.kt")
        val laying = kotlin("Laying.kt")
        val chapters = kotlin("Chapters.kt")
        val phone = python("phone_search.py")
        val voice = python("voice.py")
        val net = kotlin("Net.kt")
        val netOfReference = python("model/net.py")
        // Kotlin's name, its value; the reference's name, its value.
        val pairs = listOf(
            "SYNC_BAR" to "BAR", "SYNC_MODEL_BAR" to "MODEL_BAR", "MODEL_SIDE" to "MODEL_SIDE", "HOP_S" to "HOP_S", "BEST" to "BEST", "NARROW" to "NARROW", "WIDE" to "WIDE", "WIDEST" to "WIDEST",
            "SHARE" to "SHARE", "PROBES" to "PROBES", "PLACES" to "PLACES", "NEED" to "NEED", "EDGE" to "EDGE", "ALPHAS" to "ALPHAS",
            "SYNC_CPS" to "CPS0", "INSIDE" to "INSIDE", "TENTH" to "TENTH",
        ).map { (k, p) -> Triple("Search.$k", search[k], phone[p]) } +
            listOf(Triple("SyncFront.SHORT", kotlin("SyncFront.kt")["SHORT"], phone["SHORT"])) +
            listOf("SYNC_MAP_BAR" to "MAP_BAR", "SYNC_MAP_L" to "MAP_L", "SYNC_MAP_PAIRED" to "MAP_PAIRED")
                .map { (k, p) -> Triple("VoiceMap.$k", kotlin("VoiceMap.kt")[k], phone[p]) } +
            listOf("HOP", "WIN", "NFFT", "FMAX", "NMEL", "NCEP", "FLOOR").map { Triple("Features.$it", features[it], voice[it]) } +
            listOf(Triple("Features.FPS", features["FPS"], phone["FPS"])) +
            listOf("CTX", "MEAN_F").map { Triple("Net.$it", net[it], netOfReference[it]) } +
            listOf("GRID", "STEP", "SLACK", "UNIT", "LOOSE", "FAR", "FILL", "CLEAR", "RUNS", "EVEN").map { Triple("Chapters.$it", chapters[it], phone[it]) }
        for ((name, ours, theirs) in pairs) {
            assertTrue("$name read from the Kotlin", ours != null)
            assertTrue("$name read from the reference", theirs != null)
            assertEquals(name, theirs, ours)
        }
        // The sound decoded a piece at a time: the reference in seconds, the Kotlin in samples at 16 kHz.
        assertEquals("Search.PIECE", phone.getValue("PIECE").single() * features.getValue("RATE").single(), search.getValue("PIECE").single(), 0.0)
        // The laying's "no way through": dtw.c's #define, Laying's constant.
        val big = Regex("""#define BIG ([0-9.e+]+)f?""").find(File(reference, "dtw.c").readText())!!.groupValues[1].toDouble()
        assertEquals("Laying.BIG", big, laying.getValue("BIG").single(), 0.0)
    }

    /** The one number allowed to differ, said by name: the phone's pairing has three minutes, the reference's checks one. */
    @Test fun thePairingsTimeIsThePhonesOwn() {
        assertEquals(listOf(180.0), kotlin("Search.kt")["SYNC_PAIRING_S"])
        assertEquals(listOf(60.0), python("phone_search.py")["MINUTE"])
        assertNotEquals(kotlin("Search.kt")["SYNC_PAIRING_S"], python("phone_search.py")["MINUTE"])
    }
}
