package libri.app.screens.player

import android.content.Context
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import kotlin.math.roundToInt
import libri.app.kit.ChoiceCell
import libri.app.kit.DrawerPanel
import libri.app.kit.EmptyPlace
import libri.app.kit.Icon
import libri.app.kit.Key
import libri.app.kit.Label
import libri.app.kit.ListRow
import libri.app.kit.PageScrollView
import libri.app.kit.Segments
import libri.app.kit.SheetPanel
import libri.app.kit.SheetTabs
import libri.app.kit.Slider
import libri.app.kit.Strings
import libri.app.kit.Tokens
import libri.app.kit.TopRow
import libri.app.kit.WideKey
import libri.app.kit.emptyLine
import libri.app.kit.libri
import libri.app.kit.markRow
import libri.app.kit.scrollToLines
import libri.app.kit.showScrollBar
import libri.app.shell.Sheet
import libri.core.audio.formatTime

/**
 * The player's contents drawer, as the reader's: the title, who reads it and how far through, a track across the whole
 * audiobook, the Chapters and Bookmarks tabs, and at the foot the chapter keys round the one playing. [update] is told of
 * each move of the player while it is open.
 */
class ChaptersSheet(private val player: PlayerScreen) : Sheet() {
    override val drawer: Boolean get() = true
    private var tab = 0
    private lateinit var listBody: LinearLayout
    private val rows = ArrayList<ListRow>()
    private var shownAt = -1
    private lateinit var meta: Label
    private lateinit var track: Slider
    private lateinit var place: Label
    /** "Read by …", or the author where no narrator is known. */
    private val who: String get() = player.book?.let { if (it.narrator.isNotEmpty()) Strings.Player.readBy(it.narrator) else it.author } ?: ""

    override fun create(context: Context): View {
        val panel = DrawerPanel(context, Strings.Player.CHAPTERS)
        val side = Tokens.dp(context, Tokens.SHEET_SIDE)
        panel.setPadding(side, host.topInset() + Tokens.dp(context, 18f), side, host.bottomInset())
        panel.addView(Label(context, Tokens.TITLE, 600, serif = true).oneLine().apply { text = player.book?.title ?: "" })
        val heard = ((player.bookFraction() ?: 0.0) * 100).roundToInt()
        meta = Label(context, Tokens.SMALL, muted = true).oneLine().apply { text = Strings.Player.heardSoFar(who, heard) }
        panel.addView(meta, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = Tokens.dp(context, 4f) })
        track = Slider(context).apply {
            contentDescription = Strings.Player.HEARD_SO_FAR
            value = player.bookFraction() ?: 0.0
            onMove { v -> meta.text = Strings.Player.heardSoFar(who, (v * 100).roundToInt()) }
            onDone { v -> player.seekBook(v); host.sheets.close() }
        }
        panel.addView(track, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Tokens.dp(context, 36f)).apply { topMargin = Tokens.dp(context, 4f) })
        val tabs = SheetTabs(context, listOf(Strings.Player.CHAPTERS, Strings.Player.BOOKMARKS))
        tabs.icons = listOf(Icon.Lines, Icon.Bookmark)
        tabs.onPick { i -> tab = i; fill() }
        panel.addView(tabs, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = Tokens.dp(context, 10f) })
        listBody = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            setPadding(0, Tokens.dp(context, Tokens.S3), 0, Tokens.dp(context, Tokens.S3))
        }
        // With E-ink on it turns by the page; the chapter keys under it stay, so its place is the mark in the corner.
        val scroll = PageScrollView(context).apply {
            cornerMark = true
            showScrollBar(this)
            addView(listBody)
        }
        panel.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = Tokens.dp(context, 6f) })
        // The foot's box lines up with the tabs' box. The drawer stays open as the chapter keys move the player.
        val footSide = Tokens.dp(context, TopRow.BOX_PAD) + tabs.airSide
        val foot = TopRow(context, Tokens.TOUCH + 4f, gapDp = 0f).apply { setPadding(footSide, 0, footSide, 0); boxDp = Tokens.TOUCH }
        place = Label(context, Tokens.KEY_TEXT, 600).fitOneLine().apply { gravity = Gravity.CENTER }
        foot.start(Key(context, Icon.Back, Strings.Player.PREVIOUS_CHAPTER).apply { onTap { player.stepChapter(-1) } })
        foot.middle(place)
        foot.item(Key(context, Icon.ChevronRight, Strings.Player.NEXT_CHAPTER).apply { onTap { player.stepChapter(1) } })
        foot.paint()
        panel.addView(foot, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = Tokens.dp(context, Tokens.S3)
            bottomMargin = Tokens.dp(context, Tokens.S6)
        })
        scrollToLines(scroll, over = { tabs.airUnder }, under = { Tokens.dp(context, Tokens.S3) + foot.airOver }, watch = listOf(foot))
        showPlace()
        fill()
        return panel
    }

    override fun onShow() {
        player.contentsSheet = this
    }

    override fun onClose() {
        if (player.contentsSheet === this) player.contentsSheet = null
    }

    /** The chapter playing marked in the list and named at the foot; how far through, unless a finger holds the track. */
    fun update() {
        showPlace()
        val at = player.chapterNow()?.at ?: -1
        if (at == shownAt) return
        shownAt = at
        rows.forEachIndexed { i, row -> row.mark(i == at, at >= 0 && i < at) }
    }

    private fun showPlace() {
        val now = player.chapterNow()
        place.text = now?.chapter?.title?.trim()?.ifEmpty { null } ?: now?.let { Strings.Reader.chapter(it.at + 1) } ?: ""
        if (track.holding) return
        val f = player.bookFraction() ?: return
        track.value = f
        meta.text = Strings.Player.heardSoFar(who, (f * 100).roundToInt())
    }

    private fun fill() {
        val body = listBody
        body.removeAllViews()
        rows.clear()
        (body.parent as? ScrollView)?.scrollTo(0, 0)
        if (tab == 0) chapters(body) else bookmarks(body)
    }

    private fun chapters(body: LinearLayout) {
        val context = body.context
        val chapters = player.chapters
        val at = player.chapterNow()?.at ?: -1
        shownAt = at
        chapters.forEachIndexed { i, c ->
            val time = if (chapters.size > 1 && c.startMs > 0) formatTime(c.startMs) else ""
            val row = ListRow(context, c.title.trim().ifEmpty { Strings.Reader.chapter(i + 1) },
                c.title.trim().ifEmpty { Strings.Player.chapterOf(i + 1, chapters.size) }, time) {
                host.sheets.close()
                // Picked on purpose: the way back goes.
                player.jumps.drop()
                player.seek(c.startMs, c.index)
            }
            row.mark(i == at, at >= 0 && i < at)
            rows += row
            body.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        body.post {
            val row = rows.getOrNull(at) ?: return@post
            (body.parent as? ScrollView)?.scrollTo(0, (row.top - Tokens.dp(context, Tokens.ROW) * 2).coerceAtLeast(0))
        }
    }

    private fun bookmarks(body: LinearLayout) {
        val c = body.context
        val marks = player.bookmarks
        if (marks.isEmpty()) {
            body.addView(emptyLine(c, EmptyPlace.LIST, Strings.Player.NO_BOOKMARKS).apply {
                setPadding(Tokens.dp(c, ListRow.PAD), Tokens.dp(c, Tokens.S5), 0, 0)
            })
            return
        }
        val p = c.libri.palette
        for (mark in marks) {
            body.addView(markRow(c, Icon.Bookmark.drawable(c, p.accent, 14f, solid = true), mark.chapter.trim().ifEmpty { Strings.Player.BOOKMARK },
                formatTime(mark.positionMs), 1, Strings.Player.DELETE_BOOKMARK, {
                    host.sheets.close()
                    player.jumps.drop()
                    player.seek(mark.positionMs, mark.index)
                }) { player.marks.remove(mark.id) { if (tab == 1) fill() } })
        }
    }
}

/**
 * The sleep timer: four minute keys, the one counting pressed in, the end of the chapter under them, the time left over
 * them, and an Off key while one runs (a tap on the pressed one turns it off too). It closes once one is tapped.
 */
class SleepSheet(private val player: PlayerScreen) : Sheet() {
    private lateinit var left: Label
    private val boxes = ArrayList<Pair<ChoiceCell, () -> Boolean>>()
    /** The minutes as one toggle bar, none chosen while they are not counting. */
    private lateinit var minutesBar: Segments

    override val clear: Boolean get() = true

    override fun create(context: Context): View {
        val panel = SheetPanel(context, Strings.Player.SLEEP_LONG, host.bottomInset())
        left = Label(context, Tokens.SMALL, muted = true).apply { fontFeatureSettings = "'tnum'" }
        panel.body.addView(left,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = Tokens.dp(context, Tokens.S4) })
        val gap = Tokens.dp(context, Tokens.GAP)
        minutesBar = Segments(context, SLEEP_MINUTES.map { Strings.Player.minutesShort(it) }, SLEEP_MINUTES.map { Strings.Speak.duration(it * 60_000L) })
        minutesBar.selected = shownMinutes()
        minutesBar.onPick { i ->
            val minutes = SLEEP_MINUTES[i]
            // The minutes counting, tapped again, turn the timer off.
            val wasOn = counting() && pickedMinutes == minutes
            host.sheets.close()
            if (wasOn) {
                pickedMinutes = null
                player.setSleep(0, false, Strings.Player.SLEEP_OFF)
            } else {
                pickedMinutes = minutes
                player.setSleep(minutes, false, Strings.Player.stopsIn(minutes))
            }
        }
        panel.body.addView(minutesBar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        val endOn = { player.state?.sleepEndOfChapter == true }
        val end = ChoiceCell(context, Strings.Player.END_OF_CHAPTER)
        end.onTap {
            val wasOn = endOn()
            host.sheets.close()
            pickedMinutes = null
            if (wasOn) player.setSleep(0, false, Strings.Player.SLEEP_OFF) else player.setSleep(0, true, Strings.Player.STOPS_AT_CHAPTER_END)
        }
        boxes += end to endOn
        panel.body.addView(end, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Tokens.dp(context, Tokens.TOUCH)).apply {
            topMargin = gap
        })
        // An Off key while the timer runs: that the pressed-in time turns it off too is not obvious.
        if (counting() || endOn()) {
            val off = WideKey(context, Strings.Player.TURN_OFF, chevron = false)
            off.onTap {
                host.sheets.close()
                pickedMinutes = null
                player.setSleep(0, false, Strings.Player.SLEEP_OFF)
            }
            panel.body.addView(off,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Tokens.dp(context, Tokens.TOUCH)).apply { topMargin = gap })
        }
        update()
        return panel
    }

    private fun counting(): Boolean {
        val s = player.state ?: return false
        return s.sleepMs >= 0 && !s.sleepEndOfChapter
    }

    override fun onShow() {
        player.sleepSheet = this
    }

    override fun onClose() {
        if (player.sleepSheet === this) player.sleepSheet = null
    }

    fun update() {
        val s = player.state
        left.text = if (s != null && counting()) Strings.Player.timeLeft(formatTime(s.sleepMs)) else ""
        left.visibility = if (left.text.isEmpty()) View.GONE else View.VISIBLE
        for ((box, isOn) in boxes) box.on = isOn()
        if (this::minutesBar.isInitialized) minutesBar.selected = shownMinutes()
    }

    /** The minutes counting down, as the bar's choice; -1 for none. */
    private fun shownMinutes(): Int = if (counting()) SLEEP_MINUTES.indexOf(pickedMinutes) else -1

    companion object {
        val SLEEP_MINUTES = listOf(15, 30, 45, 60)
        /** The minutes last picked while the app runs: their box stays filled as they count down. */
        private var pickedMinutes: Int? = null
    }
}

/**
 * The speed: a key a tenth slower, the slider from 0.5× to 2.0× by tenths, a key a tenth faster, and Normal; the speed at
 * the title's end. The player takes the speed a moment after the finger rests.
 */
class SpeedSheet(private val player: PlayerScreen, speed: Float) : Sheet() {
    private var current = fitSpeed(speed.toDouble())
    private lateinit var slider: Slider
    private lateinit var value: Label
    private lateinit var slower: Key
    private lateinit var faster: Key
    private var rest: (() -> Unit)? = null

    override val clear: Boolean get() = true

    override fun create(context: Context): View {
        val panel = SheetPanel(context, Strings.Player.SPEED_LONG, host.bottomInset())
        value = Label(context, Tokens.TITLE, 600).apply { gravity = Gravity.END or Gravity.CENTER_VERTICAL; fontFeatureSettings = "'tnum'" }
        panel.titleEnd(value, 96f)
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            clipChildren = false
            clipToPadding = false
        }
        slower = Key(context, Icon.Minus, Strings.Player.SLOWER, Tokens.KEY, 18f).apply { onRepeat { setSpeed(current - STEP, REST_MS) } }
        faster = Key(context, Icon.Plus, Strings.Player.FASTER, Tokens.KEY, 18f).apply { onRepeat { setSpeed(current + STEP, REST_MS) } }
        slider = Slider(context).apply {
            contentDescription = Strings.Player.SPEED_LONG
            onMove { v -> setSpeed(MIN_SPEED + v * (MAX_SPEED - MIN_SPEED), REST_MS) }
            onDone { v -> setSpeed(MIN_SPEED + v * (MAX_SPEED - MIN_SPEED), 0) }
        }
        row.addView(slower, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        row.addView(slider, LinearLayout.LayoutParams(0, Tokens.dp(context, Tokens.TOUCH), 1f).apply {
            leftMargin = Tokens.dp(context, Tokens.S4)
            rightMargin = Tokens.dp(context, Tokens.S4)
        })
        row.addView(faster, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        val normal = WideKey(context, PlayerScreen.speedLabel(1f), chevron = false).apply {
            contentDescription = Strings.Player.NORMAL_SPEED
            onTap { setSpeed(1.0, 0) }
        }
        row.addView(normal, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = Tokens.dp(context, 10f) })
        panel.body.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        paint()
        return panel
    }

    private fun setSpeed(v: Double, restMs: Long) {
        val before = current
        current = fitSpeed(v)
        if (current != before) slider.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        paint()
        rest?.invoke()
        val chosen = current
        rest = host.app.threads.later(restMs) { player.setSpeed(chosen.toFloat()) }
    }

    private fun paint() {
        // Under the finger the slider is the finger's; let go, it settles on the tenth.
        if (!slider.holding) slider.value = (current - MIN_SPEED) / (MAX_SPEED - MIN_SPEED)
        value.text = PlayerScreen.speedLabel(current.toFloat())
        slower.isEnabled = current > MIN_SPEED + 1e-9
        faster.isEnabled = current < MAX_SPEED - 1e-9
    }

    companion object {
        const val MIN_SPEED = 0.5
        const val MAX_SPEED = 2.0
        const val STEP = 0.1
        /** The player takes a speed once the finger has rested on it this long, in ms. */
        const val REST_MS = 120L

        /** A speed on the nearest tenth, within the ends. */
        fun fitSpeed(v: Double): Double = (v.coerceIn(MIN_SPEED, MAX_SPEED) * 10).roundToInt() / 10.0
    }
}
