package libri.desk

/**
 * The sweep's counts, each kept per book (a book named by a short hash of its file) and, under a heading that depends
 * on the page, per page size. Every count declared is printed, a 0 too; names a book brings (a CSS property, a mark at a
 * row's edge) join their heading as they are met.
 */
internal class SweepTally {
    private val names = LinkedHashMap<String, LinkedHashSet<String>>()
    private val sized = HashSet<String>()
    private val counts = HashMap<String, HashMap<String, Long>>()

    /** Declares a heading's counts, in the order they print; `bySize`: counted for each page size. */
    fun declare(heading: String, bySize: Boolean, vararg counted: String) {
        names.getOrPut(heading) { LinkedHashSet() }.addAll(counted)
        if (bySize) sized.add(heading)
    }

    fun add(heading: String, name: String, book: String, n: Long = 1, size: String = "") {
        names.getOrPut(heading) { LinkedHashSet() }.add(name)
        if (n == 0L) return
        val byBook = counts.getOrPut(key(heading, name, size)) { HashMap() }
        byBook[book] = (byBook[book] ?: 0L) + n
    }

    /** Adds every count of `other`, a book's own, into this. */
    fun addAll(other: SweepTally) {
        for ((heading, list) in other.names) names.getOrPut(heading) { LinkedHashSet() }.addAll(list)
        sized.addAll(other.sized)
        for ((k, byBook) in other.counts) {
            val into = counts.getOrPut(k) { HashMap() }
            for ((book, n) in byBook) into[book] = (into[book] ?: 0L) + n
        }
    }

    /** Each heading and its counts: the total, how many books hold any, and the three that hold most. */
    fun print(sizes: List<String>) {
        for ((heading, list) in names) {
            println("$heading:")
            if (list.isEmpty()) println("  none")
            for (name in list) {
                val parts = (if (heading in sized) sizes else listOf("")).map { size ->
                    val byBook = counts[key(heading, name, size)] ?: emptyMap<String, Long>()
                    val most = byBook.entries.sortedByDescending { it.value }.take(3).joinToString(", ") { "${it.key} ${it.value}" }
                    (if (size.isEmpty()) "" else "$size ") + "${byBook.values.sum()}" +
                        (if (byBook.isEmpty()) "" else " in ${byBook.size} book${if (byBook.size == 1) "" else "s"} ($most)")
                }
                println("  $name: ${parts.joinToString("; ")}")
            }
        }
    }

    /** A count's total over every book and page size. */
    fun total(heading: String, name: String): Long =
        counts.entries.sumOf { (k, byBook) -> if (k.startsWith("$heading|$name|")) byBook.values.sum() else 0L }

    private fun key(heading: String, name: String, size: String) = "$heading|$name|$size"
}
