package libri.core

import libri.core.library.SHELF_SORT_LABELS
import libri.core.library.SHELF_SORT_MENU
import libri.core.library.ShelfDiffers
import libri.core.library.SortChoice
import libri.core.library.Sortable
import libri.core.library.authorNames
import libri.core.library.countAuthors
import libri.core.library.doneProgress
import libri.core.library.indexLetter
import libri.core.library.isFinished
import libri.core.library.itemBytes
import libri.core.library.parseShelfSort
import libri.core.library.shelfDiffers
import libri.core.library.shelfSortLabel
import libri.core.library.shelfState
import libri.core.library.sizeLabel
import libri.core.library.sortShelf
import libri.core.library.sortWords
import libri.core.library.sortable
import libri.core.library.tapSort
import libri.core.library.toContinue
import libri.core.model.AudioSource
import libri.core.model.AudiobookRecord
import libri.core.model.BookRecord
import libri.core.platform.FileRef
import libri.core.platform.FolderRef
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The sort.ts cases of test/home.test.ts and test/sort-filter.test.ts, but for the index rail's letters and the author
 * and status headings, which this app does not have. Left out, as they are other modules': the shelf view and bookSort
 * in settings (settings.ts), Reviews' sorts (finished.ts) and the sheet's UI.
 */
class SortTest {
    private data class Item(
        val id: String = "",
        override val title: String = "",
        override val author: String = "",
        override val added: Long = 0,
        override val opened: Long? = null,
        override val progress: Double = 0.0,
        override val finished: Boolean = false,
        override val bytes: Long? = null,
    ) : Sortable

    private fun <T : Sortable> sorted(items: List<T>, by: String): List<T> = sortShelf(items, by) { it }

    // describe('toContinue')

    private fun book(id: String, opened: Long?, progress: Double) = Item(id = id, opened = opened, progress = progress)

    @Test fun picksTheBookOpenedLastAFinishedOneOpenedAgainToo() {
        val books = listOf(book("a", 10, 0.2), book("b", 30, 0.999), book("c", 20, 0.5), book("d", null, 0.0))
        assertEquals("b", toContinue(books) { it.opened }?.id)
        assertEquals("c", toContinue(listOf(book("a", 10, 0.2), book("c", 20, 0.5))) { it.opened }?.id)
    }

    @Test fun hasNothingToContinueWhenNoBookWasOpened() {
        assertNull(toContinue(listOf(book("a", null, 0.0))) { it.opened })
        assertEquals("a", toContinue(listOf(book("a", 5, 1.0))) { it.opened }?.id)
        assertNull(toContinue(emptyList<Item>()) { it.opened })
    }

    @Test fun takesABookMarkedFinishedByHandAsFinishedWhereverItsPlaceIs() {
        val marked = book("a", 30, 0.4).copy(finished = true)
        assertEquals(1.0, doneProgress(marked), 0.0)
        assertTrue(isFinished(marked))
        assertFalse(isFinished(book("b", 30, 0.4)))
        assertTrue(isFinished(book("c", 30, 0.996)))
        assertEquals("a", toContinue(listOf(marked, book("b", 20, 0.4))) { it.opened }?.id)
        val items = listOf(marked.copy(title = "A"), book("b", 20, 0.8).copy(title = "B"))
        assertEquals(listOf("a", "b"), sorted(items, "progress").map { it.id })
    }

    // describe('the index rail, author headings, Status'): the filing letter and the author sort

    private fun b(title: String, author: String, added: Long, opened: Long?, progress: Double) =
        Item(title = title, author = author, added = added, opened = opened, progress = progress)

    @Test fun filesATitleUnderItsFirstLetterWithoutItsMarksHashForDigitsAndOtherAlphabets() {
        assertEquals("T", indexLetter("The Shape of the Sea"))
        assertEquals("S", indexLetter("ștefan cel Mare"))
        assertEquals("E", indexLetter("\"Émile\""))
        assertEquals("L", indexLetter("Łódź stories"))
        assertEquals("A", indexLetter("Ælfric"))
        assertEquals("#", indexLetter("1984"))
        assertEquals("#", indexLetter("Ἰλιάς"))
        assertEquals("#", indexLetter(""))
    }

    @Test fun sortsByTitleWithTheHashTitlesAfterZ() {
        val shelf = listOf(b("1984", "", 1, null, 0.0), b("Zorba", "", 2, null, 0.0), b("Ἰλιάς", "", 3, null, 0.0), b("Anna Karenina", "", 4, null, 0.0))
        assertEquals(listOf("Anna Karenina", "Zorba", "1984", "Ἰλιάς"), sorted(shelf, "title").map { it.title })
    }

    @Test fun filesAuthorsUnderHashAfterZBooksWithoutOneLast() {
        val shelf = listOf(b("Ilias", "Ὅμηρος", 1, null, 0.0), b("Untitled", "", 2, null, 0.0), b("Emma", "Jane Austen", 3, null, 0.0), b("Dracula", "Bram Stoker", 4, null, 0.0))
        assertEquals(listOf("Bram Stoker", "Jane Austen", "Ὅμηρος", ""), sorted(shelf, "author").map { it.author })
    }

    @Test fun countsTheAuthorsOnAShelf() {
        val shelf = listOf(b("A", "Anne Lamott", 1, null, 0.0), b("B", "anne lamott", 2, null, 0.0), b("C", "Neil Gaiman and Terry Pratchett", 3, null, 0.0), b("D", "", 4, null, 0.0))
        assertEquals(3, countAuthors(shelf) { it.author })
    }

    @Test fun sortsByFileSizeTheBiggestFirstAndUnknownSizesLastAndSaysEachSize() {
        // The old test's shapes as records: a book's file, an audiobook of a folder, an audiobook of one file.
        fun fileRef(name: String, size: Long) = FileRef(id = name, uri = "content://$name", name = name, size = size, mime = "", modified = 0)
        fun bookOf(title: String, size: Long) = BookRecord(
            id = title, file = fileRef("$title.epub", size), format = "epub", title = title, author = "", language = "",
            added = 1, opened = null, progress = 0.0, chapter = "", folderId = null, hasCover = false,
        )
        fun audiobookOf(title: String, source: AudioSource) = AudiobookRecord(
            id = title, title = title, author = "", narrator = "", tracks = emptyList(), marks = emptyList(), hasCover = false,
            added = 1, opened = null, progress = 0.0, source = source,
        )
        val folder = audiobookOf("Folder book", AudioSource("folder", null, FolderRef("d", "content://d", "Audio"), "Folder book"))
        val one = audiobookOf("One file", AudioSource("file", fileRef("one.m4b", 5_000_000), null, null))
        val shelf = listOf(bookOf("Small", 800_000), folder, bookOf("Big", 2_400_000_000), one)
        val ordered = sortShelf(shelf, "size") { if (it is BookRecord) sortable(it) else sortable(it as AudiobookRecord) }
        assertEquals(listOf("Big", "One file", "Small", "Folder book"), ordered.map { if (it is BookRecord) it.title else (it as AudiobookRecord).title })
        assertNull(itemBytes(folder))
        assertEquals(listOf("800 KB", "5.0 MB", "240 MB", "2.4 GB"), listOf(sizeLabel(800_000), sizeLabel(5_000_000), sizeLabel(240_000_000), sizeLabel(2_400_000_000)))
        // A list of one kind of record takes sortable as it is.
        assertEquals(listOf("Big", "Small"), sortShelf(listOf(bookOf("Small", 800_000), bookOf("Big", 2_400_000_000)), "size", ::sortable).map { it.title })
    }

    // describe('the shelf: filters, the sort menu, what is remembered')

    @Test fun sortsEachBookIntoFinishedNotStartedOrReading() {
        assertEquals("finished", shelfState(Item(progress = 1.0, opened = 5)))
        assertEquals("finished", shelfState(Item(progress = 0.2, opened = 5, finished = true)))
        assertEquals("not", shelfState(Item(progress = 0.0, opened = null)))
        // Opened and left at the start counts as being read (its cover says 0%, not NEW).
        assertEquals("reading", shelfState(Item(progress = 0.0, opened = 5)))
        assertEquals("reading", shelfState(Item(progress = 0.4, opened = 5)))
    }

    @Test fun offersSixSortOrdersSimplerAndReadsTheTwoThatWentAsTheNearestKept() {
        assertEquals(listOf("recent", "added", "title", "author", "progress", "size"), SHELF_SORT_MENU)
        assertEquals(listOf("Read", "Date", "Title", "Author", "Progress", "File size"), SHELF_SORT_MENU.map { SHELF_SORT_LABELS[it] })
        assertEquals("progress", parseShelfSort("status", "recent"))
        assertEquals("recent", parseShelfSort("unread", "title"))
        assertEquals("Played", shelfSortLabel("recent", true))
        assertEquals("Title", shelfSortLabel("title", true))
    }

    @Test fun readsAnAuthorFieldAsItsPeople() {
        assertEquals(listOf("Anne Lamott"), authorNames("Lamott, Anne"))
        assertEquals(listOf("Ursula K. Le Guin", "Ruth Robbins"), authorNames("Ursula K. Le Guin and Ruth Robbins"))
        assertEquals(listOf("Neil Gaiman", "Terry Pratchett"), authorNames("Neil Gaiman & Terry Pratchett"))
        assertEquals(listOf("J. R. R. Tolkien"), authorNames("Tolkien, J. R. R."))
        assertEquals(listOf("Homer"), authorNames("  Homer "))
        assertEquals(emptyList<String>(), authorNames(""))
    }

    // test/sort-filter.test.ts, describe('the shelf\'s sorts: no collections, no series')

    @Test fun leaveOutSeriesAndCollectionAndReadAShelfSavedWithOneAsRecentlyReadItsUsualWayRound() {
        assertFalse(SHELF_SORT_MENU.contains("series"))
        assertFalse(SHELF_SORT_MENU.contains("collection"))
        assertEquals("recent", parseShelfSort("series", "title"))
        assertEquals("recent", parseShelfSort("collection", "title"))
        // Its two parseSettings lines (bookSort, bookSortReverse) are settings.ts's.
    }

    @Test fun turnRoundAtASecondTapAndStartTheirUsualWayRoundAtAFirst() {
        assertEquals(SortChoice("title", true), tapSort(SortChoice("title", false), "title"))
        assertEquals(SortChoice("title", false), tapSort(SortChoice("title", true), "title"))
        assertEquals(SortChoice("author", false), tapSort(SortChoice("title", true), "author"))
    }

    @Test fun differFromTheUsualWhenNotRecentlyReadOrTurnedRoundOrFilteredTheViewNeverDoes() {
        assertEquals(ShelfDiffers(sort = false, filter = false), shelfDiffers("recent", false, "all"))
        assertEquals(ShelfDiffers(sort = true, filter = false), shelfDiffers("recent", true, "all"))
        assertEquals(ShelfDiffers(sort = true, filter = true), shelfDiffers("title", false, "reading"))
    }

    @Test fun sayTheWayTheyRunInWordsThatFitThem() {
        val both = listOf(false, true)
        assertEquals(listOf("Title, A to Z", "Title, Z to A"), both.map { sortWords("title", it, false) })
        assertEquals(listOf("Author, A to Z", "Author, Z to A"), both.map { sortWords("author", it, false) })
        assertEquals(listOf("Read, newest first", "Read, oldest first"), both.map { sortWords("recent", it, false) })
        assertEquals("Played, oldest first", sortWords("recent", true, true))
        assertEquals(listOf("Date, newest first", "Date, oldest first"), both.map { sortWords("added", it, false) })
        assertEquals(listOf("Progress, most first", "Progress, least first"), both.map { sortWords("progress", it, false) })
        assertEquals(listOf("File size, largest first", "File size, smallest first"), both.map { sortWords("size", it, false) })
    }
}
