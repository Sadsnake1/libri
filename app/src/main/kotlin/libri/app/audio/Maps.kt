package libri.app.audio

import libri.app.shell.CrashLog
import libri.core.sync.Pairing
import libri.core.sync.beads.BeadMap
import libri.core.sync.beads.Beads
import libri.core.sync.beads.Hearing
import libri.core.sync.beads.PartSearch
import libri.core.util.Hash
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer

/**
 * The maps of the pairs matched by the sound (core's BeadMap), files in `folder` named by audiobook and pairing: no word of
 * the book is in them. A new pairing's map is written before its pair is kept and the old one's deleted after ([keep]), so Libri ended at any moment leaves a pair with its own map. The last one read is kept in memory. Blocks, but
 * for [ready].
 */
class Maps(private val folder: File) {
    @Volatile private var last: Pair<String, BeadMap>? = null

    /** The files of a pairing whose pair is not kept yet, by name: no one else's to delete. */
    @Volatile private var pending: String? = null

    private fun name(audioId: String) = Hash.of(audioId)
    private fun name(pair: Pairing) = "${name(pair.audioId)}-${pair.made}"

    /** The pair's file of a kind; one kept before they were named by their pairing has the audiobook's name alone. */
    private fun file(pair: Pairing, kind: String): File {
        val own = File(folder, "${name(pair)}.$kind")
        return if (own.exists()) own else File(folder, "${name(pair.audioId)}.$kind").takeIf { it.exists() } ?: own
    }

    /** Where a pairing under way keeps what it heard, so it goes on from there. */
    fun heardFile(audioId: String) = File(folder, "${name(audioId)}.heard")

    /** What the search of an unfinished pair had found (PartSearch.write), so it is not searched for again when Libri is next opened. */
    fun keepFound(pair: Pairing, part: PartSearch) = put(pair, "found") { part.write(it) }

    /** Whether `part` goes on from what was kept. */
    fun goOn(pair: Pairing, part: PartSearch): Boolean = try { file(pair, "found").inputStream().use { part.goOn(it) } } catch (e: IOException) { false }

    /** The map of `pair`; null when there is none, or it is another pairing's: match again. */
    fun of(pair: Pairing): BeadMap? {
        ready(pair)?.let { return it }
        // A pair being made has none yet: that is no fault to write down.
        val kept = file(pair, "map").takeIf { it.exists() } ?: return null
        val map = try { kept.inputStream().use { BeadMap.read(it) } } catch (e: IOException) {
            CrashLog.step("a pair's map not read (${e.javaClass.simpleName})")
            return null
        }
        if (map.made != pair.made) return null
        last = pair.audioId to map
        return map
    }

    /** Whether a map of the pair's audiobook is kept at all, this pairing's or not. */
    fun kept(pair: Pairing): Boolean = file(pair, "map").exists()

    /** As [of], from memory alone. */
    fun ready(pair: Pairing): BeadMap? = last?.takeIf { it.first == pair.audioId && it.second.made == pair.made }?.second

    /**
     * Whether the rest of `pair` is still to be heard ([Filling]): its own map was made from part of the sound, or is gone
     * while what was heard for it is still here. Another pairing of the audiobook called off leaves such a file too, so the
     * map is asked, not the files. Blocks.
     */
    fun unfinished(pair: Pairing): Boolean {
        val whole = whole(pair)
        return if (whole != null) !whole else heardFile(pair.audioId).exists()
    }

    /** Whether the map of `pair` is whole; null when it has none. Its first bytes alone are read. */
    fun whole(pair: Pairing): Boolean? = ready(pair)?.whole
        ?: try { file(pair, "map").inputStream().use { BeadMap.head(it) }.takeIf { it.made == pair.made }?.whole } catch (e: IOException) { null }

    /** Whether `map` may stand where `now` does: never one that knows less of the same pairing. */
    private fun mayFollow(now: BeadMap?, map: BeadMap) = now == null || now.made != map.made || map.whole ||
        !now.whole && map.path.share >= LEAST * now.path.share

    /** The pair's newer map, in memory alone. */
    fun put(pair: Pairing, map: BeadMap) { if (mayFollow(of(pair), map)) last = pair.audioId to map }

    /** Written whole beside the old one, then put in its place. */
    fun write(pair: Pairing, map: BeadMap) {
        if (!mayFollow(of(pair), map)) return
        put(pair, "map") { map.write(it) }
        if (map.whole) file(pair, "found").delete()
        last = pair.audioId to map
    }

    /**
     * `pair` just made, and its map: the map is on the disk first, beside those of the audiobook's pair till now, and only then
     * is the pair kept, by `save`. A map that cannot be written throws, and no pair is kept. Whether both are.
     */
    fun keep(pair: Pairing, map: BeadMap, save: () -> Boolean): Boolean {
        pending = name(pair)
        var kept = false
        try {
            write(pair, map)
            kept = save()
        } finally {
            settled(pair, kept)
        }
        return kept
    }

    /** The pair being made is kept (its audiobook's other maps go), or not, and its own go. */
    private fun settled(pair: Pairing, kept: Boolean) {
        val own = name(pair)
        filesOf(name(pair.audioId)).forEach { if ((it.nameWithoutExtension == own) != kept) it.delete() }
        if (!kept && last?.second?.made == pair.made) last = null
        pending = null
    }

    /** The phone is short of memory: the map kept in it goes unless `inUse` says its audiobook's is wanted, and is read from its file again. */
    fun letGo(inUse: (String) -> Boolean) { last?.let { if (!inUse(it.first)) last = null } }

    private fun filesOf(audio: String): List<File> =
        folder.listFiles()?.filter { it.extension in OF_A_PAIR && it.nameWithoutExtension.substringBefore('-') == audio } ?: emptyList()

    private fun put(pair: Pairing, kind: String, write: (OutputStream) -> Unit) {
        folder.mkdirs()
        val to = File(folder, "${name(pair)}.$kind")
        val next = File(to.path + ".new")
        // On the disk before it takes the name: a phone switched off then has the old file, or this one whole.
        FileOutputStream(next).use { write(it); it.flush(); it.fd.sync() }
        if (!next.renameTo(to)) { to.delete(); if (!next.renameTo(to)) throw IOException("${to.extension} could not be kept") }
        if (pending != name(pair)) File(folder, "${name(pair.audioId)}.$kind").delete()
    }

    /** Files of other pairings than `kept` go: unpaired, removed or matched anew. Those of one under way stay. */
    fun keepOnly(kept: List<Pairing>) {
        val names = kept.mapTo(HashSet()) { name(it) }
        // One from before the names had a pairing: its pair's own while there is no newer.
        for (p in kept) if (!File(folder, "${name(p)}.map").exists()) names += name(p.audioId)
        folder.listFiles()?.forEach { if (it.extension in OF_A_PAIR && it.nameWithoutExtension !in names && it.nameWithoutExtension != pending) it.delete() }
        last?.let { (id, map) -> if (kept.none { it.audioId == id } && pending != "${name(id)}-${map.made}") last = null }
    }

    /** What was heard for a pairing called off goes a month after, unless its audiobook is paired. */
    fun tidy(kept: List<Pairing>, now: Long) {
        keepOnly(kept)
        val names = kept.mapTo(HashSet()) { name(it.audioId) }
        folder.listFiles()?.forEach { if (it.extension == "heard" && it.nameWithoutExtension !in names && now - it.lastModified() > HEARD_KEPT_MS) it.delete() }
    }

    /** An audiobook removed from Libri: what a pairing had heard of it goes. */
    fun forget(audioId: String) { heardFile(audioId).delete() }

    private companion object {
        val OF_A_PAIR = setOf("map", "found")
        /** A map growing may lose a little of what it believed: this share of it at the least must stay. */
        const val LEAST = 0.9
        const val HEARD_KEPT_MS = 30L * 24 * 60 * 60 * 1000
    }
}

/**
 * What a pairing has heard so far, a stretch after another in the order they came, each with its first frame and how many,
 * under `key`, the audiobook's files, their `lengths` and the model's own size: another audiobook's, or another model's, is
 * begun again. `older`: the key such a file had before the lengths were kept in it, which is gone on from too.
 */
class HeardFile(private val file: File, private val key: String, private val lengths: List<Long>, private val frames: Int, private val older: String = "") {
    private var out: DataOutputStream? = null
    private fun headOf(mark: String) = "$mark|$key|${lengths.joinToString(",")}|$frames|${Hearing.MARK}"
    private val head: ByteArray get() = headOf(MARK).toByteArray()

    /** What is kept read into `scores`; answers its stretches. What stands after the last whole one is cut off, and [add] goes on. */
    fun read(scores: ByteArray): List<IntRange> {
        file.parentFile?.mkdirs()
        val stretches = ArrayList<IntRange>()
        var good = 0L
        var old = false
        try {
            if (file.exists()) DataInputStream(file.inputStream().buffered()).use { b ->
                val h = headIn(b)
                // Two bytes a score, as they were kept once: read as one, and gone on from in a file of its own.
                val wide = String(h) == "LHRD2|$older|$frames|${Hearing.MARK}" || String(h) == headOf("LHRD3")
                if (!wide && !h.contentEquals(head)) throw IOException("another")
                good = 4L + h.size
                old = wide
                while (good < file.length()) {
                    val from = b.readInt()
                    val count = b.readInt()
                    if (from < 0 || count < 1 || from.toLong() + count > frames) throw IOException("damaged")
                    val at = from * Beads.KINDS
                    if (wide) {
                        val bytes = ByteArray(2 * count * Beads.KINDS)
                        b.readFully(bytes)
                        val was = ByteBuffer.wrap(bytes).asShortBuffer()
                        for (i in 0 until count * Beads.KINDS) scores[at + i] = Hearing.kept(was.get(i) / Short.MAX_VALUE.toFloat())
                    } else b.readFully(scores, at, count * Beads.KINDS)
                    stretches += from until from + count
                    good += 8L + (if (wide) 2 else 1) * count * Beads.KINDS
                }
            }
        } catch (e: IOException) {
            // Cut short, or another's: what was whole stands.
        }
        if (old && stretches.isNotEmpty()) {
            // Whole beside the old one before it takes its place, so an end in between loses nothing.
            val next = File(file.path + ".new")
            out = begun(next)
            for (r in stretches) add(r.first, scores.copyOfRange(r.first * Beads.KINDS, (r.last + 1) * Beads.KINDS))
            close()
            if (!next.renameTo(file)) { file.delete(); next.renameTo(file) }
            out = DataOutputStream(FileOutputStream(file, true))
        } else if (good == 0L || old) {
            file.delete()
            out = begun(file)
        } else {
            RandomAccessFile(file, "rw").use { it.setLength(good) }
            out = DataOutputStream(FileOutputStream(file, true))
        }
        return stretches
    }

    /** The scores of the stretch that begins at frame `from`. */
    fun add(from: Int, stretch: ByteArray) { out?.write(ByteBuffer.allocate(8 + stretch.size).putInt(from).putInt(stretch.size / Beads.KINDS).put(stretch).array()) }

    private fun begun(file: File) = DataOutputStream(FileOutputStream(file)).also { it.writeInt(head.size); it.write(head) }

    fun close() { try { out?.close() } catch (e: IOException) { /* what is whole is read again */ } ; out = null }

    fun drop() { close(); file.delete() }

    companion object {
        private const val MARK = "LHRD4"
        private const val MOST_HEAD = 1 shl 20

        private fun headIn(b: DataInputStream) = ByteArray(b.readInt().also { if (it !in 1..MOST_HEAD) throw IOException("not one") }).also { b.readFully(it) }

        /** The lengths the files `key` names were heard with, kept in `file`; null when it is of others, or there is none. */
        fun lengths(file: File, key: String): List<Long>? = try {
            val parts = String(DataInputStream(file.inputStream().buffered()).use { headIn(it) }).split('|')
            if (parts.size == 5 && (parts[0] == MARK || parts[0] == "LHRD3") && parts[1] == key) parts[2].split(',').map { it.toLong() } else null
        } catch (e: IOException) { null } catch (e: NumberFormatException) { null }
    }
}
