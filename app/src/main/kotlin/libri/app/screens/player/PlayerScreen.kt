package libri.app.screens.player

import android.content.Context
import android.graphics.Outline
import android.os.SystemClock
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.LinearLayout
import java.util.Locale
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.roundToInt
import libri.app.audio.AndroidAudio
import libri.app.kit.FootPill
import libri.app.kit.Icon
import libri.app.kit.IconTap
import libri.app.kit.Key
import libri.app.kit.Label
import libri.app.kit.Slider
import libri.app.kit.Strings
import libri.app.kit.Style
import libri.app.kit.Tokens
import libri.app.kit.TopRow
import libri.app.kit.Widest
import libri.app.kit.libri
import libri.app.screens.library.CoverFrame
import libri.app.screens.library.MadeCoverPainter
import libri.app.shell.CrashLog
import libri.app.shell.Screen
import libri.core.audio.Arrival
import libri.core.audio.Arrive
import libri.core.audio.Chapter
import libri.core.audio.ReadsFiles
import libri.core.audio.arrival
import libri.core.audio.audioCoverName
import libri.core.audio.chapterEnd
import libri.core.audio.chapterLine
import libri.core.audio.chaptersOf
import libri.core.audio.currentChapter
import libri.core.audio.formatTime
import libri.core.audio.heardToEnd
import libri.core.audio.isFileNameLeftover
import libri.core.audio.loadAudiobook
import libri.core.audio.readsFiles
import libri.core.audio.startOf
import libri.core.audio.titleOnce
import libri.core.model.AudioBookmark
import libri.core.model.AudiobookRecord
import libri.core.platform.PlayerState
import libri.core.platform.SavedPosition
import libri.core.stats.audioLeft
import libri.core.stats.formatDuration
import libri.core.util.keepTogether

/**
 * Now playing, one screen with no scrolling: the top row, the deck (cover, chapter line, slider and times, transport) and
 * the foot's bar of tools. The screen shows what the playback service reports and sends it commands, with no playback
 * state of its own, so it can close and open again while audio plays.
 */
class PlayerScreen(private val audiobook: AudiobookRecord, arriving: SavedPosition? = null) : Screen() {
    /** It opens as a book does, at once with no fade. */
    override val arrivesAtOnce: Boolean get() = true

    internal val id = audiobook.id
    /** Where a jump from the paired book lands once the player has said what it holds; null to open where it was left. */
    private var arriveAt: SavedPosition? = arriving
    /** Whether the player plays once at [arriveAt] (Listen from here), or is left as it was (Go to where you read). */
    private var arrivePlays = true
    internal val app get() = host.app
    internal val audio get() = app.platform.audio

    /** The record as read when the screen opened (its lengths and bookmarks may be newer than the shelf's). */
    internal var book: AudiobookRecord? = null
    internal var chapters: List<Chapter> = emptyList()
        private set
    internal var state: PlayerState? = null
        private set
    internal var bookmarks: List<AudioBookmark> = emptyList()
    /** The player's last report, before it is known to be this book's. */
    private var heard: PlayerState? = null
    private var playerReady = false
    private var decided = false
    /** Play was pressed while the book was still loading: it plays once it is. */
    private var wantsPlay = false
    /** Its files cannot be opened (access taken back, or moved). */
    internal var unreadable = false
    /**
     * Another audiobook plays: this one is shown where it would start and is not loaded until Play is pressed, so looking
     * at it does not stop the other.
     */
    internal var standby = false
        private set
    /** In standby the place was moved: Play starts there, with no step back. */
    private var chosenInStandby = false
    /** The speed kept with the book's record, for when the player has none of its own. */
    private var recordSpeed: Float? = null
    private val told: (AndroidAudio.Trouble) -> Unit = { t -> trouble.troubled(t) }
    internal var destroyed = false
        private set
    private var lastSave = 0L
    private var unsubscribe: (() -> Unit)? = null
    internal var cancelCheck: (() -> Unit)? = null
    /** The line and the times show where a finger is, not where the player is. */
    internal var scrubbing = false

    internal var contentsSheet: ChaptersSheet? = null
    internal var sleepSheet: SleepSheet? = null

    private val skipKeys = SkipKeys(this)
    private val trouble = PlayerTrouble(this)
    private val moreMenu = MoreMenu(this)
    internal val jumps = PlayerJumps(this)

    internal lateinit var root: LinearLayout
        private set
    private lateinit var top: TopRow
    private lateinit var foot: FootPill
    private lateinit var cover: CoverView
    internal lateinit var game: GameView
        private set
    private lateinit var chapterCell: ChapterCell

    private lateinit var body: PlayerBody

    /**
     * Where a docked pairing card stands: at the cover's foot; with no cover, or the way back on it, over the chapter line;
     * nowhere while the way back stands over that line too.
     */
    override fun dockArea(): View? {
        if (!::chapterCell.isInitialized || !::body.isInitialized) return null
        if (body.coverFree()) return cover
        return if (body.backOnFrame()) null else chapterCell.parent as? View
    }

    override fun dockAtFoot(area: View): Boolean = ::cover.isInitialized && area === cover
    internal lateinit var times: TimesView
        private set
    private lateinit var slider: Slider
    internal lateinit var transport: Transport
        private set
    private lateinit var contentsTool: ToolButton
    private lateinit var sleepTool: ToolButton
    private lateinit var speedTool: ToolButton
    private lateinit var bookmarkKey: Key
    internal val marks by lazy { PlayerBookmarks(this, bookmarkKey) }

    override fun create(context: Context): View {
        root = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val p = context.libri.palette
        root.setBackgroundColor(p.surface)

        top = TopRow(context, Tokens.TOP_ROW)
        top.back(Strings.Player.BACK) { host.screens.back() }
        top.title(titleOnce(audiobook.title), if (audiobook.narrator.isNotEmpty()) Strings.Player.readBy(audiobook.narrator) else audiobook.author)
        bookmarkKey = top.action(Icon.Bookmark, Strings.Player.BOOKMARK_LONG) { marks.toggle() }
        lateinit var more: Key
        more = top.action(Icon.More, Strings.Player.MORE) { moreMenu.open(more) }
        root.addView(Widest(context, top), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        val deck = DeckPanel(context)

        cover = CoverView(context, MadeCoverPainter(context))
        cover.title = audiobook.title
        cover.author = audiobook.author
        cover.contentDescription = Strings.Game.PLAY
        cover.setOnClickListener { openGame() }
        game = GameView(context, best = { app.settings.runLibriRunBest }, saveBest = { best ->
            val s = app.settings
            if (best > s.runLibriRunBest) app.saveSettings(s.copy(runLibriRunBest = best))
        })
        game.onBack = { closeGame() }
        game.cardOver = { host.docking && dockArea() === cover }
        game.alpha = 0f
        // Clipped to the cover's shape: the holders let shadows out, so the game's lines would run past its sides.
        game.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) =
                outline.setRoundRect(0, 0, view.width, view.height, CoverFrame.cornerOf(view.width.toFloat(), view.resources.displayMetrics.density) * Style.of(context.libri.palette.dark).corners)
        }
        game.clipToOutline = true

        val touch = Tokens.dp(context, Tokens.TOUCH)
        val edge = deck.lineEdge
        deck.line.addView(IconTap(context, Icon.Back, Strings.Player.PREVIOUS_CHAPTER).apply {
            onTap { stepChapter(-1) }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = edge })
        chapterCell = ChapterCell(context).apply {
            minimumHeight = touch
            setOnClickListener { openContents() }
        }
        deck.line.addView(chapterCell, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        deck.line.addView(IconTap(context, Icon.ChevronRight, Strings.Player.NEXT_CHAPTER).apply {
            onTap { stepChapter(1) }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { rightMargin = edge })

        val seek = FrameLayout(context).apply {
            setPadding(Tokens.dp(context, 12f), 0, Tokens.dp(context, 12f), 0)
            clipChildren = false
            clipToPadding = false
        }
        times = TimesView(context)
        seek.addView(times, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        slider = Slider(context).apply { contentDescription = Strings.Player.POSITION }
        slider.onMove { v ->
            if (!scrubbing) {
                scrubbing = true
                times.holding = true
                slider.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                jumps.slideStarts(state, chapterNow())
            }
            chapterNow()?.let { times.set(formatTime((v * it.lengthMs).toLong()), times.right) }
        }
        slider.onDone { v ->
            scrubbing = false
            times.holding = false
            chapterNow()?.let { c ->
                val to = c.chapter.startMs + (v * c.lengthMs).toLong()
                jumps.slid(c.chapter.index, to)
                seek(to, c.chapter.index)
            }
        }
        seek.addView(slider, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, touch, Gravity.BOTTOM))
        times.slider = touch
        times.onHint = { shown -> slider.visibility = if (shown) View.INVISIBLE else View.VISIBLE }

        transport = Transport(context)
        transport.onPlay = { togglePlay() }
        transport.onSkipDown = { dir -> skipKeys.skipDown(dir) }
        transport.onSkipUp = { dir, skips -> skipKeys.skipUp(dir, skips) }
        transport.onSkip = { dir -> if (game.open) game.jump() else skipKeys.skip(dir * 10_000L) }
        deck.hold(cover, seek, transport)

        // The deck's boxes as far in from the sides as the top bar's and the foot bar's.
        val side = Tokens.dp(context, Tokens.PILL_SIDE)
        body = PlayerBody(context, deck, game, jumps.makePill(context)).apply { setPadding(side, Tokens.dp(context, Tokens.S5), side, 0) }
        root.addView(body, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        // How far through shows on the cover's pill; with no cover (a very short screen), in the chapter line.
        body.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> chapterCell.drawsThrough = deck.coverSide == 0 }

        contentsTool = ToolButton(context, Icon.Lines, null, Strings.Player.CONTENTS_LONG).apply { onTap { openContents() } }
        sleepTool = ToolButton(context, Icon.SleepTimer, null, Strings.Player.SLEEP_LONG).apply { onTap { openSleep() } }
        speedTool = ToolButton(context, null, "1.0×", Strings.Player.SPEED_LONG).apply { onTap { openSpeed() } }
        foot = FootPill(context)
        foot.tools(listOf(contentsTool, sleepTool, speedTool))
        root.addView(Widest(context, foot), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        loadCover(context)
        return root
    }

    override fun onInsets(top: Int, bottom: Int, left: Int, right: Int) {
        // The side insets are the root's, once: the top row takes only the status bar's.
        this.top.inset(top)
        root.setPadding(left, 0, right, 0)
        foot.strip(bottom)
    }

    /** Asks again whether the audiobook is paired, for the cover's seal. */
    internal fun pairChanged() {
        if (!::cover.isInitialized) return
        app.threads.load({ app.sync.store.of(id) != null }) { paired -> if (!destroyed) cover.linked = paired }
    }

    override fun onShow() {
        pairChanged()
        if (unsubscribe == null) {
            unsubscribe = audio.onState { s ->
                heard = s
                playerReady = true
                if (decided) {
                    // In standby, another book's reports are not this screen's.
                    if (s.id == id) {
                        standby = false
                        takeState(s)
                    } else if (s.id == null && !standby) {
                        takeState(s)
                    }
                }
                maybeLoad()
            }
        }
        (audio as? AndroidAudio)?.onTrouble = told
        if (book == null) begin()
    }

    override fun onHide() {
        unsubscribe?.invoke()
        unsubscribe = null
        letGoOfTrouble()
        saveNow()
        if (game.open) game.hold()
    }

    private fun letGoOfTrouble() {
        val a = audio as? AndroidAudio ?: return
        if (a.onTrouble === told) a.onTrouble = null
    }

    override fun onPause() {
        saveNow()
        if (game.open) game.hold()
    }

    override fun onBack(): Boolean {
        if (game.open) {
            closeGame()
            return true
        }
        return false
    }

    override fun onDestroy() {
        destroyed = true
        cancelCheck?.invoke()
        letGoOfTrouble()
        game.destroy()
        unsubscribe?.invoke()
        unsubscribe = null
    }

    override fun onPalette() {
        val p = root.context.libri.palette
        root.setBackgroundColor(p.surface)
        redraw(root)
        game.repaint()
    }

    private fun redraw(v: View) {
        if (v is Label) v.paint()
        v.invalidate()
        if (v is ViewGroup) for (i in 0 until v.childCount) redraw(v.getChildAt(i))
    }

    // ---------- Loading ----------

    /** The record and its bookmarks, read afresh; then the book loaded once the player has said what it holds. */
    private fun begin() {
        app.threads.load({ app.audiobooks.get(id)?.let { Triple(it, app.audiobooks.bookmarks(id), app.audiobooks.speedOf(id)) } }) { found ->
            if (destroyed) return@load
            if (found == null) {
                host.toast(Strings.Player.GONE)
                host.screens.pop()
                return@load
            }
            val (b, marks, speed) = found
            book = b
            chapters = chaptersOf(b)
            bookmarks = marks
            recordSpeed = speed
            top.title(titleOnce(b.title), if (b.narrator.isNotEmpty()) Strings.Player.readBy(b.narrator) else b.author)
            maybeLoad()
        }
    }

    /** Once both the record and the player's first report are in: the book as it plays, or loaded where it was left. */
    private fun maybeLoad() {
        val b = book ?: return
        if (decided || !playerReady) return
        decided = true
        val current = heard
        val at = arriveAt
        if (at != null) {
            arriveAt = null
            val plays = arrivePlays
            arrivePlays = true
            val chosen = SavedPosition(at.index.coerceIn(0, max(0, b.tracks.size - 1)), max(0L, at.positionMs), recordSpeed ?: current?.speed ?: 1f)
            val loaded = current != null && current.id == id && current.count > 0
            val other = current != null && current.playing && current.id != id
            val a = arrival(decided = true, loaded = loaded, playing = loaded && current!!.playing, other = other, play = plays)
            if (loaded) takeState(current!!)
            land(b, a, chosen)
            return
        }
        when {
            current != null && current.id == id && current.count > 0 -> {
                takeState(current)
                if (wantsPlay) start(false)
            }
            current != null && current.playing && current.id != id && !wantsPlay -> wait(b)
            else -> load(b) { if (wantsPlay) start(false) }
        }
    }

    /** Another book plays: this one shown where it would start, read off the main thread (the player's memory is a file). */
    private fun wait(b: AudiobookRecord) {
        standby = true
        chosenInStandby = false
        val speed = recordSpeed
        app.threads.background {
            // Its place not read: shown from its beginning, and logged, since that is not where it will start.
            val start = runCatching { startOf(b, audio.savedPosition(id), speed) }
                .onFailure { e -> CrashLog.step("player: the waiting book's place not read (${e.javaClass.simpleName})") }
                .getOrDefault(SavedPosition(0, 0L, 1f))
            app.threads.main {
                if (destroyed || !standby) return@main
                val index = start.index.coerceIn(0, max(0, b.tracks.size - 1))
                takeState(waiting(index, start.positionMs, start.speed))
                if (wantsPlay) togglePlay()
            }
        }
    }

    /** The state shown in standby: this book at a place, not playing. */
    private fun waiting(index: Int, positionMs: Long, speed: Float): PlayerState {
        val length = book?.tracks?.getOrNull(index)?.durationMs ?: -1L
        val at = if (length > 0) positionMs.coerceIn(0L, length) else max(0L, positionMs)
        return PlayerState(id, false, index, book?.tracks?.size ?: 0, at, length, speed, -1, false, false, false)
    }

    internal fun reads(): ReadsFiles = readsFiles(app.platform.files)

    /** Loaded where it was left, or at `at`, off the main thread (it asks whether the files can be read); ends standby. */
    internal fun load(b: AudiobookRecord, at: SavedPosition? = null, then: (() -> Unit)? = null) {
        standby = false
        val files = reads()
        val speed = recordSpeed
        app.threads.background {
            val loaded = runCatching { loadAudiobook(app.platform.audio, files, b, speed, at) { destroyed } }.getOrNull()
            app.threads.main {
                if (destroyed) return@main
                if (loaded == null) { pending = false; host.toast(Strings.Player.NOT_LOADED); return@main }
                unreadable = !loaded.readable
                takeState(loaded.state)
                then?.invoke()
            }
        }
    }

    private fun loadCover(context: Context) {
        if (!audiobook.hasCover) return
        app.pictures.cover(audioCoverName(id), context.resources.displayMetrics.widthPixels) { bitmap ->
            if (destroyed || bitmap == null) return@cover
            cover.bitmap = bitmap
            game.miniCover = bitmap
        }
    }

    // ---------- Playing ----------

    private fun togglePlay() {
        cancelCheck?.invoke()
        cancelCheck = null
        val s = state
        if (s == null || !decided) {
            wantsPlay = !wantsPlay
            return
        }
        // In standby this book is loaded now and plays: at a place chosen meanwhile, not rewound for the pause before it
        // (that would move it back by up to half a minute); else where it was left, which is.
        val b = book
        if (standby && b != null) {
            load(b, if (chosenInStandby) SavedPosition(s.index, s.positionMs, s.speed) else null) { start(false) }
            return
        }
        if (s.playing || pending) { pending = false; takeState(audio.pause()) } else start(false)
    }

    /** Read: the audio paused and its place kept before the paired book opens. */
    internal fun pauseForJump() {
        val s = state ?: return
        if (!standby && s.id == id && (s.playing || pending)) { pending = false; takeState(audio.pause()) }
        saveNow()
    }

    /**
     * A jump from the paired book lands at `positionMs` in file `index`, the way back kept; played, or with `play` false
     * left playing or paused as it was.
     */
    internal fun arrive(index: Int, positionMs: Long, play: Boolean = true) {
        // The player's own place now: the one shown may be from before the screen was covered.
        val s = state?.let { shown -> if (!standby && shown.id == id) runCatching { audio.state() }.getOrNull()?.takeIf { it.id == id && it.count > 0 } ?: shown else shown }
        if (s != null && s !== state) takeState(s)
        val b = book
        // Core's arrival chooses. A player that decided and holds no book loads this one, or shows the place while another
        // plays, rather than keeping the place where nothing reads it again.
        val loaded = !standby && s != null && s.id == id && s.count > 0
        val other = standby || heard?.let { it.playing && it.id != id } == true
        val a = arrival(decided && b != null, loaded, loaded && s!!.playing, other, play)
        if (a.how == Arrive.WAIT || b == null) { arriveAt = SavedPosition(index, positionMs, recordSpeed ?: 1f); arrivePlays = play; return }
        if (s != null) chapterNow()?.let { jumps.leaving(s, it, index, positionMs) }
        land(b, a, SavedPosition(index, positionMs, recordSpeed ?: s?.speed ?: 1f))
    }

    private fun land(b: AudiobookRecord, a: Arrival, at: SavedPosition) {
        when (a.how) {
            Arrive.WAIT -> return
            Arrive.SEEK -> { seek(at.positionMs, at.index); if (a.start) start(false) }
            // The other book plays on: the place shown moves (into standby if not there yet), and Play starts from it.
            Arrive.SHOW -> if (standby && state != null) seek(at.positionMs, at.index) else {
                standby = true
                chosenInStandby = true
                takeState(waiting(at.index.coerceIn(0, max(0, b.tracks.size - 1)), at.positionMs, at.speed))
            }
            Arrive.LOAD -> load(b, at) { if (a.start) start(false) }
        }
    }

    /** Plays; `reloaded`: it was loaded afresh because it would not play. */
    internal fun start(reloaded: Boolean) {
        wantsPlay = false
        if (unreadable) {
            trouble.askForFiles()
            return
        }
        // Pause shows at once while the file opens.
        pending = true
        takeState(audio.play())
        cancelCheck = app.threads.later(1500) { trouble.checkStarted(reloaded, 0) }
    }

    internal fun seek(positionMs: Long, index: Int) {
        val s = state
        if (standby && s != null) {
            chosenInStandby = true
            takeState(waiting(if (index >= 0) index else s.index, positionMs, s.speed))
            return
        }
        takeState(audio.seek(positionMs, index))
    }

    /** The files' lengths as known now, the one playing as the player says. */
    internal fun lengthsNow(s: PlayerState, b: AudiobookRecord): List<Long> =
        b.tracks.mapIndexed { i, t -> if (i == s.index && s.durationMs > 0) s.durationMs else t.durationMs }

    /** How far through the whole audiobook, 0 to 1; null while a file's length is not known. */
    internal fun bookFraction(): Double? {
        val s = state ?: return null
        val b = book ?: return null
        val lengths = lengthsNow(s, b)
        val left = audioLeft(lengths, s.index, s.positionMs) ?: return null
        val total = lengths.sumOf { max(0L, it) }
        return if (total > 0) (1 - left.toDouble() / total).coerceIn(0.0, 1.0) else null
    }

    /** To `fraction` of the whole audiobook, the way back kept. */
    internal fun seekBook(fraction: Double) {
        val s = state ?: return
        val b = book ?: return
        val lengths = lengthsNow(s, b)
        if (lengths.any { it <= 0 }) return
        var rest = (fraction.coerceIn(0.0, 1.0) * lengths.sum()).toLong()
        var index = 0
        while (index < lengths.size - 1 && rest >= lengths[index]) { rest -= lengths[index]; index++ }
        val positionMs = rest.coerceIn(0L, lengths[index])
        chapterNow()?.let { jumps.leaving(s, it, index, positionMs) }
        seek(positionMs, index)
    }

    /** A chapter key: back to this chapter's start (the previous one's if near it), or on to the next. */
    internal fun stepChapter(delta: Int) {
        val current = chapterNow() ?: return
        val s = state ?: return
        val toThisStart = delta < 0 && s.positionMs - current.chapter.startMs > 3000
        val target = if (toThisStart) current.at else current.at + delta
        // On from the last chapter: nowhere, not back to the last chapter's start (in one file, the book's start).
        if (target >= chapters.size) return
        val chapter = chapters.getOrNull(max(0, target)) ?: return
        // Logged for Report a problem, to trace chapter keys that misbehave.
        CrashLog.step("chapter key ${if (delta > 0) "on" else "back"}: ${current.at} to ${max(0, target)}, at ${s.index}/${s.positionMs}" +
            if (standby) ", waiting on another book" else "")
        jumps.leaving(s, current, chapter.index, chapter.startMs)
        seek(chapter.startMs, chapter.index)
        state?.let { CrashLog.step("chapter key: the player is at ${it.index}/${it.positionMs}") }
    }

    internal fun setSpeed(speed: Float) {
        val s = state
        if (standby && s != null) {
            takeState(waiting(s.index, s.positionMs, speed))
            app.threads.store { app.audiobooks.saveSpeed(id, speed) }
            // The player's memory too, which a start takes over the record's.
            audio.rememberSpeed(id, speed)
            return
        }
        val answer = audio.setSpeed(speed)
        takeState(answer)
        CrashLog.step("speed $speed asked, the player says ${answer.speed}")
    }

    internal fun setSleep(minutes: Int, endOfChapter: Boolean, message: String) {
        // The timer is the player's: in standby it is the other book's, whose state is not shown here.
        val answer = audio.setSleepTimer(minutes, endOfChapter)
        if (!standby) takeState(answer)
        host.toast(message)
    }

    /** The player's answer to a command, shown at once and not on its next report. */
    internal fun takeState(s: PlayerState) {
        val before = state
        state = s
        // E-ink: while it simply plays on, shown again every STILL_TICK_MS; any other change at once.
        if (Tokens.still && before != null && s.playing && before.playing && before.id == s.id && before.index == s.index &&
            before.speed == s.speed && SystemClock.uptimeMillis() - renderedAt < STILL_TICK_MS) return
        renderedAt = SystemClock.uptimeMillis()
        render()
    }

    /** Play was asked for and the player has not said it plays yet: pause is shown meanwhile. */
    internal var pending = false

    /** Uptime ms of the last render from a state. */
    private var renderedAt = 0L

    // ---------- The sheets and the game ----------

    private fun openContents() {
        if (book == null) return
        host.sheets.show(ChaptersSheet(this))
    }

    private fun openSleep() = host.sheets.show(SleepSheet(this))

    private fun openSpeed() = host.sheets.show(SpeedSheet(this, state?.speed ?: 1f))

    /** The cover fades out and the game in; minus and plus become jumps. Not with E-ink on: the game moves every frame. */
    private fun openGame() {
        if (game.open || Tokens.still) return
        game.show()
        cover.animate().alpha(0f).setDuration(Tokens.ms(Tokens.LAMP))
        game.animate().alpha(1f).setDuration(Tokens.ms(Tokens.LAMP))
        transport.game = true
        jumps.show()
    }

    private fun closeGame() {
        if (!game.open) return
        game.hide()
        cover.animate().alpha(1f).setDuration(Tokens.ms(Tokens.LAMP))
        game.animate().alpha(0f).setDuration(Tokens.ms(Tokens.LAMP))
        transport.game = false
        jumps.show()
    }

    // ---------- Drawing the state ----------

    /** The chapter playing, its index in the list, and its length. */
    internal class Now(val at: Int, val chapter: Chapter, val lengthMs: Long)

    internal fun chapterNow(): Now? {
        val s = state ?: return null
        if (chapters.isEmpty()) return null
        val at = currentChapter(chapters, s.index, s.positionMs)
        val chapter = chapters.getOrNull(at) ?: return null
        val end = chapterEnd(chapters, at, if (s.durationMs > 0) s.durationMs else chapter.startMs + 1)
        return Now(at, chapter, max(1L, end - chapter.startMs))
    }

    internal fun showPlace(withinMs: Long, lengthMs: Long) {
        slider.value = withinMs.toDouble() / lengthMs
        times.set(formatTime(withinMs), if ((state?.durationMs ?: -1) > 0) "−${formatTime(lengthMs - withinMs)}" else "")
    }

    internal fun render() {
        val s = state ?: return
        val b = book ?: return
        contentsSheet?.update()
        sleepSheet?.update()
        marks.show()
        // Heard to its end, "Finished", so the player does not look stuck at its last second.
        if (heardToEnd(s)) chapterCell.through(Strings.Player.FINISHED, Strings.Player.FINISHED)
        else throughBook(s, b)?.let { (share, left) -> chapterCell.through(Strings.Player.throughBook(share, left), share) }
        // How far through, between the times, faint and with no frame.
        times.middle = chapterCell.throughWords
        val current = chapterNow()
        // The chapter's name: "Chapter 6" where it has none, or only what a file's machine-made name left.
        val title = current?.chapter?.let { c -> c.title.trim().takeUnless { isFileNameLeftover(it, b.tracks.getOrNull(c.index)?.name ?: "") } } ?: ""
        chapterCell.chapter(if (current != null) title.ifEmpty { Strings.Reader.chapter(current.at + 1) } else "")
        val named = if (current != null) chapterLine(title, current.at + 1, chapters.size) else Strings.Player.CHAPTERS
        chapterCell.contentDescription = Strings.Player.chapterLineSaid(named, chapterCell.throughWords)
        if (current != null && !scrubbing && !slider.holding) showPlace(max(0L, s.positionMs - current.chapter.startMs), current.lengthMs)
        if (s.playing) pending = false
        transport.playing = s.playing || pending
        speedTool.text = speedLabel(s.speed)
        sleepTool.label = if (s.sleepEndOfChapter) Strings.Player.CHAPTER_END else if (s.sleepMs >= 0) formatTime(s.sleepMs) else null
        sleepTool.icon = if (s.sleepEndOfChapter || s.sleepMs >= 0) Icon.Hourglass else Icon.SleepTimer
        speedTool.contentDescription = Strings.Player.toolSaid(Strings.Player.SPEED_LONG, speedTool.text ?: "")
        sleepTool.contentDescription = sleepTool.label?.let { Strings.Player.toolSaid(Strings.Player.SLEEP_LONG, it) } ?: Strings.Player.SLEEP_LONG
        bookmarkKey.stateDescription = if (marks.marked) Strings.Speak.CHOSEN else null
        // While it plays the service keeps the record; here a place chosen while paused, at most every 5 s (a paused sleep
        // timer pushes a state every 2 s, and each save rewrites the whole record).
        if (s.id == id && !s.playing && (s.index != savedIndex || s.positionMs != savedPositionMs) && System.currentTimeMillis() - lastSave > 5000) saveNow()
    }

    /** The place last saved from here, so the same place is not written again. */
    private var savedIndex = -1
    private var savedPositionMs = -1L
    private var savedDurationMs = -1L

    /**
     * Keeps the place and the file's learned length in the record too (the player keeps its own); nothing when unchanged,
     * so leaving after Mark unfinished does not save the end place again and mark the book finished once more.
     */
    internal fun saveNow() {
        val s = state ?: return
        if (standby || s.id != id || s.count == 0) return
        if (s.index == savedIndex && s.positionMs == savedPositionMs && s.durationMs == savedDurationMs) return
        lastSave = System.currentTimeMillis()
        savedIndex = s.index
        savedPositionMs = s.positionMs
        savedDurationMs = s.durationMs
        app.threads.store { app.audiobooks.saveProgress(id, s.index, s.positionMs, s.durationMs) }
    }

    /**
     * How far through the whole audiobook in whole percent, as the shelf says it ("45%", 1% at least once
     * begun), and the time left at this speed; null while a length is not known.
     */
    private fun throughBook(s: PlayerState, b: AudiobookRecord): Pair<String, String>? {
        val lengths = lengthsNow(s, b)
        val left = audioLeft(lengths, s.index, s.positionMs) ?: return null
        val total = lengths.sumOf { max(0L, it) }
        if (total <= 0) return null
        val fraction = 1 - left.toDouble() / total
        val percent = "${max(if (fraction > 0) 1 else 0, floor(fraction * 100).toInt())}%"
        return percent to keepTogether(formatDuration((left / max(0.1f, s.speed)).toLong()))
    }

    internal companion object {
        /** How often the place and times are shown again while playing with E-ink on, in ms. */
        const val STILL_TICK_MS = 15_000L

        /** One decimal, two for a quarter: "1.0×", "1.5×", "1.25×". */
        fun speedLabel(speed: Float): String {
            val hundredths = (speed * 100).roundToInt()
            return if (hundredths % 10 == 0) "%.1f×".format(Locale.US, hundredths / 100.0)
            else "%.2f×".format(Locale.US, hundredths / 100.0)
        }
    }
}
