package libri.app.screens.settings

import android.content.Context
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import libri.app.kit.GroupGap
import libri.app.kit.Icon
import libri.app.kit.JoinedRows
import libri.app.kit.PageScrollView
import libri.app.kit.Segments
import libri.app.kit.Strings
import libri.app.kit.Tokens
import libri.app.kit.TopRow
import libri.app.kit.WideKey
import libri.app.kit.Widest
import libri.app.kit.cardTitle
import libri.app.kit.libri
import libri.app.kit.quietLine
import libri.app.kit.scrollToLines
import libri.app.kit.showScrollBar
import libri.app.shell.App
import libri.app.shell.Screen
import libri.core.reader.AppSettings
import libri.core.reader.withHalf

/**
 * One page of Settings as a screen of its own: the top row, then the page's groups, scrolling, each under a small gray
 * heading. A change that adds or takes away rows draws the page whole again ([render]); one that only flips a control or
 * moves a choice shows in the controls already there ([follow]).
 */
abstract class SettingsPage(private val title: String) : Screen() {
    protected lateinit var app: App
    protected lateinit var body: LinearLayout
    private lateinit var root: LinearLayout
    private lateinit var bar: TopRow
    private lateinit var scroll: PageScrollView
    /** Android's strip under the page, in px; and what sets the list between the bar's line and the strip again. */
    private var strip = 0
    private var lines: () -> Unit = {}

    override fun create(context: Context): View {
        app = context.libri
        root = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        bar = TopRow(context, Tokens.TOP_ROW)
        bar.back(Strings.Settings.BACK) { host.screens.pop() }
        bar.title(title, big = true)
        // In the same column as the groups, so their edges line up on a wide screen.
        root.addView(Widest(context, bar), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        scroll = PageScrollView(context).apply {
            showScrollBar(this)
            overScrollMode = View.OVER_SCROLL_NEVER
        }
        body = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; clipChildren = false; clipToPadding = false }
        scroll.addView(Widest(context, body), ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        // With E-ink on, a page longer than the screen turns by the page, its foot under it.
        root.addView(scroll.foot(), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        // The groups cut at the bar's line as they scroll, and above Android's strip, never under its keys.
        lines = scrollToLines(scroll, over = { bar.airUnder }, under = { -strip }, watch = listOf(bar))
        root.setBackgroundColor(app.palette.surface)
        start()
        render()
        return root
    }

    /** What the page asks for once, before it is first drawn (a list read on the database thread). */
    protected open fun start() {}

    /** Adds the page's groups to [body]. */
    protected abstract fun fill(context: Context)

    /** Draws the page again. Main thread. */
    fun render() {
        if (!this::body.isInitialized) return
        followers.clear()
        body.removeAllViews()
        fill(body.context)
    }

    private val followers = ArrayList<() -> Unit>()

    /**
     * Shows the settings in this control now and after each change made in place ([update] with `inPlace`): the control
     * stays, so its own motion plays and TalkBack stays on it. `show` reads `app.settings`, never a copy.
     */
    protected fun <T : View> T.follow(show: T.() -> Unit): T {
        show()
        followers += { show() }
        return this
    }

    override fun onInsets(top: Int, bottom: Int, left: Int, right: Int) {
        val c = root.context
        // The side insets are the whole page's, so the top row and the groups are centered in the same room.
        root.setPadding(left, 0, right, 0)
        bar.inset(top)
        strip = bottom
        // With E-ink on, the pager above Android's strip and its keys, as the stats pages have it (it stood under them).
        (scroll.foot().layoutParams as? LinearLayout.LayoutParams)?.let { lp ->
            val under = bottom + Tokens.dp(c, Tokens.GAP)
            if (lp.bottomMargin != under) { lp.bottomMargin = under; scroll.foot().layoutParams = lp }
        }
        lines()
        body.setPadding(Tokens.dp(c, Tokens.SIDE), Tokens.dp(c, Tokens.S4), Tokens.dp(c, Tokens.SIDE), Tokens.dp(c, Tokens.S7))
    }

    override fun onPalette() {
        root.setBackgroundColor(app.palette.surface)
        bar.paint()
        render()
    }

    /** Adds a view across the page, `topDp` under the one before. */
    protected fun add(v: View, topDp: Float = 0f) {
        body.addView(v, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = Tokens.dp(body.context, topDp)
        })
    }

    /** A group's small gray heading on the outer line of the joined box under it, after some air when a group came before it. */
    protected fun heading(words: String) {
        if (body.childCount > 0) add(GroupGap(body.context))
        add(cardTitle(body.context, words, onEdge = true))
    }

    protected fun quiet(words: String) = add(quietLine(body.context, words))

    /** Keeps new settings and shows them: the page drawn whole, or with `inPlace` in the controls already on it. */
    protected fun update(next: AppSettings, inPlace: Boolean = false) {
        // Day to night or back fades the whole window (MainActivity.fadeLook); any other change shows at once.
        if (app.wouldRepaint(app.lookOf(next))) host.fadeLook { keep(next, inPlace) } else keep(next, inPlace)
    }

    private fun keep(next: AppSettings, inPlace: Boolean) {
        val before = app.palette.id
        app.saveSettings(next)
        host.repaint(app.lookOf(next))
        // A palette that changed has already drawn every screen again.
        if (app.palette.id != before) return
        if (inPlace) for (f in followers) f() else render()
    }

    protected fun toast(words: String) = host.toast(words)
}

/** Settings as one short page: its pages as keys in three groups told apart by air, then Day or night. */
class SettingsScreen : SettingsPage(Strings.Settings.TITLE) {
    override fun fill(context: Context) {
        val s = Strings.Settings
        group(context, listOf(
            Triple(Icon.Turning, s.NAVIGATION) { NavigationPage() },
            Triple(Icon.Screen, s.SCREEN) { ScreenPage() },
        ))
        group(context, listOf(
            Triple(Icon.Folder, s.FOLDERS) { FoldersPage() },
            Triple(Icon.Text, s.FONTS) { FontsPage() },
            Triple(Icon.Search, s.DICTIONARY) { DictionaryPage() },
            Triple(Icon.Translate, s.TRANSLATION) { TranslationPage() },
            Triple(Icon.Backup, s.BACKUP) { BackupPage() },
        ))
        group(context, listOf(
            Triple(Icon.Support, s.SUPPORT) { SupportPage() },
            Triple(Icon.Info, s.ABOUT) { AboutPage() },
        ))
        dayOrNight(context)
    }

    /** Day or night for the app and the page together; a book's paper and text for each are set in Aa › Ink & Paper. */
    private fun dayOrNight(context: Context) {
        val s = Strings.Settings
        val halves = Segments(context, listOf("", ""), listOf(s.DAY, s.NIGHT))
        // Lucide's sun is drawn smaller within its box than the moon: a little larger, they look one size.
        halves.icons(listOf(Icon.Sun to 0f, Icon.Sleep to 0f), listOf(1.15f, 1f))
        halves.selected = if (app.lookOf(app.settings).night) 1 else 0
        halves.onPick { i -> update(withHalf(app.settings, night = i == 1).copy(uiNight = i == 1)) }
        val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.END; clipChildren = false }
        row.addView(halves, LinearLayout.LayoutParams(Tokens.dp(context, 112f), ViewGroup.LayoutParams.WRAP_CONTENT))
        add(row, Tokens.GROUP_GAP)
    }

    private fun group(context: Context, rows: List<Triple<Icon, String, () -> Screen>>) {
        val box = JoinedRows(context)
        for ((icon, words, page) in rows) box.row(WideKey(context, words, icon = icon).apply { onTap { host.screens.push(page()) } })
        add(box, if (body.childCount > 0) Tokens.GROUP_GAP else 0f)
    }
}
