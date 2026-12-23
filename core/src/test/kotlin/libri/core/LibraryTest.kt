package libri.core

import libri.core.library.BookInfo
import libri.core.library.ImportReport
import libri.core.library.Library
import libri.core.library.NestedFolder
import libri.core.library.OpenStep
import libri.core.library.fileTitle
import libri.core.library.isFinished
import libri.core.library.junkPdfTitle
import libri.core.library.nestedFolder
import libri.core.library.parseBook
import libri.core.library.runPool
import libri.core.library.sortable
import libri.core.library.tidyTitle
import libri.core.model.BookRecord
import libri.core.model.ReadingPosition
import libri.core.model.Review
import libri.core.platform.FileRef
import libri.core.platform.FolderRef
import libri.core.platform.MemoryStorage
import libri.core.platform.Storage
import libri.core.reader.Annotations
import libri.core.util.Hash
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.nio.ByteBuffer
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger

/*
 * test/library.test.ts. The copies.ts case ("names the shelf book a file is likely another copy of") is in CopiesTest.
 * finishedItems (finished.ts) is not ported yet: finishedOf below reads the same of the records.
 */

private val PDF = "%PDF-1.7\n%stuff".toByteArray()

private fun epubBytes(): ByteArray {
    val out = ByteArray(30 + 8 + 20)
    "PK\u0003\u0004".toByteArray().copyInto(out)
    out[26] = 8
    "mimetypeapplication/epub+zip".toByteArray().copyInto(out, 30)
    return out
}

private fun info(title: String, cover: Boolean = false) = BookInfo(title, "Author", "en", if (cover) "img".toByteArray() else null)

private fun position(cfi: String, fraction: Double, chapter: String, updated: Long) = ReadingPosition(cfi, fraction, chapter, updated)

/** What Reviews lists of these books (finished.ts finishedItems): each finished one's title, stars and whether it is gone. */
private fun finishedOf(books: List<BookRecord>) =
    books.filter { isFinished(sortable(it)) }.map { Triple(it.title, it.review?.stars ?: 0.0, it.removed || it.missing) }

@Suppress("UNCHECKED_CAST")
private fun stored(storage: MemoryStorage, store: String, key: String) = storage.get(store, key) as Map<String, Any?>

class LibraryTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun fakeFiles(content: Map<String, ByteArray>, folders: Map<String, List<String>> = emptyMap()) =
        FakeLibraryFiles(tmp.newFolder(), content, folders)

    // A folder whose permission went (or whose card is out) is named after a look, and its books stay on the shelf as they
    // are, never removed nor taken for missing (the shelf shows no missing book).
    @Test fun aFolderThatCannotBeReadIsNamedAndItsBooksStay() {
        val files = fakeFiles(mapOf("c://f/a.epub" to epubBytes()), mapOf("tree://f" to listOf("c://f/a.epub")))
        val lib = Library(files, MemoryStorage(), { f, _ -> info(f.name) })
        lib.addFolder(FolderRef(Hash.of("tree://f"), "tree://f", "Books"))
        val a = Hash.of("c://f/a.epub")
        assertFalse(lib.book(a)!!.missing)
        files.folders.remove("tree://f")
        val report = lib.refreshFolders()
        assertEquals(listOf("Books"), report.unreadable.map { it.name })
        assertFalse("not taken for missing", lib.book(a)!!.missing)
        assertEquals("still on the shelf", 1, lib.books().size)
        files.folders["tree://f"] = listOf("c://f/a.epub")
        val again = lib.refreshFolders()
        assertEquals(emptyList<String>(), again.unreadable.map { it.name })
        assertEquals(1, lib.books().size)
    }

    // A book taken off the shelf whose file is still in its folder: a look lists it apart (not as new), and ticked and added
    // again it is back on the shelf.
    @Test fun aRemovedBookStillInItsFolderIsListedApartAndCanBePutBack() {
        val files = fakeFiles(mapOf("c://f/a.epub" to epubBytes(), "c://f/b.epub" to epubBytes()), mapOf("tree://f" to listOf("c://f/a.epub", "c://f/b.epub")))
        val lib = Library(files, MemoryStorage(), { f, _ -> info(f.name) })
        val folder = FolderRef(Hash.of("tree://f"), "tree://f", "Books")
        lib.addFolder(folder)
        val a = Hash.of("c://f/a.epub")
        lib.purge(a)
        assertEquals(1, lib.books().size)
        val report = lib.refreshFolders()
        assertEquals("not new", emptyList<String>(), report.fresh.map { it.ref.name })
        assertEquals(listOf("a.epub"), report.removedFiles.map { it.ref.name })
        val back = lib.addFromFolder(folder, report.removedFiles.map { it.ref })
        assertEquals(1, back.added)
        assertEquals(2, lib.books().size)
        assertEquals("on the shelf again, not listed", emptyList<String>(), lib.refreshFolders().removedFiles.map { it.ref.name })
    }

    // The language its text bears out is checked at a book's first opening and kept: the record says so, and keeps it
    // through a write of another field.
    @Test fun aBooksCheckedLanguageIsKeptAndSaysItWasChecked() {
        val files = fakeFiles(mapOf("c://f/a.epub" to epubBytes()), mapOf("tree://f" to listOf("c://f/a.epub")))
        val lib = Library(files, MemoryStorage(), { f, _ -> info(f.name) })
        lib.addFolder(FolderRef(Hash.of("tree://f"), "tree://f", "Books"))
        val a = Hash.of("c://f/a.epub")
        assertFalse("not checked before its first opening", lib.book(a)!!.languageChecked)
        lib.setLanguage(a, "en")
        assertEquals("en", lib.book(a)!!.language)
        assertTrue("checked, though the language was the package's already", lib.book(a)!!.languageChecked)
        lib.setLanguage(a, "ro")
        lib.setFinished(a, true)
        assertEquals(listOf("ro", "true"), lib.book(a)!!.let { listOf(it.language, "${it.languageChecked}") })
    }

    // Remove asks first when marks would go: the count is the book's own bookmarks and highlights, and purge deletes them.
    @Test fun aBooksMarksAreCountedAndGoWithItWhenPurged() {
        val files = fakeFiles(mapOf("c://f/a.epub" to epubBytes(), "c://f/b.epub" to epubBytes()), mapOf("tree://f" to listOf("c://f/a.epub", "c://f/b.epub")))
        val storage = MemoryStorage()
        val lib = Library(files, storage, { f, _ -> info(f.name) })
        lib.addFolder(FolderRef(Hash.of("tree://f"), "tree://f", "Books"))
        val a = Hash.of("c://f/a.epub")
        val b = Hash.of("c://f/b.epub")
        val marks = Annotations(storage, a)
        marks.addBookmark("epubcfi(/6/2!/4/2)", 0.1, "One", "", 1L)
        marks.saveHighlight("epubcfi(/6/2!/4/4)", "words", "yellow", "One", 0.2, 2L)
        marks.saveHighlight("epubcfi(/6/2!/4/6)", "more", "yellow", "One", 0.3, 3L)
        assertEquals(1 to 2, lib.marksOf(a))
        assertEquals("another book's are not counted", 0 to 0, lib.marksOf(b))
        lib.purge(a)
        assertEquals(0 to 0, lib.marksOf(a))
    }

    // One stop must not skip a file for good: Android stops an app that is switched away from while it adds a folder,
    // and the files being read then are tried again.
    @Test fun aFileTheAppStoppedOnOnceIsTriedAgain() {
        val files = fakeFiles(
            mapOf("c://f/big.epub" to epubBytes(), "c://f/a.epub" to epubBytes()),
            mapOf("tree://f" to listOf("c://f/big.epub", "c://f/a.epub")),
        )
        val storage = MemoryStorage()
        val big = files.ref("c://f/big.epub")
        // Written down as being read, and never cleared: the app stopped on it.
        storage.put("settings", "importTrying", mapOf(big.id to "${big.size}:${big.modified}"))
        val lib = Library(files, storage, { f, _ -> info(f.name) })
        val report = lib.add(listOf(big, files.ref("c://f/a.epub")), null)
        assertEquals("a first stop on a file is a stop, not a fault of the file", 2, report.added)
        assertEquals(emptyMap<String, Any?>(), storage.get("settings", "importTrying"))
    }

    @Test fun aFileTheAppStoppedOnTwiceIsTakenAsFailedSoALookDoesNotOfferIt() {
        val files = fakeFiles(
            mapOf("c://f/big.epub" to epubBytes(), "c://f/a.epub" to epubBytes(), "c://f/b.epub" to epubBytes()),
            mapOf("tree://f" to listOf("c://f/big.epub", "c://f/a.epub", "c://f/b.epub")),
        )
        val storage = MemoryStorage()
        val big = files.ref("c://f/big.epub")
        val stamp = mapOf(big.id to "${big.size}:${big.modified}")
        val lib = Library(files, storage, { f, _ -> info(f.name) })
        val folder = FolderRef(Hash.of("tree://f"), "tree://f", "Books")
        // Stopped on it, then (its next try) stopped on it again.
        storage.put("settings", "importTrying", stamp)
        lib.addFromFolder(folder, listOf(files.ref("c://f/a.epub")))
        storage.put("settings", "importTrying", stamp)
        lib.addFromFolder(folder, listOf(files.ref("c://f/b.epub")))
        // A look through its folder offers it no more.
        assertEquals(emptyList<String>(), lib.refreshFolders().fresh.map { it.ref.name })
        // Added by hand, it is tried again.
        assertEquals(1, lib.add(listOf(big), null).added)
    }

    @Test fun importsBooksSniffsTheirFormatKeepsCoversAndSkipsDuplicatesAndNonBooks() {
        val files = fakeFiles(mapOf("c://a.epub" to epubBytes(), "c://b.pdf" to PDF, "c://c.mp3" to PDF, "c://d.txt" to PDF))
        val lib = Library(files, MemoryStorage(), { f, _ -> info(f.name, f.name.endsWith(".epub")) }, { 100L })
        val report = lib.add(listOf("c://a.epub", "c://b.pdf", "c://c.mp3", "c://d.txt").map { files.ref(it) }, null)
        assertEquals(ImportReport(2, 2, emptyList()), report)
        assertEquals(
            listOf(listOf("a.epub", "epub", true), listOf("b.pdf", "pdf", false)),
            lib.books().map { listOf(it.title, it.format, it.hasCover) },
        )
        assertNotNull(lib.cover(Hash.of("c://a.epub")))
        assertEquals(1, lib.add(listOf(files.ref("c://a.epub")), null).skipped)
    }

    @Test fun readsTheCoverOfABookAlreadyOnTheShelfWhenItsFileIsMetAgain() { // native: a library from a backup has no covers
        val files = fakeFiles(mapOf("c://a.epub" to epubBytes()))
        val storage = MemoryStorage()
        val without = Library(files, storage, { f, _ -> info(f.name, cover = false) })
        without.add(listOf(files.ref("c://a.epub")), null)
        val id = Hash.of("c://a.epub")
        assertNull(without.cover(id))
        val lib = Library(files, storage, { f, _ -> info(f.name, cover = true) })
        assertEquals(1, lib.add(listOf(files.ref("c://a.epub")), null).skipped)
        assertNotNull(lib.cover(id))
        assertEquals(true, lib.book(id)?.hasCover)
    }

    @Test fun reportsFilesThatAreNotReallyBooksOrFailToOpen() {
        val files = fakeFiles(mapOf("c://fake.epub" to "just text, not a zip at all".toByteArray(), "c://bad.pdf" to PDF))
        val lib = Library(files, MemoryStorage(), { f, _ -> if (f.name == "bad.pdf") throw IOException("damaged") else info(f.name) })
        val report = lib.add(listOf(files.ref("c://fake.epub"), files.ref("c://bad.pdf"), files.ref("c://missing.epub")), null)
        assertEquals(0, report.added)
        assertEquals(listOf("fake.epub", "bad.pdf", "missing.epub"), report.failed.map { it.name })
    }

    // A comic goes by its first bytes, under .cbz or .cbr: a ZIP is a CBZ, a RAR is left out, anything else is damaged.
    private val zipComic = "PK\u0003\u0004".toByteArray() + ByteArray(40)
    private val rarComic = byteArrayOf(0x52, 0x61, 0x72, 0x21, 0x1a, 0x07, 0x00) + ByteArray(40)
    private val rarReason = "This comic is a RAR archive, which Libri can't open. Convert it to CBZ."

    /** As the phone reads a book's details: a "cbz" is opened as a ZIP, and one that is not a ZIP is damaged. */
    private fun comicReader(files: FakeLibraryFiles, formats: MutableList<String>): libri.core.library.InfoReader = { f, format ->
        formats += "${f.name} $format"
        val data = files.content[f.uri] ?: ByteArray(0)
        if (format == "cbz" && (data.size < 4 || data[0] != 0x50.toByte() || data[1] != 0x4b.toByte())) throw IOException("too short to be a zip")
        info(f.name)
    }

    @Test fun takesAZipComicNamedCbrInAnyCase() {
        val files = fakeFiles(mapOf("c://x.cbr" to zipComic, "c://y.CBR" to zipComic))
        val formats = ArrayList<String>()
        val lib = Library(files, MemoryStorage(), comicReader(files, formats))
        val report = lib.add(listOf(files.ref("c://x.cbr"), files.ref("c://y.CBR")), null)
        assertEquals(2, report.added)
        assertEquals(listOf("cbz", "cbz"), lib.books().map { it.format })
        assertEquals(setOf("x.cbr cbz", "y.CBR cbz"), formats.toSet())
    }

    @Test fun leavesARealRarComicOutWithItsReasonUnderEitherName() {
        val files = fakeFiles(mapOf("c://x.cbr" to rarComic, "c://x.cbz" to rarComic))
        val formats = ArrayList<String>()
        val lib = Library(files, MemoryStorage(), comicReader(files, formats))
        val report = lib.add(listOf(files.ref("c://x.cbr"), files.ref("c://x.cbz")), null)
        assertEquals(0, report.added)
        assertEquals(listOf("x.cbr" to rarReason, "x.cbz" to rarReason), report.failed.map { it.name to it.reason })
        assertEquals(emptyList<String>(), formats)
    }

    @Test fun readsAComicTooShortToTellAsADamagedOne() { // as a broken CBZ is: read as a CBZ, it fails there
        val broken = "PK\u0003\u0004 then nothing a zip has".toByteArray()
        val files = fakeFiles(mapOf(
            "c://a.cbr" to "PK\u0003".toByteArray(), "c://b.cbz" to "PK\u0003".toByteArray(),
            "c://c.cbr" to ByteArray(0), "c://d.cbz" to ByteArray(0), "c://broken.cbz" to broken,
        ))
        val formats = ArrayList<String>()
        val damaged = { f: libri.core.platform.FileRef, format: String ->
            formats += "${f.name} $format"
            throw IOException("too short to be a zip")
        }
        val lib = Library(files, MemoryStorage(), damaged)
        val names = listOf("a.cbr", "b.cbz", "c.cbr", "d.cbz", "broken.cbz")
        val report = lib.add(names.map { files.ref("c://$it") }, null)
        assertEquals(0, report.added)
        assertEquals(names.map { it to "too short to be a zip" }, report.failed.map { it.name to it.reason })
        assertEquals(names.map { "$it cbz" }.toSet(), formats.toSet())
    }

    @Test fun doesNotOfferARealRarComicAgainAtTheNextLook() {
        val files = fakeFiles(mapOf("c://c/x.cbr" to rarComic), mapOf("tree://c" to listOf("c://c/x.cbr")))
        val lib = Library(files, MemoryStorage(), comicReader(files, ArrayList()))
        val folder = FolderRef(Hash.of("tree://c"), "tree://c", "Comics")
        assertEquals(listOf(rarReason), lib.addFolder(folder).failed.map { it.reason })
        files.content["c://c/new.cbz"] = zipComic
        files.folders["tree://c"] = listOf("c://c/x.cbr", "c://c/new.cbz")
        assertEquals(listOf("new.cbz"), lib.refreshFolders().fresh.map { it.ref.name })
    }

    @Test fun opensABookWithItsSavedPositionAndRecordsProgress() {
        val files = fakeFiles(mapOf("c://a.epub" to epubBytes()))
        var clock = 1L
        val lib = Library(files, MemoryStorage(), { f, _ -> info(f.name) }, { clock++ })
        lib.add(listOf(files.ref("c://a.epub")), null)
        val id = Hash.of("c://a.epub")
        val first = lib.open(id)
        assertNull(first.position)
        // The file itself, for the engine to read where it asks (the old app gave a browser File of the book's type).
        assertEquals("epub", first.book.format)
        assertEquals(epubBytes().size.toLong(), first.file.size())
        first.file.close()
        lib.savePosition(id, position("epubcfi(/6/8)", 0.4, "Two", 9))
        val again = lib.open(id)
        assertEquals("epubcfi(/6/8)", again.position?.cfi)
        assertEquals(0.4, again.book.progress, 0.0)
        assertEquals("Two", again.book.chapter)
        again.file.close()
    }

    // A book whose file the app still holds open from its last reading: its place, no file opened, nothing written; the
    // opened time is set once its first page shows.
    @Test fun reopensABookStillOpenWithItsSavedPlaceWithoutOpeningItsFile() {
        val files = fakeFiles(mapOf("c://a.epub" to epubBytes()))
        var clock = 1L
        val lib = Library(files, MemoryStorage(), { f, _ -> info(f.name) }, { clock++ })
        lib.add(listOf(files.ref("c://a.epub")), null)
        val id = Hash.of("c://a.epub")
        lib.savePosition(id, position("epubcfi(/6/8)", 0.4, "Two", 9))
        val before = lib.book(id)!!.opened ?: 0L
        // The file cannot be opened now: reopening must not try.
        files.content.remove("c://a.epub")
        val steps = ArrayList<OpenStep>()
        assertEquals("epubcfi(/6/8)", lib.reopen(id) { steps += it }?.cfi)
        assertEquals(listOf(OpenStep.RECORD, OpenStep.PLACE), steps)
        assertEquals("nothing written on the way", before, lib.book(id)!!.opened ?: 0L)
        lib.markOpened(id)
        assertTrue((lib.book(id)!!.opened ?: 0L) > before)
        assertThrows(java.io.IOException::class.java) { lib.reopen("not-a-book") }
    }

    // Opening reads the record once, opens the file and reads the place, telling each step, and writes nothing.
    @Test fun opensInThreeToldStepsAndWritesNothing() {
        val files = fakeFiles(mapOf("c://a.epub" to epubBytes()))
        var clock = 1L
        val lib = Library(files, MemoryStorage(), { f, _ -> info(f.name) }, { clock++ })
        lib.add(listOf(files.ref("c://a.epub")), null)
        val id = Hash.of("c://a.epub")
        val before = lib.book(id)!!.opened
        val steps = ArrayList<OpenStep>()
        lib.open(id) { steps += it }.file.close()
        assertEquals(listOf(OpenStep.RECORD, OpenStep.FILE, OpenStep.PLACE), steps)
        assertEquals(before, lib.book(id)!!.opened)
    }

    // The place a book would open at, for Go to where you read: read and nothing set (its opened time as it was).
    @Test fun givesTheSavedPlaceAndLeavesTheOpenedTime() {
        val files = fakeFiles(mapOf("c://a.epub" to epubBytes()))
        var clock = 1L
        val lib = Library(files, MemoryStorage(), { f, _ -> info(f.name) }, { clock++ })
        lib.add(listOf(files.ref("c://a.epub")), null)
        val id = Hash.of("c://a.epub")
        assertNull(lib.savedPosition(id))
        lib.savePosition(id, position("epubcfi(/6/8)", 0.4, "Two", 9))
        val before = lib.book(id)!!.opened
        val saved = lib.savedPosition(id)
        assertEquals("epubcfi(/6/8)", saved?.cfi)
        assertEquals(0.4, saved!!.fraction, 0.0)
        assertEquals("Two", saved.chapter)
        assertEquals(before, lib.book(id)!!.opened)
        assertNull(lib.savedPosition("not-a-book"))
    }

    @Test fun marksABookFinishedByHandKeepsItSoAsItIsReadOnAndUnmarksIt() {
        val files = fakeFiles(mapOf("c://a.epub" to epubBytes()))
        val lib = Library(files, MemoryStorage(), { f, _ -> info(f.name) })
        lib.add(listOf(files.ref("c://a.epub")), null)
        val id = Hash.of("c://a.epub")
        lib.savePosition(id, position("epubcfi(/6/8)", 0.4, "Two", 9))
        lib.setFinished(id, true)
        assertTrue(lib.book(id)!!.finished)
        // Reading on saves the place, and the mark stays.
        lib.savePosition(id, position("epubcfi(/6/10)", 0.5, "Three", 10))
        assertTrue(lib.book(id)!!.finished)
        assertEquals(0.5, lib.book(id)!!.progress, 0.0)
        lib.setFinished(id, false)
        assertFalse(lib.book(id)!!.finished)
        // Read to the very end, then unmarked: shown as nearly done.
        lib.savePosition(id, position("epubcfi(/6/99)", 1.0, "End", 11))
        lib.setFinished(id, true)
        lib.setFinished(id, false)
        assertEquals(0.99, lib.book(id)!!.progress, 0.0)
    }

    @Test fun aBooksLanguageReadWrongIsKeptAsItsTextSaysAndTheRestStays() {
        // A package marked "ru" over English text: the reader finds out and keeps the text's language on the record.
        val files = fakeFiles(mapOf("c://a.epub" to epubBytes()))
        val lib = Library(files, MemoryStorage(), { _, _ -> BookInfo("A", "Author", "ru", null) })
        lib.add(listOf(files.ref("c://a.epub")), null)
        val id = Hash.of("c://a.epub")
        lib.savePosition(id, position("epubcfi(/6/8)", 0.4, "Two", 9))
        assertEquals("ru", lib.book(id)!!.language)
        lib.setLanguage(id, "en")
        val book = lib.book(id)!!
        assertEquals("en", book.language)
        assertEquals("A", book.title)
        assertEquals(0.4, book.progress, 0.0)
        // The same again writes nothing new; an unknown book is left alone.
        lib.setLanguage(id, "en")
        assertEquals("en", lib.book(id)!!.language)
        lib.setLanguage("not-a-book", "en")
        assertNull(lib.book("not-a-book"))
    }

    @Test fun showsADownloadNameInAnnasArchivesPatternAsItsTitleAlone() {
        assertEquals(
            "Iris Vane\u2019s Writing For Radio Volume 1",
            tidyTitle("Iris Vane\u2019s Writing For Radio Volume 1 -- Iris Vane (undifferentiated), Tom Reed -- 2nd, PS, 2003 -- isbn13 9780000000002 -- 0123456789abcdef0123456789abcdef -- Anna\u2019s Archive"),
        )
        assertEquals("Lamp Oil", tidyTitle("Lamp Oil -- Anna's Archive"))
        assertEquals("a-made-up-book.epub", tidyTitle("a-made-up-book.epub"))
        // An ordinary title, one dash pair included, stays as it is.
        assertEquals("War and Peace", tidyTitle("War and Peace"))
        assertEquals("Pride -- and Prejudice", tidyTitle("Pride -- and Prejudice"))
    }

    @Test fun letsGoOfTheWayABookOfPicturesWasReadKeptWithItBeforeOneSettingForAllNow20261121() {
        val files = fakeFiles(mapOf("c://a.epub" to epubBytes()))
        val storage = MemoryStorage()
        val lib = Library(files, storage, { f, _ -> info(f.name) })
        lib.add(listOf(files.ref("c://a.epub")), null)
        val id = Hash.of("c://a.epub")
        storage.put("books", id, stored(storage, "books", id) + mapOf("direction" to "rtl", "pageDirection" to "rtl"))
        assertNull(lib.book(id)!!.readingDirection)
        // Written again, the record no longer carries them. (The settings' pageDirection is Settings.kt's to test.)
        lib.setFinished(id, true)
        val kept = stored(storage, "books", id)
        assertFalse("direction" in kept)
        assertFalse("pageDirection" in kept)
    }

    @Test fun keepsAReviewOnTheBookStarsInHalvesTheDayALineThroughMarkingUnfinishedAndDropsIt() {
        val files = fakeFiles(mapOf("c://a.epub" to epubBytes()))
        val lib = Library(files, MemoryStorage(), { f, _ -> info(f.name) })
        lib.add(listOf(files.ref("c://a.epub")), null)
        val id = Hash.of("c://a.epub")
        lib.setFinished(id, true)
        lib.setReview(id, Review(4.4, 1_700_000_000_000, "  Best on a long drive.  "))
        val review = lib.book(id)!!.review!!
        assertEquals(4.5, review.stars, 0.0)
        assertEquals(1_700_000_000_000L, review.finishedOn)
        assertEquals("Best on a long drive.", review.line)
        lib.setFinished(id, false)
        assertEquals(4.5, lib.book(id)!!.review!!.stars, 0.0)
        lib.setReview(id, null)
        assertNull(lib.book(id)!!.review)
        // Nothing in it: not kept.
        lib.setReview(id, Review(0.0, 0, " "))
        assertNull(lib.book(id)!!.review)
    }

    @Test fun takingABookOffTheShelfLetsGoOfASinglePicksGrant() {
        // Android keeps a few hundred lasting grants and drops the oldest silently past them; the shelf's Remove
        // (purge, which keeps the record for its review) lets go of a picked file's, so they do not only grow. A book
        // of a watched folder has no grant of its own and nothing is let go.
        val files = fakeFiles(mapOf("c://a.epub" to epubBytes(), "c://f/b.epub" to epubBytes()), mapOf("tree://f" to listOf("c://f/b.epub")))
        val lib = Library(files, MemoryStorage(), { f, _ -> info(f.name) })
        lib.add(listOf(files.ref("c://a.epub")), null)
        lib.addFolder(FolderRef(Hash.of("tree://f"), "tree://f", "Books"))
        lib.purge(Hash.of("c://a.epub"))
        lib.purge(Hash.of("c://f/b.epub"))
        assertEquals(listOf("c://a.epub"), files.forgotten)
    }

    @Test fun importsAFolderAndFollowsItsChangesOnRefresh() {
        val files = fakeFiles(
            mapOf("c://f/a.epub" to epubBytes(), "c://f/b.pdf" to PDF),
            mapOf("tree://f" to listOf("c://f/a.epub", "c://f/b.pdf")),
        )
        val lib = Library(files, MemoryStorage(), { f, _ -> info(f.name) })
        val folder = FolderRef(Hash.of("tree://f"), "tree://f", "Books")
        assertEquals(2, lib.addFolder(folder).added)
        assertTrue(lib.books().all { it.folderId == folder.id })

        files.content["c://f/c.epub"] = epubBytes()
        files.folders["tree://f"] = listOf("c://f/a.epub", "c://f/c.epub")
        // A look lists the new file; picked, it is added.
        val report = lib.refreshFolders()
        assertEquals(listOf("c.epub"), report.fresh.map { it.ref.name })
        assertEquals(1, lib.addFromFolder(folder, report.fresh.map { it.ref }).added)
        assertEquals(listOf("a.epub", "c.epub"), lib.books().map { it.title }.sorted())

        // Removing the folder takes its books off the shelf but keeps what was saved for them;
        // adding the folder again brings each back whole.
        val c = Hash.of("c://f/c.epub")
        lib.savePosition(c, position("epubcfi(/6/4)", 0.2, "One", 5))
        lib.removeFolder(folder.id)
        assertEquals(emptyList<BookRecord>(), lib.books())
        assertTrue(lib.folders().isEmpty())
        assertEquals(2, lib.addFolder(folder).added)
        assertEquals(listOf("a.epub", "c.epub"), lib.books().map { it.title }.sorted())
        val opened = lib.open(c)
        assertEquals(0.2, opened.position!!.fraction, 0.0)
        opened.file.close()
    }

    @Test fun keepsEverythingWhenAFolderComesBackEmptyACardOutAndAMissingBookComesBackWhole() {
        val files = fakeFiles(
            mapOf("c://f/a.epub" to epubBytes(), "c://f/b.pdf" to PDF),
            mapOf("tree://f" to listOf("c://f/a.epub", "c://f/b.pdf")),
        )
        val storage = MemoryStorage()
        val lib = Library(files, storage, { f, _ -> info(f.name) })
        val folder = FolderRef(Hash.of("tree://f"), "tree://f", "Books")
        lib.addFolder(folder)
        val a = Hash.of("c://f/a.epub")
        lib.savePosition(a, position("epubcfi(/6/8)", 0.4, "Two", 9))
        storage.put("highlights", "$a:h1", mapOf("id" to "h1", "cfi" to "x", "text" to "words"))

        // The folder is there but lists nothing: taken as unavailable, nothing changes.
        files.folders["tree://f"] = emptyList()
        lib.refreshFolders()
        assertEquals(2, lib.books().size)

        // One book really gone: off the shelf, but its place and highlight are kept.
        files.folders["tree://f"] = listOf("c://f/b.pdf")
        lib.refreshFolders()
        assertEquals(listOf("b.pdf"), lib.books().map { it.title })
        assertNotNull(storage.get("highlights", "$a:h1"))

        // Its file is back: on the shelf again, with its place.
        files.folders["tree://f"] = listOf("c://f/a.epub", "c://f/b.pdf")
        lib.refreshFolders()
        assertEquals(2, lib.books().size)
        assertEquals(0.4, stored(storage, "positions", a)["fraction"])
    }

    @Test fun keepsDetailsSetByHandASeriesOrCollectionARecordHadGoesWhenItIsWritten() {
        val files = fakeFiles(mapOf("c://a.epub" to epubBytes()))
        val storage = MemoryStorage()
        val lib = Library(files, storage, { f, _ -> info(f.name) })
        lib.add(listOf(files.ref("c://a.epub")), null)
        val id = Hash.of("c://a.epub")
        // Details set by hand in the old app, with a series and a collection it kept.
        storage.put(
            "books", id,
            stored(storage, "books", id) + mapOf(
                "title" to "  The Odyssey ", "author" to "Homer", "edited" to true,
                "series" to "Epics", "seriesIndex" to 2, "collection" to "Greek",
            ),
        )
        lib.setFinished(id, true)
        val book = lib.book(id)!!
        assertEquals("The Odyssey", book.title)
        assertEquals("Homer", book.author)
        assertTrue(book.edited)
        val kept = stored(storage, "books", id)
        for (key in listOf("series", "seriesIndex", "collection")) assertFalse(key in kept)
    }

    @Test fun forgetsARemovedBooksPlaceBookmarksAndHighlightsKeepsItsReviewAndARescanStillLeavesItOff() {
        val files = fakeFiles(
            mapOf("c://f/a.epub" to epubBytes(), "c://f/b.pdf" to PDF),
            mapOf("tree://f" to listOf("c://f/a.epub", "c://f/b.pdf")),
        )
        val storage = MemoryStorage()
        val lib = Library(files, storage, { f, _ -> info(f.name) })
        lib.addFolder(FolderRef(Hash.of("tree://f"), "tree://f", "Books"))
        val a = Hash.of("c://f/a.epub")
        lib.savePosition(a, position("epubcfi(/6/8)", 0.4, "Two", 9))
        storage.put("bookmarks", "$a:1", mapOf("id" to "1", "cfi" to "x"))
        storage.put("highlights", "$a:1", mapOf("id" to "1", "cfi" to "x", "text" to "Sing", "note" to "a note"))
        lib.setFinished(a, true)
        lib.setReview(a, Review(4.0, 1, "Good"))
        // What was made for it (its page indexes) is told to go: the app drops it from its made store.
        val gone0 = ArrayList<String>()
        lib.onPurge = { gone0 += it }
        lib.purge(a)
        assertEquals(listOf(a), gone0)
        assertNull(storage.get("positions", a))
        assertEquals(emptyList<Any?>(), storage.all("bookmarks", "$a:"))
        assertEquals(emptyList<Any?>(), storage.all("highlights", "$a:"))
        val gone = lib.book(a)!!
        assertTrue(gone.removed)
        assertEquals(0.0, gone.progress, 0.0)
        // The review and the finished mark stay, for Reviews: removing a book does not remove its review.
        assertEquals(4.0, gone.review!!.stars, 0.0)
        assertEquals("Good", gone.review!!.line)
        assertTrue(gone.finished)
        assertEquals(listOf(Triple("a.epub", 4.0, true)), finishedOf(lib.booksForReviews()))
        lib.refreshFolders()
        assertEquals(listOf("b.pdf"), lib.books().map { it.title })
        // Added again by hand: back, from the start.
        lib.add(listOf(files.ref("c://f/a.epub")), null)
        assertEquals(2, lib.books().size)
        assertNull(storage.get("positions", a))
    }

    @Test fun deleteReviewNeverTakesABooksPlaceBookmarksOrHighlightsTakenOffWithItsFolderGoneToo() {
        val files = fakeFiles(mapOf("c://f/a.epub" to epubBytes()), mapOf("tree://f" to listOf("c://f/a.epub")))
        val storage = MemoryStorage()
        val lib = Library(files, storage, { f, _ -> info(f.name) })
        val folderId = Hash.of("tree://f")
        lib.addFolder(FolderRef(folderId, "tree://f", "Books"))
        val a = Hash.of("c://f/a.epub")
        lib.savePosition(a, position("epubcfi(/6/8)", 0.4, "Two", 9))
        storage.put("bookmarks", "$a:1", mapOf("id" to "1", "cfi" to "x"))
        storage.put("highlights", "$a:1", mapOf("id" to "1", "cfi" to "x", "text" to "Sing", "note" to "a note"))
        lib.setFinished(a, true)
        lib.setReview(a, Review(4.0, 1, ""))
        // Taken off the shelf in the old app, which kept its place, bookmarks and highlights.
        storage.put("books", a, stored(storage, "books", a) + mapOf("removed" to true))
        lib.removeFolder(folderId)
        assertTrue(lib.book(a)!!.removed)
        assertTrue(lib.book(a)!!.missing)
        lib.forgetReview(a)
        assertNull(lib.book(a)!!.review)
        assertEquals(emptyList<Any?>(), finishedOf(lib.booksForReviews()))
        assertNotNull(storage.get("positions", a))
        assertEquals(1, storage.all("bookmarks", "$a:").size)
        assertEquals(1, storage.all("highlights", "$a:").size)
    }

    /** A file of 20 MB and a little, starting as an EPUB and ending in 7. */
    private fun bigBook(): ByteArray {
        val big = ByteArray(20 * 1024 * 1024 + 5)
        epubBytes().copyInto(big)
        big[big.size - 1] = 7
        return big
    }

    @Test fun readsABigBookInPiecesToItsVeryEndWhateverSizeWasNoted() {
        // Natively the reader reads the file's channel, which has the file's own size: there are no pieces to read.
        val big = bigBook()
        val files = fakeFiles(mapOf("c://big.epub" to big))
        val storage = MemoryStorage()
        val lib = Library(files, storage, { f, _ -> info(f.name) })
        lib.add(listOf(files.ref("c://big.epub")), null)
        // Its size noted wrong (the file grew since): read whole, to its very end.
        val id = Hash.of("c://big.epub")
        val noted = stored(storage, "books", id)
        @Suppress("UNCHECKED_CAST") val file = noted["file"] as Map<String, Any?>
        storage.put("books", id, noted + ("file" to file + ("size" to 17 * 1024 * 1024)))
        val opened = lib.open(id)
        assertEquals(big.size.toLong(), opened.file.size())
        val last = ByteBuffer.allocate(1)
        opened.file.read(last, opened.file.size() - 1)
        assertEquals(7.toByte(), last.get(0))
        opened.file.close()
    }

    @Test fun opensABigBookByBlocksReadingOnlyWhatIsAskedCodeReviewO2() {
        val big = bigBook()
        val files = fakeFiles(mapOf("c://big.epub" to big))
        val lib = Library(files, MemoryStorage(), { f, _ -> info(f.name) })
        lib.add(listOf(files.ref("c://big.epub")), null)
        // Adding it read its first bytes only.
        assertTrue(files.reads.all { it[1] - it[0] <= 1024 })
        files.reads.clear()
        val opened = lib.open(Hash.of("c://big.epub"))
        assertEquals(big.size.toLong(), opened.file.size())
        assertEquals("epub", opened.book.format)
        // Nothing read to open it.
        assertTrue(files.reads.isEmpty())
        val last = ByteBuffer.allocate(1)
        opened.file.read(last, opened.file.size() - 1)
        assertEquals(7.toByte(), last.get(0))
        val head = ByteBuffer.allocate(4)
        opened.file.read(head, 0)
        assertArrayEquals(big.copyOf(4), head.array())
        // Only what was asked.
        assertEquals(2, files.reads.size)
        opened.file.close()
    }

    @Test fun dropsABookPickedOnItsOwnOnceItsFileIsGone() {
        val files = fakeFiles(mapOf("c://a.epub" to epubBytes(), "c://b.pdf" to PDF))
        val lib = Library(files, MemoryStorage(), { f, _ -> info(f.name) })
        lib.add(listOf(files.ref("c://a.epub"), files.ref("c://b.pdf")), null)
        files.content.remove("c://a.epub")
        lib.refreshFolders()
        assertEquals(listOf("b.pdf"), lib.books().map { it.title })
    }

    @Test fun remembersAFolderWithNoBooksYetAndFindsThemWhenTheyCome() {
        // An empty folder can be added (the old app let a folder without books go).
        val files = fakeFiles(emptyMap(), mapOf("tree://g" to emptyList()))
        val lib = Library(files, MemoryStorage(), { f, _ -> info(f.name) })
        val folder = FolderRef(Hash.of("tree://g"), "tree://g", "New")
        assertEquals(ImportReport(0, 0, emptyList()), lib.addFolder(folder))
        assertEquals(listOf("New"), lib.folders().map { it.folder.name })
        // A book put in it later is found by the next look through the folders, and added as picked.
        files.content["c://g/a.epub"] = epubBytes()
        files.folders["tree://g"] = listOf("c://g/a.epub")
        val report = lib.refreshFolders()
        assertEquals(listOf("a.epub"), report.fresh.map { it.ref.name })
        lib.addFromFolder(folder, report.fresh.map { it.ref })
        assertEquals(listOf("a.epub"), lib.books().map { it.title })
    }

    @Test fun keepsARenamedBookWithItsPlaceAndHighlightsInsteadOfStartingItOver() {
        val files = fakeFiles(
            mapOf("c://f/a.epub" to epubBytes(), "c://f/b.pdf" to PDF),
            mapOf("tree://f" to listOf("c://f/a.epub", "c://f/b.pdf")),
        )
        val storage = MemoryStorage()
        val lib = Library(files, storage, { f, _ -> info(f.name, true) })
        lib.addFolder(FolderRef(Hash.of("tree://f"), "tree://f", "Books"))
        val old = Hash.of("c://f/a.epub")
        lib.savePosition(old, position("epubcfi(/6/8)", 0.4, "Two", 9))
        storage.put("highlights", "$old:h1", mapOf("id" to "h1", "cfi" to "x", "text" to "words"))

        // Renamed in a file manager (and moved into a subfolder): same bytes, new URI.
        files.content["c://f/sub/Renamed.epub"] = epubBytes()
        files.content.remove("c://f/a.epub")
        files.folders["tree://f"] = listOf("c://f/sub/Renamed.epub", "c://f/b.pdf")
        // Told of the move before the old record goes: what follows a book (its pair) is moved while both are there.
        var told: Pair<String, String>? = null
        lib.onRelink = { from, to -> if (lib.book(from.id) != null && lib.book(to.id) != null) told = from.id to to.fileKey }
        val report = lib.refreshFolders()
        assertEquals("not offered as new", emptyList<String>(), report.fresh.map { it.ref.name })

        val now = Hash.of("c://f/sub/Renamed.epub")
        val book = lib.book(now)!!
        assertEquals("a.epub", book.title)
        assertEquals(old to book.fileKey, told)
        assertEquals(0.4, book.progress, 0.0)
        assertNull(lib.book(old))
        val opened = lib.open(now)
        assertEquals("epubcfi(/6/8)", opened.position?.cfi)
        opened.file.close()
        assertEquals(listOf(mapOf("id" to "h1", "cfi" to "x", "text" to "words")), storage.all("highlights", "$now:"))
        assertEquals(emptyList<Any?>(), storage.all("highlights", "$old:"))
        assertNotNull(lib.cover(now))
    }

    @Test fun doesNotOfferAFileThatFailedToImportAgainOnEveryRefreshUnlessItChanged() {
        val files = fakeFiles(mapOf("c://f/bad.pdf" to PDF), mapOf("tree://f" to listOf("c://f/bad.pdf")))
        var reads = 0
        val lib = Library(files, MemoryStorage(), { _, _ ->
            reads++
            throw IOException("damaged")
        })
        val folder = FolderRef(Hash.of("tree://f"), "tree://f", "Books")
        assertEquals(1, lib.addFolder(folder).failed.size)
        assertEquals("unchanged: not offered", emptyList<String>(), lib.refreshFolders().fresh.map { it.ref.name })
        assertEquals(1, reads)
        files.content["c://f/bad.pdf"] = "%PDF-1.7\n%a longer file now".toByteArray()
        val changed = lib.refreshFolders().fresh
        assertEquals("changed since: offered again", listOf("bad.pdf"), changed.map { it.ref.name })
        assertEquals("a look reads no book", 1, reads)
        lib.addFromFolder(folder, changed.map { it.ref })
        assertEquals(2, reads)
    }

    @Test fun parsesStoredRecordsDefensively() {
        assertNull(parseBook(null))
        assertNull(parseBook(mapOf("id" to "x", "format" to "epub")))
        assertNull(parseBook(mapOf("id" to "x", "format" to "mp3", "file" to mapOf("id" to "x", "uri" to "u", "name" to "n"))))
        assertEquals(1.0, parseBook(mapOf("id" to "x", "format" to "pdf", "file" to mapOf("id" to "x", "uri" to "u", "name" to "n.pdf"), "progress" to 7))!!.progress, 0.0)
    }

    // A book in a format a later version reads (or one this version no longer does) stays on the shelf, marked
    // (docs/DATA.md), not dropped and added again by a rescan without its place.
    @Test fun keepsABookInAFormatThisVersionDoesNotKnow() {
        val stored = mapOf("id" to "x", "format" to "djvu", "title" to "Later", "file" to mapOf("id" to "x", "uri" to "u", "name" to "n.djvu"), "progress" to 0.4)
        val book = parseBook(stored)
        assertNotNull("kept, as itself", book)
        assertEquals("djvu", book!!.format)
        assertEquals(0.4, book.progress, 0.0)
        val storage = MemoryStorage()
        storage.put("books", "x", stored)
        val lib = Library(fakeFiles(emptyMap()), storage, { f, _ -> info(f.name) })
        assertEquals("on the shelf", listOf("Later"), lib.books().map { it.title })
    }

    // A field a later version adds to a book is kept at the next write (the next page turn).
    @Test fun keepsTheFieldsOfABookItDoesNotKnowWhenItWritesItBack() {
        val storage = MemoryStorage()
        storage.put("books", "x", mapOf("id" to "x", "format" to "epub", "title" to "T", "file" to mapOf("id" to "x", "uri" to "u", "name" to "n.epub"),
            "missing" to true, "shelfColor" to "red", "later" to mapOf("a" to 1)))
        val lib = Library(fakeFiles(emptyMap()), storage, { f, _ -> info(f.name) })
        lib.savePosition("x", ReadingPosition("epubcfi(/6/2!/4/2)", 0.5, "One", 1L))
        val written = storage.get("books", "x") as Map<*, *>
        assertEquals("red", written["shelfColor"])
        assertEquals("numbers come back as the store reads them", mapOf("a" to 1.0), written["later"])
        assertEquals(0.5, (written["progress"] as Number).toDouble(), 0.0)
        assertEquals("a field this version knows and leaves out stays out", true, written["missing"])
    }

    /** The review's I: each file read the whole shelf, so a folder's time grew with the square of its size. */
    @Test fun theShelfIsNotReadAnewForEachFileAdded() {
        var reads = 0
        val storage: Storage = MemoryStorage()
        val counted = object : Storage by storage {
            override fun all(store: String, prefix: String): List<Any?> { if (store == Storage.BOOKS) reads++; return storage.all(store, prefix) }
        }
        fun ref(i: Int, uri: String = "c://f/$i") = FileRef(Hash.of(uri), uri, "book $i.epub", 1000L + i, "application/epub+zip", 1)
        val uris = (0 until 100).map { "c://f/$it" } + listOf("c://alone", "c://a/700", "c://a/701")
        val lib = Library(fakeFiles(uris.associateWith { epubBytes() }), counted, { f, _ -> info(f.name) })
        // Picked alone, and found again where a folder holds it now.
        lib.add(listOf(ref(3, "c://alone")), null)
        reads = 0
        lib.add((0 until 100).map { ref(it) }, "folder")
        assertTrue("$reads reads", reads < 10)
        assertEquals(100, lib.books().size)
        assertEquals("c://f/3", lib.books().single { it.file.name == "book 3.epub" }.file.uri)
        // Two of one name, size and kind picked alone in one go: the second is not the first one moved.
        reads = 0
        lib.add(listOf(ref(700, "c://a/700"), ref(701, "c://a/701")), null)
        assertEquals(102, lib.books().size)
    }

    @Test fun theShelfIsNotReadAnewForEachFileLookedThrough() {
        var reads = 0
        val storage: Storage = MemoryStorage()
        val counted = object : Storage by storage {
            override fun all(store: String, prefix: String): List<Any?> { if (store == Storage.BOOKS) reads++; return storage.all(store, prefix) }
        }
        val uris = (0 until 100).map { "c://f/book $it.epub" }
        val files = fakeFiles((uris + "c://alone/book 7.epub" + "c://g/book 9.epub").associateWith { epubBytes() }, mapOf("tree://f" to emptyList(), "tree://g" to listOf("c://g/book 9.epub")))
        val lib = Library(files, counted, { f, _ -> info(f.name) })
        lib.add(listOf(files.ref("c://alone/book 7.epub")), null)
        lib.addFolder(FolderRef("a", "tree://g", "G"))
        lib.addFolder(FolderRef("f", "tree://f", "F"))
        // The one picked alone, and the one that leaves its own folder, both turn up among the new files.
        files.folders["tree://f"] = uris
        files.folders["tree://g"] = listOf("c://g/else.txt")
        reads = 0
        val report = lib.refreshFolders()
        assertTrue("$reads reads", reads < 10)
        assertEquals(98, report.fresh.count { it.ref.name.endsWith(".epub") })
        assertEquals(setOf("c://f/book 7.epub", "c://f/book 9.epub"), lib.books().map { it.file.uri }.toSet())
    }

    // A file replaced in place takes its new size and date in the record (and a new page index); a book found at
    // another address is the same book, not a new one at 0%; nested folders do not hold it twice.
    @Test fun refreshesABookWhoseFileWasReplacedInPlace() {
        val files = fakeFiles(mapOf("c://f/a.epub" to epubBytes(), "c://f/b.epub" to epubBytes()), mapOf("tree://f" to listOf("c://f/a.epub", "c://f/b.epub")))
        var title = "Old"
        val lib = Library(files, MemoryStorage(), { f, _ -> info(if (f.name == "a.epub") title else f.name) })
        lib.addFolder(FolderRef("f", "tree://f", "F"))
        files.content["c://f/a.epub"] = epubBytes() + ByteArray(100)
        title = "New"
        lib.refreshFolders()
        val a = lib.books().single { it.file.name == "a.epub" }
        assertEquals((epubBytes().size + 100).toLong(), a.file.size)
        assertEquals("New", a.title)
    }

    @Test fun findsABookPickedAloneAgainWhenItsFolderIsAdded() {
        val files = fakeFiles(mapOf("c://dl/a.epub" to epubBytes(), "c://f/a.epub" to epubBytes()), mapOf("tree://f" to listOf("c://f/a.epub")))
        val lib = Library(files, MemoryStorage(), { f, _ -> info(f.name) })
        lib.add(listOf(files.ref("c://dl/a.epub")), null)
        val first = lib.books().single().id
        lib.savePosition(first, ReadingPosition("epubcfi(/6/2!/4/2)", 0.3, "One", 1L))
        lib.addFolder(FolderRef("f", "tree://f", "F"))
        val book = lib.books().single()
        assertEquals("c://f/a.epub", book.file.uri)
        assertEquals(0.3, book.progress, 0.0)
        assertEquals("f", book.folderId)
    }

    @Test fun findsAMissingBookAgainInAnotherFolder() {
        val files = fakeFiles(
            mapOf("c://f/a.epub" to epubBytes(), "c://f/keep.epub" to epubBytes() + ByteArray(1), "c://g/a.epub" to epubBytes()),
            mapOf("tree://f" to listOf("c://f/a.epub", "c://f/keep.epub"), "tree://g" to emptyList()),
        )
        val lib = Library(files, MemoryStorage(), { f, _ -> info(f.name) })
        lib.addFolder(FolderRef("f", "tree://f", "F"))
        val id = lib.books().single { it.file.name == "a.epub" }.id
        lib.savePosition(id, ReadingPosition("epubcfi(/6/2!/4/2)", 0.6, "One", 1L))
        // Moved from f to g.
        files.folders["tree://f"] = listOf("c://f/keep.epub")
        files.content.remove("c://f/a.epub")
        lib.refreshFolders()
        assertTrue(lib.books().none { it.file.name == "a.epub" })
        files.folders["tree://g"] = listOf("c://g/a.epub")
        lib.addFolder(FolderRef("a", "tree://g", "G"))
        val back = lib.books().single { it.file.name == "a.epub" }
        assertEquals("c://g/a.epub", back.file.uri)
        assertEquals(0.6, back.progress, 0.0)
    }

    @Test fun refusesAFolderInsideOneItWatchesOrHoldingOne() {
        val files = fakeFiles(mapOf("c://f/a.epub" to epubBytes()), mapOf("tree://f" to listOf("c://f/a.epub"), "tree://f/sub" to emptyList(), "tree://" to emptyList()))
        val lib = Library(files, MemoryStorage(), { f, _ -> info(f.name) })
        lib.addFolder(FolderRef("f", "tree://f", "F"))
        try { lib.addFolder(FolderRef("s", "tree://f/sub", "Sub")); fail("a folder inside a watched one") } catch (e: NestedFolder) { assertEquals("F", e.watched) }
        // Looked into first, to pick from, it is refused the same way.
        try { lib.scanFolder(FolderRef("s", "tree://f/sub", "Sub")); fail("scanned a folder inside a watched one") } catch (e: NestedFolder) { assertEquals("F", e.watched) }
        assertTrue(nestedFolder("content://x/tree/primary%3ADocuments%2FBooks", listOf(FolderRef("d", "content://x/tree/primary%3ADocuments", "Documents"))) != null)
        assertTrue(nestedFolder("content://x/tree/primary%3A", listOf(FolderRef("d", "content://x/tree/primary%3ADocuments", "Documents"))) != null)
        assertNull(nestedFolder("content://x/tree/primary%3ADocumentsMore", listOf(FolderRef("d", "content://x/tree/primary%3ADocuments", "Documents"))))
    }
}

class RunPoolTest {
    @Test fun runsEveryItemOnceWithAtMostTheLimitAtATime() {
        val running = AtomicInteger()
        val peak = AtomicInteger()
        val seen = Collections.synchronizedList(ArrayList<Int>())
        runPool(listOf(5, 1, 4, 2, 3, 0), 3, { Thread(it).start() }) { n, i ->
            peak.accumulateAndGet(running.incrementAndGet()) { a, b -> maxOf(a, b) }
            Thread.sleep(n * 20L)
            seen.add(i)
            running.decrementAndGet()
        }
        assertEquals(listOf(0, 1, 2, 3, 4, 5), seen.sorted())
        assertEquals(3, peak.get())
    }

    @Test fun doesNothingForNoItems() {
        var calls = 0
        runPool(emptyList<Int>(), 3, { Thread(it).start() }) { _, _ -> calls++ }
        assertEquals(0, calls)
    }
}

class LibraryImportOrderTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun keepsThePickedOrderEvenWhenLaterFilesFinishFirst() {
        val uris = listOf("c://1.epub", "c://2.epub", "c://3.epub", "c://4.epub")
        val files = FakeLibraryFiles(tmp.newFolder(), uris.associateWith { epubBytes() })
        val delays = mapOf("1.epub" to 30L, "2.epub" to 1L, "3.epub" to 15L, "4.epub" to 5L)
        val lib = Library(
            files,
            MemoryStorage(),
            { f, _ ->
                Thread.sleep(delays[f.name] ?: 0)
                info(f.name)
            },
            { 1000L },
            { Thread(it).start() },
        )
        val progress = Collections.synchronizedList(ArrayList<Int>())
        lib.add(uris.map { files.ref(it) }, null, { done, _, _ -> progress.add(done) })
        assertEquals(listOf("1.epub", "2.epub", "3.epub", "4.epub"), lib.books().map { it.title })
        assertEquals(listOf(0, 1, 2, 3, 4), progress)
    }
}

class ASecondCopyOfABookTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun saysWhichBooksJustAddedWereOnTheShelfAlreadyAsAnotherFile() {
        val files = FakeLibraryFiles(tmp.newFolder(), mapOf("c://a.epub" to epubBytes(), "c://b.epub" to epubBytes(), "c://c.epub" to epubBytes()))
        val titles = mapOf("a.epub" to "Dracula", "b.epub" to "Dracula", "c.epub" to "Emma")
        val lib = Library(files, MemoryStorage(), { f, _ -> info(titles[f.name] ?: f.name) })
        assertNull(lib.add(listOf(files.ref("c://a.epub")), null).copies)
        val report = lib.add(listOf(files.ref("c://b.epub"), files.ref("c://c.epub")), null)
        assertEquals(2, report.added)
        assertEquals(listOf("Dracula"), report.copies)
    }
}

class APdfWithoutARealTitleTest {
    @Test fun goesByItsFileNameWhenItsOwnTitleIsALetterUntitledOrAProgramsWord() {
        for (t in listOf("A", "", " . ", "Untitled", "Microsoft Word - report.doc", "Document1", "Slide 3")) assertTrue(t, junkPdfTitle(t))
        for (t in listOf("It", "Dune", "The Constitution")) assertFalse(t, junkPdfTitle(t))
        assertEquals("Contabilitate manual 2024", fileTitle("Contabilitate_manual_2024.pdf"))
        val record = parseBook(mapOf("id" to "x", "format" to "pdf", "title" to "A", "file" to mapOf("id" to "x", "uri" to "c://f/Manual_2024.pdf", "name" to "Manual_2024.pdf", "size" to 1, "mime" to "application/pdf", "modified" to 0)))
        assertEquals("Manual 2024", record!!.title)
        val epub = parseBook(mapOf("id" to "y", "format" to "epub", "title" to "V", "file" to mapOf("id" to "y", "uri" to "c://f/v.epub", "name" to "v.epub", "size" to 1, "mime" to "application/epub+zip", "modified" to 0)))
        assertEquals("V", epub!!.title)
    }

}
