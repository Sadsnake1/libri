package libri.core.library

import libri.core.model.AudiobookRecord
import libri.core.model.BookRecord
import libri.core.util.JS_SPACE
import libri.core.util.JS_SPACE_RUN
import java.text.CollationKey
import java.text.Collator
import java.text.Normalizer

/** A shelf's order (sortShelf), as stored. UNREAD and STATUS are older versions' (parseShelfSort). */
object ShelfSort {
    const val RECENT = "recent"
    const val ADDED = "added"
    const val UNREAD = "unread"
    const val TITLE = "title"
    const val AUTHOR = "author"
    const val PROGRESS = "progress"
    const val STATUS = "status"
    const val SIZE = "size"
}

/** The Read shelf's names (shelfSortLabel for either shelf), short enough for their boxes in Sort and filter. */
val SHELF_SORT_LABELS: Map<String, String> = linkedMapOf(
    ShelfSort.RECENT to "Read",
    ShelfSort.ADDED to "Date",
    ShelfSort.TITLE to "Title",
    ShelfSort.AUTHOR to "Author",
    ShelfSort.PROGRESS to "Progress",
    ShelfSort.SIZE to "File size",
)

fun shelfSortLabel(by: String, listening: Boolean): String =
    if (listening && by == ShelfSort.RECENT) "Played" else SHELF_SORT_LABELS[by] ?: ""

/** The only orders a shelf can be on. */
val SHELF_SORT_MENU: List<String> = listOf(ShelfSort.RECENT, ShelfSort.ADDED, ShelfSort.TITLE, ShelfSort.AUTHOR, ShelfSort.PROGRESS, ShelfSort.SIZE)

data class SortChoice(val by: String, val reversed: Boolean)

/** Another order comes its usual way round; the chosen one is turned round. */
fun tapSort(chosen: SortChoice, tapped: String): SortChoice = SortChoice(tapped, tapped == chosen.by && !chosen.reversed)

/** Each sort's direction in words: as it comes, and turned round. */
private val DIRECTION_WORDS: Map<String, Pair<String, String>> = mapOf(
    ShelfSort.RECENT to ("newest first" to "oldest first"),
    ShelfSort.ADDED to ("newest first" to "oldest first"),
    ShelfSort.TITLE to ("A to Z" to "Z to A"),
    ShelfSort.AUTHOR to ("A to Z" to "Z to A"),
    ShelfSort.PROGRESS to ("most first" to "least first"),
    ShelfSort.SIZE to ("largest first" to "smallest first"),
)

/** "Title, A to Z". */
fun sortWords(by: String, reversed: Boolean, listening: Boolean): String {
    val direction = DIRECTION_WORDS[by]?.let { if (reversed) it.second else it.first }
    return if (direction != null) "${shelfSortLabel(by, listening)}, $direction" else shelfSortLabel(by, listening)
}

data class ShelfDiffers(val sort: Boolean, val filter: Boolean)

/** What differs from the usual (Read its usual way round, and All). */
fun shelfDiffers(by: String, reversed: Boolean, filter: String, hiddenTypes: Collection<String> = emptyList()): ShelfDiffers =
    ShelfDiffers(sort = by != ShelfSort.RECENT || reversed, filter = filter != ShelfFilter.ALL || hiddenTypes.isNotEmpty())

/** An audiobook's type on the Listen shelf, from its file's (or first track's) name: "m4b", "mp3"; "audio" for none. */
fun audioType(fileName: String): String = extOf(fileName).ifEmpty { "audio" }

/** The kinds the Read shelf can show or leave out, in the sheet's order. FBZ counts as FB2, AZW as MOBI. */
val SHELF_TYPES: List<String> = listOf("epub", "pdf", "cbz", "fb2", "mobi")

val SHELF_TYPE_LABELS: Map<String, String> = linkedMapOf("epub" to "EPUB", "pdf" to "PDF", "cbz" to "CBZ", "fb2" to "FB2", "mobi" to "MOBI")

fun shelfType(format: String): String = when (format) {
    "fbz" -> "fb2"
    "azw", "azw3" -> "mobi"
    else -> format
}

object ShelfView {
    const val GRID = "grid"
    const val LIST = "list"
}

object ShelfFilter {
    const val ALL = "all"
    const val READING = "reading"
    const val NOT = "not"
    const val FINISHED = "finished"
    val VALUES = listOf(ALL, READING, NOT, FINISHED)
}

val SHELF_FILTER_LABELS: Map<String, String> = linkedMapOf(
    ShelfFilter.ALL to "All",
    ShelfFilter.READING to "Reading",
    ShelfFilter.NOT to "Not started",
    ShelfFilter.FINISHED to "Finished",
)

val AUDIO_FILTER_LABELS: Map<String, String> = LinkedHashMap(SHELF_FILTER_LABELS).apply { put(ShelfFilter.READING, "Listening") }

/** What a shelf's order reads of a book or an audiobook (sortable()). */
interface Sortable {
    val title: String
    val author: String
    val added: Long
    val opened: Long?
    val progress: Double
    /** Marked finished by hand. */
    val finished: Boolean get() = false
    val finishedAt: Long? get() = null
    /** File size (itemBytes), or null when unknown. */
    val bytes: Long? get() = null
}

private class Shelved(
    override val title: String,
    override val author: String,
    override val added: Long,
    override val opened: Long?,
    override val progress: Double,
    override val finished: Boolean,
    override val finishedAt: Long?,
    override val bytes: Long?,
) : Sortable

fun sortable(book: BookRecord): Sortable =
    Shelved(book.title, book.author, book.added, book.opened, book.progress, book.finished, book.finishedAt, itemBytes(book))

fun sortable(audiobook: AudiobookRecord): Sortable =
    Shelved(audiobook.title, audiobook.author, audiobook.added, audiobook.opened, audiobook.progress, audiobook.finished, audiobook.finishedAt, itemBytes(audiobook))

/** A ShelfFilter: finished (by hand or to the end), never opened, or being read. */
fun shelfState(item: Sortable): String {
    if (isFinished(item)) return ShelfFilter.FINISHED
    return if (item.opened == null && item.progress <= 0) ShelfFilter.NOT else ShelfFilter.READING
}

/** Progress from which a book counts as finished. */
const val FINISHED = 0.995

/** All the way when marked finished by hand. */
fun doneProgress(item: Sortable): Double = if (item.finished) 1.0 else item.progress

fun isFinished(item: Sortable): Boolean = doneProgress(item) >= FINISHED

/**
 * The `finishedAt` an item taken off keeps (with `finished` set), so it stays in Reviews whatever else is cleared; null
 * when not finished.
 */
fun finishedMark(item: Sortable): Long? {
    if (!isFinished(item)) return null
    return item.finishedAt ?: item.opened ?: item.added
}

/** Latin letters that do not decompose into a plain letter and a mark. */
private val PLAIN_LETTER: Map<String, String> = mapOf("Ł" to "L", "Ø" to "O", "Æ" to "A", "Œ" to "O", "Đ" to "D", "Ð" to "D", "Þ" to "T", "ß" to "S", "ı" to "I")

private val LETTER_OR_DIGIT = Regex("[\\p{L}\\p{N}]")

/** The letter a title or an author files under: the first without its marks ("Ștefan" under S), # for a digit or another alphabet. */
fun indexLetter(text: String): String {
    val first = LETTER_OR_DIGIT.find(text)?.value ?: ""
    val plain = (PLAIN_LETTER[first] ?: PLAIN_LETTER[first.uppercase()] ?: Normalizer.normalize(first, Normalizer.Form.NFD).take(1)).uppercase()
    return if (plain.length == 1 && plain[0] in 'A'..'Z') plain else "#"
}

fun itemBytes(book: BookRecord): Long? = book.file.size.takeIf { it >= 0 }

/** Known only for an audiobook of one file. */
fun itemBytes(audiobook: AudiobookRecord): Long? =
    if (audiobook.source.kind == "file") audiobook.source.file?.size?.takeIf { it >= 0 } else null

/** "2.4 MB", "830 KB", "1.2 GB". */
fun sizeLabel(bytes: Long): String {
    if (bytes >= 1_000_000_000) return "${toFixed(bytes / 1_000_000_000.0, 1)} GB"
    if (bytes >= 1_000_000) return "${toFixed(bytes / 1_000_000.0, if (bytes >= 100_000_000) 0 else 1)} MB"
    return "${maxOf(1L, Math.round(bytes / 1000.0))} KB"
}

/**
 * `x` (0 or more) with `digits` (0 or 1) decimals as JavaScript's toFixed: the double's exact value rounded half up
 * ("%.1f" differs at a tie).
 */
private fun toFixed(x: Double, digits: Int): String {
    val scale = if (digits == 0) 1L else 10L
    val n = if (x <= 0.0) {
        0L
    } else {
        val mantissa = (java.lang.Double.doubleToRawLongBits(x) and 0x000FFFFFFFFFFFFFL) or 0x0010000000000000L
        val shift = 52 - Math.getExponent(x)
        when {
            shift <= 0 -> (mantissa shl -shift) * scale
            shift > 62 -> 0L
            else -> (mantissa * scale + (1L shl (shift - 1))) shr shift
        }
    }
    return if (digits == 0) "$n" else "${n / 10}.${n % 10}"
}

/**
 * Titles and authors compared in the device's language, case and marks aside, numbers by value. One per sort: a
 * collator may not be shared between threads.
 */
private class ShelfCollator {
    private val collator: Collator = Collator.getInstance().apply {
        strength = Collator.PRIMARY
        decomposition = Collator.CANONICAL_DECOMPOSITION
    }

    fun key(text: String): CollationKey = collator.getCollationKey(numbered(text))

    /**
     * java.text cannot compare numbers by value, so each digit run is rewritten as its count's length, its count, its
     * digits without leading zeros ("7" is "117", "10" is "1210", "007" is "7").
     */
    private fun numbered(text: String): String {
        if (text.none { it in '0'..'9' }) return text
        val out = StringBuilder(text.length + 8)
        var i = 0
        while (i < text.length) {
            if (text[i] !in '0'..'9') {
                out.append(text[i++])
                continue
            }
            var from = i
            while (i < text.length && text[i] in '0'..'9') i++
            while (from < i - 1 && text[from] == '0') from++
            val count = (i - from).toString()
            out.append(count.length).append(count).append(text, from, i)
        }
        return out.toString()
    }
}

/** An item being sorted, its collation keys worked out once. */
private class Row<T>(val item: T, val s: Sortable, private val collator: ShelfCollator) {
    private var titleKey: CollationKey? = null
    private var authorKey: CollationKey? = null
    val author: String = s.author.trim()
    /** Filed under # (set only for the sorts that need it). */
    var titleHash = false
    var authorHash = false

    fun title(): CollationKey = titleKey ?: collator.key(s.title).also { titleKey = it }
    fun authorKey(): CollationKey = authorKey ?: collator.key(author).also { authorKey = it }
}

private inline fun Int.ifTied(next: () -> Int): Int = if (this != 0) this else next()

/** NaN is a tie. */
private fun signOf(d: Double): Int = if (d > 0) 1 else if (d < 0) -1 else 0

/**
 * A shelf in the chosen order; an unknown sort leaves it as it is. Never-opened books come after opened ones in
 * `recent`; `title` and `author` file # (a digit, another alphabet) after Z, and `author` puts books without one last.
 */
fun <T> sortShelf(items: List<T>, by: String, of: (T) -> Sortable): List<T> {
    val collator = ShelfCollator()
    val rows = items.map { Row(it, of(it), collator) }
    val title = Comparator<Row<T>> { a, b -> a.title().compareTo(b.title()) }
    val added = Comparator<Row<T>> { a, b -> b.s.added.compareTo(a.s.added).ifTied { title.compare(a, b) } }
    val opened = Comparator<Row<T>> { a, b -> (b.s.opened ?: 0L).compareTo(a.s.opened ?: 0L).ifTied { added.compare(a, b) } }
    val order: Comparator<Row<T>> = when (by) {
        ShelfSort.RECENT -> opened
        ShelfSort.ADDED -> added
        ShelfSort.TITLE -> {
            // Found once, not at every comparison: several times faster on a large shelf.
            for (row in rows) row.titleHash = indexLetter(row.s.title) == "#"
            Comparator { a, b -> a.titleHash.compareTo(b.titleHash).ifTied { title.compare(a, b) } }
        }
        ShelfSort.SIZE -> Comparator { a, b -> (b.s.bytes ?: -1L).compareTo(a.s.bytes ?: -1L).ifTied { title.compare(a, b) } }
        ShelfSort.AUTHOR -> {
            for (row in rows) row.authorHash = indexLetter(row.author) == "#"
            Comparator { a, b ->
                if (a.author.isEmpty() != b.author.isEmpty()) {
                    if (a.author.isNotEmpty()) -1 else 1
                } else {
                    a.authorHash.compareTo(b.authorHash).ifTied { a.authorKey().compareTo(b.authorKey()) }.ifTied { title.compare(a, b) }
                }
            }
        }
        ShelfSort.PROGRESS -> Comparator { a, b -> signOf(doneProgress(b.s) - doneProgress(a.s)).ifTied { title.compare(a, b) } }
        else -> return items.toList()
    }
    return rows.sortedWith(order).map { it.item }
}

/** A stored sort, or the fallback; an older version's sort the menu lacks reads as the nearest it has. */
fun parseShelfSort(value: Any?, fallback: String): String {
    if (value == ShelfSort.STATUS) return ShelfSort.PROGRESS
    if (value == ShelfSort.UNREAD || value == "series" || value == "collection") return ShelfSort.RECENT
    return SHELF_SORT_MENU.find { it == value } ?: fallback
}

private val BETWEEN_AUTHORS = Regex("$JS_SPACE*;$JS_SPACE*|$JS_SPACE+&$JS_SPACE+|$JS_SPACE+[aA][nN][dD]$JS_SPACE+")
private val LAST_FIRST = Regex("([^,]+),$JS_SPACE*([^,]+)")

/** The people in an author field: "A and B", "A & B", "A; B", and "Lamott, Anne" as Anne Lamott (a short last name). */
fun authorNames(field: String): List<String> =
    field.split(BETWEEN_AUTHORS)
        .map { part ->
            val name = part.trim().replace(JS_SPACE_RUN, " ")
            val match = LAST_FIRST.matchEntire(name)
            val last = match?.groupValues?.get(1) ?: ""
            val first = match?.groupValues?.get(2) ?: ""
            if (last.isNotEmpty() && last.split(' ').size <= 2) "${first.trim()} ${last.trim()}" else name
        }
        .filter { it.isNotEmpty() }

/** Distinct authors (case aside) across the items. */
fun <T> countAuthors(items: List<T>, author: (T) -> String): Int {
    val people = HashSet<String>()
    for (item in items) for (name in authorNames(author(item))) people.add(name.lowercase())
    return people.size
}

/** The one opened last, finished or not. */
fun <T : Any> toContinue(items: List<T>, opened: (T) -> Long?): T? {
    var latest: T? = null
    var latestOpened = 0L
    for (item in items) {
        val at = opened(item) ?: continue
        if (latest == null || at > latestOpened) {
            latest = item
            latestOpened = at
        }
    }
    return latest
}
