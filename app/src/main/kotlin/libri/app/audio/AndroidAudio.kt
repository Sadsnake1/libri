package libri.app.audio

import android.app.Activity
import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import libri.app.kit.Strings
import libri.app.shell.App
import libri.app.shell.CrashLog
import libri.core.audio.heardToEnd
import libri.core.platform.Audio
import libri.core.platform.HeardTime
import libri.core.platform.OpenRequest
import libri.core.platform.PlayerState
import libri.core.platform.SavedPosition

/**
 * The Audio interface for the screens: a Media3 MediaController connected to PlaybackService. Media3 wants its
 * controller used on the main thread: a call from there acts at once and answers with the player's state; a call from
 * another thread is passed to the main thread and answers with the state as last known. Until the controller has
 * connected (the first call starts the service), calls wait and the answer is the state as it will be.
 */
class AndroidAudio(private val context: Context) : Audio {
    private val handler = Handler(Looper.getMainLooper())
    private var controller: MediaController? = null
    private var connecting = false
    private val waiting = ArrayList<(MediaController) -> Unit>()
    private val listeners = ArrayList<(PlayerState) -> Unit>()
    /** The state last read from the player, for answers that cannot read it now. */
    @Volatile private var last: PlayerState = IDLE
    /** The last state sent: nothing is sent again while it stays the same (paused, stopped). */
    private var lastSent = ""
    /** The app is in the background: nothing is sent until it is back. */
    private var away = false
    /** The app's screens (activities) alive now. */
    private var screens = 0

    /** Releases the controller (main thread). */
    private fun letGoOfController() {
        val c = controller ?: return
        controller = null
        c.removeListener(changes)
        c.release()
    }

    init {
        (context.applicationContext as Application).registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityResumed(activity: Activity) {
                away = false
                lastSent = ""
                kick()
            }

            override fun onActivityPaused(activity: Activity) {
                away = true
                handler.removeCallbacks(push)
            }

            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) { screens++ }
            override fun onActivityStarted(activity: Activity) {}
            override fun onActivityStopped(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}

            /**
             * The app's last screen gone for good (not a rotation): the controller is let go, or the service and its
             * notification would stay some ten minutes after a swipe from Recents. Playing on, the service keeps itself.
             */
            override fun onActivityDestroyed(activity: Activity) {
                screens--
                if (screens <= 0 && !activity.isChangingConfigurations) letGoOfController()
            }
        })
    }

    private val push = object : Runnable {
        override fun run() {
            val c = controller
            if (c != null && listeners.isNotEmpty()) {
                val state = stateOf(c)
                val key = keyOf(state)
                if (key != lastSent) {
                    lastSent = key
                    for (l in listeners.toList()) l(state)
                }
            }
            // A look again only while something moves without an event of its own: the position while playing, a sleep
            // timer's countdown. Otherwise a change comes as the player's own event ([changes]).
            if (!away && listeners.isNotEmpty() && c != null) {
                val timer = (PlaybackService.instance?.sleepRemaining() ?: -1L) >= 0L
                if (c.isPlaying) handler.postDelayed(this, 500L) else if (timer) handler.postDelayed(this, 2000L)
            }
        }
    }

    /** The state at once, and the looks again while they are needed (push). */
    private fun kick() {
        handler.removeCallbacks(push)
        if (!away && listeners.isNotEmpty()) handler.post(push)
    }

    /** Any change of the player's (playing, paused, a seek, the next file, the speed, ended): pushed at once. */
    private val changes = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            kick()
        }

        override fun onPlayerError(error: PlaybackException) {
            controller?.let { troubled(it, error) }
        }
    }

    private fun onMain(): Boolean = Looper.myLooper() == Looper.getMainLooper()

    private fun withController(block: (MediaController) -> Unit) {
        if (!onMain()) {
            handler.post { withController(block) }
            return
        }
        controller?.let {
            block(it)
            return
        }
        waiting.add(block)
        if (connecting) return
        connecting = true
        val token = SessionToken(context, ComponentName(context, PlaybackService::class.java))
        val future = MediaController.Builder(context, token).setListener(object : MediaController.Listener {
            // The session let go while the app lives: this controller is dead, and the next call connects again.
            override fun onDisconnected(c: MediaController) {
                if (controller === c) controller = null
            }
        }).buildAsync()
        future.addListener({
            connecting = false
            val pending = waiting.toList()
            waiting.clear()
            try {
                val c = future.get()
                controller = c
                c.addListener(changes)
                // Each on its own: one that fails must not drop the calls after it, nor the state read below. Its caller
                // was answered already, so only the crash log hears.
                for (b in pending) runCatching { b(c) }
                    .onFailure { e -> CrashLog.step("player: a call that waited for the player failed (${e.javaClass.simpleName})") }
                last = stateOf(c)
                kick()
            } catch (e: Exception) {
                // The player could not start: the calls waiting are dropped, and the next call tries again.
            }
        }, context.mainExecutor)
    }

    /** Runs a command on the player; the state after it when it ran at once, else `guess`. */
    private fun command(guess: () -> PlayerState = { last }, block: (MediaController) -> Unit): PlayerState {
        val c = controller
        if (c != null && onMain()) {
            block(c)
            return stateOf(c).also { last = it; kick() }
        }
        withController { ready ->
            block(ready)
            last = stateOf(ready)
            kick()
        }
        return guess()
    }

    /** The book of the controller's own file ("<id>#<file>"), even before it hears the service loaded another. */
    private fun idOf(c: MediaController): String? =
        c.currentMediaItem?.mediaId?.takeIf { it.contains('#') }?.substringBeforeLast('#') ?: PlaybackService.instance?.bookId

    private fun stateOf(c: MediaController): PlayerState {
        val service = PlaybackService.instance
        return PlayerState(
            id = idOf(c),
            playing = c.isPlaying,
            index = c.currentMediaItemIndex,
            count = c.mediaItemCount,
            positionMs = c.currentPosition,
            durationMs = if (c.duration == C.TIME_UNSET) -1L else c.duration,
            speed = c.playbackParameters.speed,
            sleepMs = service?.sleepRemaining() ?: -1L,
            sleepEndOfChapter = service?.sleepEndOfChapter ?: false,
            ended = c.playbackState == Player.STATE_ENDED,
            buffering = c.playbackState == Player.STATE_BUFFERING,
        )
    }

    private fun keyOf(s: PlayerState): String =
        "${s.id}|${s.playing}|${s.index}|${s.count}|${s.positionMs}|${s.durationMs}|${s.speed}|${s.sleepMs}|${s.sleepEndOfChapter}|${s.ended}|${s.buffering}"

    /** Ready but not playing: the book before is paused and its place kept (PlaybackService.switchTo). */
    override fun open(request: OpenRequest): PlayerState {
        if (request.items.isEmpty()) throw IllegalArgumentException("This audiobook has no audio files.")
        val guess = PlayerState(request.id, false, request.startIndex.coerceIn(0, request.items.size - 1), request.items.size, maxOf(0L, request.startMs), -1,
            request.speed.coerceIn(SPEEDS), -1, false, false, true)
        last = guess
        return command({ guess }) { c ->
            PlaybackService.instance?.switchTo(request.id, request.chapters.map { it.startMs }.toLongArray(), request.chosen)
            c.pause()
            val items = PlaybackService.mediaItemsOf(request)
            c.setMediaItems(items, request.startIndex.coerceIn(0, items.size - 1), maxOf(0L, request.startMs))
            c.setPlaybackSpeed(request.speed.coerceIn(SPEEDS))
            c.prepare()
        }
    }

    override fun play(): PlayerState = command { c ->
        // Over: its last half minute again, not the whole book from 0:00, and not a start that ends at once.
        if (heardToEnd(stateOf(c))) {
            c.seekTo(c.currentMediaItemIndex, replayFrom(c.duration))
        }
        // A player let go after a long pause, or stopped by a file that would not open, is made ready again.
        if (c.playbackState == Player.STATE_IDLE && c.mediaItemCount > 0) c.prepare()
        c.play()
    }

    override fun pause(): PlayerState = command { c ->
        c.pause()
        PlaybackService.instance?.savePosition()
    }

    override fun seek(positionMs: Long, index: Int): PlayerState = command { c ->
        if (index >= 0) c.seekTo(index, maxOf(0L, positionMs)) else c.seekTo(maxOf(0L, positionMs))
    }

    /** ±ms within the current file, moving into the next or previous file of a playlist at the edges. */
    override fun skip(deltaMs: Long, previousMs: Long): PlayerState = command { c ->
        val target = c.currentPosition + deltaMs
        val duration = c.duration
        when {
            // Back across this file's start: as far before the previous file's end as the skip had left.
            target < 0 && c.currentMediaItemIndex > 0 && previousMs > 0 -> c.seekTo(c.currentMediaItemIndex - 1, maxOf(0L, previousMs + target))
            target < 0 -> c.seekTo(0)
            duration != C.TIME_UNSET && target > duration && c.hasNextMediaItem() -> c.seekTo(c.currentMediaItemIndex + 1, target - duration)
            duration != C.TIME_UNSET && target > duration -> c.seekTo(duration)
            else -> c.seekTo(target)
        }
    }

    override fun setSpeed(rate: Float): PlayerState = command { c ->
        val speed = rate.coerceIn(SPEEDS)
        c.setPlaybackSpeed(speed)
        // Kept at once, with the book's record too.
        PlaybackService.instance?.speedChosen(speed)
    }

    override fun setSleepTimer(minutes: Int, endOfChapter: Boolean): PlayerState = command { _ ->
        val service = PlaybackService.instance
        if (minutes <= 0 && !endOfChapter) service?.clearSleep() else service?.setSleep(minutes.toFloat(), endOfChapter)
    }

    override fun savedPosition(audiobookId: String): SavedPosition? = PlaybackService.savedPosition(context, audiobookId)

    override fun rememberSpeed(audiobookId: String, speed: Float) = PlaybackService.rememberSpeed(context, audiobookId, speed)

    override fun forget(audiobookId: String) {
        if (onMain()) PlaybackService.forget(context, audiobookId) else handler.post { PlaybackService.forget(context, audiobookId) }
    }

    /** The time heard since the last ask, by day, hour and audiobook (PlaybackService.takeHeard). */
    override fun takeHeard(): List<HeardTime> = PlaybackService.takeHeard(context)

    override fun state(): PlayerState {
        val c = controller
        if (c != null && onMain()) return stateOf(c).also { last = it }
        return last
    }

    override fun stop(): PlayerState = command { c ->
        PlaybackService.instance?.savePosition()
        c.stop()
        c.clearMediaItems()
    }

    /** Main thread. The state at once (connecting to the player if it must), then each change. */
    override fun onState(listener: (PlayerState) -> Unit): () -> Unit {
        listeners += listener
        lastSent = ""
        if (controller == null) withController { } else kick()
        return {
            listeners -= listener
            if (listeners.isEmpty()) handler.removeCallbacks(push)
        }
    }

    // ---------- A file that would not play ----------

    /** The player stopped on a file that would not open or play: the reader is told rather than left in silence. */
    class Trouble(val id: String?, val index: Int, val unsupported: Boolean)

    /** Told of each trouble, on the main thread, while the player screen shows; else a message says it. */
    var onTrouble: ((Trouble) -> Unit)? = null

    private fun troubled(c: MediaController, error: PlaybackException) {
        // A kind of file this phone's decoders do not know, not a damaged one.
        val unsupported = error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED ||
            error.errorCode == PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED ||
            error.errorCode == PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES ||
            error.errorCode == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED
        val t = Trouble(idOf(c), c.currentMediaItemIndex, unsupported)
        val told = onTrouble
        if (told != null) told(t) else (context.applicationContext as? App)?.say(Strings.Player.stopped(c.mediaMetadata.albumTitle?.toString() ?: ""))
    }

    internal companion object {
        private val IDLE = PlayerState(null, false, 0, 0, 0, -1, 1f, -1, false, false, false)
        /** Play on a book that is over plays this much of its end again (here and from the notification: PlaybackService). */
        const val REPLAY_END_MS = 30_000L

        /** Where play on a book that is over starts in its last file, `lengthMs` long: its last [REPLAY_END_MS]. */
        fun replayFrom(lengthMs: Long): Long = if (lengthMs == C.TIME_UNSET) 0L else maxOf(0L, lengthMs - REPLAY_END_MS)

        /** The speeds the player plays at. */
        val SPEEDS = 0.5f..3f
    }
}
