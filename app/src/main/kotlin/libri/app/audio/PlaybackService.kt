package libri.app.audio

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.PlayerMessage
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import libri.app.shell.App
import libri.app.shell.CrashLog
import libri.core.audio.PlayerTick
import libri.core.audio.chapterStepTo
import libri.core.audio.heardInGap
import libri.core.audio.heardToEnd
import libri.core.audio.interruptionRewindMs
import libri.core.audio.nextChapterStart
import libri.core.audio.openRequestOf
import libri.core.audio.pauseRewindMs
import libri.core.audio.startOf
import libri.core.platform.HeardTime
import libri.core.platform.OpenRequest
import libri.core.platform.PlayerState
import libri.core.platform.SavedPosition
import libri.core.util.Json
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

/**
 * Plays audiobooks in a foreground MediaSessionService: playback goes on with the screen off; Media3 shows the
 * notification and lock-screen controls and takes the headset's buttons and the audio focus. All that is time-critical
 * lives here, as the screens may be gone while audio plays: the sleep timer (with a short fade-out), stop at the
 * chapter's end, the listening position (preferences [PREFS], "pos:<id>" = "index:positionMs:speed"), the time heard by
 * day and hour, and the book's record kept up to date (ListenKeeper). The screens talk to it only through AndroidAudio.
 * Opts in to Media3's unstable APIs (the forwarding player, player messages), its version pinned.
 */
@androidx.annotation.OptIn(markerClass = [UnstableApi::class])
class PlaybackService : MediaSessionService() {
    companion object {
        @Volatile var instance: PlaybackService? = null
        const val PREFS = "booksmith_audio"
        /** The place saved to the preferences this often while playing, and at every pause, file and stop. */
        private const val SAVE_EVERY_MS = 60_000L
        /** The time heard as an older version kept it in the preferences, taken once (takeHeard). */
        private const val HEARD_KEY = "heard"
        /** The audiobook last played, for playing on after the app was closed (onPlaybackResumption). */
        private const val LAST_KEY = "last"
        /** Paused this long, the player lets go of its decoder and audio output (letGo). */
        private const val LET_GO_MS = 10 * 60_000L

        /** A speed for an audiobook the player does not hold now, kept with its remembered place (none: nothing). */
        fun rememberSpeed(context: Context, id: String, speed: Float) {
            val saved = savedPosition(context, id) ?: return
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(posKey(id), positionOf(saved.index, saved.positionMs, speed)).apply()
        }

        /** The key of an audiobook's saved place ("index:positionMs:speed", [positionOf]) in [PREFS]. */
        private fun posKey(id: String) = "pos:$id"

        /** The key of when an audiobook was paused by hand, in [PREFS]. */
        private fun pausedKey(id: String) = "paused:$id"

        private fun positionOf(index: Int, positionMs: Long, speed: Float) = "$index:$positionMs:$speed"

        /**
         * The audiobook is gone from Libri: its place and its pause forgotten, and the player, holding it still, writes it
         * no more, so the same files added again start from the beginning. Main thread.
         */
        fun forget(context: Context, id: String) {
            instance?.dropBook(id)
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(posKey(id)).remove(pausedKey(id)).apply()
        }

        /** An audiobook has more files: its saved place goes with its own file. Any thread, the player not holding it. */
        fun moved(context: Context, id: String, to: (Int) -> Int) {
            val saved = savedPosition(context, id) ?: return
            if (to(saved.index) != saved.index) context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(posKey(id), positionOf(to(saved.index), saved.positionMs, saved.speed)).apply()
        }

        fun savedPosition(context: Context, id: String): SavedPosition? {
            val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(posKey(id), null) ?: return null
            val parts = raw.split(':')
            if (parts.size < 2) return null
            val index = parts[0].toIntOrNull() ?: return null
            val pos = parts[1].toLongOrNull() ?: return null
            val speed = parts.getOrNull(2)?.toFloatOrNull() ?: 1f
            return SavedPosition(index, pos, speed)
        }

        /**
         * Heard and not yet taken: "day|hour|book" → ms, in memory (ListenKeeper takes it every half minute). In the
         * companion, so what was counted outlives the service.
         */
        private val heard = HashMap<String, Long>()

        /**
         * The time heard since the app last asked, forgotten here once given: counted where the player runs, so an hour
         * with the screen off is an hour. Any thread; on the main thread the time since the last tick is counted too.
         */
        fun takeHeard(context: Context): List<HeardTime> {
            if (Looper.myLooper() == Looper.getMainLooper()) instance?.count()
            val taken = synchronized(heard) { HashMap(heard).also { heard.clear() } }
            synchronized(this) {
                val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                val raw = prefs.getString(HEARD_KEY, null)
                if (raw != null) {
                    val parsed = try { Json.parse(raw) as? Map<*, *> } catch (e: Exception) { null }
                    if (parsed != null) for ((k, v) in parsed) if (k is String && v is Number) taken[k] = (taken[k] ?: 0L) + v.toLong()
                    prefs.edit().remove(HEARD_KEY).apply()
                }
            }
            val out = ArrayList<HeardTime>()
            for ((key, ms) in taken) {
                val parts = key.split('|', limit = 3)
                if (parts.size < 3) continue
                out += HeardTime(parts[0], parts[1].toIntOrNull() ?: 0, parts[2], ms)
            }
            return out
        }

        /** Each file with the book's names, for the notification and the lock screen. */
        internal fun mediaItemsOf(request: OpenRequest): List<MediaItem> = request.items.mapIndexed { i, item ->
            MediaItem.Builder()
                .setUri(Uri.parse(item.uri))
                .setMediaId("${request.id}#$i")
                .setMediaMetadata(
                    MediaMetadata.Builder()
                        .setTitle(item.title.ifEmpty { request.title })
                        .setArtist(request.author)
                        .setAlbumTitle(request.title)
                        .setTrackNumber(i + 1)
                        .setTotalTrackCount(request.items.size)
                        .build(),
                )
                .build()
        }
    }

    lateinit var player: ExoPlayer
        private set
    private var session: MediaSession? = null
    internal val handler = Handler(Looper.getMainLooper())
    private lateinit var keeper: ListenKeeper
    private val prefs by lazy { getSharedPreferences(PREFS, Context.MODE_PRIVATE) }

    @Volatile var bookId: String? = null
        private set
    /** Chapter start times inside a single-file audiobook (M4B); empty for a playlist of files. */
    private var chapterStarts = LongArray(0)
    @Volatile private var sleepDeadline = 0L
    @Volatile var sleepEndOfChapter = false
        private set
    /** With "end of chapter": the message the player delivers when it reaches the chapter's end (armChapterStop). */
    private var chapterStop: PlayerMessage? = null
    /** Counts the chapter stops armed: a message delivered after another was armed is not acted on. */
    private var chapterStopToken = 0
    private var lastSave = 0L
    /** When the audio was taken by another app (elapsedRealtime); 0 when it was not. */
    private var interruptedAt = 0L
    /** When this book was paused by hand (wall clock, kept per book as "paused:<id>" so it outlives the player); 0 when not. */
    private var pausedAt = 0L
    /** When the time heard was last counted while playing (elapsedRealtime); 0 when not playing. */
    private var countedAt = 0L
    /** The file and the place in it at that count, to measure a long gap by what was played. */
    private var countedIndex = -1
    private var countedPositionMs = 0L
    /** The book has played since it was loaded: only then is its place written into its record when it stops. */
    private var played = false
    private val dayFormat = SimpleDateFormat("yyyy-MM-dd", Locale.US)

    /** Adds the time played since the last count to this day and hour. Main thread. */
    private fun count() {
        val now = SystemClock.elapsedRealtime()
        val id = bookId
        if (countedAt > 0L && id != null) {
            val gap = now - countedAt
            // A tick's gap whole; a longer one (the phone slept the thread) by what the player went through in it.
            val ms = heardInGap(gap, player.isPlaying, player.currentMediaItemIndex == countedIndex,
                player.currentPosition - countedPositionMs, player.playbackParameters.speed)
            if (ms > 0) {
                val at = Calendar.getInstance()
                val key = "${dayFormat.format(at.time)}|${at.get(Calendar.HOUR_OF_DAY)}|$id"
                synchronized(heard) { heard[key] = (heard[key] ?: 0L) + ms }
            }
        }
        countedAt = if (player.isPlaying) now else 0L
        countedIndex = player.currentMediaItemIndex
        countedPositionMs = player.currentPosition
    }

    /** Going back a little after a pause or an interruption. */
    private fun rewind(ms: Long) {
        if (ms <= 0 || player.mediaItemCount == 0) return
        player.seekTo((player.currentPosition - ms).coerceAtLeast(0L))
    }

    private fun notePause() {
        val id = bookId ?: return
        pausedAt = System.currentTimeMillis()
        prefs.edit().putLong(pausedKey(id), pausedAt).apply()
    }

    private fun forgetPause() {
        if (pausedAt == 0L) return
        pausedAt = 0L
        bookId?.let { prefs.edit().remove(pausedKey(it)).apply() }
    }

    /** Ticks only while there is something to do (playing, a sleep timer running): no wake-ups while paused. */
    private val tick = object : Runnable {
        override fun run() {
            onTick()
            handler.removeCallbacks(this)
            nextTickMs()?.let { handler.postDelayed(this, it) }
        }
    }

    /** When the next tick is wanted, or null for none: the slow tick, the fade's start exactly, the fade's steps. */
    private fun nextTickMs(): Long? = PlayerTick.nextMs(player.isPlaying, sleepDeadline, SystemClock.elapsedRealtime())

    private fun keepTicking() {
        handler.removeCallbacks(tick)
        if (nextTickMs() != null) handler.post(tick)
    }

    /**
     * Paused a long while: a prepared player keeps its decoder and audio output and wakes its thread every second.
     * stop() lets them go and keeps the book and the place; Play prepares it again.
     */
    private val letGo = Runnable {
        // Paused by hand, or at the book's end (where the player keeps playWhenReady on): either way nothing plays.
        val idle = !player.playWhenReady || player.playbackState == Player.STATE_ENDED
        if (idle && !player.isPlaying && player.playbackState != Player.STATE_IDLE && player.mediaItemCount > 0) {
            savePosition()
            player.stop()
        }
    }

    private inner class PlayerListener : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            count()
            savePosition()
            if (isPlaying) {
                played = true
                rememberLast()
            } else if (played) {
                // Paused, ended, stopped, failed: the record has the place it stopped at (and a book heard to its end
                // is finished by it), and the time heard goes into the history.
                keeper.stopped(placeNow())
            }
            keepTicking()
        }

        override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
            if (reason != Player.DISCONTINUITY_REASON_SEEK) return
            // A place chosen while paused: Play starts there, with no rewind for the pause; and it is kept.
            if (!player.playWhenReady) {
                forgetPause()
                savePosition()
            }
            // The chapter to stop at is the one it is in now, back or on.
            armChapterStop()
        }

        // A navigation voice, a notification or a call took the audio:
        // when it gives it back, go back a few seconds to pick up the thread.
        override fun onPlaybackSuppressionReasonChanged(reason: Int) {
            if (reason == Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS) {
                interruptedAt = SystemClock.elapsedRealtime()
            } else if (reason == Player.PLAYBACK_SUPPRESSION_REASON_NONE && interruptedAt > 0) {
                val away = SystemClock.elapsedRealtime() - interruptedAt
                interruptedAt = 0
                rewind(interruptionRewindMs(away))
            }
        }

        // Paused by hand: the longer the pause, the further back it starts.
        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            handler.removeCallbacks(letGo)
            // A sleep timer that ran out while paused is over before this play starts: its tick at the deadline is a
            // handler's, which stands still while the phone sleeps, and would pause the next Play at once.
            if (playWhenReady && sleepDeadline > 0L && sleepDeadline <= SystemClock.elapsedRealtime()) clearSleep()
            if (!playWhenReady) {
                notePause()
                handler.postDelayed(letGo, LET_GO_MS)
            } else if (pausedAt > 0) {
                val away = System.currentTimeMillis() - pausedAt
                forgetPause()
                if (away > 0) rewind(pauseRewindMs(away))
            }
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            if (sleepEndOfChapter && chapterStarts.isEmpty() && reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO) {
                // A file of the playlist ended: that was the chapter (should its message not have come first).
                player.pause()
                clearSleep()
            } else {
                armChapterStop()
            }
            savePosition()
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            // The book is over: no timer and no chapter end left waiting.
            if (playbackState == Player.STATE_ENDED) {
                clearSleep()
                // Its decoder and audio output let go a while after the end, as after a pause (letGo).
                handler.removeCallbacks(letGo)
                handler.postDelayed(letGo, LET_GO_MS)
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            // A file that would not open stops the player; the screens are told by AndroidAudio. The place stays.
            count()
            savePosition()
        }
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        keeper = ListenKeeper(application as App)
        player = ExoPlayer.Builder(this)
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_SPEECH).build(),
                true,
            )
            .setHandleAudioBecomingNoisy(true)
            .setSeekBackIncrementMs(10_000)
            .setSeekForwardIncrementMs(10_000)
            .setWakeMode(C.WAKE_MODE_LOCAL)
            // Seeking by the bitrate in a file with no seek table (a raw .aac, an MP3 without its header): without it Media3
            // takes such a file as unseekable, and skipping back, the scrubber and the saved place would do nothing there.
            .setMediaSourceFactory(DefaultMediaSourceFactory(this, DefaultExtractorsFactory().setConstantBitrateSeekingEnabled(true)))
            .build()
        // No audio offload: a phone that offloads can play a book slower than it is and take no speed change.
        player.addListener(PlayerListener())
        val launch = packageManager.getLaunchIntentForPackage(packageName)
        // The headset's and notification's previous and next step by chapter in a one-file audiobook with chapters
        // (Media3's previous goes to the file's start, the whole book's); in one file with none, 10 s back and on.
        val sessionPlayer = object : ForwardingPlayer(player) {
            // Play from outside the app on a book heard to its end: its last half minute again, as the app's Play does.
            override fun seekToDefaultPosition() {
                if (!backFromTheEnd()) super.seekToDefaultPosition()
            }

            override fun play() {
                backFromTheEnd()
                super.play()
            }

            override fun seekToPrevious() {
                when {
                    stepChapter(-1) -> Unit
                    player.mediaItemCount == 1 -> player.seekBack()
                    else -> super.seekToPrevious()
                }
            }

            override fun seekToNext() {
                when {
                    stepChapter(1) -> Unit
                    player.mediaItemCount == 1 -> player.seekForward()
                    else -> super.seekToNext()
                }
            }

            private fun stepsItself(): Boolean = chapterStarts.isNotEmpty() || player.mediaItemCount == 1

            override fun isCommandAvailable(command: Int): Boolean =
                (stepsItself() && (command == Player.COMMAND_SEEK_TO_PREVIOUS || command == Player.COMMAND_SEEK_TO_NEXT)) ||
                    super.isCommandAvailable(command)

            override fun getAvailableCommands(): Player.Commands =
                if (!stepsItself()) super.getAvailableCommands()
                else super.getAvailableCommands().buildUpon().add(Player.COMMAND_SEEK_TO_PREVIOUS).add(Player.COMMAND_SEEK_TO_NEXT).build()
        }
        val builder = MediaSession.Builder(this, sessionPlayer).setCallback(object : MediaSession.Callback {
            override fun onPlaybackResumption(mediaSession: MediaSession, controller: MediaSession.ControllerInfo, isForPlayback: Boolean) = resumption()

            @Deprecated("Media3 calls the three-argument one; kept for its older callers")
            override fun onPlaybackResumption(mediaSession: MediaSession, controller: MediaSession.ControllerInfo) = resumption()
        })
        if (launch != null) {
            builder.setSessionActivity(
                PendingIntent.getActivity(this, 0, launch, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT),
            )
        }
        session = builder.build()
        keepTicking()
    }

    /**
     * The book was heard to its end (the player says it ended, or it was let go of at the last file's end): the place
     * moved back to its last half minute, and true. Else nothing, and false.
     */
    private fun backFromTheEnd(): Boolean {
        val length = player.duration
        val now = PlayerState(bookId, player.isPlaying, player.currentMediaItemIndex, player.mediaItemCount, player.currentPosition,
            if (length == C.TIME_UNSET) -1L else length, 1f, -1, false, player.playbackState == Player.STATE_ENDED, false)
        if (!heardToEnd(now)) return false
        player.seekTo(player.currentMediaItemIndex, AndroidAudio.replayFrom(length))
        return true
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    /**
     * The app swiped away from Recents: the audio stops with it, its place kept (Back on the shelf only puts the app
     * behind). Paused and stopSelf() alone, the service and its notification would stay some ten minutes, held by the
     * app's controller.
     */
    override fun onTaskRemoved(rootIntent: Intent?) {
        player.pause()
        savePosition()
        player.stop()
        pauseAllPlayersAndStopSelf()
    }

    override fun onDestroy() {
        count()
        savePosition()
        if (played) keeper.stopped(if (player.isPlaying) placeNow() else null)
        handler.removeCallbacks(tick)
        handler.removeCallbacks(letGo)
        chapterStop?.cancel()
        session?.run {
            player.release()
            release()
        }
        session = null
        instance = null
        super.onDestroy()
    }

    /**
     * Another audiobook (or the same again) is about to be loaded, ready but not playing: the book before is paused here
     * at once, while still the player's, so its place, pause and time heard are its own. The files follow through the
     * controller. Main thread.
     */
    fun switchTo(id: String, starts: LongArray, chosen: Boolean = false) {
        count()
        if (player.playWhenReady) player.pause()
        savePosition()
        setBook(id, starts)
        // A place the reader chose for it while another played: it starts there, not a step back for its old pause.
        if (chosen) forgetPause()
    }

    /** The book removed from Libri: no longer the player's to save. */
    fun dropBook(id: String) {
        if (bookId != id) return
        count()
        bookId = null
        pausedAt = 0L
    }

    fun setBook(id: String, starts: LongArray) {
        // The time played so far is the book before's.
        count()
        if (bookId != id) {
            played = false
            interruptedAt = 0L
            pausedAt = prefs.getLong(pausedKey(id), 0L)
            // A minutes timer is the listener's and runs on; the end of a chapter was the book before's.
            if (sleepEndOfChapter) {
                sleepEndOfChapter = false
                cancelChapterStop()
            }
        }
        bookId = id
        chapterStarts = starts.sortedArray()
    }

    private fun rememberLast() {
        val id = bookId ?: return
        if (prefs.getString(LAST_KEY, null) != id) prefs.edit().putString(LAST_KEY, id).apply()
    }

    /** minutes > 0 starts a timer; endOfChapter stops at the chapter's end; neither turns it off. */
    fun setSleep(minutes: Float, endOfChapter: Boolean) {
        player.volume = 1f
        sleepEndOfChapter = endOfChapter
        sleepDeadline = if (!endOfChapter && minutes > 0f) SystemClock.elapsedRealtime() + (minutes * 60_000).toLong() else 0L
        armChapterStop()
        keepTicking()
    }

    fun clearSleep() {
        sleepDeadline = 0L
        sleepEndOfChapter = false
        cancelChapterStop()
        player.volume = 1f
    }

    /** Remaining sleep-timer time in ms, or -1 when no timer runs. */
    fun sleepRemaining(): Long = if (sleepDeadline == 0L) -1L else maxOf(0L, sleepDeadline - SystemClock.elapsedRealtime())

    private fun cancelChapterStop() {
        chapterStopToken++
        chapterStop?.cancel()
        chapterStop = null
    }

    /**
     * With "end of chapter": a message the player delivers at the end of the chapter playing now (the next chapter mark
     * in a one-file book, else the file's end), armed again whenever the place moves by hand or the file changes.
     */
    private fun armChapterStop() {
        cancelChapterStop()
        if (!sleepEndOfChapter || player.mediaItemCount == 0) return
        val index = player.currentMediaItemIndex
        val end = if (chapterStarts.isNotEmpty()) nextChapterStart(chapterStarts, player.currentPosition) ?: C.TIME_END_OF_SOURCE else C.TIME_END_OF_SOURCE
        val token = chapterStopToken
        // A message the player refuses (a place its files do not hold) leaves this chapter's end unwatched: the timer stays
        // set and is armed again at the next seek or file, and the crash log is told.
        chapterStop = runCatching {
            player.createMessage { _, _ -> if (token == chapterStopToken) chapterEnded(end) }
                .setLooper(Looper.getMainLooper())
                .setPosition(index, end)
                .setDeleteAfterDelivery(true)
                .send()
        }.onFailure { e -> CrashLog.step("player: the chapter's end not watched (${e.javaClass.simpleName})") }.getOrNull()
    }

    /** Paused at the chapter's end, where Play goes on with no rewind for the pause. */
    private fun chapterEnded(end: Long) {
        if (!sleepEndOfChapter) return
        player.pause()
        forgetPause()
        clearSleep()
        if (end != C.TIME_END_OF_SOURCE && player.currentPosition > end) player.seekTo(end)
    }

    /** A chapter back or on in a one-file audiobook (chapterStepTo); false when there are none (Media3 moves by file). */
    private fun stepChapter(direction: Int): Boolean {
        if (chapterStarts.isEmpty()) return false
        chapterStepTo(chapterStarts, player.currentPosition, direction)?.let { player.seekTo(it) }
        return true
    }

    private fun onTick() {
        val now = SystemClock.elapsedRealtime()
        count()
        if (player.isPlaying) {
            if (now - lastSave >= SAVE_EVERY_MS) savePosition()
            placeNow()?.let { keeper.playing(it) }
        }
        if (sleepDeadline > 0L) {
            val left = sleepDeadline - now
            if (left <= 0L) {
                player.pause()
                clearSleep()
            } else if (left < PlayerTick.FADE_MS) {
                player.volume = (left.toFloat() / PlayerTick.FADE_MS).coerceIn(0.05f, 1f)
            }
        }
    }

    private fun placeNow(): ListenKeeper.Place? {
        val id = bookId ?: return null
        if (player.mediaItemCount == 0) return null
        val duration = player.duration
        return ListenKeeper.Place(id, player.currentMediaItemIndex, player.currentPosition, if (duration == C.TIME_UNSET) -1L else duration)
    }

    /** The place in the player's own memory, with `speed` (the one playing unless a new one was just chosen). */
    fun savePosition(speed: Float = player.playbackParameters.speed) {
        val id = bookId ?: return
        if (player.mediaItemCount == 0) return
        lastSave = SystemClock.elapsedRealtime()
        prefs.edit().putString(posKey(id), positionOf(player.currentMediaItemIndex, player.currentPosition, speed)).apply()
    }

    fun speedChosen(speed: Float) {
        savePosition(speed)
        bookId?.let { keeper.speed(it, speed) }
    }

    /**
     * Playing on after the app was closed (a headset's play): the audiobook last played, where it was left, read off the
     * main thread. Fails when there is none, or it left the shelf.
     */
    private fun resumption(): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
        val future = SettableFuture.create<MediaSession.MediaItemsWithStartPosition>()
        val id = prefs.getString(LAST_KEY, null)
        if (id == null) {
            future.setException(IllegalStateException("No audiobook was played yet"))
            return future
        }
        val app = application as App
        app.threads.store {
            val ready = runCatching {
                val book = app.audiobooks.get(id)?.takeIf { !it.removed && !it.missing } ?: throw IllegalStateException("It left the shelf")
                val saved = savedPosition(this, id)
                val start = startOf(book, saved, app.audiobooks.speedOf(id))
                openRequestOf(book, start)
            }
            handler.post {
                ready.onSuccess { request ->
                    setBook(request.id, request.chapters.map { it.startMs }.toLongArray())
                    player.setPlaybackSpeed(request.speed.coerceIn(AndroidAudio.SPEEDS))
                    val items = mediaItemsOf(request)
                    // A book with no files (its record emptied): failed as one that left the shelf, not a crash on coerceIn.
                    if (items.isEmpty()) { future.setException(IllegalStateException("It has no files")); return@onSuccess }
                    future.set(MediaSession.MediaItemsWithStartPosition(items, request.startIndex.coerceIn(0, items.size - 1), maxOf(0L, request.startMs)))
                }.onFailure { future.setException(it) }
            }
        }
        return future
    }
}
