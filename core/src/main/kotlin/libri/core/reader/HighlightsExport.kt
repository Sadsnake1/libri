package libri.core.reader

import libri.core.util.JS_SPACE_RUN
import libri.core.util.jsTrim
import libri.core.util.shortDate
import java.util.TimeZone

class ExportedHighlight(
    val text: String,
    val chapter: String,
    /** Where it is in the book, 0..1: the order they go in. */
    val fraction: Double,
    /** Epoch ms. */
    val created: Long,
)

private val REFUSED = Regex("[\\\\/:*?\"<>|]+")
private val LINE_BREAK = Regex("\\r?\\n")

/** A file name from a title: no characters a phone's folders refuse, never empty. */
fun exportFileName(title: String, what: String): String {
    val printable = buildString(title.length) { for (c in title) append(if (c.code < 32) ' ' else c) }
    val safe = jsTrim(printable.replace(REFUSED, " ").replace(JS_SPACE_RUN, " ")).take(80)
    return "${safe.ifEmpty { "Book" }} $what.md"
}

/** Each line of a quote behind "> ", blank lines kept inside the quote. */
private fun quote(text: String): String =
    jsTrim(text).split(LINE_BREAK).joinToString("\n") { line -> if (jsTrim(line).isNotEmpty()) "> ${jsTrim(line)}" else ">" }

/** A book's highlights as Markdown: title and author, then in reading order under each chapter, quoted and dated. */
fun highlightsMarkdown(title: String, author: String, highlights: List<ExportedHighlight>, now: Long, zone: TimeZone = TimeZone.getDefault()): String {
    val count = "${highlights.size} ${if (highlights.size == 1) "highlight" else "highlights"}"
    val lines = ArrayList<String>()
    lines.add("# $title")
    if (author.isNotEmpty()) lines.addAll(listOf("", author))
    lines.addAll(listOf("", "$count, from Libri on ${shortDate(now, true, zone)}."))
    var chapter: String? = null
    for (h in highlights.sortedWith { a, b -> (a.fraction - b.fraction).let { if (it < 0) -1 else if (it > 0) 1 else 0 } }) {
        val name = jsTrim(h.chapter)
        if (name != chapter) {
            chapter = name
            lines.addAll(listOf("", "## ${name.ifEmpty { "Untitled" }}"))
        }
        lines.addAll(listOf("", quote(h.text), "", "_${shortDate(h.created, true, zone)}_"))
    }
    return "${lines.joinToString("\n")}\n"
}
