package libri.app.screens.reader

import android.view.View
import libri.app.kit.Icon
import libri.app.kit.NumberPad
import libri.app.kit.Strings
import libri.app.screens.library.LibraryScreen
import libri.app.screens.sync.PairSheet
import libri.app.screens.sync.PairingCard
import libri.app.screens.sync.ReadAndListen
import libri.core.model.AudiobookRecord
import libri.core.reader.isNightHalf
import libri.core.reader.withHalf
import libri.core.sync.PAIRED_FORMATS
import libri.core.sync.Pairing

/** What the bar keys do for a book of text. */
internal class ReaderBarKeys(private val screen: ReaderScreen) : ReaderBars.Actions {
    override fun back() { screen.host.screens.pop() }

    /** Removes every bookmark on the page, else adds one at its first word, with its first words as the excerpt. */
    override fun bookmark() {
        val p = screen.shownPage ?: return
        val r = screen.reader ?: return
        if (screen.marks.bookmarkHere() != null) {
            screen.marks.removeBookmarksHere { screen.refreshBookmark() }
            return
        }
        val chapter = screen.titleOf(p)
        val area = screen.spec
        r.cfiOf(p.place) { cfi ->
            // The page's words: from its first to past the text area's far corner.
            r.selectBetween(p, p.place, (area?.width ?: 10000f) + 100f, (area?.height ?: 10000f) + 100f) { s ->
                val excerpt = s?.text?.let { SelectionBar.oneLine(it).take(EXCERPT) } ?: ""
                screen.marks.addBookmark(cfi, p.fraction, chapter, excerpt) { screen.refreshBookmark() }
            }
        }
    }

    override fun more(anchor: View) {
        if (screen.visiting || screen.book.format !in PAIRED_FORMATS) { menu(anchor, false, null, null); return }
        val app = screen.app
        app.threads.load({ app.sync.store.forBook(screen.book.id)?.let { it to if (app.sync.toMatch(it)) app.audiobooks.get(it.audioId) else null } }) { found ->
            if (!screen.closed) menu(anchor, true, found?.first, found?.second)
        }
    }

    /** `again`: the pair's audiobook when it can only be matched again. */
    private fun menu(anchor: View, pairable: Boolean, pair: Pairing?, again: AudiobookRecord?) {
        BookMenu.show(screen.host, anchor, screen.book.id, flush = { screen.leave() }, passedOver = { screen.reader?.passedOver ?: 0 }) { menu ->
            menu.item(Strings.Reader.SEARCH_IN_BOOK, Icon.Search) { screen.host.sheets.show(SearchSheet(screen)) }
            if (screen.visiting) menu.item(Strings.Reader.ADD_TO_SHELF, Icon.Plus) {
                (screen.host.screens.all().firstOrNull() as? LibraryScreen)?.addFromIntent(screen.book.file.uri)
            }
            if (pairable && pair == null) menu.item(Strings.Sync.PAIR_WITH_AUDIOBOOK, Icon.Link) { screen.host.sheets.show(PairSheet.forBook(screen.book)) }
            // The pair's rows together.
            if (pair != null) {
                if (again != null) menu.item(Strings.Sync.MATCH_AGAIN, Icon.Link) { PairingCard.start(screen.host, screen.book, again) }
                else if (screen.listening.on) menu.item(Strings.Sync.OPEN_PLAYER, Icon.Listen) { ReadAndListen.openPlayer(screen) }
                else menu.item(Strings.Sync.LISTEN_FROM_HERE, Icon.Listen) { ReadAndListen.listen(screen) }
                menu.item(Strings.Sync.UNPAIR, Icon.Unlink) { unpair(pair.audioId) }
            }
        }
    }

    private fun unpair(audioId: String) {
        screen.app.threads.load({ screen.app.sync.unpair(audioId) }) { if (!screen.closed) { screen.paired = false; screen.listening.pairChanged(null); screen.host.toast(Strings.Sync.UNPAIRED) } }
    }

    override fun pageNumber() {
        val p = screen.shownPage ?: return
        if (!screen.pageNumbers || p.of <= 0) { screen.host.toast(Strings.Reader.PAGES_COUNTING); return }
        screen.host.sheets.show(NumberPad(Strings.Reader.GO_TO_PAGE, p.of) { n ->
            screen.jumps.noteJump()
            screen.reader?.goToPage(n - 1)
        })
    }

    override fun contents() = screen.host.sheets.show(ContentsSheet(screen))

    override fun text() = screen.host.sheets.show(ReadingSheet(screen, ReadingSheet.TEXT))

    /** The paper's half and the app's own look together. */
    override fun dayNight() {
        val s = screen.app.settings
        val night = !isNightHalf(s)
        screen.switchHalf {
            val next = withHalf(screen.app.settings, night).copy(uiNight = night)
            screen.app.saveSettings(next)
            screen.host.repaint(screen.app.lookOf(next))
            screen.applySettings()
        }
    }

    override fun light() = screen.host.sheets.show(ReadingSheet(screen, ReadingSheet.LIGHT))

    private companion object {
        /** Characters a bookmark keeps of its page's words. */
        const val EXCERPT = 140
    }
}
