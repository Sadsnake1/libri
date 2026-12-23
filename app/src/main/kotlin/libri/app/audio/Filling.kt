package libri.app.audio

import libri.app.kit.Strings
import libri.app.shell.CrashLog
import libri.core.sync.Pairing
import libri.core.sync.SyncCancelled
import libri.core.sync.SyncParallel
import libri.core.sync.beads.BeadMap
import libri.core.sync.beads.BeadPath
import libri.core.sync.beads.Hearing
import libri.core.sync.beads.PartSearch
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * The rest of a pair made from part of its sound (core's PartSearch): the whole audiobook is heard behind the reader's back,
 * from where they are on, and its map grows as it is ([Maps.put]). A place asked for that is not heard yet is heard first.
 * What an earlier pairing heard is laid before anything more is heard. Once all is heard the whole is searched as if it had been heard at once, and that map is the pair's. One pair at a time,
 * on a thread of its own, and only while the phone can spare it ([waits]), but for a place asked for and what comes next to the
 * voice in the open book. Cut off (Libri closed, another pairing begun), it goes on when the book or the audiobook is next opened ([goOn]).
 */
class Filling(private val home: Home, private val mapMs: Long = MAP_MS, private val keptMs: Long = KEPT_MS) {
    /** What it works on: the app's own pairs ([Pairs]), or a test's. */
    interface Home {
        val maps: Maps
        /** The cores for a place asked for and the rest, and for what a reader waits on. */
        val parallel: SyncParallel
        val parallelAll: SyncParallel
        fun stands(pair: Pairing): Boolean
        /** The pair's text and its audiobook's sound, opened; null when they are not the ones matched any more. */
        fun open(pair: Pairing, stop: () -> Boolean): Pair<BookText, HeardSound>?
        /** Where the audiobook was left, or is played now, in seconds. */
        fun leftAt(pair: Pairing): Double?
        /** Libri is on the screen: a place may be asked for. */
        val seen: Boolean
        /** Why nothing is to be heard that nobody waits for; null: all there is may be. */
        val waits: Wait?
        /** What is left in the battery, in mAh, for the Sync log; null when the phone does not say. */
        val batteryMah: Int?
        /** Rings `bell` at each change of heat and charger, till what it answers is called. */
        fun watch(bell: () -> Unit): () -> Unit
        fun told(entry: SyncLog.Entry)
        fun background(task: () -> Unit)
    }

    /** Why nothing is heard for now. */
    enum class Wait { WARM, LOW, AWAY }
    /** Why it ended before all was heard. */
    enum class End { ANOTHER_PAIRING, ANOTHER_BOOK, NO_PAIR }

    @Volatile private var work: Work? = null
    /** A pairing is under way: no other pair's rest is gone on with, for two audiobooks' sound would be held at once. */
    @Volatile private var held = false

    /** What a pairing by the sound hands over: its parts, still open. */
    class Parts(val pair: Pairing, val text: BookText, val sound: HeardSound, val part: PartSearch)

    /** From a pairing just made. `stopped` is what its sound's `stop` asks. */
    fun begin(parts: Parts, stopped: Stop) = started(Work(parts.pair, stopped) { parts })

    /** Whether to end, told once. */
    class Stop {
        val now: Boolean get() = why != null
        @Volatile var why: End? = null
            private set
        fun end(why: End) { this.why = why; bell.release() }
        /** Rung when there is something to look at before the wait is over ([Work.held]). */
        val bell = Semaphore(0)
    }

    /** Whether the rest of this audiobook is being heard: its newest map may be in memory alone. */
    fun of(audioId: String): Boolean = work?.pair?.audioId == audioId

    /** A pair whose book or audiobook is opened: what is left of its sound is heard, if any is. Database thread. */
    fun goOn(pair: Pairing) {
        if (held || !pair.mapped || work?.pair?.made == pair.made || !home.maps.unfinished(pair)) return
        started(Work(pair, Stop()) { stop -> opened(pair, stop) })
    }

    @Synchronized private fun started(next: Work) {
        if (work?.pair?.made == next.pair.made) return
        val last = work
        work = next
        last?.stop?.end(End.ANOTHER_BOOK)
        next.thread = thread(name = "libri-filling", isDaemon = true) {
            // Two at once would hold two audiobooks' scores.
            last?.thread?.join()
            next.run()
            synchronized(this) { if (work === next) work = null }
        }
    }

    /** Libri is on the screen again: what waited for that is looked at. */
    fun look() { work?.stop?.bell?.release() }

    /** Ends it, and waits until its files are let go. Never on the main thread. */
    fun stop(why: End = End.ANOTHER_BOOK) {
        // Read as one: a work just begun has its thread by then.
        val thread = synchronized(this) { work?.let { it.stop.end(why); it.thread } }
        thread?.join()
    }

    /** For a pairing, which needs the memory and may want the same audiobook's files: ended, and none begun but by [begin] till [letGo]. */
    fun hold() { held = true; stop(End.ANOTHER_PAIRING) }

    fun letGo() { held = false }

    /** Ended when it is of this audiobook, not waited for. */
    fun stop(audioId: String) { work?.takeIf { it.pair.audioId == audioId }?.stop?.end(End.NO_PAIR) }

    /** Where `sentence` is read, its sound heard for it if need be; null when it is not found. Blocks; `cancelled` ends the wait. */
    fun start(pair: Pairing, sentence: Int, cancelled: () -> Boolean): BeadMap.Start? = ask(pair, cancelled) { w, asked ->
        val s = w.map?.start(sentence)
        if (s != null && !s.beside) { asked.start = s; null }
        else { asked.start = s; w.parts.part.frameOf(w.map!!.beadOf(sentence)) }
    }?.start

    /** The map of a pair whose own is gone, made again from what was heard for it; null when that is gone too. Blocks. */
    fun again(pair: Pairing, cancelled: () -> Boolean): BeadMap? {
        goOn(pair)
        val w = work?.takeIf { it.pair.made == pair.made } ?: return home.maps.of(pair)
        while (w.map == null && !w.over && !cancelled()) Thread.sleep(WAIT_MS)
        return w.map ?: home.maps.of(pair)
    }

    /** The sound round `second` heard, so the pair's map knows it if it reads anything. Blocks. */
    fun hear(pair: Pairing, second: Double, cancelled: () -> Boolean) {
        ask(pair, cancelled) { w, _ -> if (w.map?.at(second) != null) null else (second * FPS).toInt() }
    }

    /**
     * The voice is at `second` with the book open, told every second: what comes next is heard ahead of it, whatever the phone's
     * state. Main thread.
     */
    fun towards(pair: Pairing, second: Double) {
        val at = (second * FPS).toInt()
        work?.takeIf { it.pair.made == pair.made }?.let { it.towards(at); return }
        // Another pair's rest took its place, or it was ended: this is the one listened to. Its files are looked at off the main thread.
        // Begun by this only so often: one that cannot go on would end and begin again every second.
        if (triedFor == pair.made && now() - triedAt < TRIED_MS) return
        home.background {
            goOn(pair)
            work?.takeIf { it.pair.made == pair.made }?.let { triedFor = pair.made; triedAt = now(); it.towards(at) }
        }
    }
    @Volatile private var triedFor = 0L
    @Volatile private var triedAt = 0L

    /** `wants` answers the frame whose sound is needed, or null once it is known. */
    private class Asked(val wants: (Work, Asked) -> Int?) {
        val done = CountDownLatch(1)
        @Volatile var start: BeadMap.Start? = null
        @Volatile var cancelled = false
        var tries = 0
        /** Its stretch is being read or heard: nothing is asked for ahead of what that shows. */
        @Volatile var out = false
        var first = 0
        val since = now()
        /** Seconds of it, for the Sync log: for its sound, hearing it, what the text's pieces cost a clip, and the search. */
        var unpackS = 0.0
        var hearS = 0.0
        var magnetS = 0.0
        var searchS = 0.0
    }

    private fun ask(pair: Pairing, cancelled: () -> Boolean, wants: (Work, Asked) -> Int?): Asked? {
        goOn(pair)
        val w = work?.takeIf { it.pair.made == pair.made && !it.searching } ?: return null
        val asked = Asked(wants)
        w.asked = asked
        w.stop.bell.release()
        while (!asked.done.await(WAIT_MS, TimeUnit.MILLISECONDS)) if (cancelled() || w.over || w.searching) { asked.cancelled = true; break }
        return asked
    }

    /** The parts of a pair cut off, opened again: what was heard and found is read; with that gone, the samples are asked over the text once more. */
    private fun opened(pair: Pairing, stop: Stop): Parts? {
        val (text, sound) = home.open(pair) { stop.now } ?: return null
        try {
            val part = PartSearch(sound.scores, text.beads, home.parallel, FastRows.orPlain) { stop.now }
            for (r in sound.before) part.keep(r)
            if (!home.maps.goOn(pair, part)) {
                sound.hear(home.parallelAll, part::nextSample, part::hear)
                // Samples that do not tell leave the pair with nothing believed till all is heard: it was matched, so all is.
                if (!stop.now && part.told) keepFound(pair, part)
            }
            if (!stop.now) return Parts(pair, text, sound, part)
        } catch (e: Exception) {
            sound.close()
            throw e
        }
        sound.close()
        return null
    }

    /** What a pairing found, for another day; not kept, it is only asked again. */
    fun keepFound(pair: Pairing, part: PartSearch) = try { home.maps.keepFound(pair, part) } catch (e: IOException) {
        CrashLog.step("what a pairing found not kept (${e.javaClass.simpleName})")
    }

    private inner class Work(val pair: Pairing, val stop: Stop, private val open: (Stop) -> Parts?) {
        var thread: Thread? = null
        lateinit var parts: Parts
        @Volatile var map: BeadMap? = null
        @Volatile var asked: Asked? = null
        /** The frame to go on hearing from. */
        @Volatile var from = 0
        /** Where the voice last was in the open book; -1 before it was. The [STRETCH] after it is heard whatever the phone's state. */
        @Volatile private var voice = -1
        /** Stretches asked for and not heard yet. */
        private var out = 0
        @Volatile var over = false
        /** The sound round the page last read is to be heard first: a jump from there is the likeliest. */
        private var page = false
        /** All is heard and the whole is searched: the map as it is answers. */
        @Volatile var searching = false
        /** The map knows all that is heard. */
        private var laid = false
        /** The map as it is was written, or came from its file. */
        private var written = false
        private var mapAt = 0L
        private var keptAt = 0L
        private var lines = emptyList<String>()
        /** Seconds waited, by why; and what it waits for this moment. */
        private val waited = java.util.EnumMap<Wait, Double>(Wait::class.java)
        @Volatile private var waits: Wait? = null
        private var unwatch: (() -> Unit)? = null

        /** Few cores for what nobody waits for; for a place asked for, a pairing's. */
        private val cores = SyncParallel { count, task -> (if (asked?.out == true) home.parallelAll else home.parallel).run(count, task) }

        fun run() {
            val began = now()
            val battery = home.batteryMah
            var note = ""
            var before = 0.0
            fun ended() = Strings.SyncLog.syncFillingStopped(before / 60, if (::parts.isInitialized) parts.part.heardS / 60 else 0.0, stop.why)
            try {
                parts = open(stop) ?: return
                if (voice >= 0) from = voice else { from = listenedTo(); page = parts.text.page >= 0 }
                publish()
                written = true
                keptAt = now()
                before = parts.part.heardS
                // A place asked for does not wait for what is being read for nobody.
                while (parts.sound.hear(cores, ::next, ::heard) { asked?.out == false } && !stop.now) { parts.part.giveUp(); out = 0 }
                note = if (stop.now) ended() else finish(before)
            } catch (e: SyncCancelled) {
                note = ended()
            } catch (e: Exception) {
                // What a task on the pool threw arrives wrapped (ExecutionException).
                note = if (stop.now || e.cause is SyncCancelled) ended()
                    else Strings.SyncLog.syncFailed(e.javaClass.simpleName, e.message ?: "")
            } catch (e: OutOfMemoryError) {
                note = Strings.SyncLog.SYNC_NO_MEMORY
            } finally {
                over = true
                asked?.done?.countDown()
                unwatch?.invoke()
                if (::parts.isInitialized) {
                    parts.sound.close()
                    if (map?.whole == false) keepSoFar()
                }
                if (note.isNotEmpty()) log(Strings.SyncLog.SYNC_FILLING, map?.whole == true, note + waited.entries.joinToString("") { Strings.SyncLog.syncWaited(it.key, it.value) } + Strings.SyncLog.syncBattery(battery, home.batteryMah), began)
            }
        }

        fun towards(at: Int) {
            from = at
            voice = at
            // Asleep only while all of that is heard.
            if (waits != null && voiceNears()) stop.bell.release()
        }

        /** Whether the voice comes to sound not heard yet, nor asked for. */
        private fun voiceNears(): Boolean = voice.let { it >= 0 && (parts.part.firstLeft(it) ?: Int.MAX_VALUE) < it + STRETCH }

        /** Where the audiobook was left, or is played now: the part most likely to be wanted. */
        private fun listenedTo(): Int = ((home.leftAt(pair) ?: 0.0) * FPS).toInt()

        private fun next(): IntRange? {
            while (true) {
                if (stop.now) return null
                if (asked == null && held()) {
                    // What is out comes first; then this is asked again, and waits.
                    if (out > 0) return null
                    // What is known so far is for the reader now, and kept: this may last hours, and Libri may be ended meanwhile.
                    if (!laid) publish()
                    if (!written) keepSoFar()
                    // A few seconds' work, once: a place asked for would wait for it, on a phone that saves its battery as on any.
                    if (waits == Wait.WARM || !parts.part.prepare()) waitFor(waits!!)
                    continue
                }
                val r = wanted() ?: return null
                out++
                if (!parts.part.has(r)) return r
                // Heard for an earlier pairing: laid now, and what comes next is asked for.
                heard(r)
            }
        }

        /**
         * Asleep until something changes: the phone's state, a place asked for, the voice near what is not heard, the end. No lock
         * is held, so the phone may sleep as well.
         */
        private fun waitFor(why: Wait) {
            // Told of changes first, and then looked once more, so that none is missed.
            if (unwatch == null) { unwatch = home.watch { stop.bell.release() }; CrashLog.step(Strings.SyncLog.syncWaits(why)); return }
            val since = now()
            stop.bell.tryAcquire(LOOK_S, TimeUnit.SECONDS)
            stop.bell.drainPermits()
            waited.merge(why, (now() - since) / 1000.0, Double::plus)
        }

        /** Whether nothing is to be heard for now; [waits] is why. */
        private fun held(): Boolean {
            waits = home.waits
            // Nothing left to hear: what is still to be done is the end of it.
            if (waits == null || voiceNears() || parts.part.firstLeft(0) == null) return false
            // What is kept costs little, and the map is only as good as what is laid of it.
            return waits == Wait.WARM || !parts.part.keptLeft
        }

        private fun wanted(): IntRange? {
            asked?.let { a ->
                if (a.out) return null
                // What was heard since the map was last made may hold it already.
                if (!laid) publish()
                val frame = if (a.cancelled || a.tries == TRIES) null else a.wants(this, a)
                val r = frame?.let { from = it; parts.part.round(it) }
                if (r != null) { a.tries++; a.out = true; a.first = r.first; return r }
                // Its sound is being heard this moment, for no one: this is asked again once it is.
                if (frame != null && parts.part.awaited(frame)) return null
                answered(a)
            }
            if (page) {
                page = false
                // Nothing is heard there when it is known already.
                if (map!!.start(parts.text.page)?.beside != false) parts.part.round(parts.part.frameOf(map!!.beadOf(parts.text.page)))?.let { return it }
            }
            // What a place asked for would have to wait for, and the end needs: made now, a little at a time.
            while (!voiceNears() && parts.part.prepare()) if (stop.now || asked != null) return wanted()
            val most = if (home.seen) SHORT else STRETCH
            return if (voiceNears()) parts.part.next(voice, most) else parts.part.nextKept(from, most) ?: parts.part.next(from, most)
        }

        private fun heard(r: IntRange) {
            parts.part.hear(r)
            out--
            laid = false
            val a = asked
            if (a == null && from !in r && now() - mapAt < mapMs) {
                // A lot of it comes at once: a place asked for would wait for the laying of it all.
                if (parts.part.has(r)) parts.part.place()
                return
            }
            publish()
            if (a != null && a.out && r.first == a.first && !parts.part.has(r)) { a.unpackS += parts.sound.lastWaitS; a.hearS += parts.sound.lastHearS }
            // Libri may be ended at any time, with no word of it.
            if (a == null && mapAt - keptAt > keptMs) keepSoFar()
            // A stretch asked for before it may come first; its own is then still to come.
            if (a != null && a.out && r.first == a.first) { a.out = false; if (a.cancelled || a.wants(this, a) == null) answered(a) }
        }

        private fun answered(a: Asked) {
            if (asked === a) asked = null
            a.done.countDown()
            if (!a.cancelled && a.tries > 0) log(Strings.SyncLog.SYNC_HEARD_FOR, map?.at(from / FPS) != null,
                Strings.SyncLog.syncHeardFor(a.tries, (now() - a.since) / 1000.0, a.unpackS, a.hearS, a.magnetS, a.searchS), a.since)
        }

        private fun mapOf(path: BeadPath, whole: Boolean) = BeadMap.of(pair.made, path, parts.text.beads, parts.text.counts, whole)

        private fun publish() {
            val a = asked
            val since = now()
            val magnets = parts.part.magnetS
            val m = mapOf(parts.part.lay(asked = asked != null), whole = false)
            map = m
            laid = true
            written = false
            mapAt = now()
            if (a != null) { val of = parts.part.magnetS - magnets; a.magnetS += of; a.searchS += (mapAt - since) / 1000.0 - of }
            if (home.stands(pair)) home.maps.put(pair, m) else stop.end(End.NO_PAIR)
        }

        /** All is heard: the whole searched from what the parts told, and its map kept. One that finds less than the parts did changes nothing. */
        private fun finish(before: Double): String {
            publish()
            searching = true
            val at = now()
            val path = parts.part.finish()
            val m = path?.takeIf { it.share >= map!!.path.share * LEAST_KEPT }?.let { mapOf(it, whole = true) } ?: mapOf(map!!.path, whole = true)
            if (!home.stands(pair)) return ""
            map = m
            // Not kept (the phone is full): this session has it, and what was heard stays for the next one to end it from.
            if (keep(m)) parts.sound.drop() else home.maps.put(pair, m)
            lines = listOf(Strings.SyncLog.syncMapTimes(parts.sound.unpackS, parts.sound.hearS, (now() - at) / 1000.0, parts.sound.decoders, FastRows.orPlain === FastRows))
            return Strings.SyncLog.syncFilled(before / 60, parts.part.heardS / 60, parts.part.sureClips, parts.part.clipCount, 100 * m.path.share)
        }

        private fun keepSoFar() {
            keptAt = now()
            written = true
            if (!home.stands(pair)) return
            keep(map!!)
            keepFound(pair, parts.part)
        }

        private fun keep(m: BeadMap): Boolean = try { home.maps.write(pair, m); true } catch (e: IOException) {
            CrashLog.step("a pair's map not kept (${e.javaClass.simpleName})")
            false
        }

        private fun log(way: String, found: Boolean, note: String, since: Long) = home.told(SyncLog.Entry(way = way, found = found, fit = Double.NaN,
            wide = "", voiceMinutes = 0.0, voiceS = 0.0, decodingS = 0.0, layingS = 0.0, allS = (now() - since) / 1000.0, note = note, lines = lines))
    }

    companion object {
        /**
         * Why a phone hears nothing that nobody waits for, or null. The heat is asked first, on the charger too. Whether it saves
         * its battery is not asked: that says nothing of a phone that always does, and how full the battery is does.
         */
        fun waits(warm: Boolean, charging: Boolean, seen: Boolean, percent: Int): Wait? = when {
            warm -> Wait.WARM
            charging -> null
            !seen -> Wait.AWAY
            percent in 0 until LOW_PERCENT -> Wait.LOW
            else -> null
        }

        /** Milliseconds from no moment in particular. */
        private fun now(): Long = System.nanoTime() / 1_000_000

        private const val FPS = Hearing.FPS
        /** Frames heard at a time: over three minutes. */
        const val STRETCH = 10_000
        /** And while Libri is on the screen: a minute, as a place asked for waits behind two of them. */
        const val SHORT = 3000
        /** Held back, it looks again by itself this seldom. */
        private const val LOOK_S = 600L
        /** The least of the battery, in percent, that sound nobody waits for is heard on. */
        const val LOW_PERCENT = 30
        /** A rest that ended by itself is begun again for the voice no sooner. */
        private const val TRIED_MS = 60_000L
        /** Stretches heard for one place before it is said not to be found. */
        private const val TRIES = 6
        /** The map is made anew this often while nothing is asked for: all of its path is written each time. */
        private const val MAP_MS = 10_000L
        /** The map and what was found are written this often. */
        private const val KEPT_MS = 60_000L
        private const val WAIT_MS = 100L
        /** The whole's search must believe as much of the audiobook as its parts did, near enough. */
        private const val LEAST_KEPT = 0.9
    }
}
