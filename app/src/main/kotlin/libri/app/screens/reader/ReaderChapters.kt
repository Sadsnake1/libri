package libri.app.screens.reader

import libri.app.kit.Strings
import libri.engine.book.ContentsEntry
import libri.engine.book.Page

/*
 * Where the chapter keys of a book of text go: by contents entries when the page knows its entry, else by the files the
 * contents name.
 */

/**
 * The contents with a row for the book's first page (the cover) before them, unless the first row is already that page
 * or there are no contents.
 */
internal fun ReaderScreen.withStart(own: List<ContentsEntry>): List<ContentsEntry> {
    val start = startRow(own, book.hasCover) ?: return own
    return listOf(start) + own
}

/** The row [withStart] puts before the book's own contents `own`, or null when it puts none. */
internal fun startRow(own: List<ContentsEntry>, hasCover: Boolean): ContentsEntry? {
    val first = own.firstOrNull { it.chapter >= 0 } ?: return null
    if (first.chapter == 0 && first.fragment == null && first.title.trim().contains(COVER_WORD, ignoreCase = true)) return null
    return ContentsEntry(if (hasCover) Strings.Reader.COVER else Strings.Reader.BOOK_START, 0, null, 0)
}

private const val COVER_WORD = "cover"

/**
 * The entry a chapter key goes to from page `p`: entries with a place at any depth, in list order. Back goes to the
 * start of the one read, or from its start to the one before anything else starting on that page (a part and its first
 * chapter often share one). Null at the book's ends.
 */
internal fun ReaderScreen.entryStep(p: Page, way: Int): Int? = entryStep(contents, p, way)

internal fun entryStep(contents: List<ContentsEntry>, p: Page, way: Int): Int? {
    if (p.entry !in contents.indices) return null
    val placed = contents.indices.filter { contents[it].chapter >= 0 }
    val own = placed.lastOrNull { it <= p.entry }
    return if (way < 0) {
        if (own != null && (!p.entryOpens || own < p.entry)) own
        else placed.lastOrNull { it < (if (p.entryFirst >= 0) minOf(p.entryFirst, own ?: p.entry) else own ?: p.entry) }
    } else placed.firstOrNull { it > p.entry }
}

/** The book's files the `contents` start entries in, each once, in order. */
internal fun entryChapters(contents: List<ContentsEntry>): List<Int> = contents.map { it.chapter }.filter { it >= 0 }.distinct().sorted()

internal fun ReaderScreen.previousChapterOf(p: Page): Int? = previousChapterOf(contents, p)

internal fun previousChapterOf(contents: List<ContentsEntry>, p: Page): Int? {
    val starts = entryChapters(contents)
    val own = starts.lastOrNull { it <= p.chapter }
    // Inside a chapter, back to its start; at its start, the one before.
    if (own != null && (own < p.chapter || p.index > 0)) return own
    return starts.lastOrNull { it < p.chapter }
}

internal fun ReaderScreen.nextChapterOf(p: Page): Int? = nextChapterOf(contents, p)

internal fun nextChapterOf(contents: List<ContentsEntry>, p: Page): Int? = entryChapters(contents).firstOrNull { it > p.chapter }

/** The name of the chapter after page `p`'s, where scrolled text pulled past its end goes; null at the book's end. */
internal fun ReaderScreen.chapterNameAfter(p: Page): String? {
    if (p.entry in contents.indices) return entryStep(p, 1)?.let { i -> contents[i].title.trim().ifEmpty { Strings.Reader.chapter(contents[i].chapter + 1) } }
    val c = fileAfter(p) ?: return null
    return chapterTitle(c).ifEmpty { Strings.Reader.chapter(c + 1) }
}

/** Opens the chapter after page `p`'s at its top: a turn on, not a jump to come back from. */
internal fun ReaderScreen.goToChapterAfter(p: Page) {
    if (p.entry in contents.indices) { entryStep(p, 1)?.let { reader?.goToEntry(it) }; return }
    fileAfter(p)?.let { reader?.goToChapter(it, null) }
}

private fun ReaderScreen.fileAfter(p: Page): Int? = fileAfter(contents, p, text?.chapterCount ?: 0)

/** The book's file after page `p`'s that the `contents` start, else, with no contents, its next of `files`; null at the end. */
internal fun fileAfter(contents: List<ContentsEntry>, p: Page, files: Int): Int? =
    nextChapterOf(contents, p) ?: (p.chapter + 1).takeIf { contents.none { it.chapter >= 0 } && it < files }
