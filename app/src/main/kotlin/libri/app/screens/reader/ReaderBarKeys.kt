package libri.app.screens.reader

import android.view.View
import libri.app.kit.Icon
import libri.app.kit.NumberPad
import libri.app.kit.Strings
import libri.app.screens.library.LibraryScreen
import libri.app.screens.sync.PairSheet
import libri.app.screens.sync.ReadAndListen
import libri.core.audio.heardPlace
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
        if (screen.visiting || screen.book.format !in PAIRED_FORMATS) { menu(anchor, false, null, false); return }
        // Whether the book is paired, and whether its audiobook has a place to go to.
        val app = screen.app
        val live = app.platform.audio.state()
        app.threads.load({
            val pair = app.sync.store.forBook(screen.book.id)
            val audio = pair?.let { app.audiobooks.get(it.audioId) }
            pair to (audio != null && heardPlace(audio, live, app.platform.audio.savedPosition(audio.id)) != null)
        }) { (pair, heard) -> if (!screen.closed) menu(anchor, true, pair, heard) }
    }

    /** `heard`: the paired audiobook has a place to go to. */
    private fun menu(anchor: View, pairable: Boolean, pair: Pairing?, heard: Boolean) {
        BookMenu.show(screen.host, anchor, screen.book.id, flush = { screen.leave() }, passedOver = { screen.reader?.passedOver ?: 0 }) { menu ->
            menu.item(Strings.Reader.SEARCH_IN_BOOK, Icon.Search) { screen.host.sheets.show(SearchSheet(screen)) }
            menu.item(Strings.Reader.GO_TO_PAGE, Icon.Turning) { pageNumber() }
            if (screen.visiting) menu.item(Strings.Reader.ADD_TO_SHELF, Icon.Plus) {
                (screen.host.screens.all().firstOrNull() as? LibraryScreen)?.addFromIntent(screen.book.file.uri)
            }
            if (pairable && pair == null) menu.item(Strings.Sync.PAIR_WITH_AUDIOBOOK, Icon.Link) { screen.host.sheets.show(PairSheet.forBook(screen.book)) }
            // The pair's rows together: listen from here, go to where you listened, unpair.
            if (pair != null) {
                menu.item(Strings.Sync.LISTEN_FROM_HERE, Icon.Listen) { ReadAndListen.listen(screen) }
                if (heard) menu.item(Strings.Sync.TO_LISTENED, Icon.Target) { ReadAndListen.toListened(screen) }
                menu.item(Strings.Sync.UNPAIR, Icon.Unlink) { unpair(pair.audioId) }
            }
        }
    }

    private fun unpair(audioId: String) {
        screen.app.threads.load({ screen.app.sync.store.unpair(audioId) }) { if (!screen.closed) { screen.paired = false; screen.host.toast(Strings.Sync.UNPAIRED) } }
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
