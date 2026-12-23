package libri.core

import libri.core.library.BACKUP_FILE
import libri.core.library.BEFORE_SHRINK_FILE
import libri.core.library.LibraryBackup
import libri.core.library.PREVIOUS_FILE
import libri.core.library.NEWER_FILE
import libri.core.library.NewerLibraryFile
import libri.core.library.RESTORING_FILE
import libri.core.library.UNREADABLE_FILE
import libri.core.library.coverFile
import libri.core.library.exportLibrary
import libri.core.library.importLibrary
import libri.core.sync.Pairing
import libri.core.sync.Pairings
import libri.core.library.restoreBackup
import libri.core.library.restoreIfEmpty
import libri.core.library.whenIdle
import libri.core.library.withBackup
import libri.core.library.writeWhole
import libri.core.platform.Files
import libri.core.platform.MemoryStorage
import libri.core.platform.Storage
import libri.core.util.Json
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.util.TimeZone
import kotlin.concurrent.thread

/*
 * test/backup.test.ts. Covers are files now (Library.coverFile), not a store: where the old tests took a cover out of the
 * database, these take its file away. The old fixture's `dictionaries` record went with that store (dictionaries are
 * files now, docs/DATA.md), so a full restore brings back four records where it brought five.
 */

/** The library the old tests start from, its cover put in `files`. */
private fun library(files: Files): MemoryStorage {
    val s = MemoryStorage()
    s.put("settings", "reader", mapOf("theme" to "sepia", "fontSize" to 18))
    s.put("books", "b1", mapOf("id" to "b1", "title" to "The Iliad", "hasCover" to true))
    s.put("positions", "b1", mapOf("cfi" to "epubcfi(/6/4!/4/2)", "fraction" to 0.2))
    s.put("highlights", "b1:h1", mapOf("text" to "Sing, goddess", "color" to "yellow"))
    putCover(files, "b1", byteArrayOf(9, 8, 7))
    return s
}

class LibraryBackupTest {
    @get:Rule val tmp = TemporaryFolder()

    private val timers = ManualTimers()

    private fun appFiles() = FakeLibraryFiles(tmp.newFolder())

    /** The same backup on a phone whose database and covers were lost. */
    private fun lostCovers(files: FakeLibraryFiles) = files.withCoversIn(tmp.newFolder())

    private fun backupCovers(files: FakeLibraryFiles) = files.appFile("backup/covers").list()?.toList() ?: emptyList()

    @Test fun bringsEveryRecordAndCoverBackIntoAWipedDatabase() {
        val files = appFiles()
        val before = library(files)
        LibraryBackup(before, files, timers).flush(true)
        val wiped = MemoryStorage()
        val wipedFiles = lostCovers(files)
        assertEquals(4, restoreIfEmpty(wiped, wipedFiles))
        assertEquals(before.entries("positions"), wiped.entries("positions"))
        assertEquals(mapOf("text" to "Sing, goddess", "color" to "yellow"), wiped.get("highlights", "b1:h1"))
        assertArrayEquals(byteArrayOf(9, 8, 7), coverFile(wipedFiles, "b1").readBytes())
    }

    @Test fun restoresOverALibraryThatHasRecordsWhenAsked() {
        // Not only into an empty database: a restore cut short goes on over the records it already put back.
        val files = appFiles()
        LibraryBackup(library(files), files, timers).flush(true)
        val here = MemoryStorage()
        here.put("settings", "other", "kept")
        val covers = lostCovers(files)
        assertEquals(4, restoreBackup(here, covers))
        assertEquals(listOf("b1"), here.keys("books"))
        assertEquals(listOf("b1:h1"), here.keys("highlights"))
        assertArrayEquals(byteArrayOf(9, 8, 7), coverFile(covers, "b1").readBytes())
        assertEquals("kept", here.get("settings", "other"))
        assertEquals(listOf("other", "reader"), here.keys("settings"))
        assertEquals(null, restoreBackup(MemoryStorage(), appFiles()))
    }

    @Test fun finishesARestoreCutShortAtTheNextStartAndOnlyThenLeavesTheDatabaseAlone() {
        // The app killed half-way: the database is no longer empty, and the next snapshot would have written half a
        // library over the backup.
        val files = appFiles()
        LibraryBackup(library(files), files, timers).flush(true)
        val wiped = MemoryStorage()
        val wipedFiles = lostCovers(files)
        var stores = 0
        val dying = object : Storage by wiped {
            override fun putMany(store: String, entries: List<Pair<String, Any?>>) {
                if (++stores > 2) throw IOException("killed")
                wiped.putMany(store, entries)
            }
        }
        try {
            restoreIfEmpty(dying, wipedFiles)
            fail("not killed")
        } catch (e: IOException) {
            assertEquals("killed", e.message)
        }
        assertTrue(files.appFile(RESTORING_FILE).exists())
        assertEquals(4, restoreIfEmpty(wiped, wipedFiles))
        assertFalse(files.appFile(RESTORING_FILE).exists())
        assertEquals(mapOf("text" to "Sing, goddess", "color" to "yellow"), wiped.get("highlights", "b1:h1"))
        assertEquals(0, restoreIfEmpty(wiped, wipedFiles))
    }

    @Test fun bringsBackCoversGoneFromTheDatabaseWhileTheirBooksStayInsteadOfLettingTheCopiesGo() {
        val files = appFiles()
        val storage = library(files)
        LibraryBackup(storage, files, timers).flush(true)
        // The covers were lost (seen after an emulator crash, when they were in the database); the book still says it has one.
        coverFile(files, "b1").delete()
        LibraryBackup(storage, files, timers).flush(true)
        assertArrayEquals(byteArrayOf(9, 8, 7), coverFile(files, "b1").readBytes())
        assertTrue(backupCovers(files).isNotEmpty())
        // A book whose cover was taken away on purpose (hasCover false) gets nothing back.
        storage.put("books", "b1", mapOf("id" to "b1", "title" to "The Iliad", "hasCover" to false))
        coverFile(files, "b1").delete()
        LibraryBackup(storage, files, timers).flush(true)
        assertFalse(coverFile(files, "b1").exists())
    }

    @Test fun leavesADatabaseWithRecordsInItAlone() {
        val files = appFiles()
        LibraryBackup(library(files), files, timers).flush(true)
        val fresh = MemoryStorage()
        fresh.put("settings", "reader", mapOf("theme" to "dark"))
        assertEquals(0, restoreIfEmpty(fresh, lostCovers(files)))
        assertEquals(emptyList<Pair<String, Any?>>(), fresh.entries("books"))
    }

    @Test fun neverWritesAnEmptyDatabaseOverABackup() {
        val files = appFiles()
        LibraryBackup(library(files), files, timers).flush(true)
        val saved = files.appFile(BACKUP_FILE).readBytes()
        LibraryBackup(MemoryStorage(), files, timers).flush(true)
        assertArrayEquals(saved, files.appFile(BACKUP_FILE).readBytes())
    }

    @Test fun movesAnUnreadableBackupAsideInsteadOfWritingOverItAndRestoresFromAnEarlierDay() {
        val files = appFiles()
        // One zone without summer time, so a day earlier is always another day.
        val utc = TimeZone.getTimeZone("UTC")
        // Yesterday's backup, written by a session yesterday.
        var now = System.currentTimeMillis() - 86_400_000
        LibraryBackup(library(files), files, timers, { now }, whenIdle, utc).flush(true)
        now = System.currentTimeMillis()
        // Today's first write keeps yesterday's as the earlier copy.
        LibraryBackup(library(files), files, timers, { now }, whenIdle, utc).flush(true)
        assertTrue(files.appFile(PREVIOUS_FILE).exists())
        // The main file is damaged: a restore takes the earlier one.
        files.appFile(BACKUP_FILE).writeBytes("{ not json".toByteArray())
        val wiped = MemoryStorage()
        assertEquals(4, restoreIfEmpty(wiped, lostCovers(files)))
        // A new session does not write over the damaged file without keeping it.
        LibraryBackup(library(files), files, timers, { now }, whenIdle, utc).flush(true)
        assertEquals("{ not json", String(files.appFile(UNREADABLE_FILE).readBytes()))
    }

    // A snapshot of a later format is kept aside, not taken as damage and written over.
    @Test fun keepsASnapshotOfALaterFormatUnderItsOwnName() {
        val files = appFiles()
        val utc = TimeZone.getTimeZone("UTC")
        val later = "{\"format\":2,\"savedAt\":1,\"stores\":{}}"
        files.appFile(BACKUP_FILE).also { it.parentFile.mkdirs() }.writeBytes(later.toByteArray())
        LibraryBackup(library(files), files, timers, { System.currentTimeMillis() }, whenIdle, utc).flush(true)
        assertEquals(later, String(files.appFile(NEWER_FILE).readBytes()))
        assertFalse("not taken as damage", files.appFile(UNREADABLE_FILE).exists())
    }

    // What belongs to one install (import bookkeeping, the folder backup's own names, the fonts folder's grant) stays
    // out of every export, so the importing phone does not take another phone's backup names as its own.
    @Test fun leavesWhatBelongsToThisInstallOutOfALibraryFileAndOutOfAnImport() {
        val from = MemoryStorage()
        val local = listOf("importTrying", "importFailed", "importStoppedOnce", "coverless", "skippedFiles", "folderBackupAt", "folderBackupTriedAt", "folderBackupNames", "fonts")
        for (key in local) from.put("settings", key, mapOf("x" to 1))
        from.put("settings", "reader", mapOf("fontSize" to 18))
        val bytes = exportLibrary(from, FakeLibraryFiles(tmp.newFolder()), { 5L })
        val settings = (((Json.parse(String(bytes)) as Map<*, *>)["stores"] as Map<*, *>)["settings"] as List<*>).map { (it as List<*>)[0] }
        assertEquals(listOf("reader"), settings)
        // A file made before, with them in: they are not taken.
        val old = "{\"kind\":\"libri-library\",\"version\":1,\"exportedAt\":1,\"stores\":{\"settings\":[[\"folderBackupNames\",[\"a\"]],[\"reader\",{\"fontSize\":20}]]}}"
        val to = MemoryStorage()
        importLibrary(to, FakeLibraryFiles(tmp.newFolder()), old.toByteArray())
        assertNull(to.get("settings", "folderBackupNames"))
        assertNotNull(to.get("settings", "reader"))
    }

    // A library file a later version made is refused, not taken without a word.
    @Test fun refusesALibraryFileALaterVersionMade() {
        val files = appFiles()
        val storage = MemoryStorage()
        val later = "{\"kind\":\"libri-library\",\"version\":2,\"exportedAt\":1,\"stores\":{\"books\":[[\"x\",{\"id\":\"x\"}]]}}"
        try {
            importLibrary(storage, files, later.toByteArray())
            fail("a later version's file taken")
        } catch (e: NewerLibraryFile) {
        }
        assertNull("nothing came in", storage.get("books", "x"))
    }

    @Test fun keepsTheCopyFromBeforeWhenTheLibraryShrinksToUnderHalf() {
        val files = appFiles()
        val s = library(files)
        for (id in listOf("b2", "b3", "b4", "b5", "b6")) s.put("books", id, mapOf("id" to id, "title" to id))
        val backup = LibraryBackup(s, files, timers)
        backup.flush(true)
        for (id in listOf("b2", "b3", "b4", "b5", "b6")) s.delete("books", id)
        backup.flush(true)
        val before = Json.parse(String(files.appFile(BEFORE_SHRINK_FILE).readBytes())) as Map<*, *>
        assertEquals(6, ((before["stores"] as Map<*, *>)["books"] as List<*>).size)
    }

    @Test fun savesAfterChangesAndDropsTheFilesOfRemovedCovers() {
        val files = appFiles()
        val s = library(files)
        val backup = LibraryBackup(s, files, timers)
        backup.flush(true)
        assertTrue(files.appFile("backup/covers/b1").exists())
        val store = withBackup(s, backup)
        store.put("positions", "b1", mapOf("fraction" to 0.5))
        coverFile(files, "b1").delete()
        backup.flush()
        assertTrue(backupCovers(files).isEmpty())
        val wiped = MemoryStorage()
        restoreIfEmpty(wiped, lostCovers(files))
        assertEquals(mapOf("fraction" to 0.5), wiped.get("positions", "b1"))
    }

    @Test fun aCoverChosenAnewIsSavedAnew() {
        val files = appFiles()
        val s = library(files)
        val backup = LibraryBackup(s, files, timers)
        backup.flush(true)
        // The reader puts another picture on the book: the copy of the first is not the book's cover any more.
        writeWhole(coverFile(files, "b1"), byteArrayOf(4, 5, 6, 7))
        coverFile(files, "b1").setLastModified(System.currentTimeMillis() + 5000)
        backup.flush(true)
        val covers = lostCovers(files)
        restoreIfEmpty(MemoryStorage(), covers)
        assertArrayEquals(byteArrayOf(4, 5, 6, 7), coverFile(covers, "b1").readBytes())
    }

    @Test fun aCopyThatFailedIsTriedAgain() {
        val files = appFiles()
        val s = library(files)
        var full = true
        val filling = object : Storage by s {
            override fun entries(store: String): List<Pair<String, Any?>> = if (full) throw IOException("the disk is full") else s.entries(store)
        }
        val backup = LibraryBackup(filling, files, timers)
        backup.changed()
        backup.flush()
        assertFalse(files.appFile(BACKUP_FILE).exists())
        full = false
        // Nothing changed since, but what changed before is in no copy yet.
        backup.flush()
        assertTrue(files.appFile(BACKUP_FILE).exists())
    }

    @Test fun tellsWhenACopyCannotBeWritten() {
        val files = appFiles()
        val s = library(files)
        val broken = object : Storage by s {
            override fun entries(store: String): List<Pair<String, Any?>> = throw IOException("the disk is full")
        }
        val told = ArrayList<Exception>()
        val backup = LibraryBackup(broken, files, timers)
        backup.failed = { told += it }
        backup.flush(true)
        assertEquals(listOf("the disk is full"), told.map { it.message })
        // A copy that is written tells nothing.
        val fine = LibraryBackup(s, files, timers)
        fine.failed = { told += it }
        fine.flush(true)
        assertEquals(1, told.size)
    }

    @Test fun keepsBlobsAndByteArraysWhereverTheyAreInARecordInASnapshotOfTheUsualShape() {
        // Records hold no bytes natively; the old app's tagged ones stay as they were written, for the code that reads
        // that record (custom fonts are files now).
        val files = appFiles()
        val s = MemoryStorage()
        val fonts = mapOf(
            "faces" to listOf(mapOf("name" to "Aleo", "file" to mapOf("\$blob" to "BAU=", "type" to "font/woff2"))),
            "hash" to mapOf("\$bytes" to "BwA="),
        )
        s.put("settings", "fonts", fonts)
        LibraryBackup(s, files, timers).flush(true)
        val snapshot = Json.parse(String(files.appFile(BACKUP_FILE).readBytes())) as Map<*, *>
        assertEquals(1.0, snapshot["format"])
        assertTrue((snapshot["savedAt"] as Double) > 0)
        assertEquals(
            listOf("books", "positions", "bookmarks", "highlights", "settings", "folders", "audiobooks"),
            (snapshot["stores"] as Map<*, *>).keys.toList(),
        )
        assertEquals(emptyList<Any?>(), snapshot["covers"])
        val wiped = MemoryStorage()
        assertEquals(1, restoreIfEmpty(wiped, lostCovers(files)))
        assertEquals(fonts, wiped.get("settings", "fonts"))
    }

    @Test fun writesInIdleMomentsAStoreAtATimeWhenItIsNotUrgent() {
        val files = appFiles()
        val idle = ManualIdle()
        val backup = LibraryBackup(library(files), files, timers, System::currentTimeMillis, idle.idle)
        val writer = thread { backup.writeWhenIdle() }
        var moments = 0
        while (true) {
            val run = idle.next(writer) ?: break
            // Nothing is written until the last idle moment has come.
            assertFalse(files.appFile(BACKUP_FILE).exists())
            run()
            moments++
        }
        writer.join()
        assertTrue(files.appFile(BACKUP_FILE).exists())
        // One before each of the seven stores of records at least, and one to begin.
        assertTrue(moments > 8)
        val wiped = MemoryStorage()
        assertEquals(4, restoreIfEmpty(wiped, lostCovers(files)))
    }

    @Test fun finishesAWriteInIdleMomentsAtOnceWhenTheAppIsLeft() {
        val files = appFiles()
        val idle = ManualIdle()
        val backup = LibraryBackup(library(files), files, timers, System::currentTimeMillis, idle.idle)
        val writer = thread { backup.writeWhenIdle() }
        idle.awaitWaiting(1)
        assertEquals(1, idle.waiting.size)
        backup.flush()
        assertTrue(files.appFile(BACKUP_FILE).exists())
        // The idle moment it was waiting for was called off, and no other was asked for.
        assertTrue(idle.waiting.isEmpty())
        writer.join()
    }

    @Test fun writesAgainAfterAWriteUnderWayWhenARecordChangedDuringIt() {
        val files = appFiles()
        val idle = ManualIdle()
        val s = library(files)
        val backup = LibraryBackup(s, files, timers, System::currentTimeMillis, idle.idle)
        val store = withBackup(s, backup)
        val writer = thread { backup.writeWhenIdle() }
        // The start, then the books and the places are read.
        repeat(3) { idle.next(writer)!!.invoke() }
        idle.awaitWaiting(1)
        store.put("positions", "b1", mapOf("fraction" to 0.9))
        backup.flush()
        writer.join()
        val wiped = MemoryStorage()
        restoreIfEmpty(wiped, lostCovers(files))
        assertEquals(mapOf("fraction" to 0.9), wiped.get("positions", "b1"))
    }

    @Test fun writes3MinutesAfterTheLastChangeAndEvery15MinutesAtMostWhileChangesKeepComing() {
        val files = appFiles()
        val clock = ManualTimers(1_000_000_000L)
        val s = library(files)
        val backup = LibraryBackup(s, files, clock, { clock.clock }, whenIdle)
        val store = withBackup(s, backup)
        var writes = 0
        var lastSavedAt: Any? = null
        // Each write is told by its own time in the file.
        fun after(ms: Long) {
            clock.advance(ms)
            val file = files.appFile(BACKUP_FILE)
            if (!file.exists()) return
            val savedAt = (Json.parse(String(file.readBytes())) as Map<*, *>)["savedAt"]
            if (savedAt != lastSavedAt) {
                writes++
                lastSavedAt = savedAt
            }
        }
        store.put("positions", "b1", mapOf("fraction" to 0.3))
        after(2 * 60_000L)
        assertEquals(0, writes)
        after(60_000L)
        assertEquals(1, writes)
        // Reading page after page: a change every 30 s.
        for (page in 0 until 29) {
            store.put("positions", "b1", mapOf("fraction" to page / 100.0))
            after(30_000L)
        }
        assertEquals(1, writes)
        store.put("positions", "b1", mapOf("fraction" to 0.5))
        after(30_000L)
        assertEquals(2, writes)
    }

    @Test fun writesMadeOftenWaitForTheNextChangeOrTheFlush() {
        // The place after every turn, the time read and heard every 30 s, must not keep the 15-minute limit firing (the
        // whole library written again about 40 times over a ten-hour audiobook). Written often, they start no timer of
        // their own: the next change of another kind takes them, or the flush when the app goes away.
        val files = appFiles()
        val clock = ManualTimers(1_000_000_000L)
        val s = library(files)
        val backup = LibraryBackup(s, files, clock, { clock.clock }, whenIdle)
        val store = withBackup(s, backup)
        val file = files.appFile(BACKUP_FILE)
        fun saved(): Any? = if (file.exists()) (Json.parse(String(file.readBytes())) as Map<*, *>)["savedAt"] else null
        for (page in 0 until 120) {
            backup.often { store.put("positions", "b1", mapOf("fraction" to page / 1000.0)) }
            clock.advance(30_000L)
        }
        assertEquals("an hour of turns wrote nothing", null, saved())
        store.put("bookmarks", "m1", mapOf("bookId" to "b1", "cfi" to "x"))
        clock.advance(3 * 60_000L)
        val first = saved()
        assertTrue("a change of another kind writes, the place with it", first != null)
        backup.often { store.put("positions", "b1", mapOf("fraction" to 0.9)) }
        clock.advance(60 * 60_000L)
        assertEquals(first, saved())
        clock.advance(1L)
        backup.flush()
        assertTrue("the flush takes what was written often", saved() != first)
    }
}

class LibraryFileTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun carriesEverythingCoversTooIntoAnotherLibrary() {
        val from = MemoryStorage()
        val fromFiles = FakeLibraryFiles(tmp.newFolder())
        from.put("books", "b1", mapOf("id" to "b1", "title" to "One"))
        from.put("positions", "b1", mapOf("cfi" to "epubcfi(/6/4)", "fraction" to 0.3))
        from.put("settings", "reader", mapOf("theme" to "sepia"))
        putCover(fromFiles, "b1", byteArrayOf(1, 2, 3))
        val bytes = exportLibrary(from, fromFiles, { 5L })
        val to = MemoryStorage()
        val toFiles = FakeLibraryFiles(tmp.newFolder())
        to.put("books", "b2", mapOf("id" to "b2", "title" to "Two"))
        assertEquals(4, importLibrary(to, toFiles, bytes))
        assertEquals(mapOf("cfi" to "epubcfi(/6/4)", "fraction" to 0.3), to.get("positions", "b1"))
        assertEquals(mapOf("id" to "b2", "title" to "Two"), to.get("books", "b2"))
        assertArrayEquals(byteArrayOf(1, 2, 3), coverFile(toFiles, "b1").readBytes())
    }

    /** A library file written by the build before the review (23 December 2026): all of it comes in. */
    @Test fun aLibraryOfAnEarlierLibriComesInWhole() {
        val bytes = javaClass.getResourceAsStream("/before/library.json")!!.use { it.readBytes() }
        val to = MemoryStorage()
        importLibrary(to, FakeLibraryFiles(tmp.newFolder()), bytes)
        fun field(store: String, key: String, name: String) = (to.get(store, key) as Map<*, *>)[name]
        assertEquals(listOf("One", "epubcfi(/6/4)", "e", "Hello"), listOf(field("books", "b1", "title"), field("positions", "b1", "cfi"), field("bookmarks", "b1:x", "excerpt"), field("highlights", "b1:h", "text")))
        assertEquals(300, ((field("audiobooks", "a1", "resume") as Map<*, *>)["positionMs"] as Number).toInt())
        val pairs = Pairings(to)
        assertEquals(listOf(true, true, false), listOf("a1", "a3", "a4").map { pairs.of(it)!!.mapped })
        assertEquals(listOf(1L, 3L, 4L), listOf("a1", "a3", "a4").map { pairs.of(it)!!.made })
        assertEquals(81, pairs.of("a4")!!.voiceMap!!.size)
        assertEquals(1.02, pairs.of("a4")!!.alpha, 1e-9)
    }

    @Test fun anExportWrittenAsItGoesIsTheSameFile() {
        // Made as one text holding every cover in base64, the export would take several times a large library's size in
        // memory. Written to a stream store by store and cover by cover, it is the same file, byte for byte.
        val from = MemoryStorage()
        val fromFiles = FakeLibraryFiles(tmp.newFolder())
        from.put("books", "b1", mapOf("id" to "b1", "title" to "One \"quoted\" é"))
        from.put("books", "b2", mapOf("id" to "b2", "title" to "Two", "progress" to 0.25))
        from.put("settings", "reader", mapOf("theme" to "sepia"))
        putCover(fromFiles, "b1", byteArrayOf(1, 2, 3))
        putCover(fromFiles, "b2", ByteArray(5000) { it.toByte() })
        val out = java.io.ByteArrayOutputStream()
        libri.core.library.exportLibraryTo(from, fromFiles, out, { 5L })
        assertArrayEquals(exportLibrary(from, fromFiles, { 5L }), out.toByteArray())
    }

    private fun pair(audio: String, book: String, made: Long) = Pairing(audio, book, made, 1.0, "", "en", 15.0, emptyList(), listOf(100), "k", "k", mapped = true)

    @Test fun bringsPairsInBesideThosePairedSince() {
        val phone = MemoryStorage()
        val files = FakeLibraryFiles(tmp.newFolder())
        val pairs = Pairings(phone)
        pairs.save(pair("a1", "b1", 1))
        pairs.save(pair("a9", "b9", 9))
        val bytes = exportLibrary(phone, files, { 5L })
        pairs.unpair("a9")
        // Matched again since, and two more.
        pairs.save(pair("a1", "b1", 4))
        pairs.save(pair("a2", "b2", 2))
        pairs.save(pair("a3", "b3", 3))
        importLibrary(phone, files, bytes)
        assertEquals(mapOf("a1" to 4L, "a2" to 2L, "a3" to 3L, "a9" to 9L), pairs.list().associate { it.audioId to it.made })
        // Its book or its audiobook has another here: this phone's stays.
        val other = MemoryStorage()
        Pairings(other).save(pair("a2", "b1", 7))
        importLibrary(other, files, bytes)
        assertEquals(mapOf("a2" to 7L, "a9" to 9L), Pairings(other).list().associate { it.audioId to it.made })
    }

    @Test fun carriesThePairsMapsAndPutsNoneOverThisPhonesOwn() {
        val from = MemoryStorage()
        val files = FakeLibraryFiles(tmp.newFolder())
        val folder = files.appFolder("maps")
        java.io.File(folder, "3ab4-12.map").writeBytes(byteArrayOf(1, 2, 3))
        java.io.File(folder, "77.map").writeBytes(byteArrayOf(4))
        java.io.File(folder, "77.heard").writeBytes(ByteArray(50))
        val bytes = exportLibrary(from, files, { 5L })
        val to = FakeLibraryFiles(tmp.newFolder())
        java.io.File(to.appFolder("maps"), "77.map").writeBytes(byteArrayOf(9))
        importLibrary(MemoryStorage(), to, bytes)
        assertEquals(setOf("3ab4-12.map", "77.map"), to.appFolder("maps").list()!!.toSet())
        assertArrayEquals(byteArrayOf(1, 2, 3), java.io.File(to.appFolder("maps"), "3ab4-12.map").readBytes())
        assertArrayEquals(byteArrayOf(9), java.io.File(to.appFolder("maps"), "77.map").readBytes())
        // Too large together: none, and the rest of the library as ever.
        assertFalse("maps" in ((Json.parse(String(exportLibrary(from, files, { 5L }, mapsMost = 3))) as Map<*, *>)["stores"] as Map<*, *>))
        // A name that would leave the folder is no map's.
        importLibrary(MemoryStorage(), to, "{\"kind\":\"libri-library\",\"version\":1,\"stores\":{\"maps\":[[\"../x.map\",{\"\$bytes\":\"AQ==\"}]]}}".toByteArray())
        assertFalse(java.io.File(to.root, "x.map").exists())
    }

    @Test fun tellsWhichKeysEachStoreTookCoversToo() {
        val from = MemoryStorage()
        val fromFiles = FakeLibraryFiles(tmp.newFolder())
        from.put("books", "b1", mapOf("id" to "b1"))
        from.put("highlights", "b1:h1", mapOf("text" to "Sing"))
        putCover(fromFiles, "b1", byteArrayOf(4))
        val seen = LinkedHashMap<String, List<String>>()
        importLibrary(MemoryStorage(), FakeLibraryFiles(tmp.newFolder()), exportLibrary(from, fromFiles, { 5L })) { store, keys -> seen[store] = keys }
        assertEquals(listOf("b1"), seen["books"])
        assertEquals(listOf("b1:h1"), seen["highlights"])
        assertEquals(listOf("b1"), seen["covers"])
        assertEquals(emptyList<String>(), seen["bookmarks"])
    }

    @Test fun refusesAFileThatIsNotOneAndChangesNothing() {
        val to = MemoryStorage()
        val files = FakeLibraryFiles(tmp.newFolder())
        for (text in listOf("{\"format\":1}", "nope")) {
            try {
                importLibrary(to, files, text.toByteArray())
                fail("taken: $text")
            } catch (e: IllegalArgumentException) {
                assertTrue(e.message!!.contains("not a Libri library file"))
            }
        }
        assertEquals(emptyList<Pair<String, Any?>>(), to.entries("books"))
    }

    @Test fun aWholeWriteLeavesAnotherWritersPartAlone() {
        // Two threads writing one file (a cover filled on the import thread and found on the database thread): each
        // writes its own part, so the second does not take the first's part from under it (the first's move would
        // throw).
        val dir = tmp.newFolder()
        val file = java.io.File(dir, "cover.jpg")
        val other = java.io.File(file.path + ".part")
        other.writeText("another writer, mid-write")
        writeWhole(file, "mine".toByteArray())
        assertEquals("mine", file.readText())
        assertEquals("another writer, mid-write", other.readText())
        // And no part of its own is left behind.
        assertEquals(listOf("cover.jpg", "cover.jpg.part"), dir.list()!!.sorted())
    }
}
