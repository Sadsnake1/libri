package libri.app.screens.player

import android.content.Intent
import android.net.Uri
import android.view.View
import libri.app.kit.Icon
import libri.app.kit.Menu
import libri.app.kit.Strings
import libri.app.screens.reader.ReaderScreen
import libri.app.screens.stats.FinishedParts
import libri.app.screens.sync.PairSheet
import libri.app.screens.sync.PairingCard
import libri.app.screens.sync.ReadAndListen
import libri.app.shell.MainActivity
import libri.core.library.isFinished
import libri.core.library.sortable
import libri.core.model.AudiobookRecord
import libri.core.model.BookRecord
import libri.core.stats.FinishedKind
import libri.core.stats.itemsForKeys
import libri.core.sync.Pairing

/** The player's three dots, in the order of a book's: pairing, finished or not, shared, its facts. Removing is the shelf's. */
internal class MoreMenu(private val screen: PlayerScreen) {
    fun open(anchor: View) {
        val b = screen.book ?: return
        val app = screen.app
        app.threads.load({ app.sync.store.of(b.id)?.let { it to if (app.sync.toMatch(it)) app.library.book(it.bookId) else null } }) { found ->
            if (!screen.destroyed) show(anchor, b, found?.first, found?.second)
        }
    }

    /** `again`: the pair's book when it can only be matched again. */
    private fun show(anchor: View, b: AudiobookRecord, pair: Pairing?, again: BookRecord?) {
        val finished = isFinished(sortable(b))
        val menu = Menu(anchor.context)
        // The pair's rows together.
        if (pair != null) {
            if (again != null) menu.item(Strings.Sync.MATCH_AGAIN, Icon.Link) { PairingCard.start(screen.host, again, b) }
            else menu.item(Strings.Sync.READ, Icon.PageText) { ReadAndListen.read(screen) }
            menu.item(Strings.Sync.UNPAIR, Icon.Unlink) { unpair(pair.audioId) }
        } else menu.item(Strings.Sync.PAIR_WITH_BOOK, Icon.Link) { screen.host.sheets.show(PairSheet.forAudio(b)) }
        menu
            .item(if (finished) Strings.Listen.MARK_UNFINISHED else Strings.Listen.MARK_FINISHED, if (finished) Icon.Undo else Icon.Check) { setFinished(!finished) }
            .item(Strings.Player.SHARE, Icon.Share) { shareAudioFiles(screen.host, b) }
            .item(Strings.Player.AUDIOBOOK_DETAILS, Icon.Info) { screen.host.sheets.show(AudiobookFacts(b, screen.state)) }
            .show(anchor)
    }

    private fun unpair(audioId: String) {
        screen.app.threads.load({ screen.app.sync.unpair(audioId) }) {
            for (s in screen.host.screens.all()) (s as? ReaderScreen)?.listening?.unpaired(audioId)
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
