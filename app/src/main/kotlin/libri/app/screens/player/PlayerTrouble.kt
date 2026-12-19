package libri.app.screens.player

import libri.app.audio.AndroidAudio
import libri.app.kit.Confirm
import libri.app.kit.Strings
import libri.core.audio.FileTrouble
import libri.core.audio.fileTrouble
import libri.core.audio.playable
import libri.core.model.AudiobookRecord
import libri.core.platform.PlayerState

/**
 * When the player's book does not play: told why by what can be read of its files, and offered the folder (or file)
 * chosen again, the next file, or the book loaded afresh.
 */
internal class PlayerTrouble(private val screen: PlayerScreen) {
    /** Play pressed and nothing plays: waits for a loading file, asks for files whose access is gone, else reloads once. */
    fun checkStarted(reloaded: Boolean, waitedMs: Long) {
        if (screen.destroyed) return
        val b = screen.book ?: return
        val s = screen.audio.state()
        when (startCheck(s, screen.id, waitedMs)) {
            StartCheck.FINE -> return
            StartCheck.WAIT -> {
                screen.cancelCheck = screen.app.threads.later(2000) { checkStarted(reloaded, waitedMs + 2000) }
                return
            }
            StartCheck.LOOK -> Unit
        }
        val files = screen.reads()
        screen.app.threads.background {
            val trouble = fileTrouble(files, b.tracks.map { it.uri }, s.index)
            screen.app.threads.main {
                if (screen.destroyed) return@main
                when {
                    trouble == FileTrouble.NO_ACCESS -> {
                        screen.unreadable = true
                        askForFiles()
                    }
                    trouble == FileTrouble.GONE -> fileGone(b, s.index)
                    reloaded -> screen.host.toast(Strings.Player.DAMAGED)
                    else -> screen.load(b) { screen.start(true) }
                }
            }
        }
    }

    /** The player stopped on a file of this book: access gone, the file gone, or the file damaged or unplayable. */
    fun troubled(t: AndroidAudio.Trouble) {
        if (screen.destroyed || t.id != screen.id) return
        val b = screen.book ?: return
        screen.pending = false
        screen.cancelCheck?.invoke()
        screen.cancelCheck = null
        val files = screen.reads()
        screen.app.threads.background {
            val trouble = fileTrouble(files, b.tracks.map { it.uri }, t.index)
            screen.app.threads.main {
                if (screen.destroyed) return@main
                when (trouble) {
                    FileTrouble.NO_ACCESS -> {
                        screen.unreadable = true
                        askForFiles()
                    }
                    FileTrouble.GONE -> fileGone(b, t.index)
                    FileTrouble.NONE -> {
                        screen.pending = false
                        screen.render()
                        val name = b.tracks.getOrNull(t.index)?.name
                        screen.host.toast(troubleSaid(name, t.unsupported))
                    }
                }
            }
        }
    }

    /** One file is gone from the phone (its folder is still there): said, and the next file offered. */
    private fun fileGone(b: AudiobookRecord, index: Int) {
        val track = b.tracks.getOrNull(index) ?: return
        val message = Strings.Player.fileGone(track.name)
        if (index >= b.tracks.size - 1) {
            screen.host.toast(message)
            return
        }
        Confirm(screen.root.context, message, Strings.Player.PLAY_NEXT_FILE, Strings.Player.NOT_NOW).show { yes ->
            if (!yes || screen.destroyed) return@show
            screen.seek(0L, index + 1)
            screen.start(false)
        }
    }

    /** Its files cannot be opened: asks for the folder (or the file) to be chosen again. */
    fun askForFiles() {
        val b = screen.book ?: return
        val track = b.tracks.getOrNull(screen.state?.index ?: 0) ?: b.tracks.firstOrNull() ?: return
        val inFolder = inPickedFolder(track.uri)
        val one = b.tracks.size == 1
        Confirm(screen.root.context, "${Strings.Player.CANNOT_OPEN}\n\n${Strings.Player.cannotOpen(one, inFolder)}", Strings.Player.chooseAgain(inFolder),
            Strings.Player.NOT_NOW).show { yes ->
            if (!yes || screen.destroyed) return@show
            val after = {
                val files = screen.reads()
                screen.app.threads.background {
                    val ok = playable(files, b.tracks.map { it.uri }, screen.state?.index ?: 0)
                    screen.app.threads.main {
                        if (screen.destroyed) return@main
                        if (!ok) screen.host.toast(Strings.Player.notThere(inFolder)) else screen.load(b) { screen.start(true) }
                    }
                }
            }
            if (inFolder) screen.app.platform.files.pickFolder { folder -> if (folder != null) after() }
            else screen.app.platform.files.pickFiles(false, listOf("audio/*", "video/mp4", "application/octet-stream")) { refs -> if (refs.isNotEmpty()) after() }
        }
    }
}

/** What Play pressed with nothing playing comes to ([startCheck]). */
internal enum class StartCheck {
    /** Playing, at its end, another book's, or open and held by something else. */
    FINE,
    /** A file still loading, for less than 20 seconds: looked at again in two. */
    WAIT,
    /** Nothing loading, or loading for 20 seconds: the book's files are looked at. */
    LOOK,
}

internal fun startCheck(s: PlayerState, id: String, waitedMs: Long): StartCheck = when {
    // Its length known, the file is open: something else holds the sound (a call), and it plays when that is over.
    s.id != id || s.playing || s.ended || (s.durationMs > 0 && !s.buffering) -> StartCheck.FINE
    s.buffering && waitedMs < 20_000 -> StartCheck.WAIT
    else -> StartCheck.LOOK
}

/** A readable file that would not play: named, an unplayable kind told apart from a damaged file. */
internal fun troubleSaid(name: String?, unsupported: Boolean): String =
    if (name == null) Strings.Player.DAMAGED else if (unsupported) Strings.Player.cannotPlay(name) else Strings.Player.damaged(name)

/** Whether a file's address is inside a picked folder, not a file picked alone. */
internal fun inPickedFolder(uri: String): Boolean = uri.contains("/tree/")
