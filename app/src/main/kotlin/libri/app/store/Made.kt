package libri.app.store

import libri.engine.cache.MadeStore
import java.io.File
import java.io.IOException

/**
 * Files the app made from a book and can make again (page indexes, a comic's page sizes), kept in the cache folder as
 * `made/<kind>/<key>`. Written to a temporary name and renamed, so a half-written file is never read. A failure to read
 * or write is never an error: the thing is simply made again.
 */
class Made(private val root: File) : MadeStore {
    private fun safe(name: String): String = name.replace(UNSAFE, "_")
    private fun file(kind: String, key: String) = File(File(root, safe(kind)), safe(key))

    override fun get(kind: String, key: String): ByteArray? = try {
        val f = file(kind, key)
        if (f.isFile) { f.setLastModified(System.currentTimeMillis()); f.readBytes() } else null
    } catch (e: IOException) {
        null
    }

    override fun put(kind: String, key: String, bytes: ByteArray) {
        try {
            val f = file(kind, key)
            f.parentFile?.mkdirs()
            val part = File(f.path + ".part")
            part.writeBytes(bytes)
            if (!part.renameTo(f)) part.delete()
        } catch (e: IOException) {
            // the cache is full or gone: nothing is lost
        }
    }

    /** Deletes everything made for a book: keys that are its id or start with it and a dash, not a longer id's. */
    override fun drop(bookId: String) {
        val start = safe(bookId)
        root.listFiles()?.forEach { kind -> kind.listFiles()?.forEach { if (it.name == start || it.name.startsWith("$start-")) it.delete() } }
    }

    /** Deletes the files used longest ago until the folder is under `maxBytes`. Run now and then in the background. */
    fun trim(maxBytes: Long) {
        val all = ArrayList<File>()
        root.listFiles()?.forEach { kind -> kind.listFiles()?.let { all.addAll(it) } }
        var total = 0L
        for (f in all) total += f.length()
        all.sortBy { it.lastModified() }
        for (f in all) {
            if (total <= maxBytes) break
            total -= f.length()
            f.delete()
        }
    }

    private companion object {
        /** What a file name here may not hold. */
        val UNSAFE = Regex("[^A-Za-z0-9._-]")
    }
}
