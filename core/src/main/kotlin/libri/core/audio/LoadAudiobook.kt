package libri.core.audio

import libri.core.model.AudioTrack
import libri.core.model.AudiobookRecord
import libri.core.platform.Audio
import libri.core.platform.AudioItem
import libri.core.platform.ChapterMark
import libri.core.platform.Files
import libri.core.platform.OpenRequest
import libri.core.platform.PlayerState
import libri.core.platform.SavedPosition
import kotlin.math.floor

/* Loading an audiobook into the player where it was left. */

interface ReadsFiles {
    fun canRead(uri: String): Boolean
}

fun readsFiles(files: Files): ReadsFiles = object : ReadsFiles {
    override fun canRead(uri: String): Boolean = files.canRead(listOf(uri)).firstOrNull() ?: true
}

/**
 * Whether the player can open the audiobook's files, judged by the one it starts with: false where it cannot open them
 * at all (access taken back, files moved).
 */
fun playable(files: ReadsFiles, tracks: List<String>, index: Int): Boolean {
    val first = tracks.getOrNull(index) ?: tracks.firstOrNull() ?: return false
    // A phone that cannot say is taken at its word: the player tries.
    return runCatching { files.canRead(first) }.getOrDefault(true)
}

/** Why a file of an audiobook would not open. */
enum class FileTrouble {
    /** It can be read: the file itself is damaged, or what stopped it has passed. */
    NONE,
    /** This file is gone while the book's other files are still there. */
    GONE,
    /** None of them can be read: access taken back, or all moved. */
    NO_ACCESS,
}

/** Why file `index` would not play. Only a few neighbors are asked: a folder may hold hundreds of files. */
fun fileTrouble(files: ReadsFiles, tracks: List<String>, index: Int): FileTrouble {
    if (tracks.isEmpty()) return FileTrouble.NO_ACCESS
    val at = index.coerceIn(0, tracks.size - 1)
    if (playable(files, tracks, at)) return FileTrouble.NONE
    val others = listOf(at + 1, at - 1, 0, tracks.size - 1).distinct().filter { it in tracks.indices && it != at }
    return if (others.any { playable(files, tracks, it) }) FileTrouble.GONE else FileTrouble.NO_ACCESS
}

/**
 * Where an audiobook starts and at what speed: the player's memory (`saved`), else the record's place, else the start;
 * the speed likewise, else `recordSpeed`, else 1.0×, rounded to tenths. A book set to start over ignores `saved`.
 */
fun startOf(book: AudiobookRecord, saved: SavedPosition?, recordSpeed: Float? = null): SavedPosition {
    val kept = if (book.startOver) null else saved
    val resume = book.resumeIndex >= 0
    val index = kept?.index ?: if (resume) book.resumeIndex else 0
    val positionMs = kept?.positionMs ?: if (resume) book.resumePositionMs else 0L
    val speed = kept?.speed ?: recordSpeed?.takeIf { it in 0.5f..3f } ?: 1f
    return SavedPosition(index, positionMs, (floor(speed * 10.0 + 0.5) / 10).toFloat())
}

/** What the player is asked to open for an audiobook starting at `start`. */
fun openRequestOf(book: AudiobookRecord, start: SavedPosition, chosen: Boolean = false): OpenRequest = OpenRequest(
    id = book.id,
    title = book.title,
    author = book.author,
    items = book.tracks.map { t -> AudioItem(t.uri, t.title) },
    chapters = if (book.tracks.size == 1) book.marks.map { ChapterMark(it.title, it.startMs) } else emptyList(),
    startIndex = start.index,
    startMs = start.positionMs,
    speed = start.speed,
    chosen = chosen,
)

class LoadedAudiobook(
    val state: PlayerState,
    /** Its files can be opened. */
    val readable: Boolean,
)

/**
 * Loads an audiobook paused where it was left, or at `at` when a place was chosen first; null once `canceled`. One whose
 * files cannot be opened is loaded all the same, for its place to show, and says so.
 */
fun loadAudiobook(
    audio: Audio,
    files: ReadsFiles,
    book: AudiobookRecord,
    recordSpeed: Float? = null,
    at: SavedPosition? = null,
    canceled: () -> Boolean = { false },
): LoadedAudiobook? {
    val start = at ?: startOf(book, if (book.startOver) null else audio.savedPosition(book.id), recordSpeed)
    if (canceled()) return null
    val readable = playable(files, book.tracks.map(AudioTrack::uri), start.index)
    if (canceled()) return null
    val state = audio.open(openRequestOf(book, start, chosen = at != null))
    return LoadedAudiobook(state, readable)
}

/** How close to the last file's end a stopped player counts as at the end of the book, in ms. */
private const val END_SLACK_MS = 1000L

/**
 * Heard to its end and nothing plays: the player says it ended, or stands at the last file's end (a player that let go
 * of its file, or a book opened where it ended, does not say so).
 */
fun heardToEnd(s: PlayerState): Boolean =
    s.count > 0 && !s.playing &&
        (s.ended || s.index == s.count - 1 && s.durationMs > 0 && s.positionMs >= s.durationMs - END_SLACK_MS)
