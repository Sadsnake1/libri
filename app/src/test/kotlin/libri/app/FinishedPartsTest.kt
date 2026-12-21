package libri.app

import libri.app.screens.stats.FinishedParts
import libri.core.audio.Audiobooks
import libri.core.audio.audiobookFields
import libri.core.library.Library
import libri.core.model.AudioSource
import libri.core.model.AudioTrack
import libri.core.model.AudiobookRecord
import libri.core.model.Review
import libri.core.platform.FileRef
import libri.core.platform.Files
import libri.core.platform.FolderRef
import libri.core.platform.MemoryStorage
import libri.core.platform.Storage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.channels.FileChannel

/**
 * Finished books and audiobooks (screens/stats/FinishedParts) against the stores they are kept in: those taken off the
 * shelf listed with their reviews, only the kinds shown; marked unfinished only while on the shelf, their reviews kept;
 * and a review deleted or saved on its own kind of record, never the other's.
 */
class FinishedPartsTest {
    /** The phone's files: none of these changes reads or writes one. */
    private class NoFiles : Files {
        override fun pickFiles(multiple: Boolean, mimeTypes: List<String>, done: (List<FileRef>) -> Unit) { error("not asked") }
        override fun pickFolder(startAt: String?, done: (FolderRef?) -> Unit) { error("not asked") }
        override fun scan(folder: FolderRef, extensions: List<String>): List<FileRef> = error("not asked")
        override fun open(uri: String): FileChannel? = error("not asked")
        override fun canRead(uris: List<String>): BooleanArray = error("not asked")
        override fun forget(uri: String) { error("not asked") }
        override fun delete(uri: String): Boolean = error("not asked")
        override fun appFolder(kind: String): File = error("not asked")
        override fun saveAs(source: File, name: String, mime: String, done: (Boolean) -> Unit) { error("not asked") }
        override fun writeIntoFolder(folder: FolderRef, source: File, name: String, mime: String, sub: String): Boolean = error("not asked")
        override fun listIn(folder: FolderRef, sub: String, extensions: List<String>): List<FileRef> = error("not asked")
        override fun share(files: List<File>, mime: String) { error("not asked") }
    }

    private val storage = MemoryStorage()
    private val library = Library(NoFiles(), storage, { _, _ -> error("no book is read") })
    private val audiobooks = Audiobooks(NoFiles(), storage)

    private val review = Review(4.5, 1_765_670_400_000, "Kept me up past midnight.")

    /** A book on the shelf (or taken off it), marked finished, with a review. */
    private fun finishedBook(id: String, removed: Boolean = false) {
        val file = mapOf(
            "id" to id, "uri" to "content://books/$id.epub", "name" to "$id.epub", "size" to 100, "mime" to "application/epub+zip",
            "modified" to 1,
        )
        storage.put(
            Storage.BOOKS, id,
            mapOf(
                "id" to id, "file" to file, "format" to "epub", "title" to "Book $id", "author" to "Nobody", "language" to "en",
                "added" to 1, "progress" to 0.5, "chapter" to "", "hasCover" to false, "finished" to true,
                "finishedAt" to 1_765_670_400_000, "removed" to removed,
            ),
        )
        library.setReview(id, review)
    }

    /** An audiobook on the shelf (or taken off it), marked finished, with a review. */
    private fun finishedAudiobook(id: String, removed: Boolean = false) {
        val record = AudiobookRecord(
            id = id, title = "Audiobook $id", author = "Nobody", narrator = "No One",
            tracks = listOf(AudioTrack("content://audio/$id.m4b", "$id.m4b", "", 60_000)),
            marks = emptyList(), hasCover = false, added = 1, opened = null, progress = 0.5, source = AudioSource("file", null, null, null),
            finished = true, finishedAt = 1_765_670_400_000, removed = removed,
        )
        storage.put(Storage.AUDIOBOOKS, id, audiobookFields(record))
        audiobooks.setReview(id, review)
    }

    private fun shown(books: Boolean = true, audio: Boolean = true) = FinishedParts.load(library, audiobooks, books, audio)

    @Test fun everyFinishedOneIsListedThoseTakenOffTheShelfToo() {
        finishedBook("b1")
        finishedBook("b2", removed = true)
        finishedAudiobook("a1")
        // Read halfway, not finished: not listed.
        storage.put(Storage.BOOKS, "b3", (storage.get(Storage.BOOKS, "b1") as Map<*, *>) + mapOf("id" to "b3", "finished" to false))
        val items = shown()
        assertEquals(setOf("book:b1", "book:b2", "audio:a1"), items.map { it.key }.toSet())
        assertEquals(setOf("book:b2"), items.filter { it.gone }.map { it.key }.toSet())
    }

    @Test fun onlyTheKindsShownAreListed() {
        finishedBook("b1")
        finishedAudiobook("a1")
        assertEquals(listOf("book:b1"), shown(audio = false).map { it.key })
        assertEquals(listOf("audio:a1"), shown(books = false).map { it.key })
        assertTrue(shown(books = false, audio = false).isEmpty())
    }

    @Test fun unfinishingPutsThoseOnTheShelfBackWithTheirReviewsAndLeavesThoseTakenOff() {
        finishedBook("b1")
        finishedBook("b2", removed = true)
        finishedAudiobook("a1")
        finishedAudiobook("a2", removed = true)
        assertEquals(2, FinishedParts.unfinish(library, audiobooks, shown()))
        assertFalse(library.book("b1")!!.finished)
        assertFalse(audiobooks.get("a1")!!.finished)
        assertEquals(review.line, library.book("b1")!!.review!!.line)
        assertEquals(review.line, audiobooks.get("a1")!!.review!!.line)
        // Those taken off stay finished, and in Reviews.
        assertTrue(library.book("b2")!!.finished)
        assertTrue(audiobooks.get("a2")!!.finished)
        assertEquals(setOf("book:b2", "audio:a2"), shown().map { it.key }.toSet())
    }

    @Test fun unfinishingOnlyThoseTakenOffMarksNone() {
        finishedBook("b2", removed = true)
        assertEquals(0, FinishedParts.unfinish(library, audiobooks, shown()))
        assertTrue(library.book("b2")!!.finished)
    }

    @Test fun deletingAReviewTakesItFromItsOwnKindOnlyEvenUnderTheSameId() {
        finishedBook("x1")
        finishedAudiobook("x1")
        FinishedParts.deleteReviews(library, audiobooks, shown().filter { it.key == "book:x1" })
        assertNull(library.book("x1")!!.review)
        assertFalse(library.book("x1")!!.finished)
        assertEquals(review.line, audiobooks.get("x1")!!.review!!.line)
        assertTrue(audiobooks.get("x1")!!.finished)
        FinishedParts.deleteReviews(library, audiobooks, shown())
        assertNull(audiobooks.get("x1")!!.review)
        assertTrue(shown().isEmpty())
    }

    @Test fun deletingTheReviewOfOneTakenOffTheShelfTakesItOutOfReviews() {
        finishedBook("b2", removed = true)
        FinishedParts.deleteReviews(library, audiobooks, shown())
        assertNull(library.book("b2")!!.review)
        assertTrue(shown().isEmpty())
    }

    @Test fun aReviewIsSavedOnItsOwnKindAndNullTakesItAway() {
        finishedBook("x1")
        finishedAudiobook("x1")
        val audioItem = shown().single { it.key == "audio:x1" }
        FinishedParts.saveReview(library, audiobooks, audioItem, Review(2.0, 1_765_670_400_000, "Too slow for me."))
        assertEquals("Too slow for me.", audiobooks.get("x1")!!.review!!.line)
        assertEquals(review.line, library.book("x1")!!.review!!.line)
        FinishedParts.saveReview(library, audiobooks, audioItem, null)
        assertNull(audiobooks.get("x1")!!.review)
        assertEquals(review.line, library.book("x1")!!.review!!.line)
    }

    /** Reviews' Remove review, unlike its Delete: the books stay, finished and unrated, those off the shelf too. */
    @Test fun aRemovedReviewLeavesItsBookInReviewsUnrated() {
        finishedBook("b1")
        finishedBook("b2", removed = true)
        assertTrue(shown().all(FinishedParts::reviewed))
        for (item in shown()) FinishedParts.saveReview(library, audiobooks, item, null)
        assertEquals(setOf("book:b1", "book:b2"), shown().map { it.key }.toSet())
        assertTrue(shown().none(FinishedParts::reviewed))
        assertTrue(library.book("b1")!!.finished)
    }
}
