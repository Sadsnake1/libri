package libri.app.audio

import android.os.SystemClock
import libri.app.shell.App

/**
 * Keeps the library's record of the audiobook playing up to date whatever is on screen: its place, and the time heard
 * into the history, every 30 s while it plays and whenever it stops. The playback service tells it, on the main thread;
 * what it writes is written on the database thread.
 */
internal class ListenKeeper(private val app: App) {
    /** Where an audiobook is: its file, the place in it, and the file's length (-1 while not known). */
    class Place(val id: String, val index: Int, val positionMs: Long, val durationMs: Long)

    private var placeKept = 0L
    private var heardTaken = 0L

    /** Each tick of the service while it plays. */
    fun playing(place: Place) {
        val now = SystemClock.elapsedRealtime()
        // A tick a moment early still counts: the service ticks every 30 s while playing, faster under a sleep timer.
        if (now - placeKept >= PLACE_EVERY_MS - SLACK_MS) keep(place, now)
        if (now - heardTaken >= HEARD_EVERY_MS - SLACK_MS) takeHeard(now)
    }

    /** It stopped (a pause, the end, an error, another book loaded): the place it stopped at, if given, and the time heard. */
    fun stopped(place: Place?) {
        val now = SystemClock.elapsedRealtime()
        if (place != null) keep(place, now)
        takeHeard(now)
    }

    fun speed(id: String, speed: Float) {
        app.threads.store { app.audiobooks.saveSpeed(id, speed) }
    }

    private fun keep(place: Place, now: Long) {
        placeKept = now
        // The backup takes it with its next write, starting no timer of its own.
        app.threads.store { app.backup.often { app.audiobooks.saveProgress(place.id, place.index, place.positionMs, place.durationMs) } }
    }

    private fun takeHeard(now: Long) {
        heardTaken = now
        app.threads.store { app.backup.often { app.takeHeard() } }
    }

    private companion object {
        // Each write is the whole record and tells the backup, so not at every tick (a sleep timer's fade ticks four times a
        // second). The service keeps the exact place in its own preferences at every pause, file and stop, so 30 s here
        // loses nothing.
        const val PLACE_EVERY_MS = 30_000L
        const val HEARD_EVERY_MS = 30_000L
        const val SLACK_MS = 500L
    }
}
