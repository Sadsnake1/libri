package libri.core.audio

import libri.core.platform.FileRef
import libri.core.platform.Files
import libri.core.platform.FolderRef
import java.nio.ByteBuffer

/**
 * The picture beside a folder audiobook's files. A folder of a hundred audiobooks asks a hundred times at once, and finding
 * its pictures goes through every folder in it: they are found once and kept [KEPT_MS]. Blocks; any thread.
 */
class NearPictures(private val files: Files, private val now: () -> Long = { System.nanoTime() / 1_000_000 }) {
    private class Found(val folder: String, val at: Long, val byDir: Map<String, List<FileRef>>)
    private var last: Found? = null

    @Synchronized
    private fun of(folder: FolderRef): Map<String, List<FileRef>> {
        last?.let { if (it.folder == folder.uri && now() - it.at < KEPT_MS) return it.byDir }
        return files.scan(folder, TYPES).groupBy { parentOf(it.path ?: it.name) }.also { last = Found(folder.uri, now(), it) }
    }

    /** In its own folder (`dir`, "" for the picked folder's top), the one named cover, folder or front, else the only picture there; null with none. */
    fun of(folder: FolderRef, dir: String): ByteArray? {
        val pictures = of(folder)[dir] ?: return null
        val named = pictures.firstOrNull { p -> p.name.substringBeforeLast('.').lowercase() in NAMES }
        val chosen = named ?: pictures.singleOrNull() ?: return null
        return files.open(chosen.uri)?.use { channel ->
            val size = channel.size()
            if (size <= 0 || size > MOST_BYTES) return@use null
            val buffer = ByteBuffer.allocate(size.toInt())
            while (buffer.hasRemaining() && channel.read(buffer) > 0) Unit
            buffer.array()
        }
    }

    private companion object {
        val TYPES = listOf("jpg", "jpeg", "png", "webp")
        val NAMES = setOf("cover", "folder", "front", "albumart", "albumartlarge")
        const val MOST_BYTES = 16L * 1024 * 1024
        const val KEPT_MS = 60_000L
    }
}
