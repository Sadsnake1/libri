package libri.engine.book

import libri.engine.io.BookError

/** What the reading screen is told. Every call comes through [Work.main]. */
interface ReaderListener {
    /** The page to show and its neighbors (null at the book's ends, or while still being made). May come twice: the page alone, then with its neighbors and number. */
    fun onPages(previous: Page?, current: Page, next: Page?)

    /** Scrolled text's opening: the saved line begins `top` px down `page`, told right after the pages that bring it. */
    fun onLine(page: Page, top: Float) {}

    /** The page index grew: `known` of `total` chapters. Page numbers appear when it is complete. */
    fun onIndexed(known: Int, total: Int)

    fun onError(error: BookError)

    /** A chapter that cannot be laid out is passed over: `count` such so far in this book, each told once. */
    fun onPassedOver(count: Int) {}

    /** A chapter of `bytes` bytes ran out of memory as it was laid out (told in [onPassedOver] too), for the crash log. */
    fun onChapterTooLarge(bytes: Long) {}
}
