package libri.core

import libri.core.audio.Audiobooks
import libri.core.audio.Chapter
import libri.core.audio.FolderGroup
import libri.core.audio.NearPictures
import libri.core.audio.ReadsFiles
import libri.core.audio.authorFromDir
import libri.core.audio.bookDirOf
import libri.core.audio.chapterEnd
import libri.core.audio.chapterLine
import libri.core.audio.chapterSeconds
import libri.core.audio.chaptersOf
import libri.core.audio.currentChapter
import libri.core.audio.formatTime
import libri.core.audio.isPlainChapterTitle
import libri.core.audio.loadAudiobook
import libri.core.audio.needsAlbums
import libri.core.audio.planAudioFolder
import libri.core.audio.progressAt
import libri.core.audio.titleOnce
import libri.core.model.AudioMark
import libri.core.model.AudiobookRecord
import libri.core.model.AudioTrack
import libri.core.model.Review
import libri.core.platform.Audio
import libri.core.platform.FileRef
import libri.core.platform.Files
import libri.core.platform.FolderRef
import libri.core.platform.HeardTime
import libri.core.platform.MemoryStorage
import libri.core.platform.OpenRequest
import libri.core.platform.PlayerState
import libri.core.platform.SavedPosition
import libri.core.platform.Storage
import libri.core.util.Hash
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.channels.FileChannel

/** test/audiobooks.test.ts: chapters and progress, the Audiobooks store, folder plans and the chapter line. */
class AudiobooksTest {
    private fun track(title: String, durationMs: Long = -1) = AudioTrack("c://$title", "$title.mp3", title, durationMs)

    /** Files whose folders list URIs; every file is ten bytes of nothing and can be read. */
    private class FakeFiles(val entries: MutableMap<String, List<String>>, val refOf: (String) -> FileRef = ::plainRef) : Files {
        val root: File = java.nio.file.Files.createTempDirectory("audiobooks").toFile()
        override fun pickFiles(multiple: Boolean, mimeTypes: List<String>, done: (List<FileRef>) -> Unit) = done(emptyList())
        override fun pickFolder(startAt: String?, done: (FolderRef?) -> Unit) = done(null)
        override fun scan(folder: FolderRef, extensions: List<String>): List<FileRef> = (entries[folder.uri] ?: emptyList()).map(refOf)
        override fun open(uri: String): FileChannel = BytesChannel(ByteArray(10), ArrayList())
        override fun canRead(uris: List<String>): BooleanArray = BooleanArray(uris.size) { true }
        override fun forget(uri: String) {}
        override fun delete(uri: String): Boolean = true
        override fun appFolder(kind: String): File = File(root, kind).also { it.mkdirs() }
        override fun saveAs(source: File, name: String, mime: String, done: (Boolean) -> Unit) = done(false)
        override fun writeIntoFolder(folder: FolderRef, source: File, name: String, mime: String, sub: String): Boolean = false
        override fun listIn(folder: FolderRef, sub: String, extensions: List<String>): List<FileRef> = emptyList()
        override fun share(files: List<File>, mime: String) {}

        companion object {
            fun plainRef(uri: String): FileRef {
                val name = uri.substringAfterLast('/')
                return FileRef(Hash.of(uri), uri, name, 10, "", 0, name)
            }
        }
    }

    // describe('an audiobook title naming its series again')

    @Test fun isShownOnceTheRound3BoardAndAnyOtherTitleAsItIs() {
        assertEquals("The Hollows", titleOnce("The Hollows: The Hollows, Book 1"))
        assertEquals("The Hollows", titleOnce("The Hollows (The Hollows #1)"))
        assertEquals("The Hollows", titleOnce("The Hollows - The Hollows, Volume 2"))
        assertEquals("Leviathan Wakes: The Expanse, Book 1", titleOnce("Leviathan Wakes: The Expanse, Book 1"))
        assertEquals("Dune", titleOnce("Dune"))
        assertEquals("Fire & Blood: Fire and Blood", titleOnce("Fire & Blood: Fire and Blood"))
    }

    // describe('audiobook chapters and progress')

    @Test fun usesChapterMarksForOneFileAndOneChapterPerFileOtherwise() {
        val single = chaptersOf(listOf(track("book")), listOf(AudioMark("One", 0), AudioMark("Two", 60000)))
        assertEquals(listOf(Chapter("One", 0, 0), Chapter("Two", 0, 60000)), single)
        val folder = chaptersOf(listOf(track("a"), track("b")), emptyList())
        assertEquals(listOf("a" to 0, "b" to 1), folder.map { it.title to it.index })
    }

    @Test fun findsTheCurrentChapterAndWhereItEnds() {
        val marks = chaptersOf(listOf(track("book")), listOf(AudioMark("A", 0), AudioMark("B", 60000), AudioMark("C", 120000)))
        assertEquals(0, currentChapter(marks, 0, 0))
        assertEquals(0, currentChapter(marks, 0, 59000))
        assertEquals(1, currentChapter(marks, 0, 60000))
        assertEquals(2, currentChapter(marks, 0, 500000))
        assertEquals(120000L, chapterEnd(marks, 1, 300000))
        assertEquals(300000L, chapterEnd(marks, 2, 300000))
        val files = chaptersOf(listOf(track("a"), track("b"), track("c")), emptyList())
        assertEquals(2, currentChapter(files, 2, 10))
    }

    /**
     * The seconds each chapter lasts, for laying a book's sections against them: a single file's marks, each to the next
     * and the last to the file's end, with the sound before the first mark a piece of its own; several files, each
     * file's length; nothing while a file's length is not known.
     */
    @Test fun givesTheSecondsEachChapterLasts() {
        val marks = listOf(AudioMark("A", 0), AudioMark("B", 60000), AudioMark("C", 150500))
        assertEquals(listOf(60.0, 90.5, 149.5), chapterSeconds(listOf(track("book", 300000)), marks))
        val late = listOf(AudioMark("A", 5000), AudioMark("B", 60000))
        assertEquals("the sound before the first mark counted", listOf(5.0, 55.0, 240.0), chapterSeconds(listOf(track("book", 300000)), late))
        assertEquals("one file with no marks: one piece", listOf(300.0), chapterSeconds(listOf(track("book", 300000)), emptyList()))
        val files = listOf(track("a", 1200000), track("b", 1200000), track("c", 431250))
        assertEquals("several files: each file's length, its marks not looked at", listOf(1200.0, 1200.0, 431.25), chapterSeconds(files, marks))
        assertEquals("a length not known", emptyList<Double>(), chapterSeconds(listOf(track("a", 1200000), track("b")), emptyList()))
        assertEquals("a mark past the file's end lasts nothing", listOf(60.0, 240.0, 0.0),
            chapterSeconds(listOf(track("book", 300000)), listOf(AudioMark("A", 0), AudioMark("B", 60000), AudioMark("C", 400000))))
    }

    @Test fun computesProgressFromKnownLengthsOrByFilesWhenLengthsAreUnknown() {
        assertEquals(250.0 / 400, progressAt(listOf(track("a", 100), track("b", 300)), 1, 150), 1e-9)
        assertEquals(0.5, progressAt(listOf(track("a"), track("b"), track("c"), track("d")), 2, 0), 0.0)
        assertEquals(0.25, progressAt(listOf(track("a", 1000), track("b")), 0, 500), 1e-9)
    }

    @Test fun formatsTimes() {
        assertEquals("0:00", formatTime(0))
        assertEquals("1:05", formatTime(65_000))
        assertEquals("1:02:05", formatTime(3_725_000))
        assertEquals("0:00", formatTime(-5))
    }

    // describe('Audiobooks')

    @Test fun addsAFolderOfMp3sInNaturalOrderWithTitlesFromFileNames() {
        val folder = FolderRef("f", "tree://book", "My Audiobook")
        val books = Audiobooks(FakeFiles(mutableMapOf("tree://book" to listOf("c://10 - Ten.mp3", "c://2 - Two.mp3", "c://1 - One.mp3"))), MemoryStorage())
        val record = books.addFolder(folder).first()
        assertEquals("My Audiobook", record.title)
        assertEquals(listOf("One", "Two", "Ten"), record.tracks.map { it.title })
        assertEquals(1, books.list().size)
    }

    @Test fun keepsAFolderWithNoAudioYetAndKeepsBookmarksPerAudiobook() {
        // An empty folder can be added to Listen too. Kept with nothing in it, looked in with the others, its
        // audiobooks come in when they are put there; let go of, it is looked in no more.
        val storage = MemoryStorage()
        val entries = mutableMapOf("tree://empty" to emptyList<String>())
        val books = Audiobooks(FakeFiles(entries), storage)
        assertEquals(emptyList<AudiobookRecord>(), books.addFolder(FolderRef("e", "tree://empty", "Empty")))
        assertEquals(listOf("Empty"), books.keptFolders().map { it.name })
        assertEquals(0, books.refreshFolders().fresh.size)
        entries["tree://empty"] = listOf("c://Dune.m4b")
        assertEquals(1, books.addPlanned(books.refreshFolders().fresh).size)
        assertEquals(listOf("Dune"), books.list().map { it.title })
        books.removeFolder("tree://empty")
        assertEquals(emptyList<FolderRef>(), books.keptFolders())
        assertEquals(emptyList<AudiobookRecord>(), books.list())
        // Kept in the library's store, so it is still there when the app starts again.
        assertEquals(emptyList<FolderRef>(), Audiobooks(FakeFiles(entries), storage).keptFolders())
        Audiobooks(FakeFiles(entries), storage).addFolder(FolderRef("o", "tree://other", "Other"))
        assertEquals(listOf("Other"), Audiobooks(FakeFiles(entries), storage).keptFolders().map { it.name })
        books.addBookmark("book1", 0, 5000, "One")
        books.addBookmark("book1", 0, 1000, "One")
        books.addBookmark("book2", 1, 0, "Two")
        assertEquals(listOf(1000L, 5000L), books.bookmarks("book1").map { it.positionMs })
    }

    @Test fun dropsAudiobooksWhoseFilesAreGoneAndPicksUpNewOnes() {
        val entries = mutableMapOf("tree://shelf" to listOf("c://Dune/1.mp3", "c://Dune/2.mp3", "c://Myths of Old.m4b"))
        val books = Audiobooks(FakeFiles(entries), MemoryStorage())
        books.addFolder(FolderRef("s", "tree://shelf", "Shelf"))
        fun files() = books.list().map { b -> b.tracks.joinToString(" ") { it.uri } }.sorted()
        assertEquals(listOf("c://Dune/1.mp3 c://Dune/2.mp3", "c://Myths of Old.m4b"), files())
        entries["tree://shelf"] = listOf("c://Dune/1.mp3", "c://Dune/2.mp3", "c://Hobbit.m4b")
        books.refreshFolders().let { assertEquals(1, it.removed); assertEquals(1, books.addPlanned(it.fresh).size) }
        assertEquals(listOf("c://Dune/1.mp3 c://Dune/2.mp3", "c://Hobbit.m4b"), files())
        // With the other book gone the rest is the whole folder: it stays the one audiobook it was.
        entries["tree://shelf"] = listOf("c://Dune/1.mp3", "c://Dune/2.mp3")
        books.refreshFolders().let { assertEquals(0, it.fresh.size); assertEquals(1, it.removed) }
        assertEquals(listOf("c://Dune/1.mp3 c://Dune/2.mp3"), files())
    }

    /** The review's M: a serial's new parts, and one put between two it had. */
    @Test fun aFoldersNewFilesJoinItsAudiobookAndItsPlacesStayOnTheirFiles() {
        val entries = mutableMapOf("tree://shelf" to listOf("c://Serial/01.mp3", "c://Serial/03.mp3", "c://Alone.m4b"))
        val books = Audiobooks(FakeFiles(entries), MemoryStorage())
        val folder = FolderRef("s", "tree://shelf", "Shelf")
        val id = books.addFolder(folder).first { it.tracks.size == 2 }.id
        books.saveProgress(id, 1, 7000, 60_000)
        books.addBookmark(id, 0, 500, "One"); books.addBookmark(id, 1, 5000, "Three")
        val told = ArrayList<String>()
        books.onGrown = { book, moved -> told += "$book ${moved(0)} ${moved(1)}" }
        entries["tree://shelf"] = listOf("c://Serial/01.mp3", "c://Serial/02.mp3", "c://Serial/03.mp3", "c://Serial/04.mp3", "c://Alone.m4b")
        books.held = { it == id }
        assertEquals("the player has it: later", 0, books.refreshFolders().fresh.size)
        assertEquals(2, books.get(id)!!.tracks.size)
        books.held = { false }
        assertEquals(0, books.refreshFolders().fresh.size)
        val grown = books.get(id)!!
        assertEquals(listOf("01.mp3", "02.mp3", "03.mp3", "04.mp3"), grown.tracks.map { it.name })
        assertEquals("a length learned stays", 60_000L, grown.tracks[2].durationMs)
        assertEquals(2 to 7000L, grown.resumeIndex to grown.resumePositionMs)
        assertEquals(listOf(0 to 500L, 2 to 5000L), books.bookmarks(id).map { it.index to it.positionMs })
        assertEquals(listOf("$id 0 2"), told)
        books.refreshFolders()
        assertEquals("told once", 1, told.size)
        // Added again by hand, as a rescan does.
        entries["tree://shelf"] = entries.getValue("tree://shelf") + "c://Serial/05.mp3"
        assertEquals(listOf(1, 5), books.addFolder(folder).map { it.tracks.size }.sorted())
        // One gone and one come: not known which is which, so it is left as it is.
        entries["tree://shelf"] = listOf("c://Serial/01.mp3", "c://Serial/02b.mp3", "c://Serial/03.mp3", "c://Serial/04.mp3", "c://Serial/05.mp3", "c://Serial/06.mp3")
        books.refreshFolders()
        assertEquals(5, books.get(id)!!.tracks.size)
    }

    @Test fun leavesAudiobooksAloneWhenTheirFolderComesBackEmptyAndKeepsAMissingOneForItsReturn() {
        val entries = mutableMapOf("tree://shelf" to listOf("c://Dune/1.mp3", "c://Dune/2.mp3", "c://Myths of Old.m4b"))
        val books = Audiobooks(FakeFiles(entries), MemoryStorage())
        books.addFolder(FolderRef("s", "tree://shelf", "Shelf"))
        entries["tree://shelf"] = emptyList()
        books.refreshFolders().let { assertEquals(0, it.fresh.size); assertEquals(0, it.removed) }
        assertEquals(2, books.list().size)
        entries["tree://shelf"] = listOf("c://Dune/1.mp3", "c://Dune/2.mp3")
        books.refreshFolders()
        assertEquals(1, books.list().size)
        entries["tree://shelf"] = listOf("c://Dune/1.mp3", "c://Dune/2.mp3", "c://Myths of Old.m4b")
        books.refreshFolders()
        assertEquals(2, books.list().size)
    }

    @Test fun keepsOneOfAnAudiobookAddedTwiceTheOneOpenedLast() {
        val storage = MemoryStorage()
        val books = Audiobooks(FakeFiles(mutableMapOf("tree://b" to listOf("c://1.mp3", "c://2.mp3"))), storage)
        val first = books.addFolder(FolderRef("b", "tree://b", "B")).first()
        @Suppress("UNCHECKED_CAST")
        val twin = LinkedHashMap(storage.get(Storage.AUDIOBOOKS, first.id) as Map<String, Any?>).apply { put("id", "twin"); put("opened", 7) }
        storage.put(Storage.AUDIOBOOKS, "twin", twin)
        books.refreshFolders().let { assertEquals(0, it.fresh.size); assertEquals(1, it.removed) }
        assertEquals(listOf("twin"), books.list().map { it.id })
    }

    @Test fun anOldFolderIsNotTakenApartWhenTheNewOnesCannotBeKept() {
        val inner = MemoryStorage()
        var full = false
        val storage = object : Storage by inner {
            override fun put(store: String, key: String, value: Any?) { if (full && key != "old") throw IOException("full"); inner.put(store, key, value) }
        }
        val names = listOf("The Hollows.m4b", "Myths of Old.m4b")
        val books = Audiobooks(FakeFiles(mutableMapOf("tree://audiobooks" to names)) { ref(it) }, storage, { 7L })
        inner.put(Storage.AUDIOBOOKS, "old", linkedMapOf(
            "id" to "old", "title" to "Audiobooks", "added" to 1, "opened" to 5, "progress" to 0.1,
            "tracks" to names.map { linkedMapOf("uri" to "c://$it", "name" to it, "title" to it, "durationMs" to -1) },
            "source" to linkedMapOf("kind" to "folder", "folder" to linkedMapOf("id" to "f", "uri" to "tree://audiobooks", "name" to "Audiobooks")),
        ))
        full = true
        runCatching { books.splitOldFolders { null } }
        assertEquals("the storage full, the old one stays", "Audiobooks", books.get("old")?.title)
        full = false
        assertEquals(1, books.splitOldFolders { null })
        assertEquals(listOf("Myths of Old", "The Hollows"), books.list().map { it.title }.sorted())
    }

    @Test fun ofTwoRecordsOfTheSameFilesTheOneOnTheShelfStaysWithBothsBookmarks() {
        val storage = MemoryStorage()
        val names = listOf("a/01.mp3", "a/02.mp3")
        val books = Audiobooks(FakeFiles(mutableMapOf("tree://t" to names)) { ref(it) }, storage, { 7L })
        fun record(id: String, vararg more: Pair<String, Any?>) = storage.put(Storage.AUDIOBOOKS, id, linkedMapOf(
            "id" to id, "title" to id, "added" to 1, "progress" to 0.1, "planned" to true,
            "tracks" to names.map { linkedMapOf("uri" to "c://$it", "name" to it, "title" to it, "durationMs" to -1) },
            "source" to linkedMapOf("kind" to "folder", "folder" to linkedMapOf("id" to "f", "uri" to "tree://t", "name" to "t")),
        ) + more)
        // Taken off the shelf after it was heard, then its folder's files added again under another id.
        record("before", "opened" to 9, "removed" to true)
        record("now")
        books.addBookmark("before", 1, 5_000L, "Two")
        books.refreshFolders()
        assertEquals(listOf("now"), books.list().map { it.id })
        assertEquals(listOf(1 to 5_000L), books.bookmarks("now").map { it.index to it.positionMs })
    }

    @Test fun aFolderOfManyAudiobooksIsLookedThroughForPicturesOnce() {
        var scans = 0
        val files = object : Files by FakeFiles(HashMap()) {
            override fun scan(folder: FolderRef, extensions: List<String>): List<FileRef> { scans++; return (1..100).map { ref("b$it/cover.jpg") } + ref("b1/other.jpg") }
        }
        var time = 0L
        val pictures = NearPictures(files) { time }
        val folder = FolderRef("f", "tree://t", "t")
        for (i in 1..100) assertEquals(10, pictures.of(folder, "b$i")?.size)
        assertNull(pictures.of(folder, "none"))
        assertEquals(1, scans)
        time = 60_000
        pictures.of(folder, "b1")
        assertEquals("looked for again later", 2, scans)
    }

    @Test fun savesProgressAndLearnedFileLengths() {
        val books = Audiobooks(FakeFiles(mutableMapOf("tree://b" to listOf("c://1.mp3", "c://2.mp3"))), MemoryStorage(), { 42L })
        val record = books.addFolder(FolderRef("b", "tree://b", "B")).first()
        books.saveProgress(record.id, 1, 30000, 60000)
        val after = books.get(record.id)!!
        assertEquals(60000L, after.tracks[1].durationMs)
        assertEquals(0.75, after.progress, 1e-9)
        assertEquals(42L, after.opened)
        // The file and the time in the record, which backups carry.
        assertEquals(1, after.resumeIndex)
        assertEquals(30000L, after.resumePositionMs)
    }

    // A file's length is part of what a pair was matched with (Pairs.audioKey): the player's own reading of it, a
    // millisecond off, must not change it and ask for Match again.
    @Test fun keepsAKnownFileLengthUnlessThePlayerSaysMoreThanASecondOff() {
        val books = Audiobooks(FakeFiles(mutableMapOf("tree://b" to listOf("c://1.mp3", "c://2.mp3"))), MemoryStorage(), { 42L })
        val id = books.addFolder(FolderRef("b", "tree://b", "B")).first().id
        fun length() = books.get(id)!!.tracks[0].durationMs
        books.saveProgress(id, 0, 1000, 600_000)
        assertEquals("a length not known yet is taken", 600_000L, length())
        books.saveProgress(id, 0, 2000, 600_001)
        assertEquals(600_000L, length())
        books.saveProgress(id, 0, 3000, 599_200)
        assertEquals(600_000L, length())
        books.saveProgress(id, 0, 4000, 620_000)
        assertEquals("more than a second off: the player's", 620_000L, length())
    }

    // What a later version adds to an audiobook's record is kept through every change.
    @Test fun keepsTheFieldsOfAnAudiobookItDoesNotKnowThroughEveryChange() {
        val storage = MemoryStorage()
        val books = Audiobooks(FakeFiles(mutableMapOf("tree://b" to listOf("c://1.mp3", "c://2.mp3"))), storage, { 42L })
        val id = books.addFolder(FolderRef("b", "tree://b", "B")).first().id
        storage.put("audiobooks", id, (storage.get("audiobooks", id) as Map<*, *>).entries.associate { it.key.toString() to it.value } + mapOf("chaptersFrom" to "tags"))
        books.saveProgress(id, 1, 30000, 60000)
        books.setFinished(id, true)
        assertEquals("tags", (storage.get("audiobooks", id) as Map<*, *>)["chaptersFrom"])
    }

    @Test fun keepsTheSpeedWithTheRecordThroughEveryOtherChange() {
        val books = Audiobooks(FakeFiles(mutableMapOf("tree://b" to listOf("c://1.mp3", "c://2.mp3"))), MemoryStorage(), { 42L })
        val id = books.addFolder(FolderRef("b", "tree://b", "B")).first().id
        assertNull(books.speedOf(id))
        books.saveSpeed(id, 1.5f)
        books.saveProgress(id, 1, 30000, 60000)
        books.setFinished(id, true)
        books.setReview(id, Review(4.0, 1, ""))
        assertEquals(1.5f, books.speedOf(id)!!, 0f)
        books.saveSpeed(id, 0.8f)
        assertEquals(0.8f, books.speedOf(id)!!, 0f)
        books.saveSpeed(id, 7f)
        assertEquals(0.8f, books.speedOf(id)!!, 0f)
        // Taken off the shelf and added again: still its speed.
        books.removeFolder("tree://b")
        books.addFolder(FolderRef("b", "tree://b", "B"))
        assertEquals(0.8f, books.speedOf(id)!!, 0f)
    }

    @Test fun keepsDetailsSetByHandAndStartsAnAudiobookKeptToStartOverAtItsStart() {
        val storage = MemoryStorage()
        val books = Audiobooks(FakeFiles(mutableMapOf("tree://b" to listOf("c://1.mp3", "c://2.mp3"))), storage, { 42L })
        val id = books.addFolder(FolderRef("b", "tree://b", "B")).first().id
        fun stored() = (storage.get("audiobooks", id) as Map<*, *>).entries.associate { it.key.toString() to it.value }
        // Details set by hand in the old app.
        storage.put("audiobooks", id, stored() + mapOf("title" to "Dune", "author" to "Frank Herbert", "narrator" to "Scott Brick", "edited" to true))
        books.get(id)!!.let {
            assertEquals("Dune", it.title); assertEquals("Frank Herbert", it.author); assertEquals("Scott Brick", it.narrator); assertTrue(it.edited)
        }
        books.saveProgress(id, 1, 30000, 60000)
        // A record kept to start over, its place forgotten.
        storage.put("audiobooks", id, stored() - "resume" + mapOf("startOver" to true))
        val gone = books.get(id)!!
        assertTrue(gone.startOver)
        assertEquals("Dune", gone.title)
        assertEquals(-1, gone.resumeIndex)
        // The player's own saved place is not used for it, until a new place is saved.
        val opened = ArrayList<OpenRequest>()
        val audio = FakeAudio(SavedPosition(1, 30000, 1.5f), opened)
        loadAudiobook(audio, object : ReadsFiles { override fun canRead(uri: String) = true }, gone)
        assertEquals(0, opened[0].startIndex)
        assertEquals(0L, opened[0].startMs)
        books.saveProgress(id, 0, 5000, 60000)
        assertFalse(books.get(id)!!.startOver)
    }

    @Test fun keepsStarsGivenWhileThePlaceIsBeingSavedOneChangeAtATimePerAudiobook() {
        val books = Audiobooks(FakeFiles(mutableMapOf("tree://b" to listOf("c://1.mp3", "c://2.mp3"))), MemoryStorage(), { 42L })
        val id = books.addFolder(FolderRef("b", "tree://b", "B")).first().id
        val a = Thread { books.saveProgress(id, 0, 1000, 60000) }
        val b = Thread { books.setReview(id, Review(4.0, 1, "")) }
        a.start(); b.start(); a.join(); b.join()
        books.saveProgress(id, 0, 6000, 60000)
        val after = books.get(id)!!
        assertEquals(4.0, after.review!!.stars, 0.0)
        assertEquals(0, after.resumeIndex)
        assertEquals(6000L, after.resumePositionMs)
    }

    // describe('audiobook folders')

    private fun ref(path: String, size: Long = 10): FileRef = FileRef(Hash.of(path), "c://$path", path.substringAfterLast('/'), size, "", 0, path)

    private fun names(group: FolderGroup): List<String> = when (group) {
        is FolderGroup.Single -> listOf(group.file.name)
        is FolderGroup.Tracks -> group.files.map { it.name }
    }

    private fun kind(group: FolderGroup) = if (group is FolderGroup.Single) "single" else "tracks"

    /** Discs are one book whatever they are called; two folders named only "Book 1" and "Book 2" are one where their album tag says so. */
    @Test fun aSeriesInNumberedFoldersIsSeveralBooks() {
        val files = listOf("S/Book 1/01.mp3", "S/Book 1/02.mp3", "S/Book 2/01.mp3", "S/Book 2/02.mp3").map(::ref)
        fun dirs(albums: Map<String, String?>, of: List<FileRef> = files) = planAudioFolder(of, albums).map { (it as FolderGroup.Tracks).let { t -> t.dir to t.files.size } }
        assertEquals(listOf("S/Book 1" to 2, "S/Book 2" to 2), dirs(emptyMap()))
        assertEquals(listOf("S/Book 1" to 2, "S/Book 2" to 2), dirs(mapOf(files[0].uri to "One", files[2].uri to "Two")))
        assertEquals(listOf("S" to 4), dirs(mapOf(files[0].uri to "The Whole", files[2].uri to "the whole ")))
        assertEquals("their tags are asked for", listOf(files[0], files[2]).map { it.uri }, needsAlbums(files).map { it.uri })
        val discs = listOf("S/CD 1/01.mp3", "S/CD 1/02.mp3", "S/CD 2/01.mp3").map(::ref)
        assertEquals(listOf("S" to 3), dirs(emptyMap(), discs))
        assertEquals(0, needsAlbums(discs).size)
        assertEquals("one alone", listOf("S" to 2), dirs(emptyMap(), files.take(2)))
    }

    @Test fun joinsDiscFoldersIntoOneBookInDiscOrderAndReadsTheAuthorFromTheFolders() {
        val plan = planAudioFolder(
            listOf("Tolkien/The Hobbit/CD2/01 Riddles.mp3", "Tolkien/The Hobbit/CD1/02 Roast Mutton.mp3", "Tolkien/The Hobbit/CD1/01 An Unexpected Party.mp3", "Tolkien/The Hobbit/CD10/01 End.mp3").map { ref(it) },
        )
        assertEquals(1, plan.size)
        val g = plan[0] as FolderGroup.Tracks
        assertEquals(listOf("Tolkien/The Hobbit", "01 An Unexpected Party.mp3", "02 Roast Mutton.mp3", "01 Riddles.mp3", "01 End.mp3"), listOf(g.dir) + g.files.map { it.name })
        assertEquals("Tolkien", authorFromDir("Tolkien/The Hobbit"))
        assertEquals("", authorFromDir("The Hobbit"))
        assertEquals("Book", bookDirOf(ref("Book/Disc 2/a.mp3")))
        assertEquals("Book", bookDirOf(ref("Book/Vol. 1/a.mp3")))
        assertEquals("Book/Extras", bookDirOf(ref("Book/Extras/a.mp3")))
    }

    @Test fun keepsBigSingleFileBooksInAnAuthorFolderApartAndSmallUntitledFilesTogether() {
        val big = 300L * 1024 * 1024
        val authors = planAudioFolder(listOf(ref("King/11-22-63.mp3", big), ref("King/The Stand.mp3", big), ref("King/It.ogg", big)))
        assertEquals(listOf("single", "single", "single"), authors.map(::kind))
        val chapters = planAudioFolder(listOf(ref("Essays/Introduction.mp3"), ref("Essays/On Rivers.mp3"), ref("Essays/Afterword.mp3")))
        assertEquals(listOf("tracks"), chapters.map(::kind))
    }

    @Test fun makesEachM4bAndEachSubfolderAnAudiobookOfItsOwn() {
        val plan = planAudioFolder(listOf("Myths of Old.m4b", "The Hollows.m4b", "Dune/02 - Two.mp3", "Dune/01 - One.mp3", "Hobbit/Part 1/1.mp3", "Hobbit/Part 1/2.mp3").map { ref(it) })
        assertEquals(
            listOf("Dune: 01 - One.mp3, 02 - Two.mp3", "Hobbit: 1.mp3, 2.mp3", "Myths of Old.m4b", "The Hollows.m4b"),
            plan.map { g -> if (g is FolderGroup.Tracks) "${g.dir}: ${names(g).joinToString(", ")}" else names(g)[0] },
        )
    }

    @Test fun keepsNumberedLooseFilesTogetherAsOneBook() {
        val files = listOf("Chapter 1.mp3", "Chapter 2.mp3", "Chapter 10.mp3").map { ref(it) }
        assertEquals(emptyList<FileRef>(), needsAlbums(files))
        val plan = planAudioFolder(files)
        assertEquals(1, plan.size)
        assertEquals(listOf("Chapter 1.mp3", "Chapter 2.mp3", "Chapter 10.mp3"), (plan[0] as FolderGroup.Tracks).files.map { it.name })
    }

    @Test fun splitsLooseSingleFileBooksByAlbumTagUntaggedOnesStandAlone() {
        val files = listOf("Jane Writer - The Hollows.mp3", "Myths of Old (Unabridged).mp3", "Norse Mythology a.mp3", "Gaiman Norse b.mp3").map { ref(it) }
        assertEquals(4, needsAlbums(files).size)
        val albums = mapOf("c://Norse Mythology a.mp3" to "Norse Mythology", "c://Gaiman Norse b.mp3" to "Norse Mythology ", "c://Myths of Old (Unabridged).mp3" to "Myths of Old")
        val plan = planAudioFolder(files, albums)
        assertEquals(
            listOf("Gaiman Norse b.mp3 + Norse Mythology a.mp3", "Jane Writer - The Hollows.mp3", "Myths of Old (Unabridged).mp3"),
            plan.map { names(it).joinToString(" + ") },
        )
    }

    @Test fun splitsAnOldOneFolderAudiobookIntoItsBooksAndResumesTheOnePlaying() {
        val storage = MemoryStorage()
        val names = listOf("The Hollows.m4b", "Myths of Old.m4b", "Of Rain and Rivers.m4b")
        val files = FakeFiles(mutableMapOf("tree://audiobooks" to names)) { ref(it) }
        val books = Audiobooks(files, storage, { 7L })
        val folder = linkedMapOf("id" to "f", "uri" to "tree://audiobooks", "name" to "Audiobooks")
        // As older versions stored it: the whole folder as one book, each file a chapter.
        val sorted = listOf("Myths of Old.m4b", "Of Rain and Rivers.m4b", "The Hollows.m4b")
        storage.put(Storage.AUDIOBOOKS, "old", linkedMapOf(
            "id" to "old", "title" to "Audiobooks", "author" to "", "narrator" to "", "marks" to emptyList<Any>(), "hasCover" to false,
            "added" to 1, "opened" to 5, "progress" to 0.1,
            "tracks" to sorted.map { linkedMapOf("uri" to "c://$it", "name" to it, "title" to it, "durationMs" to -1) },
            "source" to linkedMapOf("kind" to "folder", "folder" to folder),
        ))
        val gone = ArrayList<String>()
        books.onRemoved = { gone += it }
        books.addBookmark("old", 1, 65_000L, "Of Rain and Rivers")
        val split = books.splitOldFolders { id -> if (id == "old") 2 to 10_863_000L else null }
        assertEquals("a pair with it goes", listOf("old"), gone)
        assertEquals(1, split)
        val list = books.list()
        assertEquals(listOf("Myths of Old", "Of Rain and Rivers", "The Hollows"), list.map { it.title }.sorted())
        val hollows = list.find { it.title == "The Hollows" }!!
        assertEquals(0, hollows.resumeIndex)
        assertEquals(10_863_000L, hollows.resumePositionMs)
        assertNull(books.get("old"))
        assertEquals("its bookmark is with its file", listOf(0 to 65_000L), books.bookmarks(list.find { it.title == "Of Rain and Rivers" }!!.id).map { it.index to it.positionMs })
        // Nothing more to split the second time.
        assertEquals(0, books.splitOldFolders { null })
    }

    @Test fun aTrackOnTheNetworkIsNeverTakenIn() {
        // The player opens what a track's address says, a web address too, and an imported backup's records are taken
        // as they are: an https track would stream the book from the network, and nothing may leave the phone unasked.
        // Only files are tracks.
        val storage = MemoryStorage()
        val books = Audiobooks(FakeFiles(mutableMapOf()) { ref(it) }, storage, { 7L })
        storage.put(Storage.AUDIOBOOKS, "web", linkedMapOf(
            "id" to "web", "title" to "Web", "author" to "", "narrator" to "", "marks" to emptyList<Any>(), "hasCover" to false,
            "added" to 1, "opened" to 0, "progress" to 0.0,
            "tracks" to listOf(
                linkedMapOf("uri" to "https://example.com/one.mp3", "name" to "one.mp3", "title" to "One", "durationMs" to -1),
                linkedMapOf("uri" to "c://two.mp3", "name" to "two.mp3", "title" to "Two", "durationMs" to -1),
                linkedMapOf("uri" to "HTTP://example.com/three.mp3", "name" to "three.mp3", "title" to "Three", "durationMs" to -1),
            ),
            "source" to linkedMapOf("kind" to "files"),
        ))
        assertEquals(listOf("c://two.mp3"), books.get("web")!!.tracks.map { it.uri })
    }

    // describe('the chapter line')

    @Test fun saysTheNumberOnceWhenTheNameIsOnlyTheNumber() {
        assertEquals("Ch. 9 of 72", chapterLine("Chapter 9", 9, 72))
        assertEquals("Ch. 9 of 72", chapterLine("09", 9, 72))
        assertEquals("Ch. 9 of 72", chapterLine("Track 9", 9, 72))
        assertEquals("Ch. 9 of 72", chapterLine("Capitolul 9", 9, 72))
        assertFalse(isPlainChapterTitle("Chapter 10", 9))
    }

    @Test fun keepsARealNameAfterThePlace() {
        assertEquals("Ch. 1 of 13 · Laying Plans", chapterLine("Laying Plans", 1, 13))
        assertEquals("Ch. 9 of 72 · Chapter 9: The Bridge", chapterLine("Chapter 9: The Bridge", 9, 72))
        assertEquals("Ch. 3 of 5", chapterLine("", 3, 5))
    }
}

/** A player that remembers one place and keeps what it was asked to open. */
class FakeAudio(private val saved: SavedPosition?, private val asked: MutableList<OpenRequest>) : Audio {
    private val idle = PlayerState(null, false, 0, 0, 0, -1, 1f, -1, false, false, false)
    override fun open(request: OpenRequest): PlayerState {
        asked += request
        return PlayerState(request.id, false, request.startIndex, request.items.size, request.startMs, -1, request.speed, -1, false, false, false)
    }
    override fun play() = idle
    override fun pause() = idle
    override fun seek(positionMs: Long, index: Int) = idle
    override fun skip(deltaMs: Long, previousMs: Long) = idle
    override fun takeHeard(): List<HeardTime> = emptyList()
    override fun setSpeed(rate: Float) = idle
    override fun setSleepTimer(minutes: Int, endOfChapter: Boolean) = idle
    override fun savedPosition(audiobookId: String): SavedPosition? = saved
    override fun rememberSpeed(audiobookId: String, speed: Float) {}
    override fun forget(audiobookId: String) {}
    override fun state() = idle
    override fun stop() = idle
    override fun onState(listener: (PlayerState) -> Unit): () -> Unit = {}
}
