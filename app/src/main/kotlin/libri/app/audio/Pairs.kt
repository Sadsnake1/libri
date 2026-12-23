package libri.app.audio

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.PowerManager
import android.os.SystemClock
import java.io.File
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.Future
import libri.app.kit.Strings
import libri.app.shell.App
import libri.app.shell.CrashLog
import libri.core.model.AudiobookRecord
import libri.core.model.BookRecord
import libri.core.sync.BesideLandings
import libri.core.sync.NextTry
import libri.core.sync.Pairing
import libri.core.sync.Pairings
import libri.core.sync.Search
import libri.core.sync.SyncParallel
import libri.core.sync.Timeline
import libri.core.sync.asMatched
import libri.core.sync.beads.Hearing
import libri.core.sync.healed

/**
 * Reading and listening at one place, for the whole app: the pairs as kept (core's Pairings; its calls block, so on the
 * database thread), the cores the search's looks share, and the Sync log.
 */
class Pairs(private val app: App) : Filling.Home {
    val store = Pairings(app.platform.storage)

    /** The maps of the pairs matched by the sound. */
    override val maps = Maps(File(app.filesDir, "maps"))

    /** Hears the rest of the pairs made from part of their sound. */
    val filling = Filling(this)

    val log = SyncLog(File(app.filesDir, "sync-log.txt"), app.version) { app.threads.background(it) }

    /**
     * What the last pairing stopped at its minute kept, for the next pairing of the same book, audiobook and voice to go
     * on from (core's NextTry). In memory only.
     */
    val nextTry = NextTry()

    /** A jump's layings side by side, on the phone's cores (all but one, four at most). */
    override val parallel: SyncParallel by lazy { onCores(4) }

    /** A whole pairing's: every core but one, the small ones too, for its work comes in many small tasks. */
    override val parallelAll: SyncParallel by lazy { onCores(8) }

    private fun onCores(most: Int): SyncParallel {
        val cores = (Runtime.getRuntime().availableProcessors() - 1).coerceIn(1, most)
        val pool = Executors.newFixedThreadPool(cores) { task -> Thread(task, "libri-sync-looks").apply { priority = Thread.NORM_PRIORITY - 1 } }
        return SyncParallel { count, task ->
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
    @Volatile private var jumpWork: Triple<String, Long, Search.Work>? = null

    init {
        // Let go of at once, not on the sync thread, where a pairing would hold it up to three minutes.
        app.threads.main {
            app.whenShortOfMemory {
                jumpWork = null
                maps.letGo { it == app.platform.audio.state()?.id || filling.of(it) }
            }
        }
    }

    /** The work kept for pair `key` (its book's and audiobook's ids), if its last jump was lately. */
    fun jumpWork(key: String): Search.Work? = jumpWork?.takeIf { it.first == key && SystemClock.elapsedRealtime() - it.second < JUMP_WORK_MS }?.third

    /** A jump of pair `key` done: what it read and decoded kept, the last pair's let go. */
    fun keepJumpWork(key: String, work: Search.Work) {
        jumpWork = Triple(key, SystemClock.elapsedRealtime(), work)
    }

    /** Where jumps landed beside the place asked, for the next jump from the same place (BesideLandings). Sync thread. */
    val beside = BesideLandings()

    /** The audiobooks paired with a book, by id: the shelf's link on their covers. Database thread. */
    fun pairedAudio(): Set<String> = store.list().mapTo(HashSet()) { it.audioId }

    /** Whether `pair` is still the audiobook's own: not unpaired, removed or matched anew since. Not on the main thread. */
    override fun stands(pair: Pairing): Boolean = stored { store.of(pair.audioId)?.made == pair.made } == true

    /** Neither its map nor what was heard for it is here (a library brought in without them): only matching it again helps. Not on the main thread. */
    fun toMatch(pair: Pairing): Boolean = pair.mapped && !maps.kept(pair) && !maps.heardFile(pair.audioId).exists()

    /** What keeps `pair` from the book and the audiobook as they are now; null when they are the files matched. */
    fun changed(pair: Pairing, book: BookRecord, audio: AudiobookRecord): Loose? =
        if (bookKey(book) != pair.bookKey) Loose.BOOK else if (asMatched(pair, audio) == null) Loose.AUDIO else null

    /**
     * Whether `book` is the one matched: its file is, or one written anew whose sections all have the characters they
     * had (its key is then kept, so this reads the book once). Blocks for the reading; not on the main thread.
     */
    fun matched(pair: Pairing, book: BookRecord): Boolean {
        if (bookKey(book) == pair.bookKey) return true
        val same = SyncBook.open(app, book)?.use { t -> t.sections == pair.sections.size && pair.sections.indices.all { t.section(it).chars == pair.sections[it] } } == true
        if (same) app.threads.store { store.sameText(pair, bookKey(book)) }
        return same
    }

    /**
     * The audiobook with its files as long as `pair` was matched with (core's asMatched), by which every second of the pair
     * counts; null when they are other files. A pair made before its lengths were kept gets them here, once: found again
     * where the player has since learned another length (core's healed). Blocks.
     */
    fun matched(pair: Pairing, audio: AudiobookRecord): AudiobookRecord? {
        asMatched(pair, audio)?.let { if (pair.lengths.isNotEmpty()) return it }
        val mapMs = if (pair.mapped) maps.of(pair)?.let { Hearing.msOf(it.path.frames) } ?: 0L else 0L
        val healed = healed(pair, audio, mapMs) { app.audioFacts.durationOf(it) } ?: return asMatched(pair, audio)
        app.threads.store { store.healed(healed) }
        return asMatched(healed, audio)
    }

    /** A paired book or audiobook is on the screen: its rest is gone on with. Database thread. */
    fun shown(pair: Pairing) {
        // Before the player learns another length for a file: this needs no file opened.
        if (pair.lengths.isEmpty()) app.audiobooks.get(pair.audioId)?.let { a -> if (asMatched(pair, a) != null) healed(pair, a, 0L) { -1L }?.let(store::healed) }
        filling.goOn(pair)
    }

    override fun open(pair: Pairing, stop: () -> Boolean): Pair<BookText, HeardSound>? {
        val book = stored { app.library.book(pair.bookId) } ?: return null
        val audio = stored { app.audiobooks.get(pair.audioId) } ?: return null
        fun loose(why: Loose): Pair<BookText, HeardSound>? { log.refused(Strings.SyncLog.SYNC_FILLING, Strings.SyncLog.syncLoose(why)); return null }
        if (!matched(pair, book)) return loose(Loose.BOOK)
        val matched = matched(pair, audio) ?: return loose(Loose.AUDIO)
        val text = BookText.read(app, book, stop) ?: return loose(Loose.UNREAD)
        return text to SoundHeard(app, matched, Timeline(matched.tracks.map { it.durationMs }), stop)
    }

    override fun leftAt(pair: Pairing): Double? {
        val at = app.platform.audio.savedPosition(pair.audioId) ?: return null
        val audio = stored { app.audiobooks.get(pair.audioId) }?.let { asMatched(pair, it) } ?: return null
        return Timeline(audio.tracks.map { it.durationMs }).secondOf(at.index, at.positionMs)
    }

    private val power by lazy { app.getSystemService(PowerManager::class.java) }
    private val battery by lazy { app.getSystemService(BatteryManager::class.java) }
    override val seen: Boolean get() = app.seen
    override val waits: Filling.Wait? get() = Filling.waits(power.currentThermalStatus >= PowerManager.THERMAL_STATUS_MODERATE,
        battery.isCharging, app.seen, battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY))
    override val batteryMah: Int? get() = battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER).takeIf { it > 0 }?.div(1000)

    override fun watch(bell: () -> Unit): () -> Unit {
        val told = object : BroadcastReceiver() { override fun onReceive(context: Context, intent: Intent) = bell() }
        val what = IntentFilter(BatteryManager.ACTION_CHARGING).apply { addAction(BatteryManager.ACTION_DISCHARGING) }
        app.registerReceiver(told, what, Context.RECEIVER_NOT_EXPORTED)
        val warmth = PowerManager.OnThermalStatusChangedListener { bell() }
        power.addThermalStatusListener(warmth)
        return { app.unregisterReceiver(told); power.removeThermalStatusListener(warmth) }
    }

    override fun told(entry: SyncLog.Entry) = log.add(entry)

    override fun background(task: () -> Unit) = app.threads.background { task() }

    /** Each pair as it stands, for Report a problem: no title and no file's name. Blocks; not on the main thread. */
    fun states(): List<String> = stored {
        store.list().map { p ->
            val book = app.library.book(p.bookId)
            val audio = app.audiobooks.get(p.audioId)
            Strings.SyncLog.syncPairState(p.mapped, maps.whole(p), book != null && audio != null, if (book != null && audio != null) changed(p, book, audio) else null)
        }
    } ?: emptyList()

    /** [libri.app.shell.Threads.stored]: null means it was not done. */
    fun <T> stored(work: () -> T): T? = app.threads.stored(work = work)

    /** A book or an audiobook removed from Libri: its pair goes. Database thread (the caller's). */
    fun removed(bookId: String?, audioId: String?) {
        store.removed(bookId, audioId)
        audioId?.let { filling.stop(it) }
        maps.keepOnly(store.list())
        audioId?.let { maps.forget(it) }
    }

    /** A pair taken apart: its map goes too. Database thread. */
    fun unpair(audioId: String) {
        store.unpair(audioId)
        filling.stop(audioId)
        maps.keepOnly(store.list())
    }

    /** Once a run: files no pair has any more go, and what was heard for a pairing called off long ago. Database thread. */
    fun tidy() = maps.tidy(store.list(), System.currentTimeMillis())

    companion object {
        /** How long a jump's work stays for the next jump of the same pair. */
        private const val JUMP_WORK_MS = 10 * 60 * 1000L

        /** The book's file as matched: its id, size and time. */
        fun bookKey(b: BookRecord): String = b.fileKey
    }
}

/** What keeps a pair from being used as it is: each said in the Sync log by its own words. */
enum class Loose { BOOK, AUDIO, NO_MAP, OTHER_MAP, SECTIONS, UNREAD }

/**
 * The Sync log: each pairing and jump, newest first. The last [KEPT] are written to `file` off the main thread as each is
 * added and read back by [load] at start, so a pairing that ended Libri is still there next time. Each entry's first
 * line is also a crash-log step. No book text and no file name in it.
 */
class SyncLog(private val file: File? = null, private val version: String = "", private val background: (Runnable) -> Unit = { it.run() }) {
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
    ) {
        /** When it was added, and by which Libri; 0 and empty for one kept by a Libri that did not say. */
        var at = 0L
            internal set
        var version = ""
            internal set
    }

    private val entries = ArrayList<Entry>()

    /**
     * Held while the file is read or written, as two saves at once would write the same new file. [loaded] is false until
     * the kept entries are read, so a save before that writes nothing over them.
     */
    private val fileLock = Object()
    private var loaded = file == null

    fun add(e: Entry) {
        e.at = System.currentTimeMillis()
        e.version = version
        synchronized(entries) { entries.add(0, e) }
        CrashLog.step(Strings.SyncLog.syncEntry(e.way, e.found, e.fit, e.wide, e.voiceMinutes))
        background { save() }
    }

    /** What could not begin, and why. */
    fun refused(way: String, why: String) = add(Entry(way = way, found = false, fit = Double.NaN, wide = "", voiceMinutes = 0.0, voiceS = 0.0,
        decodingS = 0.0, layingS = 0.0, allS = 0.0, note = why))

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
        listOf(e.way, e.found, e.fit, e.wide, e.voiceMinutes, e.voiceS, e.decodingS, e.layingS, e.allS, e.note, e.at, e.version).joinToString(TAB) { flat(it.toString()) } +
            e.lines.joinToString("") { LINE + flat(it) }

    /** A field on its one line: a tab becomes a space, a line's end the unit mark, given back by [parse]. */
    private fun flat(s: String) = s.replace(TAB, " ").replace(LINE, UNIT)

    /** An entry read back; null when it is not one. */
    private fun parse(block: String): Entry? {
        val rows = block.split(LINE).map { it.replace(UNIT, LINE) }
        val head = rows.first().split(TAB)
        // Ten before the time and the version were kept.
        if (head.size != 10 && head.size != 12) return null
        fun num(i: Int) = head[i].toDoubleOrNull() ?: Double.NaN
        return Entry(head[0], head[1] == "true", num(2), head[3], num(4), num(5), num(6), num(7), num(8), head[9], rows.drop(1).filter { it.isNotEmpty() }).also { if (head.size == 12) { it.at = head[10].toLongOrNull() ?: 0L; it.version = head[11] } }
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
