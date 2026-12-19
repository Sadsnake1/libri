package libri.app.audio

import android.os.SystemClock
import libri.app.kit.Strings
import libri.app.shell.App
import libri.app.shell.CrashLog
import libri.core.model.AudiobookRecord
import libri.core.model.BookRecord
import libri.core.sync.NextTry
import libri.core.sync.Pairings
import libri.core.sync.Search
import libri.core.sync.SyncParallel
import libri.core.util.Hash
import java.io.File
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.Future

/**
 * Reading and listening at one place, for the whole app: the pairs as kept (core's Pairings; its calls block, so on the
 * database thread), the cores the search's looks share, and the Sync log.
 */
/**
 * Where jumps of a pair landed beside the place asked (a stretch the voice could not be heard in: music, an effect),
 * by pair (its book's and audiobook's ids and the voice), for as long as Libri runs: a jump from the same place goes
 * straight there, with no search (the review of 19 December, item 21). At most [MOST] a pair, the oldest let go first.
 */
class BesideLandings {
    /** A jump that landed beside: from `from` (a character of the book, or a second of the audiobook) to its place. */
    class Landing(val toBook: Boolean, val from: Double, val index: Int, val ms: Long, val cfi: String?, val awayS: Double)

    private val all = HashMap<String, ArrayDeque<Landing>>()

    /** The landing kept for pair `key` from within `reach` of `from`, the same way, the latest; null when there is none. */
    fun near(key: String, toBook: Boolean, from: Double, reach: Double): Landing? =
        all[key]?.lastOrNull { it.toBook == toBook && Math.abs(it.from - from) <= reach }

    /** A jump of pair `key` landed beside: kept for the next jump from the same place. */
    fun keep(key: String, b: Landing) {
        val mine = all.getOrPut(key) { ArrayDeque() }
        mine.removeAll { it.toBook == b.toBook && it.from == b.from }
        mine.addLast(b)
        while (mine.size > MOST) mine.removeFirst()
    }

    companion object {
        /** The landings kept for each pair. */
        const val MOST = 64
    }
}

class Pairs(private val app: App) {
    val store = Pairings(app.platform.storage)

    val log = SyncLog(File(app.filesDir, "sync-log.txt")) { app.threads.background(it) }

    /**
     * What the last pairing stopped at its minute kept, for the next pairing of the same book, audiobook and voice to go
     * on from (core's NextTry). In memory only.
     */
    val nextTry = NextTry()

    /** The search's layings side by side, on the phone's cores (all but one, four at most). */
    val parallel: SyncParallel by lazy {
        val cores = (Runtime.getRuntime().availableProcessors() - 1).coerceIn(1, 4)
        val pool = Executors.newFixedThreadPool(cores) { task -> Thread(task, "libri-sync-looks").apply { priority = Thread.NORM_PRIORITY - 1 } }
        SyncParallel { count, task ->
            val done = ArrayList<Future<*>>(count)
            for (i in 0 until count) done += pool.submit { task(i) }
            for (f in done) f.get()
        }
    }

    /**
     * The last jump's reading and decoding (core's Search.Work), for the next jump of the same pair: a jump back and forth
     * within a few pages reads and decodes nothing again. One pair's at a time, for [JUMP_WORK_MS] after its jump; let
     * go when the phone is short of memory. Sync thread.
     */
    private var jumpWork: Triple<String, Long, Search.Work>? = null
    private var watching = false

    /** The work kept for pair `key` (its book's and audiobook's ids), if its last jump was lately. */
    fun jumpWork(key: String): Search.Work? = jumpWork?.takeIf { it.first == key && SystemClock.elapsedRealtime() - it.second < JUMP_WORK_MS }?.third

    /** A jump of pair `key` done: what it read and decoded kept, the last pair's let go. */
    fun keepJumpWork(key: String, work: Search.Work) {
        if (!watching) { watching = true; app.whenShortOfMemory { app.threads.sync { jumpWork = null } } }
        jumpWork = Triple(key, SystemClock.elapsedRealtime(), work)
    }

    /** Where jumps landed beside the place asked, for the next jump from the same place (BesideLandings). Sync thread. */
    val beside = BesideLandings()

    /** The audiobooks paired with a book, by id: the shelf's link on their covers. Database thread. */
    fun pairedAudio(): Set<String> = store.list().mapTo(HashSet()) { it.audioId }

    /** A book or an audiobook removed from Libri: its pair goes. Database thread (the caller's). */
    fun removed(bookId: String?, audioId: String?) = store.removed(bookId, audioId)

    /** A book given a new id (renamed or moved in its folder): its pair follows it, on the database thread. */
    fun relinked(from: String, to: String) = app.threads.store { store.relinked(from, to) }

    companion object {
        /** How long a jump's work stays for the next jump of the same pair. */
        private const val JUMP_WORK_MS = 10 * 60 * 1000L

        /** The book's file as matched: its id, size and time. */
        fun bookKey(b: BookRecord): String = b.fileKey

        /** The audiobook's files as matched: each one's address and length. */
        fun audioKey(a: AudiobookRecord): String = Hash.of(a.tracks.joinToString("|") { "${it.uri}:${it.durationMs}" })
    }
}

/**
 * The Sync log: each pairing and jump, newest first. The last [KEPT] are written to `file` off the main thread as each is
 * added and read back by [load] at start, so a pairing that ended Libri is still there next time. Each entry's first
 * line is also a crash-log step. No book text and no file name in it.
 */
class SyncLog(private val file: File? = null, private val background: (Runnable) -> Unit = { it.run() }) {
    class Entry(
        val way: String,
        val found: Boolean,
        /** The fit of the place believed (NaN when none). */
        val fit: Double,
        /** How wide it searched. */
        val wide: String,
        /** Minutes of voice read. */
        val voiceMinutes: Double,
        val voiceS: Double,
        val decodingS: Double,
        val layingS: Double,
        val allS: Double,
        /** What else is worth knowing (pairing's places found, a refusal's reason). */
        val note: String,
        /** Lines under it: a pairing's looks, its sound, voice and book. */
        val lines: List<String> = emptyList(),
    )

    private val entries = ArrayList<Entry>()

    /**
     * Held while the file is read or written, as two saves at once would write the same new file. [loaded] is false until
     * the kept entries are read, so a save before that writes nothing over them.
     */
    private val fileLock = Object()
    private var loaded = file == null

    fun add(e: Entry) {
        synchronized(entries) { entries.add(0, e) }
        CrashLog.step(Strings.SyncLog.syncEntry(e.way, e.found, e.fit, e.wide, e.voiceMinutes))
        background { save() }
    }

    fun all(): List<Entry> = synchronized(entries) { entries.toList() }

    /** The entries kept from before, after any of this run's, then the file written again. Blocks: at start, off the main thread. */
    fun load() {
        val f = file ?: return
        synchronized(fileLock) {
            if (loaded) return
            val text = try { if (f.exists()) f.readText() else "" } catch (e: IOException) { "" }
            val read = if (text.isEmpty()) emptyList() else text.split(BETWEEN).mapNotNull { parse(it) }
            synchronized(entries) { entries.addAll(read) }
            loaded = true
        }
        save()
    }

    /** The newest [KEPT] entries written over the file, once the kept ones are read. On a background thread. */
    private fun save() {
        val f = file ?: return
        synchronized(fileLock) {
            if (!loaded) return
            val text = synchronized(entries) { entries.take(KEPT).joinToString(BETWEEN) { write(it) } }
            try {
                val next = File(f.path + ".new")
                next.writeText(text)
                if (!next.renameTo(f)) { f.delete(); next.renameTo(f) }
            } catch (e: IOException) {
                // Not kept this time; the next entry tries again.
            }
        }
    }

    /** One entry: its numbers and words on a line, tab between them, then its lines under it. */
    private fun write(e: Entry): String =
        listOf(e.way, e.found, e.fit, e.wide, e.voiceMinutes, e.voiceS, e.decodingS, e.layingS, e.allS, e.note).joinToString(TAB) { flat(it.toString()) } +
            e.lines.joinToString("") { LINE + flat(it) }

    /** A field on its one line: a tab becomes a space, a line's end the unit mark, given back by [parse]. */
    private fun flat(s: String) = s.replace(TAB, " ").replace(LINE, UNIT)

    /** An entry read back; null when it is not one. */
    private fun parse(block: String): Entry? {
        val rows = block.split(LINE).map { it.replace(UNIT, LINE) }
        val head = rows.first().split(TAB)
        if (head.size != 10) return null
        fun num(i: Int) = head[i].toDoubleOrNull() ?: Double.NaN
        return Entry(head[0], head[1] == "true", num(2), head[3], num(4), num(5), num(6), num(7), num(8), head[9], rows.drop(1).filter { it.isNotEmpty() })
    }

    private companion object {
        /** Entries kept on the phone. */
        const val KEPT = 20
        const val TAB = "\t"
        const val LINE = "\n"
        /** A line's end inside a field (a jump's note has two lines): the unit separator, never in a log's words. */
        const val UNIT = "\u001F"
        /** Between two entries in the file: an empty line. */
        const val BETWEEN = "\n\n"
    }
}
