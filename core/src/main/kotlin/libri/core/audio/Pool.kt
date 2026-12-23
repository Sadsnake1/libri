package libri.core.audio

/** Things dear to make, kept between uses by their kind, `most` of a kind at once; `release` lets one go. Any thread. */
class Pool<T : Any>(private val most: Int, private val release: (T) -> Unit) {
    private val kept = HashMap<String, ArrayDeque<T>>()

    /** One of the kind, no longer kept; null when none is. */
    fun take(kind: String): T? = synchronized(kept) { kept[kind]?.removeLastOrNull() }

    fun putBack(kind: String, one: T) {
        val full = synchronized(kept) { kept.getOrPut(kind) { ArrayDeque() }.let { q -> (q.size >= most).also { if (!it) q.addLast(one) } } }
        if (full) release(one)
    }

    /** Lets go of every kind but these. */
    fun keepOnly(kinds: Set<String>) {
        val gone = synchronized(kept) { (kept.keys - kinds).flatMap { kept.remove(it)!! } }
        gone.forEach(release)
    }

    fun close() = keepOnly(emptySet())
}
