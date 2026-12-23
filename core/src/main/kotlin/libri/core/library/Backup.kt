package libri.core.library

import libri.core.platform.Files
import libri.core.platform.Storage
import libri.core.reader.Timers
import libri.core.sync.Pairings
import libri.core.util.Json
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.nio.file.StandardCopyOption
import java.util.Base64
import java.util.Calendar
import java.util.TimeZone
import java.util.concurrent.CountDownLatch
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/*
 * A copy of the library's records outside the database, in the app's files, in case the database is lost. Written to
 * `backup/library.json` a while after each change and at once when the app goes to the background; an app starting with
 * an empty database restores it before anything else runs. Covers are saved once each under `backup/covers/`.
 *
 * One bad write never costs the library: `library.1.json` is an earlier day's (restore falls back to it), an unreadable
 * main file is moved aside rather than written over, and a shelf shrinking to under half keeps the whole copy as
 * `library.before-shrink.json`.
 *
 * The format is backup format 1, which older backups share (docs/DATA.md): records as stored, and values tagged as bytes
 * ({"$bytes": …}, {"$blob": …, "type": …}) kept as written. A path's first part names the app folder (Files.appFolder).
 */

const val BACKUP_FILE = "backup/library.json"
const val PREVIOUS_FILE = "backup/library.1.json"
const val UNREADABLE_FILE = "backup/library.unreadable.json"
/** A later Libri's snapshot (a higher "format"), kept aside rather than written over or taken as damage. */
const val NEWER_FILE = "backup/library.newer.json"
const val BEFORE_SHRINK_FILE = "backup/library.before-shrink.json"
private const val COVERS_DIR = "backup/covers/"
private const val FORMAT = 1
/** Quiet time after a change before writing, so page turns do not write the whole library each time. */
private const val SETTLE_MS = 3 * 60_000L
/** Longest a run of changes waits: how far behind the backup can fall. */
private const val MAX_WAIT_MS = 15 * 60_000L
/** The shrink guard watches shelves of at least this many books. */
private const val SHRINK_FROM = 5
/** As Library.coverFile keeps them. */
private const val COVER_TYPE = "image/jpeg"

/** A cover's key with its picture type. */
private typealias CoverEntry = Pair<String, String>

private class Snapshot(
    val savedAt: Long,
    /** Each store's entries, [key, value]. */
    val stores: Map<*, *>,
    val covers: List<CoverEntry>,
)

private fun appFile(files: Files, path: String): File {
    val slash = path.indexOf('/')
    return File(files.appFolder(path.substring(0, slash)), path.substring(slash + 1))
}

/**
 * Writes `file` whole or not at all: into a temporary part beside it, synced, then moved over it. Each write has its own
 * part, as two threads may write the same file.
 */
fun writeWhole(file: File, bytes: ByteArray) {
    val dir = file.absoluteFile.parentFile
    dir.mkdirs()
    val part = File.createTempFile(file.name + ".", ".part", dir)
    try {
        FileOutputStream(part).use { out ->
            out.write(bytes)
            out.fd.sync()
        }
        java.nio.file.Files.move(part.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    } finally {
        part.delete()
    }
}

private fun writeAppFile(files: Files, path: String, bytes: ByteArray) = writeWhole(appFile(files, path), bytes)

/** One that is not there is no error. */
private fun removeAppFile(files: Files, path: String) {
    val file = appFile(files, path)
    if (file.exists() && !file.delete()) throw IOException("Could not remove $path")
}

private fun coverBackupPath(key: String) = COVERS_DIR + uriComponent(key)

/** A cover's copy in the backup, or null when it cannot be read. */
private fun readCover(files: Files, key: String): ByteArray? =
    try { appFile(files, coverBackupPath(key)).takeIf { it.isFile }?.readBytes() } catch (_: IOException) { null }

/** The keys of the covers kept now (Library.coverFile), in key order. */
private fun coverKeys(files: Files): List<String> =
    (files.appFolder("covers").list() ?: emptyArray()).mapNotNull { coverKey(it) }.sorted()

private fun keptCover(files: Files, key: String): ByteArray? =
    try { coverFile(files, key).takeIf { it.isFile }?.readBytes() } catch (_: IOException) { null }

/** Calls `run` at the next idle moment; the function returned calls it off. */
typealias WhenIdle = (run: () -> Unit) -> () -> Unit

/** Every moment is idle: the backup is written off the main thread. */
val whenIdle: WhenIdle = { run ->
    run()
    NOTHING_TO_CALL_OFF
}

private val NOTHING_TO_CALL_OFF: () -> Unit = {}

/** A write under way: whether it must finish at once, and how to end the idle wait it is in. */
private class Pace(var urgent: Boolean) {
    var wake: (() -> Unit)? = null
}

private class BackupRead(val state: String, val bytes: ByteArray = ByteArray(0), val snapshot: Snapshot? = null) {
    companion object {
        const val MISSING = "missing"
        const val UNREADABLE = "unreadable"
        /** A later Libri's format. */
        const val NEWER = "newer"
        const val OK = "ok"
    }
}

private fun readBackup(files: Files, path: String): BackupRead {
    val bytes = try {
        appFile(files, path).readBytes()
    } catch (_: IOException) {
        return BackupRead(BackupRead.MISSING)
    }
    try {
        val parsed = Json.parse(String(bytes, Charsets.UTF_8).removePrefix("\uFEFF")) as? Map<*, *>
            ?: return BackupRead(BackupRead.UNREADABLE, bytes)
        val stores = parsed["stores"]
        val format = parsed["format"] as? Number
        if (format != null && format.toDouble() > FORMAT) return BackupRead(BackupRead.NEWER, bytes)
        if (format?.toDouble() != FORMAT.toDouble() || (stores !is Map<*, *> && stores !is List<*>)) {
            return BackupRead(BackupRead.UNREADABLE, bytes)
        }
        val covers = (parsed["covers"] as? List<*> ?: emptyList<Any?>()).mapNotNull { entry ->
            val pair = entry as? List<*> ?: return@mapNotNull null
            val key = pair.getOrNull(0) as? String ?: return@mapNotNull null
            key to (pair.getOrNull(1) as? String ?: "")
        }
        val snapshot = Snapshot((parsed["savedAt"] as? Number)?.toLong() ?: 0L, stores as? Map<*, *> ?: emptyMap<Any?, Any?>(), covers)
        return BackupRead(BackupRead.OK, bytes, snapshot)
    } catch (_: Exception) {
        return BackupRead(BackupRead.UNREADABLE, bytes)
    }
}

/** The [key, value] entries of a store in a snapshot or a library file. */
private fun entriesOf(list: Any?): List<Pair<String, Any?>> =
    (list as? List<*> ?: emptyList<Any?>()).mapNotNull { entry ->
        val pair = entry as? List<*> ?: return@mapNotNull null
        val key = pair.getOrNull(0) as? String ?: return@mapNotNull null
        key to pair.getOrNull(1)
    }

/** Present while a restore runs, so one cut short runs again rather than leave half a library to be backed up. */
const val RESTORING_FILE = "backup/restoring"

private fun putAll(storage: Storage, store: String, entries: List<Pair<String, Any?>>) {
    if (entries.isEmpty()) return
    storage.putMany(store, entries)
}

private fun shelfSize(s: Snapshot): Int =
    ((s.stores[Storage.BOOKS] as? List<*>)?.size ?: 0) + ((s.stores[Storage.AUDIOBOOKS] as? List<*>)?.size ?: 0)

/** Restores when the database is empty or a restore was cut short. Returns how many records came back. */
fun restoreIfEmpty(storage: Storage, files: Files, note: (String) -> Unit = {}): Int {
    val unfinished = appFile(files, RESTORING_FILE).exists()
    // Keys only (the settings store holds the whole reading history), settings first: the store surest to have any.
    if (!unfinished && (listOf(Storage.SETTINGS) + Storage.STORES.filter { it != Storage.SETTINGS }).any { storage.keys(it).isNotEmpty() }) return 0
    val restored = restoreBackup(storage, files)
    // Not removed: the next start finds nothing to do and says so again.
    if (restored == null && unfinished) try { removeAppFile(files, RESTORING_FILE) } catch (e: IOException) { note("restore: the mark of one cut short not removed (${e.javaClass.simpleName})") }
    return restored ?: 0
}

/** The keys an import put in place, a store at a time (the covers' under "covers"). */
typealias Seen = (store: String, keys: List<String>) -> Unit

/**
 * Puts every record and cover of the backup (or an earlier day's when the main one cannot be read) over those with the
 * same keys. Returns how many records came in, or null when no backup can be read (nothing changes then).
 */
fun restoreBackup(storage: Storage, files: Files): Int? {
    val main = readBackup(files, BACKUP_FILE)
    val backup = if (main.state == BackupRead.OK) main else readBackup(files, PREVIOUS_FILE)
    val snapshot = backup.snapshot
    if (backup.state != BackupRead.OK || snapshot == null) return null
    writeAppFile(files, RESTORING_FILE, byteArrayOf(1))
    var restored = 0
    for (store in Storage.STORES) {
        val entries = entriesOf(snapshot.stores[store])
        putAll(storage, store, entries)
        restored += entries.size
    }
    for ((key, _) in snapshot.covers) {
        val cover = readCover(files, key) ?: continue
        writeWhole(coverFile(files, key), cover)
    }
    removeAppFile(files, RESTORING_FILE)
    return restored
}

/**
 * Keeps `backup/library.json` up to date: `changed()` after every database write, `flush()` when the app goes to the
 * background. A write that is not urgent goes a store at a time, each step in an idle moment; `flush()` writes at once
 * and hurries one under way.
 *
 * Calls block while they write, so they are made off the main thread. A write waiting for an idle moment blocks its
 * thread until `idle` calls back, so `idle` must call back from another thread, or at once.
 */
class LibraryBackup(
    private val storage: Storage,
    private val files: Files,
    private val timers: Timers,
    private val now: () -> Long = System::currentTimeMillis,
    private val idle: WhenIdle = whenIdle,
    private val zone: TimeZone = TimeZone.getDefault(),
    /** Told what could not be done, in kinds and no names, for the crash log. */
    private val note: (String) -> Unit = {},
) {
    private val lock = ReentrantLock()
    /** Signaled when a write ends. */
    private val ended = lock.newCondition()
    private var timer: Int? = null
    /** When the first of the changes the timer waits on came. */
    private var firstChangeAt = 0L
    /** A record changed since the last snapshot was begun. */
    private var dirty = false
    private var writing = false
    private var writesEnded = 0L
    private var pace: Pace? = null
    /** Another write wanted once this one is done: NOW, or IDLE. */
    private var again: String? = null
    /** Cover files already saved (key -> type), read from the last snapshot at the first write. */
    private var savedCovers: LinkedHashMap<String, String>? = null
    /** Books and audiobooks in the last backup, for the shrink guard. */
    private var lastShelfSize = 0
    private var shrinkKept = false

    /** Set on a thread while it runs [often]'s block. */
    private val quiet = ThreadLocal<Boolean>()

    /** Told, on the writing thread, when a copy could not be written (storage full). */
    @Volatile var failed: ((Exception) -> Unit)? = null

    /**
     * Runs `block`, whose frequent writes (the place after each turn, time read every 30 s) mark the backup changed but
     * start no timer; otherwise they would keep the 15-minute limit firing all through a long audiobook.
     */
    fun <T> often(block: () -> T): T {
        val was = quiet.get()
        quiet.set(true)
        try {
            return block()
        } finally {
            quiet.set(was)
        }
    }

    /** Writes in idle moments once things are quiet for SETTLE_MS, or MAX_WAIT_MS on while they are not. */
    fun changed() {
        lock.withLock {
            dirty = true
            if (quiet.get() == true) return
            val now = now()
            val running = timer
            if (running == null) firstChangeAt = now else timers.clearTimeout(running)
            val wait = maxOf(0L, minOf(SETTLE_MS, firstChangeAt + MAX_WAIT_MS - now))
            timer = timers.setTimeout({
                lock.withLock { timer = null }
                start(false)
            }, wait)
        }
    }

    /** Writes now if anything changed (or `force`); a write under way finishes at once. */
    fun flush(force: Boolean = false) {
        lock.withLock {
            stopTimer()
            pace?.let {
                it.urgent = true
                it.wake?.invoke()
            }
            if (!dirty && !force) {
                waitForTheWrite()
                return
            }
        }
        start(true)
    }

    /** The first copy of a session. */
    fun writeWhenIdle() = start(false)

    private fun stopTimer() {
        timer?.let { timers.clearTimeout(it) }
        timer = null
    }

    /** The lock held. */
    private fun waitForTheWrite() {
        if (!writing) return
        val seen = writesEnded
        while (writesEnded == seen) ended.await()
    }

    private fun start(urgent: Boolean) {
        val pace = Pace(urgent)
        lock.withLock {
            stopTimer()
            if (writing) {
                // The records may have changed after this write read them: one more follows, on its thread.
                again = if (urgent || again == NOW) NOW else IDLE
                waitForTheWrite()
                return
            }
            dirty = false
            this.pace = pace
            writing = true
        }
        try {
            write(pace)
        } catch (error: Exception) {
            // What changed is in no copy yet: the next flush tries again.
            lock.withLock { dirty = true }
            System.err.println("The library backup could not be written: $error")
            failed?.invoke(error)
        } finally {
            val next = lock.withLock {
                writing = false
                this.pace = null
                writesEnded++
                ended.signalAll()
                again.also { again = null }
            }
            if (next != null) start(next == NOW)
        }
    }

    private fun idleMoment(pace: Pace) {
        val came = CountDownLatch(1)
        lock.withLock {
            if (pace.urgent) return
            // Asked for under the lock, so a flush either comes first (and the write is urgent) or finds it to call off.
            val callOff = idle { came.countDown() }
            pace.wake = {
                callOff()
                came.countDown()
            }
        }
        came.await()
        lock.withLock { pace.wake = null }
    }

    private fun day(ms: Long): Long {
        val d = Calendar.getInstance(zone)
        d.timeInMillis = ms
        return d.get(Calendar.YEAR) * 1000L + d.get(Calendar.DAY_OF_YEAR)
    }

    /** At the first write of a session: an earlier day's backup kept, an unreadable or newer one moved aside. */
    private fun keepOlder() {
        val main = readBackup(files, BACKUP_FILE)
        if (main.state == BackupRead.UNREADABLE) writeAppFile(files, UNREADABLE_FILE, main.bytes)
        if (main.state == BackupRead.NEWER) writeAppFile(files, NEWER_FILE, main.bytes)
        val snapshot = main.snapshot
        if (main.state != BackupRead.OK || snapshot == null) {
            savedCovers = LinkedHashMap()
            return
        }
        if (day(snapshot.savedAt) != day(now())) writeAppFile(files, PREVIOUS_FILE, main.bytes)
        savedCovers = LinkedHashMap<String, String>().apply { for ((key, type) in snapshot.covers) put(key, type) }
        lastShelfSize = shelfSize(snapshot)
        healCovers(snapshot.covers)
    }

    /** Brings back covers gone from the app's files whose books still have one; the next snapshot would delete the copies. */
    private fun healCovers(listed: List<CoverEntry>) {
        if (listed.isEmpty()) return
        val kept = coverKeys(files).toSet()
        var healed = 0
        for ((key, _) in listed) {
            if (key in kept) continue
            val owner = if (key.startsWith("audio:")) storage.get(Storage.AUDIOBOOKS, key.removePrefix("audio:")) else storage.get(Storage.BOOKS, key)
            if (owner !is Map<*, *> || owner["hasCover"] != true) continue
            val cover = readCover(files, key) ?: continue
            writeWhole(coverFile(files, key), cover)
            healed++
        }
        if (healed > 0) println("Covers brought back from the backup: $healed")
    }

    private fun write(pace: Pace) {
        idleMoment(pace)
        if (savedCovers == null) keepOlder()
        val savedCovers = this.savedCovers ?: LinkedHashMap()
        val parts = ArrayList<String>()
        var records = 0
        var shelf = 0
        for (store in Storage.STORES) {
            idleMoment(pace)
            val entries = storage.entries(store)
            records += entries.size
            if (store == Storage.BOOKS || store == Storage.AUDIOBOOKS) shelf += entries.size
            parts.add(Json.write(store) + ":" + Json.write(entries.map { listOf(it.first, it.second) }))
        }
        // An empty database is never written over a backup: that is the case the backup is for.
        if (records == 0) return
        if (!shrinkKept && lastShelfSize >= SHRINK_FROM && shelf * 2 < lastShelfSize) {
            val whole = readBackup(files, BACKUP_FILE)
            if (whole.state != BackupRead.MISSING) writeAppFile(files, BEFORE_SHRINK_FILE, whole.bytes)
            shrinkKept = true
        }
        val covers = saveCovers(savedCovers, pace)
        idleMoment(pace)
        val text = "{\"format\":$FORMAT,\"savedAt\":${now()},\"stores\":{${parts.joinToString(",")}},\"covers\":${Json.write(covers.map { listOf(it.key, it.value) })}}"
        writeAppFile(files, BACKUP_FILE, text.toByteArray(Charsets.UTF_8))
        lastShelfSize = shelf
    }

    /** Another picture since its copy was made: the reader chose one, or it was read again from the book. */
    private fun coverChanged(key: String): Boolean = coverFile(files, key).lastModified() > appFile(files, coverBackupPath(key)).lastModified()

    /** Saves the covers not saved yet, or changed since, and deletes the copies of those gone; returns them all (key -> type). */
    private fun saveCovers(saved: LinkedHashMap<String, String>, pace: Pace): LinkedHashMap<String, String> {
        val covers = LinkedHashMap<String, String>()
        for (key in coverKeys(files)) {
            val savedType = saved[key]
            if (savedType != null && !coverChanged(key)) {
                covers[key] = savedType
                continue
            }
            idleMoment(pace)
            val cover = keptCover(files, key) ?: continue
            covers[key] = COVER_TYPE
            writeAppFile(files, coverBackupPath(key), cover)
            saved[key] = COVER_TYPE
        }
        for (key in saved.keys.toList()) {
            if (key in covers) continue
            // Not removed: an unneeded copy stays; the next backup tries again.
            try { removeAppFile(files, coverBackupPath(key)) } catch (e: IOException) { note("backup: a cover's copy not removed (${e.javaClass.simpleName})") }
            saved.remove(key)
        }
        return covers
    }

    private companion object {
        const val NOW = "now"
        const val IDLE = "idle"
    }
}

/** The same storage, telling the backup of every change. */
fun withBackup(storage: Storage, backup: LibraryBackup): Storage = object : Storage by storage {
    override fun put(store: String, key: String, value: Any?) {
        storage.put(store, key, value)
        backup.changed()
    }

    override fun putMany(store: String, entries: List<Pair<String, Any?>>) {
        putAll(storage, store, entries)
        backup.changed()
    }

    override fun delete(store: String, key: String) {
        storage.delete(store, key)
        backup.changed()
    }

    override fun deletePrefix(store: String, prefix: String) {
        storage.deletePrefix(store, prefix)
        backup.changed()
    }
}

/** What a library file says it is (Export). */
internal const val EXPORT_KIND = "libri-library"
/** A library file's stores, in this order. `covers` holds the cover files as tagged pictures. */
private const val COVERS = "covers"
private val EXPORT_STORES = listOf(Storage.BOOKS, COVERS, Storage.POSITIONS, Storage.BOOKMARKS, Storage.HIGHLIGHTS, Storage.SETTINGS, Storage.FOLDERS, Storage.AUDIOBOOKS)


/**
 * The maps of the pairs matched by the sound (the app's Maps, files in this folder of its own): some hundred thousand bytes
 * a book, and no word of it. They go into a library file as "maps", tagged bytes under their files' names, for without its
 * map a pair must be matched again.
 */
private const val MAPS = "maps"
private val MAP_NAME = Regex("[0-9A-Za-z]{1,80}(-[0-9]{1,19})?\\.map")
/** All the maps together may be this large in a library file, and in the folder's own copies, of which several are kept; above it none goes in. */
const val MAPS_MOST = 20L * 1024 * 1024
const val MAPS_MOST_IN_FOLDER = 5L * 1024 * 1024

private fun maps(files: Files, most: Long): List<File> =
    (files.appFolder(MAPS).listFiles() ?: emptyArray()).filter { it.isFile && MAP_NAME.matches(it.name) }.sortedBy { it.name }
        .let { all -> if (all.sumOf { it.length() } <= most) all else emptyList() }

private fun notALibraryFile() = IllegalArgumentException("This is not a Libri library file.")

/**
 * Settings keys of this install, not of the library: the import's bookkeeping (by this install's file ids), the folder
 * backup's own (another device must not tidy its backups away), and the granted fonts folder. Never exported or imported.
 */
private val INSTALL_LOCAL = setOf(
    "importTrying", "importFailed", "importStoppedOnce", "coverless", "skippedFiles",
    "folderBackupAt", "folderBackupTriedAt", "folderBackupNames", "fonts",
)

private fun installLocal(store: String, key: String) = store == Storage.SETTINGS && key in INSTALL_LOCAL

/** A higher one is a later Libri's. */
private const val LIBRARY_VERSION = 1

/** A later Libri's library file: refused whole. */
class NewerLibraryFile : IllegalArgumentException("This library file was made by a newer Libri.")

/** Everything Libri keeps as one file (not the books themselves); a cover as {"$blob": base64, "type": …}. */
fun exportLibrary(storage: Storage, files: Files, now: () -> Long = System::currentTimeMillis, mapsMost: Long = MAPS_MOST, leaveOut: ((store: String, key: String) -> Boolean)? = null): ByteArray =
    ByteArrayOutputStream().also { exportLibraryTo(storage, files, it, now, mapsMost, leaveOut) }.toByteArray()

/**
 * [exportLibrary] streamed to `out`, one record or cover at a time: built whole, a large library with base64 covers
 * would run out of memory. `out` is left open.
 */
fun exportLibraryTo(storage: Storage, files: Files, out: OutputStream, now: () -> Long = System::currentTimeMillis, mapsMost: Long = MAPS_MOST, leaveOut: ((store: String, key: String) -> Boolean)? = null) {
    val w = out.bufferedWriter(Charsets.UTF_8)
    w.write("{" + Json.write("kind") + ":" + Json.write(EXPORT_KIND) + "," + Json.write("version") + ":" + Json.write(LIBRARY_VERSION) + ",")
    w.write(Json.write("exportedAt") + ":" + Json.write(now()) + "," + Json.write("stores") + ":{")
    EXPORT_STORES.forEachIndexed { i, store ->
        if (i > 0) w.write(",")
        w.write(Json.write(store) + ":[")
        var first = true
        fun entry(key: String, value: Any?) {
            if (installLocal(store, key) || leaveOut?.invoke(store, key) == true) return
            if (!first) w.write(",")
            first = false
            w.write(Json.write(listOf(key, value)))
        }
        if (store == COVERS) {
            for (key in coverKeys(files)) {
                val picture = keptCover(files, key) ?: continue
                entry(key, linkedMapOf("\$blob" to Base64.getEncoder().encodeToString(picture), "type" to COVER_TYPE))
            }
        } else for ((key, value) in storage.entries(store)) entry(key, value)
        w.write("]")
    }
    val maps = maps(files, mapsMost)
    if (maps.isNotEmpty()) {
        w.write("," + Json.write(MAPS) + ":[")
        maps.forEachIndexed { i, file ->
            if (i > 0) w.write(",")
            w.write(Json.write(listOf(file.name, linkedMapOf("\$bytes" to Base64.getEncoder().encodeToString(file.readBytes())))))
        }
        w.write("]")
    }
    w.write("}}")
    w.flush()
}

/** A {"$blob": base64} picture, or null; {"$bytes": …} for a map. */
private fun tagged(value: Any?, tag: String = "\$blob"): ByteArray? {
    val blob = (value as? Map<*, *>)?.get(tag) as? String ?: return null
    return try { Base64.getDecoder().decode(blob) } catch (_: IllegalArgumentException) { null }
}

/**
 * Puts every record of a library file over one with the same key (the pairs are joined); the rest is left. Returns how many records came in.
 * A file that is not one throws, and nothing changes.
 */
fun importLibrary(storage: Storage, files: Files, bytes: ByteArray, seen: Seen? = null): Int {
    val parsed = try {
        Json.parse(String(bytes, Charsets.UTF_8).removePrefix("\uFEFF"))
    } catch (_: Json.JsonError) {
        throw notALibraryFile()
    }
    val file = parsed as? Map<*, *> ?: throw notALibraryFile()
    val stores = file["stores"]
    if (file["kind"] != EXPORT_KIND || (stores !is Map<*, *> && stores !is List<*>)) throw notALibraryFile()
    if (((file["version"] as? Number)?.toDouble() ?: 1.0) > LIBRARY_VERSION) throw NewerLibraryFile()
    var count = 0
    for (store in EXPORT_STORES) {
        val entries = (stores as? Map<*, *>)?.get(store) as? List<*> ?: continue
        // One transaction a store: thousands of records one by one take minutes.
        val records = entriesOf(entries)
        if (store == COVERS) {
            val written = ArrayList<String>()
            for ((key, value) in records) tagged(value)?.let { writeWhole(coverFile(files, key), it); written += key }
            seen?.invoke(store, written)
        } else {
            // The pairs are one record for all: joined, or those made on this phone since the file was written would go.
            val taken = records.filter { !installLocal(store, it.first) }
                .map { (key, value) -> if (store == Storage.SETTINGS && key == Pairings.KEY) key to Pairings.joined(storage.get(store, key), value) else key to value }
            putAll(storage, store, taken)
            seen?.invoke(store, taken.map { it.first })
        }
        count += records.size
    }
    // After the pairs; one of the name is this phone's own, and stays.
    for ((name, value) in entriesOf((stores as? Map<*, *>)?.get(MAPS))) {
        if (!MAP_NAME.matches(name)) continue
        val file = File(files.appFolder(MAPS), name)
        if (!file.exists()) tagged(value, "\$bytes")?.let { writeWhole(file, it) }
    }
    return count
}
