package libri.core.model

import libri.core.platform.FileRef
import libri.core.platform.FolderRef

/*
 * The library's records, stored as JSON under their field names (docs/DATA.md); the names must not change. Each has a
 * `parse…` function that checks every field of a stored one and fills what is missing.
 */

/** Stars in halves, the day it was finished and a line about it. */
class Review(val stars: Double, val finishedOn: Long, val line: String)

class BookRecord(
    val id: String,
    val file: FileRef,
    /** "epub", "pdf", "fb2", "fbz", "mobi", "azw" or "cbz"; one Libri does not read (AZW3) stays on the shelf, marked. */
    val format: String,
    val title: String,
    val author: String,
    val language: String,
    val added: Long,
    val opened: Long?,
    /** 0 to 1. */
    val progress: Double,
    /** The chapter last read. */
    val chapter: String,
    /** The picked folder this book came from, or null for a single pick. */
    val folderId: String?,
    val hasCover: Boolean,
    /** When the reader set a picture of their own as its cover. */
    val coverSet: Long? = null,
    val missing: Boolean = false,
    val removed: Boolean = false,
    val finished: Boolean = false,
    val review: Review? = null,
    /** When it was marked finished by hand (the Finished screen's day when there is no review). */
    val finishedAt: Long? = null,
    /** Title or author set by hand. */
    val edited: Boolean = false,
    /** "ltr" or "rtl"; null for the book's own. */
    val readingDirection: String? = null,
    /** Whether [language] is the one its text bears out, found at its first opening: later ones take it as it is. */
    val languageChecked: Boolean = false,
) {
    /** Id, size and time: what is made from the file is kept under it, so a file written over is not taken for the old. */
    val fileKey: String get() = "$id-${file.size}-${file.modified}"
}

class FolderRecord(val id: String, val folder: FolderRef, val added: Long)

/** Where the reader is in a book: the `positions` store, keyed by the book's id. */
class ReadingPosition(val cfi: String, val fraction: Double, val chapter: String, val updated: Long)

class Bookmark(val id: String, val cfi: String, val fraction: Double, val chapter: String, val excerpt: String, val created: Long)

/** `color` is "yellow", "pink" or "green". `cfi` is a range. */
class Highlight(val id: String, val cfi: String, val text: String, val color: String, val chapter: String, val fraction: Double, val created: Long)

class AudioTrack(val uri: String, val name: String, val title: String, val durationMs: Long)

class AudioMark(val title: String, val startMs: Long)

/** One file (with the folder it was found in, if any) or a folder (with `dir`, the part that is this audiobook). */
class AudioSource(val kind: String, val file: FileRef?, val folder: FolderRef?, val dir: String?)

class AudiobookRecord(
    val id: String,
    val title: String,
    val author: String,
    val narrator: String,
    val tracks: List<AudioTrack>,
    /** Chapter marks of a single-file audiobook; empty means one chapter per file. */
    val marks: List<AudioMark>,
    val hasCover: Boolean,
    val coverSet: Long? = null,
    val added: Long,
    val opened: Long?,
    /** 0 to 1. */
    val progress: Double,
    val source: AudioSource,
    /** Where it was left, for when the player has no saved position of its own. */
    val resumeIndex: Int = -1,
    val resumePositionMs: Long = 0,
    val planned: Boolean = false,
    val missing: Boolean = false,
    val removed: Boolean = false,
    val finished: Boolean = false,
    val review: Review? = null,
    val finishedAt: Long? = null,
    val edited: Boolean = false,
    val startOver: Boolean = false,
) {
    /** The same audiobook with its files of these lengths, one for each. */
    fun withLengths(ms: List<Long>) = AudiobookRecord(id, title, author, narrator, tracks.zip(ms) { t, l -> AudioTrack(t.uri, t.name, t.title, l) }, marks, hasCover,
        coverSet, added, opened, progress, source, resumeIndex, resumePositionMs, planned, missing, removed, finished, review, finishedAt, edited, startOver)
}

class AudioBookmark(val id: String, val index: Int, val positionMs: Long, val chapter: String, val created: Long)
