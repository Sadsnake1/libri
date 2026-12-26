package libri.app.screens.reader

import android.os.SystemClock
import android.view.View
import libri.app.audio.MapText
import libri.app.kit.Confirm
import libri.app.kit.Strings
import libri.app.kit.Tokens
import libri.app.platform.AndroidSystem
import libri.app.screens.player.SpeedSheet
import libri.app.screens.sync.FindingSheet
import libri.app.screens.sync.PairingCard
import libri.core.audio.loadAudiobook
import libri.core.audio.readsFiles
import libri.core.audio.skipTarget
import libri.core.model.AudiobookRecord
import libri.core.platform.PlayerState
import libri.core.platform.SavedPosition
import libri.core.reader.VoiceFollow
import libri.core.reader.VoiceFollow.Sight
import libri.core.reader.VoiceScroll
import libri.core.sync.Pairing
import libri.core.sync.Timeline
import libri.core.sync.VoiceStep
import libri.core.sync.beads.BeadMap
import libri.core.sync.beads.Spoken
import libri.engine.book.Page
import libri.engine.place.Place

/**
 * Listening in the book: the paired audiobook plays while the page follows it. What is read stands in full ink and the text
 * to come is faint; paused, the sentence is underlined (PageView.voice). The page turns by itself, and scrolled text drifts up
 * under the voice. Turned, scrolled or gone elsewhere by the reader, the page is only looked at (VoiceFollow): the voice reads on
 * where it is, a pill goes back to it ([lost], ReaderJumps), and once the voice comes to what is shown the page follows again. A tap is
 * a tap on the page: the voice goes to another sentence by the mini player's arrows, or by "Listen from here" on selected
 * words. The player opened from here is at the same place, and the text follows again once it is closed ([handOver]). Where the audiobook reads nothing of the book (music, credits) nothing is marked and
 * the page holds still. Only for a pair with a map. Main thread, the look-ups on the sync thread.
 */
internal class Listening(private val screen: ReaderScreen) {
    var on = false
        private set
    private val app get() = screen.app
    private val player get() = app.platform.audio
    private var audio: AudiobookRecord? = null
    private val timeline: Timeline? get() = text?.timeline
    private var text: MapText? = null
    private val sections = HashMap<Int, Spoken?>()
    private val asked = HashSet<Int>()
    /** Counts what was asked, so an answer to an earlier start, tap or turn is dropped. */
    @Volatile private var asking = 0
    /** The voice's new place is being looked up: nothing follows it till then. */
    private var moving = false
    private var startedAt = 0L
    /** The reader wants it playing, whether or not the player has begun (VoiceStep). */
    private var wantsPlay = false
    /** Until when the page [keepUp] asked for is waited for. */
    private var turnUntil = 0L
    /** Until when the player, sent somewhere, may say that it does not play: it makes ready, and the page stays as it is. */
    private var readyUntil = 0L
    /** The voice was sent somewhere: its page is gone to at once, not turned to. */
    private var hopped = false
    /** Whether the page is the voice's or the reader's, who turned, scrolled or went elsewhere. */
    private val following = VoiceFollow { screen.jumps.showBack() }
    /** Where the voice last was in the book, for the way back while it reads nothing of it. */
    private var stood: Place? = null
    /** The pill that goes back to the voice is to be shown. */
    val lost: Boolean get() = on && following.lost && !lookingUp
    /** The sentence the voice was last sent to: just before it, where the voice begins, it is that one's already. */
    private var sent: BeadMap.Start? = null
    /** Paused, and moved to another sentence since: shown as it would be playing. */
    private var pointed = false
    /** The player is open over the book, on the same place: the voice is its own till [back]. */
    private var handed = false
    /** The pair whose player was opened from this book: back here while it plays, the text follows it. */
    private var expected: Pair<Pairing, AudiobookRecord>? = null
    /** The voice plays: the time is counted as listening alone (Stats.readAlong). */
    var reads = false
        private set(value) { if (field != value) { field = value; app.stats.readAlong(value) } }
    /** It plays, or will once it is where it was sent: the volume keys are its volume. */
    val sounds: Boolean get() = on && (plays(player.state()) || moving && wantsPlay)
    /** Something is looked up on the page; the voice was paused for it at this sentence, -1 when it was not. */
    private var lookingUp = false
        set(value) { if (field != value) { field = value; screen.jumps.showBack() } }
    private var pausedAt = -1
    /** The reader sent the voice to the words selected ([sending]), and it is on its way: it does not go back to where it paused for them. */
    private var sending = false
    private var awakeAt = 0L
    /** [sounds] as the screen was last kept on for it; null when that is to be asked anew. */
    private var awake: Boolean? = null
    private var toldAt = 0L
    private val marks = VoiceMarks(screen) { on && !following.held }

    private val ticker = object : Runnable {
        override fun run() {
            if (!on) return
            screen.root.postDelayed(this, if (Tokens.still || screen.root.windowVisibility != View.VISIBLE) STILL_TICK_MS else TICK_MS)
            tick()
        }
    }

    // ---- begun and ended ----

    /** The voice is to go to the words selected: told as the key is pressed, before the pair is read and the selection closes. */
    fun sending() { sending = true }

    /** It came to nothing: the voice goes on from where it paused, if it did. */
    fun unsent() { sending = false }

    /** From the first sentence that begins on the page, or the one at `from`. */
    fun start(pair: Pairing, record: AudiobookRecord, from: Place?) {
        val page = screen.shownPage ?: return
        if (from != null) begin(pair, record, from, true) else screen.placeNow(page) { begin(pair, record, it, false) }
    }

    private fun begin(pair: Pairing, record: AudiobookRecord, place: Place, exact: Boolean) {
        val mine = ++asking
        // Read aloud already, nothing else moves the voice or the page till the place is found.
        moving = on
        slow(mine) { FindingSheet { asking++; settled(); unsent() }.also { finding = it; screen.host.sheets.show(it) } }
        app.threads.sync {
            val opened = text?.takeIf { it.serves(pair) } ?: MapText.open(app, pair, screen.book, record) { why ->
                app.sync.log.refused(Strings.SyncLog.SYNC_LISTENING, Strings.SyncLog.syncLoose(why))
            }
            val start = opened?.let { runCatching { it.startAt(place, exact) { mine != asking } }.getOrNull() }
            app.threads.main {
                found()
                val wanted = mine == asking && !screen.closed
                if (mine == asking) unsent()
                if (wanted && opened != null && start != null) {
                    if (text !== opened) { text?.let { letGo(it) }; sections.clear(); asked.clear() }
                    text = opened
                    audio = record
                    wantsPlay = true
                    val at = opened.timeline.at(ms(start))
                    turnedOn()
                    sent = start
                    play(record, at, mine)
                    aside(start)
                    return@main
                }
                if (opened != null && opened !== text) letGo(opened)
                if (!wanted) return@main
                settled()
                if (opened == null) askAgain(record) else screen.host.toast(Strings.Sync.NOT_READ_HERE)
            }
        }
    }

    /** The sentence asked is not one the map is sure of, and the voice went to one beside it: said, with how far. */
    private fun aside(start: BeadMap.Start) { if (start.beside) screen.host.toast(Strings.Sync.aboutHere(start.awayS)) }

    /** The book's pair is taken apart or made anew (`made`): what is played is the old one's. */
    fun pairChanged(pair: Pairing?) { if (on && (pair == null || text?.serves(pair) != true)) close(pause = !handed) }

    /** Unpaired in the player over the book: the audiobook plays on there. */
    fun unpaired(audioId: String) { if (audio?.id == audioId) pairChanged(null) }

    /** A place whose sound is not heard yet takes some seconds: `say` tells it when it does. */
    private fun slow(mine: Int, say: () -> Unit) {
        screen.root.removeCallbacks(slow)
        slow = Runnable { if (mine == asking && !screen.closed) say() }
        screen.root.postDelayed(slow, SLOW_MS)
    }
    private var slow = Runnable {}
    /** "Finding this place…" with its Cancel, while the voice is not begun; once it is, a toast is enough. */
    private var finding: FindingSheet? = null

    private fun found() {
        screen.root.removeCallbacks(slow)
        finding?.finish()
        finding = null
    }

    /** The pair's map is gone or of another book: offers to pair again. */
    private fun askAgain(record: AudiobookRecord) =
        Confirm(screen.host, Strings.Sync.MATCH_AGAIN_MAP, Strings.Sync.MATCH_AGAIN, Strings.Sync.CANCEL).show { yes ->
            if (yes) PairingCard.start(screen.host, screen.book, record)
        }

    /** The audiobook from `at`: moved there when the player holds it, else opened there at its own speed. */
    private fun play(record: AudiobookRecord, at: Timeline.At, mine: Int) {
        if (VoiceStep.way(player.state(), record.id) == VoiceStep.Way.SEEK) {
            player.seek(at.ms, at.index)
            if (wantsPlay) player.play()
            settled()
            readies(wantsPlay)
            return
        }
        val files = readsFiles(app.platform.files)
        app.threads.load({ app.audiobooks.speedOf(record.id) }) { kept ->
            if (!on || mine != asking) return@load
            app.threads.background {
                val loaded = runCatching { loadAudiobook(player, files, record, kept, SavedPosition(at.index, at.ms, kept ?: 1f)) { !on } }.getOrNull()
                app.threads.main {
                    if (!on || mine != asking) return@main
                    if (loaded == null || !loaded.readable) { close(); screen.host.toast(Strings.Player.CANNOT_OPEN); return@main }
                    if (wantsPlay) player.play()
                    settled()
                    readies(wantsPlay)
                }
            }
        }
    }

    private fun turnedOn() {
        marks.anew()
        pausedAt = -1
        moving = true
        startedAt = SystemClock.elapsedRealtime()
        hopped = true
        following.follows()
        expected = null
        awake = null
        if (on) return
        on = true
        screen.bars.listening = true
        // The page alone, as it is read; a tap brings the bars, the mini player with them.
        screen.showBars(false)
        screen.applyControls()
        screen.root.post(ticker)
    }

    private fun readies(plays: Boolean) { readyUntil = if (plays) SystemClock.elapsedRealtime() + READY_MS else 0L }

    /** It plays, or will in a moment. */
    private fun plays(s: PlayerState): Boolean = s.playing || !s.ended && SystemClock.elapsedRealtime() < readyUntil

    private fun settled() {
        moving = false
        startedAt = SystemClock.elapsedRealtime()
    }

    /** Ends it: the marks and the bar go, the audiobook pauses at its place. */
    fun close(pause: Boolean = true) {
        asking++
        if (!on) return
        on = false
        reads = false
        handed = false
        lookingUp = false
        sending = false
        pausedAt = -1
        sent = null
        pointed = false
        val id = audio?.id
        if (pause && player.state().id == id) player.pause()
        screen.root.removeCallbacks(ticker)
        marks.clear()
        text?.let { letGo(it) }
        text = null
        audio = null
        sections.clear()
        asked.clear()
        moving = false
        stood = null
        following.follows()
        screen.bars.listening = false
        if (!screen.closed) { screen.showBars(screen.bars.shown); screen.applyControls() }
    }

    // ---- the player over the book ----

    /** For the player opened on the audiobook, which plays on: what it is; null when none is read. */
    fun handOver(): AudiobookRecord? = audio?.takeIf { on }?.also { handed = true }

    /** The book's menu opens the player at the page, with the book not read aloud till then. */
    fun expect(pair: Pairing, record: AudiobookRecord) { if (!on) expected = pair to record }

    /** The book leaves the screen: the voice stops, but for its own player. */
    fun leave() {
        if (!handed) { close(); return }
        reads = false
        screen.root.removeCallbacks(ticker)
    }

    fun gone() = close(pause = !handed)

    /** The book is on the screen again: the text follows what its player plays. */
    fun back() {
        val wanted = expected
        expected = null
        if (on) {
            if (!handed) return
            handed = false
            if (player.state().id != audio?.id) { close(pause = false); return }
            asking++
            lookingUp = false
            pointed = true
            turnedOn()
            settled()
            screen.applyControls()
            screen.root.post(ticker)
        } else if (wanted != null) {
            val s = player.state()
            if (s.playing && s.id == wanted.second.id) follow(wanted.first, wanted.second)
        }
    }

    /** What plays already is followed, moved nowhere. */
    private fun follow(pair: Pairing, record: AudiobookRecord) {
        val mine = ++asking
        app.threads.sync {
            val opened = MapText.open(app, pair, screen.book, record) { why -> app.sync.log.refused(Strings.SyncLog.SYNC_LISTENING, Strings.SyncLog.syncLoose(why)) }
            app.threads.main {
                if (opened == null) return@main
                if (mine != asking || on || screen.closed || !screen.root.isShown || player.state().id != record.id) { letGo(opened); return@main }
                sections.clear()
                asked.clear()
                text = opened
                audio = record
                turnedOn()
                settled()
            }
        }
    }

    private fun letGo(t: MapText) = app.threads.sync { runCatching { t.close() } }

    // ---- the mini player ----

    fun playPause() {
        pausedAt = -1
        val s = player.state()
        wantsPlay = !plays(s)
        readyUntil = 0L
        if (!wantsPlay) { player.pause(); return }
        pointed = false
        if (following.away) returns()
        player.play()
    }

    /** A sentence back or on; where none is known, ten seconds. Paused, it stays so, and the sentence is shown. */
    fun step(way: Int) {
        val line = timeline ?: return
        if (moving) return
        val s = player.state()
        val to = text?.map?.step(line.secondOf(s.index, s.positionMs), way, sent) ?: return skip(way)
        stepped(s)
        sent = to
        val at = line.at(ms(to))
        player.seek(at.ms, at.index)
    }

    /** The voice is sent elsewhere by a key: its page is gone to, whatever was looked at. */
    private fun stepped(s: PlayerState) {
        marks.anew()
        hopped = true
        following.follows()
        pausedAt = -1
        pointed = !plays(s)
        readies(!pointed)
    }

    private fun skip(way: Int) {
        val s = player.state()
        val a = audio ?: return
        val lengths = a.tracks.mapIndexed { i, t -> if (i == s.index && s.durationMs > 0) s.durationMs else t.durationMs }
        val (index, at) = skipTarget(lengths, s.index, s.positionMs, way * SKIP_MS) ?: return
        stepped(s)
        player.seek(at, index)
    }

    fun speed() {
        val a = audio ?: return
        screen.host.sheets.show(SpeedSheet(player.state().speed) { chosen ->
            player.setSpeed(chosen)
            player.rememberSpeed(a.id, chosen)
            app.threads.store { app.audiobooks.saveSpeed(a.id, chosen) }
        })
    }

    // ---- what the reader does ----

    /** Another page is shown; `turn`: turned, by this one or the reader, else handed over (VoiceFollow.turned). */
    fun turned(turn: Boolean) {
        if (!on) return
        marks.redraw()
        following.turned(turn, marks.moves, SystemClock.elapsedRealtime())
    }

    /** Contents, Go to page, a search's find, a link or the way back: the page that comes is the reader's. */
    fun jumped() {
        if (!on) return
        turnUntil = 0L
        marks.still()
        following.jumped(SystemClock.elapsedRealtime())
    }

    /** The pages laid out anew (another size or font). */
    fun relaid() { if (on) marks.redraw() }

    /** Scrolled by hand, and the finger lifted. */
    fun looked() { if (on) { following.looked(); marks.still() } }
    fun lifted() = following.lifted()

    /** The pill: the page goes to the voice and follows it again. */
    fun returns() {
        following.follows()
        marks.anew()
        hopped = true
        pointed = !plays(player.state())
        // Music, or a gap: to where it last read.
        if (reading(player.state()) == null) stood?.let { goTo(it, SystemClock.elapsedRealtime()) }
    }

    /** The pill's ×: away for as long as the page is only looked at. */
    fun hush() = following.hush()

    /** Told where the voice, reading `r` of `s`, is to what is shown: the page may follow it again. */
    private fun look(r: BeadMap.Reading, s: Spoken.Sentence, now: Long) {
        val at = wordPlace(s, r)
        stood = at
        val scrolled = app.settings.scrollText
        val glides = scrolled && screen.page.gliding
        if (glides) following.glides()
        if (!following.held) return
        val page = screen.shownPage ?: return
        val sight = if (scrolled) scrolledSight(page, at) ?: return else sight(page, at, r, s)
        following.sees(sight, quiet = !glides && !(scrolled && screen.selection.active), now)
    }

    private fun sight(page: Page, at: Place, r: BeadMap.Reading, s: Spoken.Sentence): Sight {
        if (onPage(page, at)) return Sight.HERE
        // Turned a little early: the voice comes to it in this sentence or with the next.
        val soon = page.place > at && (onPage(page, s.to) || sentence(r.sentence + 1)?.let { onPage(page, it.from) } == true)
        return if (soon) Sight.NEAR else Sight.GONE
    }

    /** Null while the row read is not known. */
    private fun scrolledSight(page: Page, at: Place): Sight? {
        val next = screen.pages?.next
        if (!onPage(page, at) && !VoiceScroll.comesTo(next?.place, next?.end, screen.page.endsChapter, at)) return Sight.GONE
        val (top, foot, high) = marks.stands() ?: return null
        return if (!VoiceScroll.seen(top, foot, high)) Sight.GONE else if (VoiceScroll.rejoins(top, foot, high)) Sight.HERE else Sight.NEAR
    }

    // ---- following ----

    private fun tick() {
        val a = audio ?: return
        val root = screen.root
        if (!root.isShown || root.windowVisibility != View.VISIBLE) return
        val s = player.state()
        val now = SystemClock.elapsedRealtime()
        if (s.id != a.id) {
            // Another audiobook plays, or the player was put away; a moment is given while this one opens.
            if (!moving && now - startedAt > OPENING_MS) close(pause = false)
            return
        }
        reads = s.playing
        val plays = plays(s)
        screen.bars.listen.show(plays || moving && wantsPlay, s.speed)
        // Paused, the screen goes off as in any book: a phone put down, or a sleep timer run out, must not leave it lit.
        if (sounds != awake) { awake = sounds; screen.keepAwake() }
        if (awake == true && now - awakeAt > AWAKE_MS) { awakeAt = now; (app.platform.system as? AndroidSystem)?.stillThere() }
        if (plays == s.playing) wantsPlay = VoiceStep.wants(s, a.id, moving, wantsPlay)
        if (moving) return
        if (s.ended) { close(); return }
        if (s.playing) heardAhead(s, now)
        val r = reading(s)
        if (lookedUp(s, r)) return
        if (plays) pointed = false
        val read = r?.let { sentenceOf(it) }
        if (r != null && read != null) look(r, read, now)
        if (!following.held && (s.playing || hopped)) (reading(s, (if (Tokens.still) STILL_AHEAD_S else AHEAD_S) * s.speed) ?: r)?.let { keepUp(it, now) }
        if (r == null) marks.nothing(now) else if (read != null) mark(r, read, plays && !following.away)
        if (app.settings.scrollText && (plays || pointed)) marks.hold()
    }

    /**
     * The voice waits while a word is looked up: paused as the selection's popup, a note or the dictionary opens, and on from
     * the start of its sentence once they are gone, if it was playing. True when it was set off just now.
     */
    private fun lookedUp(s: PlayerState, r: BeadMap.Reading?): Boolean {
        val now = screen.selection.active || screen.host.sheets.open is DictionarySheet
        if (now == lookingUp || !now && sending) return false
        lookingUp = now
        if (now) {
            if (s.playing && r != null) { pausedAt = r.sentence; wantsPlay = false; player.pause() }
            return false
        }
        val start = text?.map?.takeIf { pausedAt >= 0 }?.start(pausedAt)
        pausedAt = -1
        val record = audio
        val line = timeline
        if (start == null || record == null || line == null) return false
        wantsPlay = true
        marks.anew()
        hopped = !following.held
        sent = start
        play(record, line.at(ms(start)), ++asking)
        return true
    }

    /** The sentences marked together with E-ink on, the first and the last. */
    private var together = 0..-1

    /** The sentence of `r` marked; with E-ink on, one read in a moment has the next marked with it, so the panel is not drawn twice in a second. */
    private fun mark(r: BeadMap.Reading, s: Spoken.Sentence, playing: Boolean) {
        val map = text?.map
        if (!Tokens.still || map == null) { marks.show(r, s, r.sentence, s.from, s.to, playing); return }
        if (r.sentence !in together) {
            fun second(k: Int) = map.start(k)?.takeIf { !it.beside }?.second
            val began = second(r.sentence)
            var last = r.sentence
            while (last - r.sentence < TOGETHER && sentence(last + 1)?.from?.chapter == s.from.chapter) {
                val next = second(last + 1)
                if (began == null || next == null || next - began >= SHORT_S) break
                last++
            }
            together = r.sentence..last
        }
        val from = sentence(together.first) ?: s
        val to = sentence(together.last) ?: s
        marks.show(r, s, together.first, from.from, to.to, playing)
    }

    /** Told every second where the voice is, so the sound to come is heard before the voice comes to it. */
    private fun heardAhead(s: PlayerState, now: Long) {
        if (now - toldAt < TOLD_MS) return
        toldAt = now
        timeline?.let { text?.voiceAt(it.secondOf(s.index, s.positionMs)) }
    }

    private fun reading(s: PlayerState, on: Double = 0.0): BeadMap.Reading? {
        val line = timeline ?: return null
        val second = line.secondOf(s.index, s.positionMs)
        val began = sent?.second?.takeIf { second < it && second > it - 2 * EARLY_S }
        return text?.map?.at((began?.plus(BEGUN_S) ?: second) + on)
    }

    /** The sentence of a reading, its section read first when it is not here yet (null until then). */
    private fun sentenceOf(r: BeadMap.Reading): Spoken.Sentence? = sentence(r.sentence)

    private fun sentence(n: Int): Spoken.Sentence? {
        val t = text ?: return null
        if (n >= t.map.sentences) return null
        val (c, k) = t.map.placeOf(n)
        if (c in sections) return sections[c]?.sentences?.getOrNull(k)
        if (asked.add(c)) app.threads.sync {
            val spoken = runCatching { t.spoken(c) }.getOrNull()
            app.threads.main { if (text === t) { if (sections.size > SECTIONS_KEPT) { sections.clear(); asked.clear(); asked.add(c) }; sections[c] = spoken } }
        }
        return null
    }

    private fun wordPlace(s: Spoken.Sentence, r: BeadMap.Reading): Place = s.wordAt(r.bead, r.of).let { if (it < 0) s.from else s.fromOf(it) }

    private fun onPage(page: Page, at: Place): Boolean = Spoken.onPage(page.place, nextPlace(page), at)

    private fun nextPlace(page: Page): Place? {
        val tp = screen.pages ?: return null
        return page.end ?: when {
            page === tp.previous -> tp.current?.place
            page === tp.current -> tp.next?.place
            else -> null
        }
    }

    /** The page turned to where the voice is about to be, when it is not on what is shown. */
    private fun keepUp(r: BeadMap.Reading, now: Long) {
        val tp = screen.pages ?: return
        val page = screen.shownPage ?: return
        val at = wordPlace(sentenceOf(r) ?: return, r)
        val next = tp.next
        if (onPage(page, at)) { hopped = false; return }
        // Sent on by a key once more, it does not wait for the page gone to before.
        if (now < turnUntil && !hopped || screen.selection.active) return
        // Scrolled text shows the next page under this one: it is moved to (VoiceMarks.hold), not turned to.
        val scrolled = app.settings.scrollText
        if (scrolled && VoiceScroll.comesTo(next?.place, next?.end, screen.page.endsChapter, at)) return
        val onNext = next != null && Spoken.onPage(next.place, next.end, at)
        if (onNext && !hopped && !scrolled) { turnUntil = now + TURN_MS; following.turns(now); screen.page.turn(1) } else goTo(at, now)
        hopped = false
    }

    private fun goTo(at: Place, now: Long) {
        turnUntil = now + TURN_MS
        screen.reader?.goTo(at)
    }

    private fun ms(start: BeadMap.Start): Long = ((start.second - EARLY_S) * 1000).toLong().coerceAtLeast(0)

    private companion object {
        const val TICK_MS = 40L
        const val STILL_TICK_MS = 250L
        const val SKIP_MS = 10_000L
        /** The page turns this long before the voice comes to the next one, in the audiobook's seconds. */
        const val AHEAD_S = 0.25
        /** And with E-ink on: a panel takes longer to draw a page. Not tried on one yet. */
        const val STILL_AHEAD_S = 0.7
        /** A sentence shorter than this, and so many after it at the most, are marked together with E-ink on. */
        const val SHORT_S = 1.2
        const val TOGETHER = 3
        /** The voice begins this much before its sentence, so its first sound is not cut. */
        const val EARLY_S = 0.12
        /** Just past a sentence's first moment: half a step of the map. */
        const val BEGUN_S = 0.02
        const val TURN_MS = 1200L
        /** The player makes ready within this after it was sent somewhere. */
        const val READY_MS = 1500L
        const val OPENING_MS = 5000L
        const val AWAKE_MS = 30_000L
        const val TOLD_MS = 1000L
        const val SLOW_MS = 1000L
        const val SECTIONS_KEPT = 4
    }
}
