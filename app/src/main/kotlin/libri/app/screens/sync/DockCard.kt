package libri.app.screens.sync

import android.annotation.SuppressLint
import android.content.Context
import android.os.SystemClock
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import libri.app.kit.Icon
import libri.app.kit.Key
import libri.app.kit.Label
import libri.app.kit.LoadBar
import libri.app.kit.Panel
import libri.app.kit.Strings
import libri.app.kit.Tokens
import libri.app.screens.player.PlayerScreen
import libri.app.shell.MainActivity

/**
 * A pairing's card, docked over the screens (MainActivity.dock): the book, a line of what is being done, a bar and a key.
 * Over the player's chapter frame, as tall as it, so the cover and the game on it stay free. Shared by the two ways to pair: by the sound
 * (SoundPairing) and by the phone's voice (PairingCard). Main thread.
 */
internal class DockCard(private val host: MainActivity, book: String, private val audioId: String, tapped: () -> Unit) {
    private val panel = Panel(host, Tokens.LIFT_CARD, Tokens.CARD).apply { orientation = LinearLayout.VERTICAL }
    private val title = Label(host, Tokens.KEY_TEXT, 600).apply {
        text = book
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }
    /** What is being done, on one row: too long, it is cut in its middle, so how far along stays to be read. */
    private val line = Label(host, Tokens.SMALL, muted = true).apply {
        isSingleLine = true
        ellipsize = TextUtils.TruncateAt.MIDDLE
        text = Strings.Sync.READING_BOOK
    }
    private val bar = LoadBar(host)
    private val key = Key(host, Icon.Close, Strings.Sync.CANCEL).apply { quiet = true }
    private val words = LinearLayout(host).apply { orientation = LinearLayout.VERTICAL }
    private var short = false
    /** Short, over another audiobook's player: the line names the book, or that one would read as being matched. */
    private var named = false
    private var told = Strings.Sync.READING_BOOK
    private var gone = false

    /** Whether its window still has it. */
    val attached: Boolean get() = panel.isAttachedToWindow

    init {
        val c: Context = host
        val pad = Tokens.dp(c, Tokens.S4)
        panel.setPadding(Tokens.dp(c, Tokens.S5), pad, pad, pad)
        val row = LinearLayout(c).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        words.addView(title)
        words.addView(line)
        row.addView(words, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val side = Tokens.dp(c, Tokens.KEY)
        row.addView(key, LinearLayout.LayoutParams(side, side).apply { leftMargin = Tokens.dp(c, Tokens.S3) })
        panel.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        panel.addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Tokens.dp(c, LoadBar.HEIGHT)).apply {
            topMargin = Tokens.dp(c, Tokens.S3)
        })
        key.onTap { tapped() }
        swallowTouches(panel)
        panel.keepScreenOn = true
    }

    fun open() {
        host.dock(panel) { isShort -> form(isShort) }
        panel.alpha = 0f
        panel.animate().alpha(1f).setDuration(Tokens.ms(Tokens.LAMP))
        say(Strings.Sync.MATCHING)
        player()?.gameWhilePairing()
    }

    /** The audiobook's own player, when it is the screen shown. */
    private fun player(): PlayerScreen? = (host.screens.top as? PlayerScreen)?.takeIf { it.id == audioId && !it.destroyed }

    /**
     * The card's form as the shell places it (MainActivity.dock): short over the player's chapter frame, the bar under
     * the line, as tall as the frame; else full, in the middle, with the book's title over the line.
     */
    private fun form(isShort: Boolean) {
        if (host.isDestroyed) return
        val name = isShort && (host.screens.top as? PlayerScreen)?.id != audioId
        if (name != named) { named = name; write(told) }
        if (isShort != short) {
            short = isShort
            title.visibility = if (short) View.GONE else View.VISIBLE
            val c: Context = host
            val v = if (short) 0 else Tokens.dp(c, Tokens.S4)
            panel.setPadding(Tokens.dp(c, Tokens.S5), v, if (short) 0 else Tokens.dp(c, Tokens.S4), v)
            (bar.parent as? ViewGroup)?.removeView(bar)
            val tall = Tokens.dp(c, LoadBar.HEIGHT)
            if (short) words.addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, tall).apply { topMargin = Tokens.dp(c, Tokens.S2) })
            else panel.addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, tall).apply { topMargin = Tokens.dp(c, Tokens.S3) })
        }
    }

    /** What is being done, and how far along (0 to 1); the bar gets there over a step. With E-ink on it is there at once. */
    fun show(doing: String, along: Float) {
        write(doing)
        if (Tokens.still) bar.done = along else bar.moveTo(along, STEP_MS)
    }

    /** Told the same again, the line draws nothing. */
    private fun write(words: String) {
        told = words
        val shown = if (named) "${title.text} · $words" else words
        if (!TextUtils.equals(line.text, shown)) line.text = shown
    }

    fun say(words: String) = panel.announceForAccessibility(words)

    /** From here the key closes the card, and is not named Cancel. */
    fun keyCloses() { key.contentDescription = Strings.Sync.CLOSE }

    /** The result, the bar full when paired; it stays for a few seconds of Libri on the screen, then `closed` is asked for. */
    fun result(words: String, done: Boolean, closed: () -> Unit) {
        panel.keepScreenOn = false
        write(words)
        line.tone(false)
        // Why it did not work is told whole.
        if (!done) {
            line.isSingleLine = false
            line.maxLines = 3
            line.ellipsize = TextUtils.TruncateAt.END
        }
        if (done) bar.moveTo(1f, STEP_MS / 2)
        keyCloses()
        say(words)
        afterSeen(Tokens.readingTime(host, RESULT_MS), closed)
    }

    /** `closed` once its window has been shown (Libri in front, the screen on) for `ms`, counted in steps of two steps' worth at most. */
    private fun afterSeen(ms: Long, closed: () -> Unit) {
        var seen = 0L
        var last = SystemClock.elapsedRealtime()
        val step = object : Runnable {
            override fun run() {
                if (gone) return
                val now = SystemClock.elapsedRealtime()
                if (panel.windowVisibility == View.VISIBLE) seen += minOf(now - last, 2 * SEEN_STEP_MS)
                last = now
                if (seen >= ms || host.isDestroyed) closed() else host.app.threads.later(SEEN_STEP_MS, this)
            }
        }
        host.app.threads.later(SEEN_STEP_MS, step)
    }

    fun close() {
        gone = true
        if (!host.isDestroyed) player()?.pairingOver()
        if (!attached) { host.undock(panel); return }
        panel.animate().alpha(0f).setDuration(Tokens.ms(Tokens.LAMP)).withEndAction { if (!host.isDestroyed) host.undock(panel) }
    }

    companion object {
        /** From one [show] to the next. */
        const val STEP_MS = 1000L
        /** How long the result stays on the card while Libri is on the screen, and how often that is looked at. */
        private const val RESULT_MS = 4000L
        private const val SEEN_STEP_MS = 250L
    }
}

/** The card is no key: it only keeps touches from the screen under it, and TalkBack reaches its own key. */
@SuppressLint("ClickableViewAccessibility")
private fun swallowTouches(v: View) = v.setOnTouchListener { _, _ -> true }
