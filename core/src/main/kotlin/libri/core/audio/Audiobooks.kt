package libri.core.audio

import libri.core.AUDIO_EXTENSIONS
import libri.core.library.FINISHED
import libri.core.library.coverFile
import libri.core.library.uriComponent
import libri.core.library.writeWhole
import libri.core.model.AudioBookmark
import libri.core.model.AudioMark
import libri.core.model.AudioSource
import libri.core.model.AudioTrack
import libri.core.model.AudiobookRecord
import libri.core.model.Review
import libri.core.platform.FileRef
import libri.core.platform.Files
import libri.core.platform.FolderRef
import libri.core.platform.Storage
import libri.core.stats.parseReview
import libri.core.stats.reviewFields
import libri.core.util.Hash
import libri.core.util.JS_SPACE
import libri.core.util.jsTrim
import libri.core.util.keepUnknown
import libri.core.util.keyedQueue
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.text.Collator
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/*
 * Audiobooks: an M4B (or MP3/M4A) file, or a folder of MP3 files. Records are stored in the `audiobooks` store; keep
 * their field layout, which older libraries were written in. Covers are files (covers/audio%3A<id>.jpg);
 * bookmarks are in the `bookmarks` store under "audio:<id>:". Every call blocks: call off the main thread.
 */

/** The record's field for its playing speed: not one of AudiobookRecord's, carried through changes. */
private const val SPEED = "speed"
/** Settings' key for the audio folders added with nothing in them. */
private const val KEPT_FOLDERS = "audioFoldersKept"
/** Every record field this version writes or drops on purpose; any other (a later version's, or SPEED) is kept. */
private val AUDIOBOOK_FIELDS = setOf(
    "id", "title", "author", "narrator", "tracks", "marks", "hasCover", "coverSet", "added", "opened", "progress", "source",
    "resume", "planned", "missing", "removed", "finished", "review", "finishedAt", "edited", "startOver",
)

/** Loose files whose album tags are read to tell books apart; beyond this, one book. */
private const val MAX_TAG_READS = 60
private const val MAX_TAG_BYTES = 8 * 1024 * 1024

/** How far the player's length for a file may differ from the one kept before it replaces it (ms). */
private const val LENGTH_SLACK_MS = 1000L

fun isAudioName(name: String): Boolean = name.substring(name.lastIndexOf('.') + 1).lowercase() in AUDIO_EXTENSIONS

data class Chapter(val title: String, val index: Int, val startMs: Long)

/** An audiobook a folder would make, for the list to pick from. */
class PlannedAudiobook(
    /** Stable for the same files: what the list remembers when it is left out. */
    val key: String,
    val name: String,
    val files: Int,
    val size: Long,
    val modified: Long,
    val folder: FolderRef,
    val group: FolderGroup,
    /** The folder's only audiobook: its id is the folder's own. */
    val whole: Boolean,
)

/** A look through the audiobook folders: how many left the shelf, the new audiobooks found, to be picked from, and how many files joined one. */
class AudioRefresh(val removed: Int, val fresh: List<PlannedAudiobook>, val joined: Int)

fun chaptersOf(tracks: List<AudioTrack>, marks: List<AudioMark>): List<Chapter> {
    if (tracks.size == 1 && marks.isNotEmpty()) return marks.map { Chapter(it.title, 0, it.startMs) }
    return tracks.mapIndexed { index, t -> Chapter(t.title, index, 0) }
}

fun chaptersOf(book: AudiobookRecord): List<Chapter> = chaptersOf(book.tracks, book.marks)

private val PLAIN_CHAPTER = Regex(
    "$JS_SPACE*(?:[cC][hH][aA][pP][tT][eE][rR]|[cC][hH]\\.?|[tT][rR][aA][cC][kK]|[pP][aA][rR][tT]|[cC][aA][pP][iI][tT][oO][lL][uU][lL]|" +
        "[cC][aA][pP]\\.?|[kK][aA][pP][iI][tT][eE][lL]|[cC][hH][aA][pP][iI][tT][rR][eE]|[cC][aA][pP][iIíÍ][tT][uU][lL][oO])?$JS_SPACE*0*([0-9]+)$JS_SPACE*",
)

/** A chapter name that says no more than its number ("Chapter 9", "09", "Track 9", "Capitolul 9"). */
fun isPlainChapterTitle(title: String, number: Int): Boolean {
    val m = PLAIN_CHAPTER.matchEntire(title) ?: return false
    return m.groupValues[1].toBigInteger() == number.toBigInteger()
}

private val TITLE_ONCE = Regex(
    "(.+?)$JS_SPACE*(?::$JS_SPACE*|$JS_SPACE[-–—]$JS_SPACE*|\\($JS_SPACE*)(.+?)(?:,?$JS_SPACE*(?:[bB][oO][oO][kK]|[vV][oO][lL][uU][mM][eE]|[vV][oO][lL]\\.?|[pP][aA][rR][tT]|#)$JS_SPACE*[0-9]+)?$JS_SPACE*\\)?$JS_SPACE*",
)
private val NOT_LETTERS = Regex("[^\\p{L}\\p{N}]+")

/** A title that repeats itself as its series ("The Hollows: The Hollows, Book 1") as the title once; others as they are. */
fun titleOnce(title: String): String {
    val m = TITLE_ONCE.matchEntire(jsTrim(title)) ?: return title
    fun plain(s: String) = jsTrim(s.lowercase().replace(NOT_LETTERS, " "))
    val a = m.groupValues[1]
    val b = m.groupValues[2]
    return if (a.isNotEmpty() && b.isNotEmpty() && plain(a) == plain(b)) jsTrim(a) else title
}

/** The place line in the player: "Ch. 9 of 72", with the chapter's name after it when it has a real one. */
fun chapterLine(title: String, number: Int, count: Int): String {
    val where = "Ch. $number of $count"
    val name = jsTrim(title)
    return if (name.isNotEmpty() && !isPlainChapterTitle(name, number)) "$where · $name" else where
}

/** The chapter playing at (file index, position): the last one that started before it. */
fun currentChapter(chapters: List<Chapter>, index: Int, positionMs: Long): Int {
    var current = 0
    for ((i, c) in chapters.withIndex()) {
        if (c.index < index || (c.index == index && c.startMs <= positionMs + 250)) current = i else break
    }
    return current
}

/** Where a chapter ends: the next chapter's start in the same file, or the file's end. */
fun chapterEnd(chapters: List<Chapter>, i: Int, fileDurationMs: Long): Long {
    val c = chapters.getOrNull(i)
    val next = chapters.getOrNull(i + 1)
    if (c != null && next?.index == c.index) return next.startMs
    return fileDurationMs
}

/**
 * The seconds each chapter lasts, in order, for sync's Chapters. Sound before a single file's first mark is a piece of
 * its own, so the pieces count from the first second. Empty while a file's length is not known.
 */
fun chapterSeconds(tracks: List<AudioTrack>, marks: List<AudioMark>): List<Double> {
    if (tracks.any { it.durationMs <= 0 }) return emptyList()
    val chapters = chaptersOf(tracks, marks)
    val out = ArrayList<Double>()
    val lead = chapters.firstOrNull()?.let { min(it.startMs, tracks[it.index].durationMs) } ?: 0L
    if (lead > 0) out += lead / 1000.0
    // A mark past its file's end lasts nothing, and the one before it ends with the file.
    for ((i, c) in chapters.withIndex()) {
        val whole = tracks[c.index].durationMs
        out += max(0L, min(whole, chapterEnd(chapters, i, whole)) - c.startMs) / 1000.0
    }
    return out
}

/** Progress through the whole book from a position, using known file lengths. */
fun progressAt(tracks: List<AudioTrack>, index: Int, positionMs: Long): Double {
    val known = tracks.all { it.durationMs > 0 }
    if (known) {
        val total = tracks.sumOf { it.durationMs }
        val before = tracks.take(max(0, index)).sumOf { it.durationMs }
        return if (total > 0) min(1.0, (before + positionMs).toDouble() / total) else 0.0
    }
    val length = tracks.getOrNull(index)?.durationMs ?: 0L
    val within = if (length > 0) positionMs.toDouble() / length else 0.0
    return if (tracks.isNotEmpty()) min(1.0, (index + within) / tracks.size) else 0.0
}

/** "1:02:05" or "4:07". */
fun formatTime(ms: Long): String {
    val total = max(0L, floor(ms / 1000.0).toLong())
    val h = total / 3600
    val m = (total % 3600) / 60
    val ss = (total % 60).toString().padStart(2, '0')
    return if (h > 0) "$h:${m.toString().padStart(2, '0')}:$ss" else "$m:$ss"
}

private fun longOrNull(m: Map<*, *>, key: String): Long? = (m[key] as? Number)?.let { if (it is Double && it.isNaN()) null else it.toLong() }

private fun parseFileRef(v: Any?): FileRef? {
    val f = v as? Map<*, *> ?: return null
    val uri = f["uri"] as? String ?: return null
    return FileRef(
        id = f["id"] as? String ?: Hash.of(uri),
        uri = uri,
        name = f["name"] as? String ?: uri.substringAfterLast('/'),
        size = longOrNull(f, "size") ?: -1L,
        mime = f["mime"] as? String ?: "",
        modified = longOrNull(f, "modified") ?: 0L,
        path = f["path"] as? String,
    )
}

private fun parseFolderRef(v: Any?): FolderRef? {
    val f = v as? Map<*, *> ?: return null
    val uri = f["uri"] as? String ?: return null
    return FolderRef(f["id"] as? String ?: "", uri, f["name"] as? String ?: "")
}

private fun fileFields(ref: FileRef): LinkedHashMap<String, Any?> {
    val m = linkedMapOf<String, Any?>("id" to ref.id, "uri" to ref.uri, "name" to ref.name, "size" to ref.size, "mime" to ref.mime, "modified" to ref.modified)
    ref.path?.let { m["path"] = it }
    return m
}

private fun folderFields(ref: FolderRef): LinkedHashMap<String, Any?> = linkedMapOf("id" to ref.id, "uri" to ref.uri, "name" to ref.name)

/** A track is a file on the phone, never one of these (an https track would stream). */
private val NETWORK_SCHEMES = setOf("http", "https", "ftp", "rtsp", "rtmp", "rtp", "udp", "mms")

private fun parseTrack(v: Any?): AudioTrack? {
    val t = v as? Map<*, *> ?: return null
    val uri = t["uri"] as? String ?: return null
    if (uri.substringBefore(':', "").lowercase() in NETWORK_SCHEMES) return null
    val name = t["name"] as? String ?: uri.substringAfterLast('/')
    return AudioTrack(uri, name, t["title"] as? String ?: chapterTitleFromFileName(name), longOrNull(t, "durationMs") ?: -1L)
}

private fun parseMark(v: Any?): AudioMark? {
    val m = v as? Map<*, *> ?: return null
    return AudioMark(m["title"] as? String ?: "", longOrNull(m, "startMs") ?: return null)
}

private fun parseSource(v: Any?): AudioSource? {
    val s = v as? Map<*, *> ?: return null
    val kind = s["kind"] as? String ?: return null
    return AudioSource(kind, parseFileRef(s["file"]), parseFolderRef(s["folder"]), s["dir"] as? String)
}

fun parseAudiobook(v: Any?): AudiobookRecord? {
    val a = v as? Map<*, *> ?: return null
    val id = a["id"] as? String ?: return null
    val rawTracks = a["tracks"] as? List<*> ?: return null
    if (rawTracks.isEmpty()) return null
    val source = parseSource(a["source"]) ?: return null
    val tracks = rawTracks.mapNotNull(::parseTrack)
    if (tracks.isEmpty()) return null
    val resume = a["resume"] as? Map<*, *>
    val resumeIndex = resume?.let { r -> (r["index"] as? Number)?.toInt()?.takeIf { (r["positionMs"] is Number) } }
    return AudiobookRecord(
        id = id,
        title = a["title"] as? String ?: "Audiobook",
        author = a["author"] as? String ?: "",
        narrator = a["narrator"] as? String ?: "",
        tracks = tracks,
        marks = (a["marks"] as? List<*>)?.mapNotNull(::parseMark) ?: emptyList(),
        hasCover = a["hasCover"] == true,
        coverSet = longOrNull(a, "coverSet"),
        added = longOrNull(a, "added") ?: 0L,
        opened = longOrNull(a, "opened"),
        progress = (a["progress"] as? Number)?.let { min(1.0, max(0.0, it.toDouble())) } ?: 0.0,
        source = source,
        resumeIndex = resumeIndex ?: -1,
        resumePositionMs = if (resumeIndex != null) longOrNull(resume, "positionMs") ?: 0L else 0L,
        planned = a["planned"] == true,
        missing = a["missing"] == true,
        removed = a["removed"] == true,
        finished = a["finished"] == true,
        review = parseReview(a["review"]),
        finishedAt = longOrNull(a, "finishedAt"),
        edited = a["edited"] == true,
        startOver = a["startOver"] == true,
    )
}

private fun trackFields(tracks: List<AudioTrack>) =
    tracks.map { linkedMapOf("uri" to it.uri, "name" to it.name, "title" to it.title, "durationMs" to it.durationMs) }

/** An audiobook's record as it is stored: what a change to it starts from. */
fun audiobookFields(book: AudiobookRecord): LinkedHashMap<String, Any?> {
    val source = linkedMapOf<String, Any?>("kind" to book.source.kind)
    book.source.file?.let { source["file"] = fileFields(it) }
    book.source.folder?.let { source["folder"] = folderFields(it) }
    book.source.dir?.let { source["dir"] = it }
    val m = linkedMapOf<String, Any?>(
        "id" to book.id,
        "title" to book.title,
        "author" to book.author,
        "narrator" to book.narrator,
        "tracks" to trackFields(book.tracks),
        "marks" to book.marks.map { linkedMapOf("title" to it.title, "startMs" to it.startMs) },
        "hasCover" to book.hasCover,
    )
    book.coverSet?.let { m["coverSet"] = it }
    m["added"] = book.added
    m["opened"] = book.opened
    m["progress"] = book.progress
    m["source"] = source
    if (book.resumeIndex >= 0) m["resume"] = linkedMapOf("index" to book.resumeIndex, "positionMs" to book.resumePositionMs)
    if (book.planned) m["planned"] = true
    if (book.missing) m["missing"] = true
    if (book.removed) m["removed"] = true
    if (book.finished) m["finished"] = true
    book.review?.let { m["review"] = reviewFields(it) }
    book.finishedAt?.let { m["finishedAt"] = it }
    if (book.edited) m["edited"] = true
    if (book.startOver) m["startOver"] = true
    return m
}

/** The key of an audiobook's cover file and the prefix of its bookmarks: stored keys, unchanged. */
fun audioCoverKey(id: String): String = "audio:$id"

/** The name of an audiobook's cover file less ".jpg", as [coverFile] names it ("audio%3A<id>"). */
fun audioCoverName(id: String): String = uriComponent(audioCoverKey(id))
private fun bookmarkPrefix(id: String): String = "audio:$id:"

private fun groupFiles(group: FolderGroup): List<FileRef> = when (group) {
    is FolderGroup.Single -> listOf(group.file)
    is FolderGroup.Tracks -> group.files
}

private fun dirName(dir: String, folder: FolderRef): String = if (dir.isNotEmpty()) dir.substring(dir.lastIndexOf('/') + 1) else folder.name


private class FileDetails(var title: String, var author: String = "", var narrator: String = "", var durationMs: Long = -1, var marks: List<AudioChapter> = emptyList(), var cover: ByteArray? = null)

/**
 * The audiobook shelf. `shrink` makes a cover the shelf's size (by default kept as is); `pictureNear` finds a picture
 * beside a folder audiobook's files (cover.jpg) and `pictureIn` one inside a file whose tags are not read here (FLAC,
 * Ogg); by default none.
 */
class Audiobooks(
    private val files: Files,
    private val storage: Storage,
    private val now: () -> Long = System::currentTimeMillis,
    private val shrink: (ByteArray) -> ByteArray? = { it },
    private val pictureNear: (folder: FolderRef, dir: String) -> ByteArray? = { _, _ -> null },
    private val pictureIn: (file: FileRef) -> ByteArray? = { null },
) {
    /** Whether the app reads a folder for something else (books, fonts): its access then outlives its audiobooks. */
    @Volatile var folderInUse: (uri: String) -> Boolean = { false }

    private val queue = keyedQueue()

    /** Changes an audiobook's record, read inside its queue. `change` returns the new record, or null to leave it. */
    private fun update(id: String, change: (book: AudiobookRecord) -> Map<String, Any?>?) {
        queue(id) {
            val stored = storage.get(Storage.AUDIOBOOKS, id)
            val book = parseAudiobook(stored)
            val next = if (book != null) change(book) else null
            if (next != null) storage.put(Storage.AUDIOBOOKS, id, keepUnknown(stored, next, AUDIOBOOK_FIELDS))
        }
    }

    /** Keeps the playing speed (0.5× to 3×) with the record, so a backup or a player that lost its memory has it. */
    fun saveSpeed(id: String, speed: Float) {
        if (speed !in 0.5f..3f) return
        update(id) { book -> audiobookFields(book).apply { put(SPEED, Math.round(speed * 100.0) / 100.0) } }
    }

    fun speedOf(id: String): Float? =
        ((storage.get(Storage.AUDIOBOOKS, id) as? Map<*, *>)?.get(SPEED) as? Number)?.toFloat()?.takeIf { it in 0.5f..3f }

    /** The audiobooks on the shelf (missing and removed ones left out). */
    fun list(): List<AudiobookRecord> = listAll().filter { !it.missing && !it.removed }

    /** Every audiobook Reviews may show, those taken off or gone missing too. */
    fun listForReviews(): List<AudiobookRecord> = listAll()

    /** Reviews' Delete. */
    fun forgetReview(id: String) {
        get(id) ?: return
        setReview(id, null)
        setFinished(id, false)
    }

    fun setFinished(id: String, on: Boolean) {
        update(id) { book ->
            val next = audiobookFields(book)
            if (on) {
                next["finished"] = true
                next["finishedAt"] = now()
            } else {
                next.remove("finished")
                next.remove("finishedAt")
                if (book.progress >= FINISHED) next["progress"] = 0.99
            }
            next
        }
    }

    fun setReview(id: String, review: Review?) {
        val kept = review?.let { parseReview(reviewFields(it)) }
        update(id) { book ->
            val next = audiobookFields(book)
            if (kept != null) next["review"] = reviewFields(kept) else next.remove("review")
            next
        }
    }

    fun removeFromShelf(id: String) {
        onRemoved?.invoke(id)
        update(id) { book -> if (book.removed) null else audiobookFields(book).apply { put("removed", true) } }
    }

    private fun setMissing(book: AudiobookRecord, missing: Boolean) {
        if (book.missing == missing) return
        update(book.id) { current ->
            if (current.missing == missing) return@update null
            val next = audiobookFields(current)
            if (missing) next["missing"] = true else next.remove("missing")
            next
        }
    }

    /** Every audiobook record, missing ones too. */
    private fun listAll(): List<AudiobookRecord> {
        val collator = Collator.getInstance()
        return storage.all(Storage.AUDIOBOOKS)
            .mapNotNull(::parseAudiobook)
            .sortedWith(
                compareByDescending<AudiobookRecord> { it.opened ?: 0L }
                    .thenByDescending { it.added }
                    .thenComparator { a, b -> collator.compare(a.title, b.title) },
            )
    }

    fun get(id: String): AudiobookRecord? = parseAudiobook(storage.get(Storage.AUDIOBOOKS, id))

    /** Keeps a picture as the cover; false when there is none or it is no picture. */
    private fun keepCover(id: String, picture: ByteArray?): Boolean {
        if (picture == null) return false
        val small = runCatching { shrink(picture) }.getOrNull() ?: return false
        writeWhole(coverFile(files, audioCoverKey(id)), small)
        return true
    }

    private fun deleteCover(id: String) {
        coverFile(files, audioCoverKey(id)).delete()
    }

    /** Bytes `start` until `end` of a file, or fewer at its end. */
    private fun readRange(channel: FileChannel, start: Long, end: Long): ByteArray {
        val length = max(0L, end - start).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        val buffer = ByteBuffer.allocate(length)
        var at = start
        while (buffer.hasRemaining()) {
            val n = channel.read(buffer, at)
            if (n <= 0) break
            at += n
        }
        return if (buffer.position() == length) buffer.array() else buffer.array().copyOf(buffer.position())
    }

    /** What an audio file's tags say; the title is made from its name where they give none. */
    private fun readDetails(ref: FileRef): FileDetails {
        val details = FileDetails(chapterTitleFromFileName(ref.name))
        val name = ref.name.lowercase()
        if ((name.endsWith(".m4b") || name.endsWith(".m4a")) && ref.size > 0) {
            try {
                files.open(ref.uri)?.use { channel ->
                    val info = readMp4Info({ start, end -> readRange(channel, start, end) }, ref.size)
                    details.title = info.title ?: info.album ?: details.title
                    details.author = info.author ?: ""
                    details.narrator = info.narrator ?: ""
                    details.durationMs = if (info.durationMs > 0) info.durationMs else -1
                    details.marks = info.chapters
                    info.cover?.let { c -> details.cover = readRange(channel, c.offset, c.offset + c.size) }
                }
            } catch (e: Exception) {
                // Unreadable metadata: the name stands for the title.
            }
        } else if (name.endsWith(".mp3")) {
            val tag = readTag(ref)
            if (tag != null) {
                details.title = tag.album ?: tag.title ?: details.title
                details.author = tag.artist ?: ""
                tag.picture?.let { details.cover = it.data }
            }
        }
        return details
    }

    /** Adds a single audio file (an M4B with chapters, or one MP3/M4A); `folder` when found in one. */
    fun addFile(ref: FileRef, folder: FolderRef? = null): AudiobookRecord {
        val existing = get(ref.id)
        // Added again by hand after it was taken off the shelf: back, with its place and bookmarks.
        if (existing != null && existing.removed && folder == null) return backOnShelf(existing)
        if (existing != null) return if (existing.missing) backOnShelf(existing) else existing
        val d = readDetails(ref)
        val hasCover = keepCover(ref.id, d.cover) || keepCover(ref.id, runCatching { pictureIn(ref) }.getOrNull())
        val record = AudiobookRecord(
            id = ref.id,
            title = d.title,
            author = d.author,
            narrator = d.narrator,
            tracks = listOf(AudioTrack(ref.uri, ref.name, d.title, d.durationMs)),
            marks = d.marks.map { AudioMark(it.title, it.startMs) },
            hasCover = hasCover,
            added = now(),
            opened = null,
            progress = 0.0,
            source = AudioSource("file", ref, folder, null),
        )
        storage.put(Storage.AUDIOBOOKS, record.id, audiobookFields(record))
        return record
    }

    private fun planFiles(found: List<FileRef>): List<FolderGroup> {
        val albums = HashMap<String, String?>()
        for (f in needsAlbums(found).take(MAX_TAG_READS)) albums[f.uri] = readTag(f)?.album
        return planAudioFolder(found, albums)
    }

    /** Those of the audiobooks a folder would make that are not on the shelf yet, without adding them. */
    private fun plannedOf(folder: FolderRef, plan: List<FolderGroup>): List<PlannedAudiobook> {
        val known = listAll().filter { it.source.folder?.uri == folder.uri && !it.removed }
        val planned = ArrayList<PlannedAudiobook>()
        for (group in plan) {
            val groupFiles = groupFiles(group)
            val uris = groupFiles.map { it.uri }.toSet()
            if (known.any { a -> a.tracks.any { it.uri in uris } }) continue
            planned += PlannedAudiobook(
                key = Hash.of("${folder.uri}|${uris.sorted().joinToString("|")}"),
                name = when (group) {
                    is FolderGroup.Single -> group.file.name.replaceFirst(LAST_EXTENSION, "")
                    is FolderGroup.Tracks -> group.album ?: dirName(group.dir, folder)
                },
                files = groupFiles.size,
                size = groupFiles.sumOf { max(0L, it.size) },
                modified = max(0L, groupFiles.maxOfOrNull { it.modified } ?: 0L),
                folder = folder,
                group = group,
                whole = plan.size == 1,
            )
        }
        return planned
    }

    /** Adds the audiobooks picked from a folder's list, back on the shelf if taken off before. */
    fun addPlanned(items: List<PlannedAudiobook>): List<AudiobookRecord> =
        items.map { backOnShelf(addGroup(it.folder, it.group, it.whole)) }

    /**
     * Adds a folder's audiobooks, new or known, back on the shelf with their places if taken off before. An empty folder
     * is kept (keptFolders) and looked in again with the others.
     */
    fun addFolder(folder: FolderRef): List<AudiobookRecord> {
        val found = files.scan(folder, AUDIO_EXTENSIONS)
        if (found.isEmpty()) {
            keepFolder(folder)
            return emptyList()
        }
        return addFound(folder, found).map { backOnShelf(it) }
    }

    /** The folders added while empty, kept to look in again (an audiobook's record keeps the others). */
    fun keptFolders(): List<FolderRef> {
        val saved = storage.get(Storage.SETTINGS, KEPT_FOLDERS) as? List<*> ?: return emptyList()
        return saved.mapNotNull(::parseFolderRef)
    }

    private fun keepFolder(folder: FolderRef) {
        val kept = keptFolders().filter { it.uri != folder.uri } + folder
        storage.put(Storage.SETTINGS, KEPT_FOLDERS, kept.map(::folderFields))
    }

    private fun forgetKeptFolder(uri: String) {
        val kept = keptFolders()
        if (kept.none { it.uri == uri }) return
        storage.put(Storage.SETTINGS, KEPT_FOLDERS, kept.filter { it.uri != uri }.map(::folderFields))
    }

    private fun backOnShelf(book: AudiobookRecord): AudiobookRecord {
        if (!book.removed && !book.missing) return book
        update(book.id) { b -> if (!b.removed && !b.missing) null else audiobookFields(b).apply { remove("removed"); remove("missing") } }
        return parseAudiobook(storage.get(Storage.AUDIOBOOKS, book.id)) ?: book
    }

    /** Takes a folder's audiobooks off the shelf (places and bookmarks stay) and lets go of it unless `keepAccess`. */
    fun removeFolder(uri: String, keepAccess: Boolean = false) {
        val inFolder = listAll().filter { it.source.folder?.uri == uri }
        for (a in inFolder) removeFromShelf(a.id)
        val folder = inFolder.firstOrNull()?.source?.folder ?: keptFolders().find { it.uri == uri }
        forgetKeptFolder(uri)
        if (folder != null && !keepAccess) runCatching { files.forget(folder.uri) }
    }

    /**
     * Makes audiobooks of a folder's audio files. Files already in one of its audiobooks stay there, so a changed plan
     * does not add them again under another id; `but`: one that is to be parted into these, and holds none back.
     */
    private fun addFound(folder: FolderRef, found: List<FileRef>, but: String? = null): List<AudiobookRecord> {
        val plan = planFiles(found)
        val known = list().filter { it.source.folder?.uri == folder.uri && it.id != but }
        val records = ArrayList<AudiobookRecord>()
        for (group in plan) {
            val uris = groupFiles(group).map { it.uri }.toSet()
            val held = known.find { a -> a.tracks.any { it.uri in uris } }
            if (held == null) records += addGroup(folder, group, plan.size == 1)
            else if (records.none { it.id == held.id }) records += grown(held, group, known)
        }
        return records
    }

    /**
     * Marks a folder's audiobooks missing or found by the `present` files, and deletes a second record of the same files
     * (one on the shelf stays before one taken off it, then the one opened last; it takes over what the other had). Returns how many became missing and the ids deleted.
     */
    private fun markFound(inFolder: List<AudiobookRecord>, present: Set<String>): Pair<Int, List<String>> {
        var missing = 0
        val deleted = ArrayList<String>()
        val seen = HashMap<String, AudiobookRecord>()
        val ordered = inFolder.sortedWith(compareBy<AudiobookRecord> { it.removed }.thenByDescending { it.opened ?: 0L }.thenByDescending { it.progress })
        for (a in ordered) {
            if (a.tracks.none { it.uri in present }) {
                // Its place and bookmarks are kept: a rescan deletes nothing saved.
                if (!a.missing) missing++
                setMissing(a, true)
                continue
            }
            setMissing(a, false)
            val key = a.tracks.map { it.uri }.sorted().joinToString("\n")
            val stays = seen.putIfAbsent(key, a) ?: continue
            carryMarks(a, listOf(stays))
            if (stays.review == null) a.review?.let { setReview(stays.id, it) }
            removeRecords(a.id)
            onRemoved?.invoke(a.id)
            deleted += a.id
        }
        return missing to deleted
    }

    /**
     * A folder's audiobook with the files its folder has now: new ones join it in their place, and its own place, its
     * bookmarks and the lengths learned stay with their files. Left as it is when one of its files is gone (renamed, or
     * taken away: not known which), when a file is another audiobook's, and while the player holds it (it grows the next
     * time the folders are looked in).
     */
    private fun grown(book: AudiobookRecord, group: FolderGroup, inFolder: List<AudiobookRecord>): AudiobookRecord {
        if (group !is FolderGroup.Tracks || book.source.kind != "folder") return book
        val now = group.files.map { it.uri }
        val had = book.tracks.mapTo(HashSet()) { it.uri }
        if (now.size <= had.size || !now.containsAll(had) || held(book.id)) return book
        if (inFolder.any { other -> other.id != book.id && other.tracks.any { it.uri in now } }) return book
        fun moved(index: Int): Int = book.tracks.getOrNull(index)?.let { now.indexOf(it.uri) } ?: index
        update(book.id) { b ->
            if (b.tracks.map { it.uri } != book.tracks.map { it.uri }) return@update null
            val kept = b.tracks.associateBy { it.uri }
            val tracks = group.files.map { kept[it.uri] ?: AudioTrack(it.uri, it.name, chapterTitleFromFileName(it.name), -1) }
            audiobookFields(b).apply {
                put("tracks", trackFields(tracks))
                if (b.resumeIndex >= 0) {
                    put("resume", linkedMapOf("index" to moved(b.resumeIndex), "positionMs" to b.resumePositionMs))
                    put("progress", progressAt(tracks, moved(b.resumeIndex), b.resumePositionMs))
                }
            }
        }
        // From the last file on, so none is written over one not moved yet.
        for (mark in bookmarks(book.id).asReversed()) {
            val index = moved(mark.index)
            if (index == mark.index) continue
            saveMark(book.id, AudioBookmark("$index-${mark.positionMs}", index, mark.positionMs, mark.chapter, mark.created))
            removeBookmark(book.id, mark.id)
        }
        onGrown?.invoke(book.id, ::moved)
        return get(book.id) ?: book
    }

    /** The bookmarks of an audiobook about to go, set in those that hold its files now. */
    private fun carryMarks(from: AudiobookRecord, to: List<AudiobookRecord>) {
        for (mark in bookmarks(from.id)) {
            val uri = from.tracks.getOrNull(mark.index)?.uri ?: continue
            val holder = to.find { a -> a.tracks.any { it.uri == uri } } ?: continue
            val index = holder.tracks.indexOfFirst { it.uri == uri }
            saveMark(holder.id, AudioBookmark("$index-${mark.positionMs}", index, mark.positionMs, mark.chapter, mark.created))
        }
    }

    private fun canRead(uri: String): Boolean = files.canRead(listOf(uri)).firstOrNull() ?: false

    /**
     * Rescans every audiobook folder: new ones are listed in `fresh`, to be picked from, ones whose files are all gone
     * leave the shelf, as do unreadable single files. An unreadable folder is left alone.
     */
    fun refreshFolders(): AudioRefresh {
        val fresh = ArrayList<PlannedAudiobook>()
        // Missing ones too: they are found again when their files are back.
        val known = listAll()
        val folders = LinkedHashMap<String, FolderRef>()
        for (a in known) a.source.folder?.let { folders[it.uri] = it }
        for (f in keptFolders()) folders.getOrPut(f.uri) { f }
        var removed = 0
        var joined = 0
        for (folder in folders.values) {
            if (!runCatching { canRead(folder.uri) }.getOrDefault(false)) continue
            val found = runCatching { files.scan(folder, AUDIO_EXTENSIONS) }.getOrNull() ?: continue
            val inFolder = known.filter { it.source.folder?.uri == folder.uri }
            // Empty where it had audiobooks: taken as unavailable (a card out, a folder renamed).
            if (found.isEmpty() && inFolder.any { !it.missing }) continue
            val (missing, deleted) = markFound(inFolder, found.map { it.uri }.toHashSet())
            removed += missing + deleted.size
            if (found.isEmpty()) continue
            val plan = runCatching { planFiles(found) }.getOrNull() ?: continue
            val here = inFolder.filter { !it.removed && it.id !in deleted }
            for (group in plan) {
                val uris = groupFiles(group).mapTo(HashSet()) { it.uri }
                here.find { a -> a.tracks.any { it.uri in uris } }?.let { joined += grown(it, group, here).tracks.size - it.tracks.size }
            }
            fresh += plannedOf(folder, plan)
        }
        for (a in known) {
            if (a.source.kind != "file" || a.source.folder != null) continue
            val file = a.source.file ?: continue
            val readable = runCatching { canRead(file.uri) }.getOrDefault(true)
            if (!readable && !a.missing) removed++
            setMissing(a, !readable)
        }
        return AudioRefresh(removed, fresh, joined)
    }

    private fun addGroup(folder: FolderRef, group: FolderGroup, whole: Boolean): AudiobookRecord = when (group) {
        is FolderGroup.Single -> addFile(group.file, folder)
        is FolderGroup.Tracks -> addTracks(folder, group, whole)
    }

    private fun addTracks(folder: FolderRef, group: FolderGroup.Tracks, whole: Boolean): AudiobookRecord {
        val id = if (whole) Hash.of(folder.uri) else Hash.of("${folder.uri}|${group.dir}|${group.album ?: ""}")
        get(id)?.let { return it }
        val first = group.files.firstOrNull()
        val tag = if (first != null) readTag(first) else null
        val hasCover = keepCover(id, tag?.picture?.data) || keepCover(id, runCatching { pictureNear(folder, group.dir) }.getOrNull())
        val record = AudiobookRecord(
            id = id,
            title = tag?.album ?: group.album ?: dirName(group.dir, folder),
            author = tag?.artist ?: authorFromDir(group.dir),
            narrator = "",
            tracks = group.files.map { AudioTrack(it.uri, it.name, chapterTitleFromFileName(it.name), -1) },
            marks = emptyList(),
            hasCover = hasCover,
            added = now(),
            opened = null,
            progress = 0.0,
            source = AudioSource("folder", null, folder, group.dir.ifEmpty { null }),
            planned = true,
        )
        storage.put(Storage.AUDIOBOOKS, id, audiobookFields(record))
        return record
    }

    /**
     * Splits folder audiobooks stored without `planned` (each folder taken as one) into the several the folder holds,
     * the one that was playing resuming where it was (`position`: the player's file index and ms), the bookmarks with
     * their files. The old one goes last: cut off before, it is split at the next look. Returns how many split.
     */
    fun splitOldFolders(position: (id: String) -> Pair<Int, Long>?): Int {
        var split = 0
        for (old in list()) {
            if (old.source.kind != "folder" || old.source.dir != null || old.planned || old.tracks.size < 2) continue
            val folder = old.source.folder ?: continue
            if (!canRead(folder.uri)) continue
            val found = files.scan(folder, AUDIO_EXTENSIONS)
            if (planFiles(found).size < 2) {
                storage.put(Storage.AUDIOBOOKS, old.id, audiobookFields(old).apply { put("planned", true) })
                continue
            }
            val saved = runCatching { position(old.id) }.getOrNull()
            val playingUri = if (saved != null) old.tracks.getOrNull(saved.first)?.uri else null
            val parts = addFound(folder, found, but = old.id).map { backOnShelf(it) }
            for (record in parts) {
                val index = if (playingUri != null) record.tracks.indexOfFirst { it.uri == playingUri } else -1
                if (saved != null && index >= 0) {
                    storage.put(Storage.AUDIOBOOKS, record.id, audiobookFields(record).apply {
                        put("resume", linkedMapOf("index" to index, "positionMs" to saved.second))
                        put("opened", old.opened)
                    })
                }
            }
            carryMarks(old, parts)
            removeRecords(old.id)
            onRemoved?.invoke(old.id)
            split++
        }
        return split
    }

    private fun readTag(ref: FileRef): Id3Info? = try {
        files.open(ref.uri)?.use { channel ->
            val head = readRange(channel, 0, ID3_HEADER_BYTES.toLong())
            val size = id3TagSize(head)
            if (size <= 0) null else readId3(readRange(channel, 0, min(size, MAX_TAG_BYTES).toLong()))
        }
    } catch (e: Exception) {
        null
    }

    /** Records the listening position (the player also keeps its own) and learned file lengths. */
    fun saveProgress(id: String, index: Int, positionMs: Long, durationMs: Long) {
        update(id) { book ->
            // The player's length replaces the kept one only past a second's difference: a millisecond's would change
            // the pair's audio key (PairLengths) and ask for Match again.
            val tracks = book.tracks.mapIndexed { i, t ->
                if (i == index && durationMs > 0 && (t.durationMs <= 0 || abs(t.durationMs - durationMs) > LENGTH_SLACK_MS)) AudioTrack(t.uri, t.name, t.title, durationMs) else t
            }
            audiobookFields(book).apply {
                put("tracks", trackFields(tracks))
                put("opened", now())
                put("progress", progressAt(tracks, index, positionMs))
                // Kept so a backup brings the place back: the player's own memory goes with an uninstall.
                put("resume", linkedMapOf("index" to index, "positionMs" to max(0L, positionMs)))
                remove("startOver")
            }
        }
    }

    /** File lengths read from the files' headers (`durationOf`), kept for the files whose length was not known. */
    fun learnDurations(id: String, durationOf: (uri: String) -> Long) {
        val book = get(id) ?: return
        if (book.tracks.all { it.durationMs > 0 }) return
        val learned = book.tracks.map { t -> if (t.durationMs > 0) t.durationMs else runCatching { durationOf(t.uri) }.getOrDefault(-1L) }
        update(id) { current ->
            if (current.tracks.size != learned.size) return@update null
            val tracks = current.tracks.mapIndexed { i, t -> if (t.durationMs <= 0 && learned[i] > 0) AudioTrack(t.uri, t.name, t.title, learned[i]) else t }
            audiobookFields(current).apply {
                put("tracks", trackFields(tracks))
                if (current.resumeIndex >= 0 && current.opened != null) put("progress", progressAt(tracks, current.resumeIndex, current.resumePositionMs))
            }
        }
    }

    /** Whether the player holds an audiobook now: its files are not changed under it. Any thread. */
    var held: (String) -> Boolean = { false }

    /** Told of an audiobook whose folder had more files, with where each file it had went; on the caller's thread. */
    var onGrown: ((id: String, moved: (Int) -> Int) -> Unit)? = null

    /** Told of an audiobook removed or taken off the shelf (its pair with a book goes), on the caller's thread. */
    var onRemoved: ((String) -> Unit)? = null

    /** Removes the audiobook from Libri; the files stay. */
    fun remove(id: String) {
        val book = get(id)
        removeRecords(id)
        onRemoved?.invoke(id)
        if (book == null) return
        val folder = book.source.folder
        if (folder == null) {
            if (book.source.kind == "file") book.source.file?.let { f -> runCatching { files.forget(f.uri) } }
            return
        }
        val others = list().any { it.source.folder?.uri == folder.uri }
        if (!others && !runCatching { folderInUse(folder.uri) }.getOrDefault(true)) runCatching { files.forget(folder.uri) }
    }

    private fun removeRecords(id: String) {
        storage.delete(Storage.AUDIOBOOKS, id)
        deleteCover(id)
        storage.deletePrefix(Storage.BOOKMARKS, bookmarkPrefix(id))
    }

    fun bookmarks(id: String): List<AudioBookmark> =
        storage.all(Storage.BOOKMARKS, bookmarkPrefix(id))
            .mapNotNull { v ->
                val b = v as? Map<*, *> ?: return@mapNotNull null
                val positionMs = longOrNull(b, "positionMs") ?: return@mapNotNull null
                AudioBookmark(b["id"] as? String ?: "", (b["index"] as? Number)?.toInt() ?: 0, positionMs, b["chapter"] as? String ?: "", longOrNull(b, "created") ?: 0L)
            }
            .sortedWith(compareBy<AudioBookmark> { it.index }.thenBy { it.positionMs })

    fun addBookmark(id: String, index: Int, positionMs: Long, chapter: String): AudioBookmark {
        val mark = AudioBookmark("$index-$positionMs", index, positionMs, chapter, now())
        saveMark(id, mark)
        return mark
    }

    private fun saveMark(id: String, mark: AudioBookmark) = storage.put(
        Storage.BOOKMARKS, bookmarkPrefix(id) + mark.id,
        linkedMapOf("id" to mark.id, "index" to mark.index, "positionMs" to mark.positionMs, "chapter" to mark.chapter, "created" to mark.created),
    )

    fun removeBookmark(id: String, markId: String) {
        storage.delete(Storage.BOOKMARKS, bookmarkPrefix(id) + markId)
    }
}
