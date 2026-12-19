package libri.app.screens.reader

import android.graphics.Bitmap
import android.graphics.Color
import libri.app.kit.Strings
import libri.core.model.Bookmark
import libri.core.model.Highlight
import libri.engine.book.ContentsEntry
import libri.engine.book.SearchHit

/** Contents and Search for a PDF or a comic. */
internal class PagedContents(private val screen: PagedScreen) : ContentsHost, SearchHost {
    override val entries: List<ContentsEntry> get() = screen.contents
    override val chapterNow: Int get() = screen.shown

    override val bookTitle: String get() = screen.book.title
    override val bookAuthor: String get() = screen.book.author
    override val fractionNow: Double get() = if (screen.count > 0 && screen.shown >= 0) (screen.shown + 1.0) / screen.count else 0.0
    override val wasAtShare: Double? get() = screen.wayBack
    override val canPrevious: Boolean get() = screen.shown >= 0 && (if (screen.comic != null) screen.shown > 0 else screen.previousStart(screen.shown) != null)
    override val canNext: Boolean get() = screen.shown >= 0 && (if (screen.comic != null) screen.shown < screen.count - 1 else screen.nextStart(screen.shown) != null)

    /** The outline entry the page is under, else "Page 4 of 40". */
    override val placeWords: String get() =
        (if (screen.comic != null) "" else screen.outlineTitle(screen.shown)).ifEmpty { Strings.Reader.pageOf(screen.shown + 1, screen.count) }

    override fun watchPlace(moved: (() -> Unit)?) { screen.placeWatch = moved }

    override fun seeking(fraction: Double) = screen.seeking(fraction)

    override fun seek(fraction: Double) = screen.seek(fraction)

    override fun chapterStep(way: Int) = screen.chapterStep(way)

    override fun goToEntry(entry: ContentsEntry) {
        if (entry.chapter in 0 until screen.count) screen.goTo(entry.chapter) else screen.host.toast(Strings.Paged.NOWHERE)
    }

    override val bookmarks: List<Bookmark> get() = screen.marks.bookmarks
    override val highlights: List<Highlight> get() = screen.marks.highlights
    override val showsHighlights: Boolean get() = screen.marks.highlights.isNotEmpty()
    override val pageCount: Int get() = if (screen.pages != null) screen.count else 0
    override val pageNow: Int get() = screen.shown.coerceAtLeast(0)
    override fun pageThumb(i: Int, w: Int, wanted: () -> Boolean, done: (Bitmap?) -> Unit) {
        val p = screen.pages ?: return done(null)
        p.thumbnail(i, w, wanted, done)
    }
    override fun pageAspect(i: Int): Float = screen.pages?.aspectOf(i, 1.41f) ?: 1.41f
    override val pagesDark: Boolean get() = screen.pdfDark()
    override fun goToPage(i: Int) = screen.goTo(i)
    override fun removeBookmark(id: String) = screen.marks.remove(listOf(id))
    override fun removeHighlight(id: String) = screen.marks.removeHighlight(id)

    override fun goToMark(cfi: String) {
        val i = screen.pageOfPlace(cfi)
        if (i < 0) return
        if (screen.bars.shown) screen.showBars(false)
        screen.goTo(i)
    }

    override fun pageNumberOf(entry: ContentsEntry): Int? = if (screen.isPdf && entry.chapter >= 0) entry.chapter + 1 else null

    override fun bookmarkWords(b: Bookmark): String = b.excerpt.ifEmpty { screen.pageOfPlace(b.cfi).takeIf { it >= 0 }?.let { Strings.Paged.page(it + 1) } ?: "…" }

    override fun shareHighlights() = HighlightsShare.open(screen.host, screen.book, screen.marks.highlights)

    // ---- search (a PDF's) ----

    override val searchState = SearchState()
    private var foundRun = 0

    override fun search(query: String, hit: (SearchHit) -> Unit, done: (Int) -> Unit) {
        val f = screen.finder ?: return done(0)
        f.start(query, screen.pages?.page ?: 0, hit, done)
    }

    override fun stopSearch() { screen.finder?.stop() }

    override val textUnread: Boolean get() = screen.finder?.textUnread == true

    /** Over a page's finds: the page and its outline entry. */
    override fun titleOf(hit: SearchHit): String {
        val title = screen.outlineTitle(hit.chapter)
        return if (title.isEmpty()) Strings.Paged.page(hit.chapter + 1) else Strings.Paged.pageIn(title, hit.chapter + 1)
    }

    /** Goes to the find's page and outlines it for [OUTLINE_MS]. */
    override fun goToFound(hit: SearchHit) {
        val p = screen.pages ?: return
        val i = screen.pageOfPlace(hit.cfi)
        if (i < 0) return
        if (screen.bars.shown) screen.showBars(false)
        screen.goTo(i)
        val boxes = screen.finder?.boxesOf(hit.cfi) ?: return
        if (boxes.isEmpty()) return
        val run = ++foundRun
        p.outlineFound(i, boxes, if (screen.pdfDark()) 0xFFE6E6E6.toInt() else Color.BLACK)
        screen.app.threads.later(OUTLINE_MS) { if (run == foundRun && !screen.closed) p.clearFound() }
    }

    private companion object {
        const val OUTLINE_MS = 4000L
    }
}
