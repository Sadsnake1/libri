package libri.core.library

import libri.core.platform.FileRef
import libri.core.platform.Files
import libri.core.platform.FolderRef
import libri.core.platform.Storage
import libri.core.util.Json
import java.io.File
import java.nio.ByteBuffer
import java.util.Calendar
import java.util.TimeZone

/*
 * The automatic backup that outlives the app: uninstalling takes the database and the app's own backup, so a library
 * file (the same as Export's) is written now and then into a hidden `.libri` folder in the reader's first book folder;
 * adding that folder on a fresh install offers to bring it back.
 *
 * Each backup is a new file named by day and time, read back and checked, and only then are all but the newest four of
 * this install's own deleted: a new install cannot write over an old library, an interrupted write spoils only the
 * newest file, and an empty shelf writes nothing. Another install's newest four are kept too. writeIntoFolder answering
 * false or throwing both count as not written.
 */

/** An older version's single backup name: read, never written over or deleted. */
const val FOLDER_BACKUP_NAME = "Libri backup.json"

/** That name while being written (Files.writeIntoFolder): a write stopped midway is left under it. */
private const val FOLDER_BACKUP_SAVING = "Libri backup (saving).json"

/** Hidden, so scans pass over it and the reader's own files are left alone. Older versions wrote at the folder's top. */
const val BACKUP_FOLDER = ".libri"

/** After a failed write: else every leaving of the screen would try again, in every folder. */
const val FOLDER_BACKUP_RETRY_MS = 60 * 60_000L

/** At most this often: a picked folder is slow to write, and the app's own copy covers the hours between. */
const val FOLDER_BACKUP_EVERY_MS = 6 * 60 * 60_000L

const val FOLDER_BACKUPS_KEPT = 4

/** The copy made first in the app's files, removed once it is in the folder. */
private const val APP_COPY_FOLDER = "backup"
private const val APP_COPY_NAME = "folder-copy.json"

/** Settings keys: last written, last tried, and the names this install wrote (newest last; the only ones it deletes). */
private const val WRITTEN_KEY = "folderBackupAt"
private const val TRIED_KEY = "folderBackupTriedAt"
private const val OWN_KEY = "folderBackupNames"

/** An older backup on its way from the folder's top into the hidden folder. */
private const val MOVING_NAME = "folder-moving.json"

/** "Libri backup 2026-11-21 1830.json". */
private val DATED = Regex("^Libri backup \\d{4}-\\d{2}-\\d{2} \\d{4}\\.json$")

private val DATED_SAVING = Regex("^Libri backup \\d{4}-\\d{2}-\\d{2} \\d{4} \\(saving\\)\\.json$")

/** An older version's day-only name ("Libri backup 2026-11-02.json"): read, never deleted. */
private val DAY_ONLY = Regex("^Libri backup \\d{4}-\\d{2}-\\d{2}\\.json$")

/** Null where the store cannot be read. */
private fun stored(storage: Storage, key: String): Any? = try { storage.get(Storage.SETTINGS, key) } catch (_: Exception) { null }

/** Null when this install never wrote one. */
fun folderBackupAt(storage: Storage): Long? = (stored(storage, WRITTEN_KEY) as? Number)?.toLong()

/** Until it has, a backup found in a folder is another install's. */
fun folderBackupWritten(storage: Storage): Boolean = folderBackupAt(storage) != null

/** "Libri backup 2026-11-21 1830.json", by its day and time in `zone`. */
fun folderBackupName(savedAt: Long, zone: TimeZone = TimeZone.getDefault()): String {
    val d = Calendar.getInstance(zone)
    d.timeInMillis = savedAt
    fun two(n: Int) = n.toString().padStart(2, '0')
    return "Libri backup ${d.get(Calendar.YEAR)}-${two(d.get(Calendar.MONTH) + 1)}-${two(d.get(Calendar.DAY_OF_MONTH))} " +
        "${two(d.get(Calendar.HOUR_OF_DAY))}${two(d.get(Calendar.MINUTE))}.json"
}

/** None where they cannot be listed. */
private fun jsonFilesIn(files: Files, folder: FolderRef, sub: String): List<FileRef> =
    try { files.listIn(folder, sub, listOf("json")) } catch (_: Exception) { emptyList() }

/** Null where it cannot be read. */
private fun readAll(files: Files, ref: FileRef): ByteArray? = try {
    files.open(ref.uri)?.use { c ->
        val size = c.size()
        if (size > Int.MAX_VALUE) return@use null
        val buffer = ByteBuffer.allocate(size.toInt())
        while (buffer.hasRemaining() && c.read(buffer) >= 0) Unit
        buffer.array().copyOf(buffer.position())
    }
} catch (_: Exception) {
    null
}

/** Its fields, or null when it is no library file (cut short, another file). */
private fun libraryFile(bytes: ByteArray): Map<*, *>? = try {
    (Json.parse(String(bytes, Charsets.UTF_8).removePrefix("\uFEFF")) as? Map<*, *>)?.takeIf { it["kind"] == EXPORT_KIND }
} catch (_: Exception) {
    null
}

/** Books and audiobooks in a library file, or null when it is not one. */
private fun libraryCount(bytes: ByteArray): Int? {
    val library = libraryFile(bytes) ?: return null
    val stores = library["stores"] as? Map<*, *> ?: return null
    fun count(store: Any?) = (store as? List<*>)?.size ?: 0
    return count(stores[Storage.BOOKS]) + count(stores[Storage.AUDIOBOOKS])
}

/**
 * Writes the library file into the first of `folders` that takes it, unless written within FOLDER_BACKUP_EVERY_MS or
 * tried within FOLDER_BACKUP_RETRY_MS (`force` writes anyway), or the shelf is empty. True when written and checked.
 * Blocks: off the main thread.
 */
fun writeFolderBackup(
    files: Files,
    storage: Storage,
    folders: List<FolderRef>,
    now: Long = System.currentTimeMillis(),
    force: Boolean = false,
    zone: TimeZone = TimeZone.getDefault(),
    /** Told what could not be done, in kinds and no names, for the crash log. */
    note: (String) -> Unit = {},
): Boolean {
    if (folders.isEmpty()) return false
    val lastWritten = stored(storage, WRITTEN_KEY)
    // A last write dated ahead (a clock since put right) blocks nothing.
    if (!force && lastWritten is Number && now - lastWritten.toLong() in 0 until FOLDER_BACKUP_EVERY_MS) return false
    val tried = stored(storage, TRIED_KEY)
    if (!force && tried is Number && now - tried.toLong() in 0 until FOLDER_BACKUP_RETRY_MS) return false
    // An empty backup could be taken for the library.
    val shelf = storage.keys(Storage.BOOKS).size + storage.keys(Storage.AUDIOBOOKS).size
    if (shelf == 0) return false
    // Covers read again from the books stay out (they would bloat the file); chosen covers and audiobooks' go in.
    val rebuildable = storage.all(Storage.BOOKS)
        .mapNotNull { b -> (b as? Map<*, *>)?.takeIf { !it.containsKey("coverSet") }?.get("id") as? String }
        .toSet()
    val bytes = exportLibrary(storage, files, { now }, MAPS_MOST_IN_FOLDER) { store, key -> store == "covers" && key in rebuildable }
    val expected = libraryCount(bytes)
    val name = folderBackupName(now, zone)
    // Not kept, the next try may only come sooner: go on, the backup is what matters.
    try { storage.put(Storage.SETTINGS, TRIED_KEY, now) } catch (e: Exception) { note("folder backup: the time of its try not kept (${e.javaClass.simpleName})") }
    val copy = File(files.appFolder(APP_COPY_FOLDER), APP_COPY_NAME)
    writeWhole(copy, bytes)
    try {
        for (folder in folders) {
            val written = try { files.writeIntoFolder(folder, copy, name, "application/json", BACKUP_FOLDER) } catch (_: Exception) { false }
            if (!written) continue
            if (!verifyBackup(files, folder, name, expected, note)) continue
            val own = ownNames(storage, lastWritten, zone)
            val kept = tidy(files, folder, own.filter { it != name } + name, note)
            // Written and checked: a name or time not kept costs only a backup kept too long or one written sooner.
            try { storage.put(Storage.SETTINGS, OWN_KEY, kept) } catch (e: Exception) { note("folder backup: the names of its backups not kept (${e.javaClass.simpleName})") }
            try { storage.put(Storage.SETTINGS, WRITTEN_KEY, now) } catch (e: Exception) { note("folder backup: the time it was written not kept (${e.javaClass.simpleName})") }
            return true
        }
        return false
    } finally {
        copy.delete()
    }
}

/** Whether the backup just written reads back with as many books as the library; deleted when not. */
private fun verifyBackup(files: Files, folder: FolderRef, name: String, expected: Int?, note: (String) -> Unit): Boolean {
    val ref = jsonFilesIn(files, folder, BACKUP_FOLDER).firstOrNull { it.name == name } ?: return false
    val count = libraryCount(readAll(files, ref) ?: ByteArray(0))
    if (count != null && count == expected) return true
    // Not deleted: the bad file stays, and the next write tries again.
    try { files.delete(ref.uri) } catch (e: Exception) { note("folder backup: one that did not read back not deleted (${e.javaClass.simpleName})") }
    return false
}

/** Newest first: the names sort as their days and times. */
private fun newestFirst(refs: List<FileRef>, name: Regex): List<FileRef> =
    refs.filter { name.matches(it.name) }.sortedWith { a, b -> b.name.compareTo(a.name) }

/** The backups this install wrote; where no list was kept, only its last one (by when it was written). */
private fun ownNames(storage: Storage, lastWritten: Any?, zone: TimeZone): List<String> {
    val kept = stored(storage, OWN_KEY)
    if (kept is List<*>) return kept.filterIsInstance<String>()
    return if (lastWritten is Number) listOf(folderBackupName(lastWritten.toLong(), zone)) else emptyList()
}

/**
 * Moves dated backups at the folder's top into the hidden folder (this install's own and non-library files are just
 * deleted), then keeps the newest FOLDER_BACKUPS_KEPT of this install's own and as many of the rest, deleting this
 * install's stopped writes. Single-name and day-only backups stay. Returns the own names kept.
 */
private fun tidy(files: Files, folder: FolderRef, own: List<String>, note: (String) -> Unit): List<String> {
    val mine = own.toSet()
    val moving = File(files.appFolder(APP_COPY_FOLDER), MOVING_NAME)
    try {
        for (ref in jsonFilesIn(files, folder, "")) {
            if (!DATED.matches(ref.name) && !DATED_SAVING.matches(ref.name)) continue
            val gone = ownName(ref.name) in mine || moveIn(files, folder, ref, moving)
            // Not deleted: it stays at the top; nothing is lost.
            if (gone) try { files.delete(ref.uri) } catch (e: Exception) { note("folder backup: an old one at the folder's top not deleted (${e.javaClass.simpleName})") }
        }
    } finally {
        moving.delete()
    }
    val refs = jsonFilesIn(files, folder, BACKUP_FOLDER)
    val dated = newestFirst(refs, DATED)
    val old = dated.filter { it.name in mine }.drop(FOLDER_BACKUPS_KEPT) + dated.filter { it.name !in mine }.drop(FOLDER_BACKUPS_KEPT)
    val stopped = newestFirst(refs, DATED_SAVING).filter { ownName(it.name) in mine }
    // Not deleted: one backup more stays, and the next write tries again.
    for (ref in old + stopped) try { files.delete(ref.uri) } catch (e: Exception) { note("folder backup: an old one not deleted (${e.javaClass.simpleName})") }
    return own.filter { DATED.matches(it) }.sortedDescending().take(FOLDER_BACKUPS_KEPT)
}

/** The name it was being written as. */
private fun ownName(name: String): String = name.replace(" (saving).json", ".json")

/**
 * Copies a backup at the folder's top into the hidden folder (unless one of its name is there). True when it may be
 * deleted from the top: copied, or no library file at all.
 */
private fun moveIn(files: Files, folder: FolderRef, ref: FileRef, moving: File): Boolean {
    if (jsonFilesIn(files, folder, BACKUP_FOLDER).any { it.name == ref.name }) return true
    val bytes = readAll(files, ref) ?: return false
    if (libraryFile(bytes) == null) return true
    writeWhole(moving, bytes)
    return try { files.writeIntoFolder(folder, moving, ref.name, "application/json", BACKUP_FOLDER) } catch (_: Exception) { false }
}

class FoundBackup(val bytes: ByteArray, val savedAt: Long)

/**
 * The newest backup in a folder (hidden folder or top) that reads as a library file: dated ones, then stopped writes,
 * then older versions' names. Blocks: off the main thread.
 */
fun findFolderBackup(files: Files, folder: FolderRef): FoundBackup? {
    val top = jsonFilesIn(files, folder, "")
    val refs = jsonFilesIn(files, folder, BACKUP_FOLDER) + top
    fun named(name: String) = top.filter { it.name == name }
    for (ref in newestFirst(refs, DATED) + newestFirst(refs, DATED_SAVING) + named(FOLDER_BACKUP_NAME) + named(FOLDER_BACKUP_SAVING) + newestFirst(top, DAY_ONLY)) {
        val bytes = readAll(files, ref) ?: continue
        val library = libraryFile(bytes) ?: continue
        return FoundBackup(bytes, (library["exportedAt"] as? Number)?.toLong() ?: ref.modified)
    }
    return null
}
