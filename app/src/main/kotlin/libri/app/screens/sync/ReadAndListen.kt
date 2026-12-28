package libri.app.screens.sync

import android.content.Context
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import kotlin.math.exp
import libri.app.audio.Jump
import libri.app.audio.MapJump
import libri.app.audio.SyncJump
import libri.app.kit.Confirm
import libri.app.kit.Icon
import libri.app.kit.Key
import libri.app.kit.LoadBar
import libri.app.kit.SheetPanel
import libri.app.kit.Strings
import libri.app.kit.Tokens
import libri.app.kit.sheetLead
import libri.app.screens.player.PlayerScreen
import libri.app.screens.reader.ReaderScreen
import libri.app.shell.MainActivity
import libri.app.shell.Sheet
import libri.core.model.AudiobookRecord
import libri.core.model.BookRecord
import libri.core.platform.SavedPosition
import libri.core.sync.Pairing
import libri.engine.place.Place
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Reading and listening at one place, as the screens use it. "From here" takes your place to the other side and opens
 * it. While a jump runs, "Finding this
 * place…" and Cancel stand over the screen; a jump that finds no place says what to try next and nothing moves.
 */
internal object ReadAndListen {
    /** Listen from here: the player, from the page shown; from a selection (`from`, its first word) in the book itself for a pair with a map. */
    fun listen(reader: ReaderScreen, from: Place? = null) {
        // A pair whose pairing is still finishing is read only once it has kept all it found.
        PairingCard.busyLine(reader.book.id, null)?.let { reader.listening.unsent(); reader.host.toast(it); return }
        if (from != null) listen(reader, from, true)
        // Scrolled text shows the page moved up: from the first line on the screen, not the page's own.
        else reader.placeNow(reader.shownPage ?: return) { if (!reader.closed) listen(reader, it, false) }
    }

    /** The book is read aloud: the player opened where the voice is, which goes on; back in the book the text follows it again. */
    fun openPlayer(reader: ReaderScreen) {
        val audio = reader.listening.handOver() ?: return
        val all = reader.host.screens.all()
        val under = all.getOrNull(all.size - 2) as? PlayerScreen
        if (all.lastOrNull() === reader && under != null && under.id == audio.id) reader.host.screens.pop()
        else reader.host.screens.push(PlayerScreen(audio))
    }

    private fun listen(reader: ReaderScreen, place: Place, selected: Boolean) {
        val app = reader.app
        reader.leave()
        app.threads.load({ app.sync.store.forBook(reader.book.id)?.let { p -> p to app.audiobooks.get(p.audioId) } }, { reader.listening.unsent() }) { found ->
            val pair = found?.first
            val audio = found?.second
            // Matched by the sound: a word selected is read in the book itself (Listening).
            if (pair?.mapped == true && audio != null && selected && !reader.closed) { reader.listening.start(pair, audio, place); return@load }
            reader.listening.unsent()
            if (pair == null || audio == null || reader.closed) return@load
            if (!selected || !pair.older) { toAudio(reader, pair, audio, place, selected); return@load }
            // A pair from an older Libri has no words to light: paired again it has, and till then the player opens as it did.
            Confirm(reader.host, Strings.Sync.READ_ALONG_ASK, Strings.Sync.PAIR_AGAIN, Strings.Sync.OPEN_PLAYER).choose { again ->
                if (again == true) PairingCard.start(reader.host, reader.book, audio, pair)
                else if (again == false && !reader.closed) toAudio(reader, pair, audio, place, true)
            }
        }
    }

    /** The player at `place`, found by the pair. */
    private fun toAudio(reader: ReaderScreen, pair: Pairing, audio: AudiobookRecord, place: Place, selected: Boolean) {
        find(reader.host, pair, reader.book, audio, if (selected) Strings.Sync.NOT_FOUND_SENTENCE else Strings.Sync.NOT_FOUND_PAGE,
            { j -> j.toAudio(place, selected) }) { outcome ->
            if (outcome is Jump.Outcome.ToAudio) {
                if (pair.mapped) reader.listening.expect(pair, audio)
                toPlayer(reader.host, reader, audio, outcome.index, outcome.ms)
            }
        }
    }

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
            find(player.host, pair, book, record, Strings.Sync.NOT_FOUND_HEARD, { j -> j.toBook(s.index, s.positionMs) }) { outcome ->
                if (outcome is Jump.Outcome.ToBook) toReader(player.host, player, book, outcome.cfi, outcome.sentence)
            }
        }
    }

    /** The jump on the sync thread under "Finding this place…"; a place found goes to `landed`, the rest are said here. */
    private fun find(host: MainActivity, pair: Pairing, book: BookRecord, audio: AudiobookRecord, notFound: String, jump: (Jump) -> Jump.Outcome,
        landed: (Jump.Outcome) -> Unit) {
        // A pairing holds the sync thread: a jump would wait behind it, under "Finding this place…", for minutes.
        PairingCard.busyLine(book.id, audio.id)?.let { host.toast(it); return }
        val app = host.app
        val cancelled = AtomicBoolean(false)
        val j: Jump = if (pair.mapped) MapJump(app, pair, book, audio) else SyncJump(app, pair, book, audio) { cancelled.get() }
        val sheet = FindingSheet { cancelled.set(true); j.stop() }
        // A looked-up jump is over before a sheet would have risen; shown only when it is slow.
        val slow = SlowSheet({ host.sheets.show(sheet) }, sheet::finish)
        if (pair.mapped) app.threads.later(SLOW_MS) { if (!host.isDestroyed) slow.due() } else slow.due()
        app.threads.sync {
            val outcome = jump(j)
            app.threads.main {
                // Called off, or the window it was asked on is gone (the activity made again): nothing to land on.
                val gone = cancelled.get() || host.isDestroyed
                slow.over(gone)
                if (gone) return@main
                when (outcome) {
                    is Jump.Outcome.ToAudio, is Jump.Outcome.ToBook -> {
                        landed(outcome)
                        // Landed near the place asked, not on it: said so, and no sentence underlined.
                        (outcome as? Jump.Outcome.ToAudio)?.takeIf { it.beside }?.let { host.toast(Strings.Sync.aboutHere(it.awayS)) }
                        (outcome as? Jump.Outcome.ToBook)?.takeIf { it.beside }?.let { host.toast(Strings.Sync.aboutHere(it.awayS)) }
                    }
                    Jump.Outcome.NotFound -> host.toast(notFound, long = true)
                    Jump.Outcome.NoVoice -> host.toast(Strings.Sync.noVoice(languageName(pair.language)))
                    Jump.Outcome.MatchAgain -> Confirm(host, if (pair.mapped) Strings.Sync.MATCH_AGAIN_MAP else Strings.Sync.MATCH_AGAIN_ASK, Strings.Sync.MATCH_AGAIN, Strings.Sync.CANCEL).show { yes ->
                        if (yes) PairingCard.start(host, book, audio)
                    }
                }
            }
        }
    }

    private const val SLOW_MS = 600L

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

    /** The book at `cfi`, its `sentence` underlined as it arrives: the reader under the player moved, else a new one. */
    private fun toReader(host: MainActivity, from: PlayerScreen, book: BookRecord, cfi: String, sentence: String?) {
        val all = host.screens.all()
        val under = all.getOrNull(all.size - 2) as? ReaderScreen
        if (all.lastOrNull() === from && under != null && under.book.id == book.id) {
            host.screens.pop()
            under.arrive(cfi, sentence)
        } else host.screens.push(ReaderScreen(book, arriving = cfi).also { it.underlineNext = sentence })
    }
}

/** A sheet that rises only for what is slow: one never shown has no window to go from, and one over does not rise any more. */
internal class SlowSheet(private val show: () -> Unit, private val finish: () -> Unit) {
    private var over = false
    private var shown = false

    /** It takes long enough to be shown. */
    fun due() {
        if (over) return
        shown = true
        show()
    }

    /** What it stood for is over; `gone`: so is the sheet, or its window. */
    fun over(gone: Boolean) {
        over = true
        if (shown && !gone) finish()
    }
}

/**
 * "Finding this place…", a bar and a key at its end; closed by Back or the key, the jump is called off. The bar creeps toward nine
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
        // The key at the bar's end, as the pairing's card has it (DockCard).
        val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        row.addView(b, LinearLayout.LayoutParams(0, Tokens.dp(context, LoadBar.HEIGHT), 1f))
        val side = Tokens.dp(context, Tokens.KEY)
        row.addView(Key(context, Icon.Close, Strings.Sync.CANCEL).apply { quiet = true; onTap { host.sheets.close() } },
            LinearLayout.LayoutParams(side, side).apply { leftMargin = Tokens.dp(context, Tokens.S3) })
        panel.body.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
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
