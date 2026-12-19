package libri.core.library

/**
 * When Libri looks through the reader's folders by itself (at most once a day), and which found files it offers (never
 * the same one twice). The clock is passed in.
 */
object Looking {
    /** Between looks by itself; a look the reader asks for comes at once. */
    const val EVERY_MS = 24L * 60 * 60 * 1000

    /** `lastLooked` 0 for never; a clock set back counts as due. */
    fun byItself(lastLooked: Long, now: Long): Boolean = lastLooked <= 0L || now < lastLooked || now - lastLooked >= EVERY_MS

    /** A left-out file by id, size and time, so the same file changed is offered again. */
    fun leftOutKey(id: String, size: Long, modified: Long): String = "$id@$size@$modified"

    /** By its key, or by its id alone (as older lists kept it). */
    fun isLeftOut(skipped: Set<String>, id: String, size: Long, modified: Long): Boolean =
        leftOutKey(id, size, modified) in skipped || id in skipped

    /**
     * The left-out keys still standing after a look, given the found files not on the shelves (`present`: id, size,
     * time); one gone or changed is forgotten.
     */
    fun kept(skipped: Set<String>, present: List<Triple<String, Long, Long>>): Set<String> {
        val found = HashSet<String>()
        for ((id, size, modified) in present) { found += leftOutKey(id, size, modified); found += "id:$id" }
        return skipped.filterTo(LinkedHashSet()) { k -> if ('@' in k) k in found else "id:$k" in found }
    }
}
