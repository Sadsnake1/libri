package libri.core.audio

import java.io.File
import java.io.IOException

/**
 * How many pieces a long sound is decoded in side by side, found on the phone as it works: decoders share more than the
 * cores, and on some phones one alone is sooner than four. The first stretches try each of [WAYS], the rest take the
 * quickest. `known`: what an earlier audiobook of the kind found on this phone ([KeptWays]), taken from the first; 0 for none.
 */
class Quickest(most: Int, private val known: Int = 0) {
    private val ways = WAYS.filter { it <= most }
    /** Seconds a second of sound took, by the pieces tried. */
    private val took = HashMap<Int, Double>()

    /** The quickest so far; before the first, the one known. */
    val best: Int get() = took.minByOrNull { it.value }?.key ?: known

    /** The pieces for the next stretch. */
    fun next(): Int = if (known in ways) known else ways.firstOrNull { it !in took } ?: best

    /** Whether every way was tried, so [best] is worth keeping. */
    val told: Boolean get() = took.keys.containsAll(ways)

    /** A stretch of `soundS` seconds took `seconds` in `pieces`; the first of each number counts. Short ones say nothing. */
    fun took(pieces: Int, soundS: Double, seconds: Double) { if (soundS >= ENOUGH_S) took.putIfAbsent(pieces, seconds / soundS) }

    private companion object {
        val WAYS = listOf(4, 1, 8, 2)
        const val ENOUGH_S = 120.0
    }
}

/** What [Quickest] found on this phone by the kind of sound, a line each in `file`; tried anew once `system`, the phone's own version, is another. */
class KeptWays(private val file: File, private val system: String) {
    private fun lines(): List<String> = try { file.readLines().takeIf { it.firstOrNull() == system }?.drop(1) } catch (e: IOException) { null } ?: emptyList()

    /** The pieces for the kind; 0 when not known. */
    @Synchronized
    fun of(kind: String): Int = lines().firstOrNull { it.substringBefore('=') == kind }?.substringAfter('=')?.toIntOrNull() ?: 0

    @Synchronized
    fun keep(kind: String, pieces: Int) {
        val all = lines().filter { it.substringBefore('=') != kind } + "$kind=$pieces"
        // Not kept, it is only found again.
        try { file.writeText((listOf(system) + all).joinToString("\n")) } catch (e: IOException) { return }
    }
}
