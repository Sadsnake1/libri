package libri.app.screens.sync

import android.content.Context
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import kotlin.math.exp
import libri.app.audio.SyncJump
import libri.app.kit.Confirm
import libri.app.kit.LoadBar
import libri.app.kit.SheetPanel
import libri.app.kit.Strings
import libri.app.kit.Tokens
import libri.app.kit.WideKey
import libri.app.kit.sheetLead
import libri.app.screens.player.PlayerScreen
import libri.app.screens.reader.ReaderScreen
import libri.app.shell.MainActivity
import libri.app.shell.Sheet
import libri.core.audio.ReadFrom
import libri.core.audio.heardPlace
import libri.core.audio.readFrom
import libri.core.model.AudiobookRecord
import libri.core.model.BookRecord
import libri.core.platform.SavedPosition
import libri.core.sync.Pairing
import libri.engine.place.Place
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Reading and listening at one place, as the screens use it. "From here" takes your place to the other side and opens
 * it; "Go to where you…" brings the other side's place to this screen and stays. While a jump runs, "Finding this
 * place…" and Cancel stand over the screen; a jump that finds no place says what to try next and nothing moves.
 */
internal object ReadAndListen {
    /** Listen, or Listen from here (`from`, the selection's first word). */
    fun listen(reader: ReaderScreen, from: Place? = null) {
        val place = from ?: reader.shownPage?.place ?: return
        val app = reader.app
        // A pair whose pairing is still finishing is read only once it has kept all it found.
        PairingCard.busyLine(reader.book.id, null)?.let { reader.host.toast(it); return }
        reader.leave()
        app.threads.load({ app.sync.store.forBook(reader.book.id)?.let { p -> Triple(p, app.audiobooks.get(p.audioId), reader.book) } }) { found ->
            val (pair, audio, book) = found ?: return@load
            if (audio == null || reader.closed) return@load
            find(reader.host, pair, book, audio, if (from != null) Strings.Sync.NOT_FOUND_SENTENCE else Strings.Sync.NOT_FOUND_PAGE,
                { j -> j.toAudio(place, from != null) }) { outcome ->
                if (outcome is SyncJump.Outcome.ToAudio) toPlayer(reader.host, reader, audio, outcome.index, outcome.ms)
            }
        }
    }

    /**
     * Go to where you listened: the paired audiobook's place, playing or as left, found in the book and the page moved
     * there, the sentence outlined. The player is not touched.
     */
    fun toListened(reader: ReaderScreen) {
        val app = reader.app
        PairingCard.busyLine(reader.book.id, null)?.let { reader.host.toast(it); return }
        val live = app.platform.audio.state()
        app.threads.load({
            val pair = app.sync.store.forBook(reader.book.id) ?: return@load null
            val audio = app.audiobooks.get(pair.audioId) ?: return@load null
            Triple(pair, audio, heardPlace(audio, live, app.platform.audio.savedPosition(audio.id)))
        }) { found ->
            val (pair, audio, at) = found ?: return@load
            if (reader.closed) return@load
            if (at == null) { reader.host.toast(Strings.Sync.NOT_HEARD); return@load }
            find(reader.host, pair, reader.book, audio, Strings.Sync.NOT_FOUND_LISTENED, { j -> j.toBook(j.secondOf(at.index, at.positionMs)) }) { outcome ->
                if (outcome is SyncJump.Outcome.ToBook && !reader.closed) reader.arrive(outcome.cfi, outcome.sentence)
            }
        }
    }

    /**
     * Go to where you read: the paired book's place (the page its reader under the player shows, else where it would
     * open) found in the audiobook, and the player moved there as it was, playing or paused. The book is not touched.
     */
    fun toRead(player: PlayerScreen) {
        val audio = player.book ?: return
        PairingCard.busyLine(null, audio.id)?.let { player.host.toast(it); return }
        val app = player.app
        val shown = pagesShown(player)
        app.threads.load({
            val pair = app.sync.store.of(audio.id) ?: return@load null
            val book = app.library.book(pair.bookId) ?: return@load null
            ReadPlace(pair, book, app.audiobooks.get(audio.id) ?: audio, readFrom(shown[pair.bookId], app.library.savedPosition(pair.bookId)))
        }) { found ->
            if (found == null || player.destroyed) return@load
            val jump: (SyncJump) -> SyncJump.Outcome = when (val from = found.from) {
                is ReadFrom.Page -> { j -> j.toAudio(from.place, false) }
                is ReadFrom.Saved -> { j -> j.toAudio(from.cfi) }
                // Its place lost since the menu asked (the book's position taken away meanwhile).
                null -> { player.host.toast(Strings.Sync.NOT_OPENED); return@load }
            }
            find(player.host, found.pair, found.book, found.audio, Strings.Sync.NOT_FOUND_READ, jump) { outcome ->
                if (outcome is SyncJump.Outcome.ToAudio && !player.destroyed) player.arrive(outcome.index, outcome.ms, play = false)
            }
        }
    }

    /** The page each reader on the screens under `player` shows, by book: the nearest one last, so it is the one kept. Main thread. */
    fun pagesShown(player: PlayerScreen): Map<String, Place> {
        val shown = HashMap<String, Place>()
        for (s in player.host.screens.all()) if (s is ReaderScreen && !s.closed) s.shownPage?.place?.let { shown[s.book.id] = it }
        return shown
    }

    private class ReadPlace(val pair: Pairing, val book: BookRecord, val audio: AudiobookRecord, val from: ReadFrom?)

    /** Read: the audio paused and its place kept, then the paired book opened at the sentence heard. */
    fun read(player: PlayerScreen) {
        val audio = player.book ?: return
        // Asked before the pause, so a refused jump leaves the audiobook playing.
        PairingCard.busyLine(null, audio.id)?.let { player.host.toast(it); return }
        player.pauseForJump()
        val s = player.state ?: return
        val app = player.app
        // The record read again: the player's copy may predate its files' measured lengths, and the jump checks the
        // pair's key against it.
        app.threads.load({ app.sync.store.of(audio.id)?.let { p -> Triple(p, app.library.book(p.bookId), app.audiobooks.get(audio.id) ?: audio) } }) { found ->
            val (pair, book, record) = found ?: return@load
            if (book == null || player.destroyed) return@load
            find(player.host, pair, book, record, Strings.Sync.NOT_FOUND_HEARD, { j -> j.toBook(j.secondOf(s.index, s.positionMs)) }) { outcome ->
                if (outcome is SyncJump.Outcome.ToBook) toReader(player.host, player, book, outcome.cfi, outcome.sentence)
            }
        }
    }

    /** The jump on the sync thread under "Finding this place…"; a place found goes to `landed`, the rest are said here. */
    private fun find(host: MainActivity, pair: Pairing, book: BookRecord, audio: AudiobookRecord, notFound: String, jump: (SyncJump) -> SyncJump.Outcome,
        landed: (SyncJump.Outcome) -> Unit) {
        // A pairing holds the sync thread: a jump would wait behind it, under "Finding this place…", for minutes.
        PairingCard.busyLine(book.id, audio.id)?.let { host.toast(it); return }
        val app = host.app
        val cancelled = AtomicBoolean(false)
        val j = SyncJump(app, pair, book, audio) { cancelled.get() }
        val sheet = FindingSheet { cancelled.set(true); j.stop() }
        host.sheets.show(sheet)
        app.threads.sync {
            val outcome = jump(j)
            app.threads.main {
                // Called off, or the window it was asked on is gone (the activity made again): nothing to land on.
                if (cancelled.get() || host.isDestroyed) return@main
                sheet.finish()
                when (outcome) {
                    is SyncJump.Outcome.ToAudio, is SyncJump.Outcome.ToBook -> {
                        landed(outcome)
                        // Landed near the place asked, not on it: said so, and no sentence outlined.
                        (outcome as? SyncJump.Outcome.ToAudio)?.takeIf { it.beside }?.let { host.toast(Strings.Sync.aboutHere(it.awayS)) }
                        (outcome as? SyncJump.Outcome.ToBook)?.takeIf { it.beside }?.let { host.toast(Strings.Sync.aboutHere(it.awayS)) }
                    }
                    SyncJump.Outcome.NotFound -> host.toast(notFound, long = true)
                    SyncJump.Outcome.NoVoice -> host.toast(Strings.Sync.noVoice(languageName(pair.language)))
                    SyncJump.Outcome.MatchAgain -> Confirm(host, Strings.Sync.MATCH_AGAIN_ASK, Strings.Sync.MATCH_AGAIN, Strings.Sync.CANCEL).show { yes ->
                        if (yes) PairingCard.start(host, book, audio)
                    }
                }
            }
        }
    }

    private fun languageName(code: String): String =
        Locale.forLanguageTag(code).getDisplayLanguage(Locale.ENGLISH).ifEmpty { code }

    /** The player of `audio` at `ms` into file `index`, playing: the one under the reader moved, else a new one. */
    private fun toPlayer(host: MainActivity, from: ReaderScreen, audio: AudiobookRecord, index: Int, ms: Long) {
        val all = host.screens.all()
        val under = all.getOrNull(all.size - 2) as? PlayerScreen
        if (all.lastOrNull() === from && under != null && under.id == audio.id) {
            host.screens.pop()
            under.arrive(index, ms)
        } else host.screens.push(PlayerScreen(audio, arriving = SavedPosition(index, ms, 1f)))
    }

    /** The book at `cfi`, its `sentence` outlined as it arrives: the reader under the player moved, else a new one. */
    private fun toReader(host: MainActivity, from: PlayerScreen, book: BookRecord, cfi: String, sentence: String?) {
        val all = host.screens.all()
        val under = all.getOrNull(all.size - 2) as? ReaderScreen
        if (all.lastOrNull() === from && under != null && under.book.id == book.id) {
            host.screens.pop()
            under.arrive(cfi, sentence)
        } else host.screens.push(ReaderScreen(book, arriving = cfi).also { it.outlineNext = sentence })
    }
}

/**
 * "Finding this place…", a bar and Cancel; closed by Back or Cancel, the jump is called off. The bar creeps toward nine
 * tenths at the pace of a typical jump (some six seconds) and never claims the end before it is over.
 */
internal class FindingSheet(private val cancel: () -> Unit) : Sheet() {
    private var finished = false
    private var bar: LoadBar? = null
    private val since = SystemClock.elapsedRealtime()
    private val tick = object : Runnable {
        override fun run() {
            val b = bar ?: return
            if (finished) return
            val t = (SystemClock.elapsedRealtime() - since) / 1000.0
            b.moveTo((0.9 * (1 - exp(-t / PACE_S))).toFloat(), TICK_MS)
            b.postDelayed(this, TICK_MS)
        }
    }

    override fun create(context: Context): View {
        val panel = SheetPanel(context, null, host.bottomInset())
        panel.body.addView(sheetLead(context, Strings.Sync.FINDING))
        val b = LoadBar(context).also { bar = it }
        panel.body.addView(b, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Tokens.dp(context, LoadBar.HEIGHT))
            .apply { topMargin = Tokens.dp(context, Tokens.S4) })
        panel.body.addView(WideKey(context, Strings.Sync.CANCEL, chevron = false).apply { onTap { host.sheets.close() } },
            // At the right, under the bar's end, as a sheet's last key stands.
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = Tokens.dp(context, Tokens.S4); gravity = Gravity.END })
        b.post(tick)
        return panel
    }

    override fun onClose() {
        bar?.removeCallbacks(tick)
        if (!finished) cancel()
    }

    /** The jump is over: the bar full, and the sheet goes without calling it off. */
    fun finish() {
        finished = true
        bar?.done = 1f
        if (host.sheets.open === this) host.sheets.close()
    }

    private companion object {
        /** How often the bar moves, and how slowly it creeps: in this many seconds it comes a little over halfway. */
        const val TICK_MS = 250L
        const val PACE_S = 5.0
    }
}
