package libri.app.screens.player

import android.content.Intent
import android.net.Uri
import android.view.View
import libri.app.kit.Icon
import libri.app.kit.Menu
import libri.app.kit.Strings
import libri.app.screens.library.LibraryScreen
import libri.app.screens.stats.FinishedParts
import libri.app.screens.sync.PairSheet
import libri.app.screens.sync.ReadAndListen
import libri.app.shell.MainActivity
import libri.core.audio.readFrom
import libri.core.library.isFinished
import libri.core.library.sortable
import libri.core.model.AudiobookRecord
import libri.core.stats.FinishedKind
import libri.core.stats.itemsForKeys
import libri.core.sync.Pairing

/** The player's three dots: pairing, the book's facts, finished or not, shared, unpaired, or removed from Libri. */
internal class MoreMenu(private val screen: PlayerScreen) {
    fun open(anchor: View) {
        val b = screen.book ?: return
        // The pair, and whether its book has a place to go to (core's readFrom, as the jump asks it).
        val shown = ReadAndListen.pagesShown(screen)
        val app = screen.app
        app.threads.load({
            val pair = app.sync.store.of(b.id)
            pair to (pair != null && readFrom(shown[pair.bookId], app.library.savedPosition(pair.bookId)) != null)
        }) { (pair, read) -> if (!screen.destroyed) show(anchor, b, pair, read) }
    }

    /** `read`: the paired book has a place to go to (Go to where you read is shown only then). */
    private fun show(anchor: View, b: AudiobookRecord, pair: Pairing?, read: Boolean) {
        val finished = isFinished(sortable(b))
        val menu = Menu(anchor.context)
        // The pair's rows together: read from here, go to where you read, unpair.
        if (pair != null) {
            menu.item(Strings.Sync.READ, Icon.PageText) { ReadAndListen.read(screen) }
            if (read) menu.item(Strings.Sync.TO_READ, Icon.Target) { ReadAndListen.toRead(screen) }
            menu.item(Strings.Sync.UNPAIR, Icon.Unlink) { unpair(pair.audioId) }
        } else menu.item(Strings.Sync.PAIR_WITH_BOOK, Icon.Link) { screen.host.sheets.show(PairSheet.forAudio(b)) }
        menu
            .item(Strings.Player.AUDIOBOOK_DETAILS, Icon.Info) { screen.host.sheets.show(AudiobookFacts(b, screen.state)) }
            .item(if (finished) Strings.Listen.MARK_UNFINISHED else Strings.Listen.MARK_FINISHED, Icon.Done) { setFinished(!finished) }
            .item(Strings.Player.SHARE, Icon.Share) { shareAudioFiles(screen.host, b) }
        menu
            .item(Strings.Listen.REMOVE, Icon.Trash) { removeBook(b) }
            .show(anchor)
    }

    private fun unpair(audioId: String) {
        screen.app.threads.load({ screen.app.sync.store.unpair(audioId) }) {
            if (!screen.destroyed) { screen.host.toast(Strings.Sync.UNPAIRED); screen.pairChanged() }
        }
    }

    /** Marked finished with no review yet, the Rate sheet comes. */
    private fun setFinished(on: Boolean) {
        screen.saveNow()
        screen.app.threads.load({
            screen.app.audiobooks.setFinished(screen.id, on)
            val fresh = screen.app.audiobooks.get(screen.id)
            val rate = if (on && fresh != null && fresh.review == null) {
                itemsForKeys(emptyList(), listOf(fresh), listOf("${FinishedKind.AUDIO}:${screen.id}")).firstOrNull()
            } else null
            fresh to rate
        }) { (fresh, rate) ->
            if (screen.destroyed) return@load
            val held = screen.book
            if (fresh != null && held != null) screen.book = finishedAs(held, fresh)
            screen.host.toast(if (on) Strings.Player.MARKED_FINISHED else Strings.Player.MARKED_UNFINISHED)
            if (rate != null) FinishedParts.rate(screen.host, rate) {}
        }
    }

    /**
     * The held record with only the fresh one's finished state and progress. Its files and chapter marks stay the held
     * ones, which the screen and the player's queue were made from; a rescan may have changed them in the store.
     */
    private fun finishedAs(held: AudiobookRecord, fresh: AudiobookRecord) = AudiobookRecord(
        id = held.id, title = held.title, author = held.author, narrator = held.narrator, tracks = held.tracks, marks = held.marks,
        hasCover = held.hasCover, coverSet = held.coverSet, added = held.added, opened = held.opened, progress = fresh.progress,
        source = held.source, resumeIndex = held.resumeIndex, resumePositionMs = held.resumePositionMs, planned = held.planned,
        missing = held.missing, removed = held.removed, finished = fresh.finished, review = held.review, finishedAt = fresh.finishedAt,
        edited = held.edited, startOver = held.startOver,
    )

    /** Out of Libri, its files left on the phone: the player closes and the shelf removes it with Undo. */
    private fun removeBook(b: AudiobookRecord) {
        if (screen.destroyed) return
        val host = screen.host
        val shelf = host.screens.all().firstOrNull() as? LibraryScreen ?: return
        host.screens.pop()
        shelf.removeLater(emptyList(), listOf(b))
    }
}

/** An audiobook's files handed to another app through the share sheet. */
internal fun shareAudioFiles(host: MainActivity, b: AudiobookRecord) {
    val uris = ArrayList(b.tracks.map { Uri.parse(it.uri) })
    val send = if (uris.size == 1) {
        Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris[0])
    } else {
        Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
    }
    send.setType("audio/*").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    try {
        host.startActivity(Intent.createChooser(send, null))
    } catch (e: Exception) {
        // A file known only by its path cannot be handed to another app, nor one Android no longer lets Libri read.
        host.toast(Strings.Player.NOT_SHARED)
    }
}
