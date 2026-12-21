package libri.app.screens.stats

import libri.app.kit.Confirm
import libri.app.kit.Strings
import libri.app.shell.App
import libri.app.shell.MainActivity
import libri.core.audio.Audiobooks
import libri.core.library.Library
import libri.core.model.Review
import libri.core.stats.FinishedItem
import libri.core.stats.FinishedKind
import libri.core.stats.finishedItems

/**
 * Loading and changing finished books and audiobooks. Each call taking a [Library] and [Audiobooks] is what the one
 * taking the [App] does, for tests; all but [unfinishAll], [removeAll], [deleteAll] and [rate] run on the database thread.
 */
object FinishedParts {
    /** Back on the shelf where they were, reviews kept (those taken off the shelf are left as they are); `done` when any was. */
    fun unfinishAll(host: MainActivity, items: List<FinishedItem>, done: () -> Unit) {
        host.app.threads.load({ unfinish(host.app, items) }) { marked -> if (marked > 0) done() }
    }

    /** Asks once, then the stars of those that have any go, their books staying in Reviews; `done` once they are gone. */
    fun removeAll(host: MainActivity, items: List<FinishedItem>, done: () -> Unit) {
        val rated = items.filter(::reviewed)
        if (rated.isEmpty()) return
        val single = rated.size == 1
        val question = if (single) Strings.Reviews.REMOVE_ONE else Strings.Reviews.removeMany(rated.size)
        Confirm(host, question, Strings.Reviews.REMOVE, Strings.Reviews.CANCEL).show { yes ->
            if (!yes) return@show
            host.app.threads.load({ for (item in rated) saveReview(host.app, item, null) }) {
                host.toast(if (single) Strings.Reviews.REMOVED_ONE else Strings.Reviews.removedMany(rated.size))
                done()
            }
        }
    }

    /** Whether an item has a review to remove: its stars. */
    fun reviewed(item: FinishedItem): Boolean = item.stars > 0

    /** Asks once, then each review goes, and its book or audiobook leaves Reviews; `done` once they are gone. */
    fun deleteAll(host: MainActivity, items: List<FinishedItem>, done: () -> Unit) {
        val first = items.firstOrNull() ?: return
        val single = items.size == 1
        val question = if (single) Strings.Reviews.DELETE_ONE else Strings.Reviews.deleteMany(items.size)
        val what = if (single) Strings.Reviews.deleteOneWhat(first.title, first.gone) else Strings.Reviews.DELETE_MANY_WHAT
        Confirm(host, "$question\n\n${Strings.Reviews.cannotUndo(what)}", Strings.Reviews.DELETE, Strings.Reviews.CANCEL).show { yes ->
            if (!yes) return@show
            host.app.threads.load({ deleteReviews(host.app, items) }) {
                host.toast(if (single) Strings.Reviews.DELETED_ONE else Strings.Reviews.deletedMany(items.size))
                done()
            }
        }
    }

    /** The finished books and audiobooks of the kinds shown, newest first, those taken off the shelf too (their reviews stay). */
    fun load(app: App): List<FinishedItem> {
        val s = app.settings
        return load(app.library, app.audiobooks, s.books, s.audiobooks)
    }

    internal fun load(library: Library, audiobooks: Audiobooks, showBooks: Boolean, showAudio: Boolean): List<FinishedItem> {
        val books = if (showBooks) library.booksForReviews() else emptyList()
        val audio = if (showAudio) audiobooks.listForReviews() else emptyList()
        return finishedItems(books, audio)
    }

    /** Deletes these items' reviews: each leaves Reviews. */
    fun deleteReviews(app: App, items: List<FinishedItem>) = deleteReviews(app.library, app.audiobooks, items)

    internal fun deleteReviews(library: Library, audiobooks: Audiobooks, items: List<FinishedItem>) {
        for (item in items) if (item.kind == FinishedKind.BOOK) library.forgetReview(item.id) else audiobooks.forgetReview(item.id)
    }

    /** Marks these unfinished, except those taken off the shelf; how many were marked. */
    fun unfinish(app: App, items: List<FinishedItem>): Int = unfinish(app.library, app.audiobooks, items)

    internal fun unfinish(library: Library, audiobooks: Audiobooks, items: List<FinishedItem>): Int {
        val onShelf = items.filter { !it.gone }
        for (item in onShelf) if (item.kind == FinishedKind.BOOK) library.setFinished(item.id, false) else audiobooks.setFinished(item.id, false)
        return onShelf.size
    }

    /** Saves a review, or removes it (null). */
    fun saveReview(app: App, item: FinishedItem, review: Review?) = saveReview(app.library, app.audiobooks, item, review)

    internal fun saveReview(library: Library, audiobooks: Audiobooks, item: FinishedItem, review: Review?) {
        if (item.kind == FinishedKind.BOOK) library.setReview(item.id, review) else audiobooks.setReview(item.id, review)
    }

    /** The Rate sheet for a finished item; `after` runs once its review is saved or removed. Main thread. */
    fun rate(host: MainActivity, item: FinishedItem, after: () -> Unit) {
        val app = host.app
        app.threads.load({
            if (item.kind == FinishedKind.BOOK) app.library.book(item.id)?.let { Found(it.review) } else app.audiobooks.get(item.id)?.let { Found(it.review) }
        }) { found ->
            if (found != null) host.sheets.show(RateSheet(item, found.review, after))
        }
    }

    /** A record there is, its review or none. */
    private class Found(val review: Review?)
}
