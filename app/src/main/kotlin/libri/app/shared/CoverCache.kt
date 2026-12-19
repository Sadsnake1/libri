package libri.app.shared

import android.graphics.Bitmap
import android.util.LruCache

/**
 * The shelf's covers, decoded at the width they are drawn and kept while they fit. `decode` reads one off the main
 * thread and answers on it (Pictures.cover); asking again for one on its way does nothing.
 */
class CoverCache(private val decode: (id: String, width: Int, done: (Bitmap?) -> Unit) -> Unit, private val tintOf: (String) -> Int?) {
    /** A cover's foot color, once its picture came (Pictures.coverTint); null before. */
    fun tint(id: String): Int? = tintOf(id)

    private val kept = object : LruCache<String, Bitmap>(maxBytes()) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.allocationByteCount
    }
    /** Covers on their way, by key, with everyone waiting for each: a cell rebound while one came still hears it. */
    private val asked = HashMap<String, MutableList<(String) -> Unit>>()
    private val none = HashSet<String>()

    /** The cover now, or null; when it is not here yet it is asked for and `ready` hears when it comes. */
    fun get(id: String, width: Int, ready: (String) -> Unit): Bitmap? {
        val k = key(id, width)
        kept.get(k)?.let { return it }
        if (id in none) return null
        asked[k]?.let { waiting -> if (ready !in waiting) waiting += ready; return null }
        asked[k] = mutableListOf(ready)
        decode(id, width) { bitmap ->
            val waiting = asked.remove(k).orEmpty()
            if (bitmap == null) none += id else kept.put(k, bitmap)
            for (w in waiting) w(id)
        }
        return null
    }

    /** Whether the book was found to have no readable cover picture (its made cover is drawn). */
    fun hasNone(id: String): Boolean = id in none

    /** A cover changed (picked by hand, read again): it is decoded afresh next time. */
    fun forget(id: String) {
        none.remove(id)
        for (k in kept.snapshot().keys) if (k.startsWith("$id@")) kept.remove(k)
    }

    fun clear() {
        kept.evictAll()
        none.clear()
    }

    private fun key(id: String, width: Int) = "$id@$width"

    private companion object {
        /** About two screenfuls of grid covers on a large phone. */
        const val MAX_BYTES = 48 * 1024 * 1024

        /** What one of the three caches keeps: an eighth of the app's memory limit, [MAX_BYTES] at most, 8 MB at least. */
        fun maxBytes(): Int = minOf(MAX_BYTES.toLong(), Runtime.getRuntime().maxMemory() / 8).coerceAtLeast(8L shl 20).toInt()
    }
}
