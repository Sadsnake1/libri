package libri.core.audio

import libri.core.platform.FileRef
import libri.core.util.JS_SPACE
import libri.core.util.jsTrim
import libri.engine.util.NaturalOrder

/*
 * How a picked folder becomes audiobooks: one book of chapters, or a shelf of them (one M4B, one subfolder or one loose
 * MP3 per book).
 */

sealed class FolderGroup {
    /** One file that is a whole audiobook. */
    class Single(val file: FileRef) : FolderGroup()

    /** Several files that are the chapters of one audiobook; `dir` is their subfolder ("" for the top). */
    class Tracks(val dir: String, val album: String?, val files: List<FileRef>) : FolderGroup()
}

internal fun parentOf(path: String): String {
    val slash = path.lastIndexOf('/')
    return if (slash > 0) path.substring(0, slash) else ""
}

private fun pathOf(file: FileRef): String = file.path ?: file.name

private fun dirOf(file: FileRef): String = parentOf(pathOf(file))

/** A folder for one disc or part of a book: "CD1", "Disc 2", "Part 03", "Vol. 1", "1". */
private val DISC = Regex("(?:(?:cd|disc|disk|part|pt|volume|vol|book|tape|side)(?:$JS_SPACE|[._-])*[0-9]+[a-z]?|[0-9]{1,2})", RegexOption.IGNORE_CASE)

/** Those of them that are as often a series' books, each its own: "Book 1", "Volume 2". */
private val VOLUME = Regex("(?:volume|vol|book)(?:$JS_SPACE|[._-])*[0-9]+[a-z]?", RegexOption.IGNORE_CASE)

/** The folder of the book a file belongs to: disc and part folders count as their parent. */
fun bookDirOf(file: FileRef): String {
    var dir = dirOf(file)
    while (dir.isNotEmpty() && DISC.matches(jsTrim(dir.substring(dir.lastIndexOf('/') + 1)))) dir = parentOf(dir)
    return dir
}

/** Files bigger than this, not numbered like chapters, are taken for books of their own. */
private const val BOOK_SIZE = 40L * 1024 * 1024

private const val WORD = "[A-Za-z0-9_]"

/** A name that starts with a number or holds "chapter 3" and the like. */
private val TRACK_NAME = Regex(
    "^$JS_SPACE*\\(?[0-9]{1,4}(?!$WORD)|(?<!$WORD)(?:chapter|ch|track|part|pt|cd|disc|disk|kapitel|capitolul|chapitre)\\.?$JS_SPACE*[0-9]+",
    RegexOption.IGNORE_CASE,
)

private fun commonPrefixLength(names: List<String>): Int {
    val first = names.firstOrNull() ?: return 0
    var length = first.length
    for (name in names.drop(1)) {
        var i = 0
        while (i < length && i < name.length && name[i].lowercase() == first[i].lowercase()) i++
        length = i
    }
    return length
}

/** A file name's last extension, its dot included. */
internal val LAST_EXTENSION = Regex("\\.[^.]+\\z")

/** Whether files read as numbered chapters of one book ("01 - Intro.mp3", "Chapter 3.mp3", "MyBook - 02.mp3"). */
private fun looksLikeTracks(files: List<FileRef>): Boolean {
    if (files.size < 2) return false
    val names = files.map { it.name.replaceFirst(LAST_EXTENSION, "") }
    val numbered = names.count { TRACK_NAME.containsMatchIn(it) }
    return numbered * 2 >= names.size || commonPrefixLength(names) >= 6
}

private fun normalAlbum(album: String?): String = album?.let { jsTrim(it).lowercase() } ?: ""

private fun isM4b(file: FileRef): Boolean = file.name.lowercase().endsWith(".m4b")

private fun groupBy(files: List<FileRef>, keyOf: (FileRef) -> String): LinkedHashMap<String, MutableList<FileRef>> {
    val groups = LinkedHashMap<String, MutableList<FileRef>>()
    for (file in files) groups.getOrPut(keyOf(file)) { ArrayList() }.add(file)
    return groups
}

/** The non-M4B files by the folder of the book they belong to. */
private fun byBookDir(files: List<FileRef>) = groupBy(files.filter { !isM4b(it) }, ::bookDirOf)

/** Whether a book folder's files came from disc or part subfolders (then they are one book). */
private fun hasDiscs(files: List<FileRef>, dir: String): Boolean = files.any { dirOf(it) != dir }

/** The files of book folder `dir` by the numbered book or volume right under it ("Book 1"); by null those in none. */
private fun volumes(dir: String, files: List<FileRef>): Map<String?, List<FileRef>> = files.groupBy { f ->
    val under = if (dir.isEmpty()) dirOf(f) else dirOf(f).removePrefix(dir).removePrefix("/")
    under.substringBefore('/').takeIf { VOLUME.matches(jsTrim(it)) }
}

/**
 * The book folders with their files. Numbered books or volumes of one folder are apart, each its own, unless one album tag
 * says they are one: they are named as discs are, and as a series is.
 */
private fun bookDirs(files: List<FileRef>, albums: Map<String, String?>): List<Pair<String, List<FileRef>>> = byBookDir(files).flatMap { (dir, inDir) ->
    val volumes = volumes(dir, inDir)
    val named = volumes.filterKeys { it != null }.values.map { normalAlbum(albums[it.first().uri]) }
    if (named.size < 2 || named[0].isNotEmpty() && named.all { it == named[0] }) listOf(dir to inDir)
    else volumes.map { (name, its) -> (if (name == null) dir else if (dir.isEmpty()) name else "$dir/$name") to its }
}

/** The audiobooks of one book folder's non-M4B files. */
private fun planDir(dir: String, files: List<FileRef>, albums: Map<String, String?>): List<FolderGroup> {
    val first = files.firstOrNull() ?: return emptyList()
    fun albumOf(file: FileRef) = albums[file.uri]
    val oneBook = FolderGroup.Tracks(dir, albumOf(first), files)
    if (files.size == 1) return listOf(if (dir.isNotEmpty()) oneBook else FolderGroup.Single(first))
    if (looksLikeTracks(files) || hasDiscs(files, dir)) return listOf(oneBook)
    // Not numbered chapters: a shared album tag makes one book; the rest are books of their own, except in a subfolder
    // of small files, which are its chapters.
    val byAlbum = groupBy(files) { normalAlbum(albumOf(it)) }
    val untagged = byAlbum.remove("") ?: emptyList<FileRef>()
    val groups = ArrayList<FolderGroup>()
    if (untagged.isNotEmpty()) {
        val big = untagged.all { it.size > BOOK_SIZE }
        if (dir.isEmpty() || big || untagged.size == 1) for (file in untagged) groups += FolderGroup.Single(file)
        else groups += FolderGroup.Tracks(dir, null, untagged)
    }
    for (sameAlbum in byAlbum.values) {
        val one = sameAlbum.firstOrNull() ?: continue
        groups += if (sameAlbum.size == 1) FolderGroup.Single(one) else FolderGroup.Tracks(dir, albumOf(one), sameAlbum)
    }
    return groups
}

/**
 * Plans the audiobooks in a folder: every M4B is a book; each subfolder's files are one book; loose files at the top are
 * one book when they read as chapters, else grouped by album tag (`albums`, by file URI), untagged ones books of their own.
 */
fun planAudioFolder(files: List<FileRef>, albums: Map<String, String?> = emptyMap()): List<FolderGroup> {
    val sorted = files.sortedWith { a, b -> NaturalOrder.compare(pathOf(a), pathOf(b)) }
    val groups = ArrayList<FolderGroup>()
    for (file in sorted) if (isM4b(file)) groups += FolderGroup.Single(file)
    for ((dir, inDir) in bookDirs(sorted, albums)) groups += planDir(dir, inDir, albums)
    // In name order, so books are added as the folder shows them.
    fun sortPath(group: FolderGroup): String = when (group) {
        is FolderGroup.Tracks -> if (group.dir.isNotEmpty()) group.dir else group.files.firstOrNull()?.let(::pathOf) ?: ""
        is FolderGroup.Single -> pathOf(group.file)
    }
    return groups.sortedWith { a, b -> NaturalOrder.compare(sortPath(a), sortPath(b)) }
}

/** The files whose album tags planning needs: those in folders where the names do not read as chapters, and the first of each numbered volume. */
fun needsAlbums(files: List<FileRef>): List<FileRef> {
    val volumes = byBookDir(files).flatMap { (dir, inDir) -> volumes(dir, inDir).filterKeys { it != null }.values.takeIf { it.size > 1 }?.map { it.first() } ?: emptyList() }
    val unnumbered = bookDirs(files, emptyMap()).flatMap { (dir, inDir) -> if (inDir.size > 1 && !looksLikeTracks(inDir) && !hasDiscs(inDir, dir)) inDir else emptyList() }
    return (volumes + unnumbered).distinct()
}

/** The author a folder layout suggests: "Author/Book" gives "Author". */
fun authorFromDir(dir: String): String {
    val parts = dir.split('/').filter { it.isNotEmpty() }
    return parts.getOrNull(parts.size - 2) ?: ""
}
