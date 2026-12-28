package libri.app.screens.sync

import android.os.SystemClock
import libri.app.audio.MapPairing
import libri.app.kit.Confirm
import libri.app.kit.Strings
import libri.app.kit.Tokens
import libri.app.screens.player.PlayerScreen
import libri.app.screens.reader.ReaderScreen
import libri.app.shell.MainActivity
import libri.core.model.AudiobookRecord
import libri.core.model.BookRecord
import libri.core.sync.Pairing

/**
 * A book paired with its audiobook by the sound (MapPairing), in a card over the screens (DockCard), so the reader can
 * read or play on meanwhile. The key calls it off; what was heard is kept, so the next try goes on from there. The work
 * needs no window: one made again (the display's size changed) gets the card anew. A book the letters' rules do not know
 * goes to the voice's card instead, unless the voice has its pair already (`again`): that one stands. Main thread, the
 * work on the sync thread.
 */
internal class SoundPairing private constructor(private var host: MainActivity, private val book: BookRecord, private val audio: AudiobookRecord,
    private val again: Pairing?) {
    private val app = host.app
    @Volatile private var stopped = false
    @Volatile private var doing = MapPairing.Doing.BOOK
    @Volatile private var along = 0f
    private var over = false
    private val since = SystemClock.elapsedRealtime()
    /** Since when no window holds the card; 0 while one does. */
    private var lostAt = 0L
    private var card: DockCard = cardOn(host)

    private val tick = object : Runnable {
        override fun run() {
            if (over) return
            val now = SystemClock.elapsedRealtime()
            if (!host.isDestroyed) { lostAt = 0L; show(now) }
            else if (lostAt == 0L) lostAt = now
            else if (now - lostAt > LOST_MS) { callOff(); return }
            app.threads.later(DockCard.STEP_MS, this)
        }
    }

    private fun cardOn(window: MainActivity): DockCard = DockCard(window, book.title, audio.id) { if (over) card.close() else callOff() }

    private fun begin() {
        card.open()
        app.threads.later(DockCard.STEP_MS, tick)
        app.threads.sync {
            val outcome = MapPairing(app, book, audio, { stopped }) { what, f -> doing = what; along = f }.run()
            app.threads.main { ended(outcome) }
        }
    }

    private fun show(now: Long) {
        val what = when (doing) {
            MapPairing.Doing.BOOK -> Strings.Sync.READING_BOOK
            MapPairing.Doing.HEARING -> Strings.Sync.DOING_SOUND
            MapPairing.Doing.MATCHING -> Strings.Sync.DOING_LAYING
        }
        val percent = (along * 100).toInt()
        // With E-ink on the card changes with each percent, not each second.
        if (Tokens.still) card.show(Strings.Sync.pairingStill(what, percent), percent / 100f)
        else card.show(Strings.Sync.pairingLine(what, percent, (now - since) / 1000), along)
    }

    /** The card goes at once; the work ends at its next step, and [running] is let go of there. */
    private fun callOff() {
        stopped = true
        over = true
        card.close()
    }

    private fun ended(outcome: MapPairing.Outcome) {
        if (running === this) running = null
        if (stopped) return
        over = true
        if (host.isDestroyed) return
        when (outcome) {
            is MapPairing.Outcome.Paired -> {
                for (s in host.screens.all()) {
                    if (s is ReaderScreen && s.book.id == book.id) { s.paired = true; s.listening.pairChanged(outcome.pairing) }
                    if (s is PlayerScreen && !s.destroyed) s.pairChanged()
                }
                result(if (again != null) Strings.Sync.PAIRED_AGAIN else Strings.Sync.PAIRED, done = true)
            }
            MapPairing.Outcome.PartOfBook, MapPairing.Outcome.NoMatch, MapPairing.Outcome.OtherLanguage -> if (again != null) stays(again) else refused(outcome)
            MapPairing.Outcome.WentWrong -> result(Strings.Sync.WENT_WRONG, done = false)
            MapPairing.Outcome.CalledOff -> card.close()
        }
    }

    private fun refused(outcome: MapPairing.Outcome) = when (outcome) {
        MapPairing.Outcome.PartOfBook -> told(Strings.Sync.PART_OF_BOOK)
        MapPairing.Outcome.OtherLanguage -> { card.close(); PairingCard.startByVoice(host, book, audio) }
        else -> told(Strings.Sync.REFUSED_NONE)
    }

    /** The voice's pair is as good as it was, and reading along is not offered for it again. */
    private fun stays(pair: Pairing) {
        app.threads.store { app.sync.store.soundTried(pair.audioId, pair.made) }
        told(Strings.Sync.NOT_READ_ALONG)
    }

    private fun result(words: String, done: Boolean) = card.result(words, done) { card.close() }

    private fun told(why: String) { card.close(); Confirm.tell(host, why) {} }

    /** The card on a window made after its own went. */
    private fun moveTo(window: MainActivity) {
        if (over || window === host) return
        host = window
        card = cardOn(window)
        card.open()
        show(SystemClock.elapsedRealtime())
    }

    companion object {
        /** With no window for this long Libri was closed: called off. */
        private const val LOST_MS = 10_000L

        /** The pairing under way, until its thread has let go. */
        var running: SoundPairing? = null
            private set

        fun start(host: MainActivity, book: BookRecord, audio: AudiobookRecord, again: Pairing?) {
            host.app.windowMade = { window -> running?.moveTo(window) }
            SoundPairing(host, book, audio, again).also { running = it }.begin()
        }
    }
}
