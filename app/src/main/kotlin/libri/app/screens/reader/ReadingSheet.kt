package libri.app.screens.reader

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import libri.app.kit.Choice
import libri.app.kit.ColorBars
import libri.app.kit.ColorKey
import libri.app.kit.Confirm
import libri.app.kit.Icon
import libri.app.kit.Key
import libri.app.kit.Menu
import libri.app.kit.NumberRow
import libri.app.kit.PageCard
import libri.app.kit.SheetHead
import libri.app.kit.Row
import libri.app.kit.Segments
import libri.app.kit.SheetPanel
import libri.app.kit.Stepper
import libri.app.kit.Strings
import libri.app.kit.Switch
import libri.app.kit.Tokens
import libri.app.kit.Wheel
import libri.app.kit.WideKey
import libri.app.kit.cardTitle
import libri.app.kit.group
import libri.app.shell.App
import libri.app.shell.MainActivity
import libri.app.shell.Sheet
import libri.core.reader.AppSettings
import libri.core.reader.BuiltInFont
import libri.core.reader.CUSTOM_PREFIX
import libri.core.reader.DEFAULT_SETTINGS
import libri.core.reader.FONT_LABELS
import libri.core.reader.FONT_WHEEL_LABELS
import libri.core.reader.INK_LABELS
import libri.core.reader.PAPER_LABELS
import libri.core.reader.RANGES
import libri.core.reader.RangeKey
import libri.core.reader.STATUS_ITEMS
import libri.core.reader.STATUS_LABELS
import libri.core.reader.StatusFont
import libri.core.reader.customFamily
import libri.core.reader.fontHas
import libri.core.reader.formatSetting
import libri.core.reader.halfTheme
import libri.core.reader.isNightHalf
import libri.core.reader.scriptOf
import libri.core.reader.snap
import libri.core.reader.withHalf
import libri.core.reader.withHalfColors
import libri.core.reader.withHalfLook
import libri.core.reader.withHalfReset
import java.util.Locale

/** The cards over the page that open from Aa › Page (Margins, Status bar): one width, in dp. */
private const val PAGE_CARD_W = 300f

/**
 * The reading settings (Aa): Text, with keys to the Spacing, Page and Ink & Paper pages; or, opened at LIGHT, the Light
 * sheet alone. The page stays visible behind (no dim), so each change shows at once.
 */
class ReadingSheet(private val screen: ReaderScreen, private val startPage: Int, private val opensAt: Int = TEXT) : Sheet() {
    override val clear: Boolean get() = true

    override fun create(context: Context): View {
        val panel = SheetPanel(context, null, host.bottomInset())
        if (startPage == LIGHT) {
            panel.body.addView(lightPage(context))
            return panel
        }
        go = { which ->
            shown = which
            panel.body.removeAllViews()
            panel.body.addView(when (which) {
                SPACING -> under(context, Strings.Reader.SPACING, spacingPage(context))
                PAGE -> under(context, Strings.Reader.PAGE_GROUP, pagePage(context))
                COLOR -> colorPage(context)
                else -> textPage(context)
            })
        }
        go(opensAt)
        return panel
    }

    /** Shows one page of the sheet, made afresh from the settings: TEXT, SPACING, PAGE or COLOR. */
    private var go: (Int) -> Unit = {}
    private var shown = TEXT

    /** Settings changed from outside (the colors put back): the page shown made afresh, its color bars with it. */
    override fun onSettingsChanged() = go(shown)

    /** Back on a page under Text goes to Text; on Text the sheet closes. */
    override fun onBack(): Boolean {
        if (shown == TEXT) return false
        go(TEXT)
        return true
    }

    /** A page under Text: its name and a key back to Text over its settings; `end` stands at the head's end. */
    private fun under(context: Context, title: String, body: View, end: View? = null): LinearLayout {
        val page = column(context)
        page.addView(SheetHead(context, title, backKey(context) { go(TEXT) }, end))
        page.addView(body, gap(context, 10f))
        return page
    }

    private fun groupKey(context: Context, words: String, which: Int, icon: Icon): View =
        WideKey(context, words, icon = icon).apply { onTap { go(which) } }

    private val app get() = host.app

    private fun change(next: AppSettings) {
        app.saveSettings(next)
        screen.applySettings()
    }

    // ---- Text ----

    private fun textPage(context: Context): LinearLayout {
        val page = column(context)
        val s = app.settings

        // The font wheel: the fonts ticked in Settings › Fonts (the fonts folder's among them) and the one in use.
        val inFolder = app.fonts.families().map { CUSTOM_PREFIX + it.family }.toSet()
        val fonts = (s.wheelFonts.filter { it in FONT_LABELS || it in inFolder } + s.font).distinct()
        val faces = arrayOfNulls<Typeface>(fonts.size)
        val wheel = Wheel(context, fonts.map { FONT_WHEEL_LABELS[it] ?: customFamily(it) ?: it }) { i -> faces.getOrNull(i) }
        // Peeks 23 dp high, level with the two steppers beside it (44 + 10 + 44).
        wheel.peekDp = 23f
        wheel.contentDescription = Strings.Reader.FONT
        wheel.selected = fonts.indexOf(s.font).coerceAtLeast(0)
        wheel.onPick { i ->
            if (fonts[i] == app.settings.font) return@onPick
            change(app.settings.copy(font = fonts[i]))
            // Only Literata of the shipped fonts has Cyrillic and Greek: picking another for such a book says so.
            val script = scriptOf(screen.bookLanguage)
            if (script != null && !fontHas(fonts[i])) host.toast(Strings.Reader.noLetters(FONT_LABELS[fonts[i]] ?: fonts[i], script))
        }
        readFaces(app, fonts, faces, wheel)
        val steppers = column(context)
        steppers.addView(stepper(context, Strings.Reader.SIZE, RangeKey.FONT_SIZE, { it.fontSize }, step = 1.0) { v -> app.settings.copy(fontSize = v) }.apply { square() })
        steppers.addView(stepper(context, Strings.Reader.WEIGHT, RangeKey.FONT_WEIGHT, { it.fontWeight }) { v -> app.settings.copy(fontWeight = v) }.apply { square() },
            gap(context, 10f))
        page.addView(PairOrStack(context, cell(context, wheel), cell(context, steppers)), gap(context, 14f))

        page.addView(pair(context, groupKey(context, Strings.Reader.SPACING, SPACING, Icon.Spacing), groupKey(context, Strings.Reader.PAGE_GROUP, PAGE, Icon.PageText)),
            gap(context, 12f))
        // Ink & Paper and Reset on one row; the fonts beyond the wheel are in Settings › Fonts.
        val lastRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        lastRow.addView(groupKey(context, Strings.Reader.PAPER_AND_INK, COLOR, Icon.InkPaper),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        lastRow.addView(WideKey(context, Strings.Reader.RESET, icon = Icon.Undo, chevron = false).apply {
            contentDescription = Strings.Reader.RESET_TEXT
            onTap { resetText() }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = Tokens.dp(context, 10f) })
        page.addView(lastRow, gap(context, 10f))
        return page
    }

    /** The type as Libri ships it; the margins and the status bar keep theirs (each has its own Reset). */
    private fun resetText() {
        Confirm(host, Strings.Reader.RESET_TEXT_ASK, Strings.Reader.RESET, Strings.Reader.KEEP).show { yes ->
            if (!yes) return@show
            val d = DEFAULT_SETTINGS
            change(app.settings.copy(
                font = d.font, fontSize = d.fontSize, fontWeight = d.fontWeight, lineHeight = d.lineHeight,
                wordSpacing = d.wordSpacing, letterSpacing = d.letterSpacing, paragraphSpacing = d.paragraphSpacing,
                paragraphIndent = d.paragraphIndent, justify = d.justify, hyphenate = d.hyphenate, dropCaps = d.dropCaps,
            ))
            go(TEXT)
        }
    }

    /** Spacing in two rows of numbers under one minus and one plus: a tap picks a number, the keys step it. */
    private fun spacingPage(context: Context): LinearLayout {
        val page = column(context)
        class Number(val name: String, val key: String, val read: (AppSettings) -> Double, val write: (Double) -> AppSettings)
        fun row(numbers: List<Number>): NumberRow {
            val row = NumberRow(context, numbers.map { it.name }).apply { square() }
            fun show() { row.values = numbers.map { formatSetting(it.key, it.read(app.settings)) } }
            show()
            row.selected = 0
            row.onStep { i, way ->
                val n = numbers[i]
                val range = RANGES.getValue(n.key)
                change(n.write(snap(n.key, (n.read(app.settings) + way * range.step).coerceIn(range.min, range.max))))
                show()
            }
            return row
        }
        page.addView(row(listOf(
            Number(Strings.Reader.LINE, RangeKey.LINE_HEIGHT, { it.lineHeight }) { v -> app.settings.copy(lineHeight = v) },
            Number(Strings.Reader.WORD, RangeKey.WORD_SPACING, { it.wordSpacing }) { v -> app.settings.copy(wordSpacing = v) },
            Number(Strings.Reader.LETTER, RangeKey.LETTER_SPACING, { it.letterSpacing }) { v -> app.settings.copy(letterSpacing = v) },
        )))
        page.addView(row(listOf(
            Number(Strings.Reader.PARAGRAPH, RangeKey.PARAGRAPH_SPACING, { it.paragraphSpacing }) { v -> app.settings.copy(paragraphSpacing = v) },
            Number(Strings.Reader.INDENT_SHORT, RangeKey.PARAGRAPH_INDENT, { it.paragraphIndent }) { v -> app.settings.copy(paragraphIndent = v) },
        )), gap(context, 12f))
        return page
    }

    /** Page: the three switches, then Margins and Status bar as keys side by side. */
    private fun pagePage(context: Context): LinearLayout {
        val page = column(context)
        val s = app.settings
        page.addView(pair(context,
            switch(context, Strings.Reader.JUSTIFIED, s.justify) { on -> change(app.settings.copy(justify = on)) }.apply { icon = Icon.Lines },
            switch(context, Strings.Reader.HYPHENS, s.hyphenate) { on -> change(app.settings.copy(hyphenate = on)) }.apply { icon = Icon.Hyphens }))
        page.addView(switch(context, Strings.Reader.DROP_CAPS, s.dropCaps) { on -> change(app.settings.copy(dropCaps = on)) }.apply { icon = Icon.DropCap }, gap(context, 10f))
        page.addView(pair(context,
            WideKey(context, Strings.Reader.MARGINS, icon = Icon.Margins).apply { onTap { host.sheets.show(MarginsCard(screen)) } },
            WideKey(context, Strings.Reader.STATUS_BAR, icon = Icon.StatusBar).apply { onTap { host.sheets.show(StatusSheet(screen)) } }), gap(context, 12f))
        return page
    }

    // ---- Colors ----

    private fun colorPage(context: Context): LinearLayout {
        val rest = column(context)
        // Day or night at the head's end: the half changed is the one read in, and the app's look turns with it.
        val halves = Segments(context, listOf("", ""), listOf(Strings.Reader.DAY, Strings.Reader.NIGHT))
        halves.icons(listOf(Icon.Sun to 0f, Icon.Sleep to 0f), listOf(1.15f, 1f))
        halves.selected = if (isNightHalf(app.settings)) 1 else 0
        halves.onPick { i ->
            screen.switchHalf {
                change(withHalf(app.settings, night = i == 1).copy(uiNight = i == 1))
                fillColors(context, rest)
            }
        }
        halves.layoutParams = LinearLayout.LayoutParams(Tokens.dp(context, 112f), ViewGroup.LayoutParams.WRAP_CONTENT)
        fillColors(context, rest)
        return under(context, Strings.Reader.PAPER_AND_INK, rest, halves)
    }

    /** Which color's bars are open under the keys: the paper (0), the text (1), or none (-1). */
    private var picked = -1

    /** The half's two colors as keys that open their bars, a round reset; its ink and paper; the paper's numbers. */
    private fun fillColors(context: Context, part: LinearLayout) {
        part.removeAllViews()
        val s = app.settings
        val night = isNightHalf(s)
        val theme = halfTheme(s, night)
        fun colors(): Pair<Int, Int> { val t = halfTheme(app.settings, night); return colorOf(t.bg, Color.WHITE) to colorOf(t.fg, Color.BLACK) }
        val (paper, text) = colors()
        // Paper and Text, each a key with its color's dot that opens its bars under the row; Reset after them.
        val paperKey = ColorKey(context, Strings.Reader.PAPER).apply { color = paper }
        val textKey = ColorKey(context, Strings.Reader.TEXT_COLOR).apply { color = text }
        val reset = WideKey(context, Strings.Reader.RESET, icon = Icon.Undo, chevron = false).apply {
            contentDescription = Strings.Reader.RESET_COLORS
            onTap {
                change(withHalfReset(app.settings, night))
                val (p, t) = colors()
                screen.previewColors(p, t)
                go(COLOR)
            }
        }
        val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; clipChildren = false }
        row.addView(paperKey, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(textKey, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = Tokens.dp(context, 10f) })
        row.addView(reset, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = Tokens.dp(context, 10f) })
        part.addView(row, gap(context, 10f))

        val bars = ColorBars(context, if (picked == 1) Strings.Reader.TEXT_COLOR else Strings.Reader.PAGE_COLOR, if (picked == 1) text else paper)
        fun show() {
            paperKey.open = picked == 0
            textKey.open = picked == 1
            bars.visibility = if (picked >= 0) View.VISIBLE else View.GONE
            if (picked >= 0) { val (p, t) = colors(); bars.set(if (picked == 0) p else t, if (picked == 0) Strings.Reader.PAGE_COLOR else Strings.Reader.TEXT_COLOR) }
        }
        paperKey.onTap { picked = if (picked == 0) -1 else 0; show() }
        textKey.onTap { picked = if (picked == 1) -1 else 1; show() }
        bars.onMove { c ->
            val (p, t) = colors()
            if (picked == 0) { screen.previewColors(c, t); paperKey.color = c } else { screen.previewColors(p, c); textKey.color = c }
        }
        bars.onDone { c ->
            change(if (picked == 0) withHalfColors(app.settings, night, bg = hex(c)) else withHalfColors(app.settings, night, fg = hex(c)))
            val (p, t) = colors()
            paperKey.color = p
            textKey.color = t
        }
        part.addView(bars, gap(context, 12f))
        show()

        // Ink and paper texture as two small wheels; a new pick grays out or lights its number below.
        var inkPicked: () -> Unit = {}
        var paperPicked: () -> Unit = {}
        val inks = INK_LABELS.keys.toList()
        val papers = PAPER_LABELS.keys.toList()
        val inkWheel = Wheel(context, inks.map { INK_LABELS.getValue(it) }).apply {
            contentDescription = Strings.Reader.INK
            selected = inks.indexOf(theme.ink).coerceAtLeast(0)
            onPick { i -> if (inks[i] != halfTheme(app.settings, night).ink) { change(withHalfLook(app.settings, night, ink = inks[i])); inkPicked() } }
        }
        val paperWheel = Wheel(context, papers.map { PAPER_LABELS.getValue(it) }).apply {
            contentDescription = Strings.Reader.PAPER
            selected = papers.indexOf(theme.paper).coerceAtLeast(0)
            onPick { i -> if (papers[i] != halfTheme(app.settings, night).paper) { change(withHalfLook(app.settings, night, paper = papers[i])); paperPicked() } }
        }
        fun named(name: String, wheel: View): LinearLayout = column(context).apply {
            addView(cardTitle(context, name))
            addView(wheel, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        part.addView(pair(context, named(Strings.Reader.INK, inkWheel), named(Strings.Reader.PAPER, paperWheel)), gap(context, 4f))

        // The ink's strength (grayed out with no ink), the paper's size and its edges, in one row of numbers.
        fun theme() = halfTheme(app.settings, night)
        fun clean() = theme().ink == "none"
        fun bare() = theme().paper == "none"
        val keys = listOf(RangeKey.INK_STRENGTH, RangeKey.PAPER_SCALE, RangeKey.VIGNETTE)
        fun valueOf(i: Int): Double = theme().let { t ->
            when (i) { 0 -> t.inkStrength; 1 -> t.paperScale; else -> t.vignette }.toDouble()
        }
        val numbers = NumberRow(context, listOf(Strings.Reader.INK, Strings.Reader.PAPER, Strings.Reader.EDGES)).apply { square() }
        fun showNumbers() { numbers.values = keys.indices.map { formatSetting(keys[it], valueOf(it)) } }
        showNumbers()
        // A number with nothing to change is grayed out, and the selection moves off it.
        fun enableNumbers() {
            numbers.enable(0, !clean())
            numbers.enable(1, !bare())
            if ((numbers.selected == 0 && clean()) || (numbers.selected == 1 && bare())) numbers.selected = when { !bare() -> 1; !clean() -> 0; else -> 2 }
        }
        numbers.selected = when { !bare() -> 1; !clean() -> 0; else -> 2 }
        enableNumbers()
        inkPicked = ::enableNumbers
        paperPicked = ::enableNumbers
        numbers.onStep { i, way ->
            val range = RANGES.getValue(keys[i])
            val v = snap(keys[i], (valueOf(i) + way * range.step).coerceIn(range.min, range.max)).toInt()
            change(when (i) {
                0 -> withHalfLook(app.settings, night, inkStrength = v)
                1 -> withHalfLook(app.settings, night, paperScale = v)
                else -> withHalfLook(app.settings, night, vignette = v)
            })
            showNumbers()
        }
        part.addView(numbers, gap(context, 14f))
    }

    // ---- Light ----

    /** The Light sheet: brightness (or the phone's own) and the night light, each a row of icon, slider and key. */
    private fun lightPage(context: Context): LinearLayout {
        val page = column(context)
        val (brightness, warmth) = lightRows(host, context) { change(it) }
        page.addView(brightness, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        page.addView(warmth, gap(context, 8f))
        return page
    }

    // ---- parts ----

    private fun stepper(context: Context, name: String, key: String, read: (AppSettings) -> Double, step: Double? = null, write: (Double) -> AppSettings): Stepper =
        settingStepper(context, app, name, key, read, step, ::change, write)

    private fun switch(context: Context, name: String, on: Boolean, act: (Boolean) -> Unit): Switch =
        Switch(context, name).apply {
            this.on = on
            onChange(act)
        }

    /** Two equal columns 10 dp apart, each part in its own cell so a raised part's shadow cannot move the split. */
    private fun pair(context: Context, a: View, b: View): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        clipChildren = false
        addView(cell(context, a), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        addView(cell(context, b), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = Tokens.dp(context, 10f) })
    }

    private fun cell(context: Context, v: View): FrameLayout = cellOf(context, v)

    private fun column(context: Context) = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        clipChildren = false
    }

    private fun gap(context: Context, dp: Float) = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
        topMargin = Tokens.dp(context, dp)
    }

    private fun hex(c: Int): String = String.format(Locale.US, "#%06x", c and 0xFFFFFF)

    companion object {
        const val TEXT = 0
        const val COLOR = 1
        const val SPACING = 3
        const val PAGE = 4
        /** The sun's sheet, shown alone. */
        const val LIGHT = 2
    }
}

/**
 * Margins: a small card in the middle of the page with Top, Sides and Bottom steppers. While it is open dashed lines
 * mark the margins on the page, those last stepped in the accent.
 */
class MarginsCard(private val screen: ReaderScreen) : Sheet() {
    override val clear: Boolean get() = true
    override val card: Boolean get() = true

    override fun create(context: Context): View {
        // The bars go while the card is up, so the whole page and its margins show.
        screen.hideBars()
        val app = host.app
        val card = PageCard(context)
        val reset = WideKey(context, Strings.Reader.RESET, icon = Icon.Undo, chevron = false).apply { contentDescription = Strings.Reader.RESET_MARGINS }
        card.addView(SheetHead(context, Strings.Reader.MARGINS, backKey(context) { host.sheets.close() }, reset),
            LinearLayout.LayoutParams(Tokens.dp(context, PAGE_CARD_W), ViewGroup.LayoutParams.WRAP_CONTENT))
        val shows = ArrayList<() -> Unit>()
        fun row(name: String, side: String, key: String, read: (AppSettings) -> Double, write: (Double) -> AppSettings): Stepper {
            val range = RANGES.getValue(key)
            val st = Stepper(context, name)
            fun show() { val v = read(app.settings); st.value = formatSetting(key, v); st.ends(v > range.min, v < range.max) }
            show()
            shows += ::show
            st.onStep { way ->
                val v = snap(key, (read(app.settings) + way * range.step).coerceIn(range.min, range.max))
                app.saveSettings(write(v))
                show()
                screen.applySettings()
                screen.marginLines(side)
            }
            return st
        }
        val params = { top: Float -> LinearLayout.LayoutParams(Tokens.dp(context, PAGE_CARD_W), ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = Tokens.dp(context, top) } }
        card.addView(row(Strings.Reader.TOP, MarginLines.TOP, RangeKey.MARGIN_TOP, { it.marginTop }) { v -> app.settings.copy(marginTop = v) }, params(12f))
        card.addView(row(Strings.Reader.SIDES, MarginLines.SIDES, RangeKey.MARGIN_LEFT, { it.marginLeft }) { v -> app.settings.copy(marginLeft = v, marginRight = v) }, params(8f))
        card.addView(row(Strings.Reader.BOTTOM, MarginLines.BOTTOM, RangeKey.MARGIN_BOTTOM, { it.marginBottom }) { v -> app.settings.copy(marginBottom = v) }, params(8f))
        reset.onTap {
            val d = DEFAULT_SETTINGS
            app.saveSettings(app.settings.copy(marginTop = d.marginTop, marginLeft = d.marginLeft, marginRight = d.marginRight, marginBottom = d.marginBottom))
            for (s in shows) s()
            screen.applySettings()
            screen.marginLines(MarginLines.TOP)
        }
        return card
    }

    override fun onShow() = screen.marginLines(MarginLines.TOP)
    override fun onClose() {
        screen.marginLines(null)
        backToAa(host, screen)
    }
}

/** A setting with a range as a stepper, each step the setting's own (or `step`); `change` saves it and lays the book out. */
private fun settingStepper(
    context: Context, app: App, name: String, key: String, read: (AppSettings) -> Double, step: Double?,
    change: (AppSettings) -> Unit, write: (Double) -> AppSettings,
): Stepper {
    val range = RANGES.getValue(key)
    val by = step ?: range.step
    val st = Stepper(context, name)
    fun show(v: Double) {
        st.value = formatSetting(key, v)
        st.ends(v > range.min, v < range.max)
    }
    show(read(app.settings))
    st.onStep { way ->
        val v = snap(key, (read(app.settings) + way * by).coerceIn(range.min, range.max))
        show(v)
        change(write(v))
    }
    return st
}

/** Two columns of the same width, 10 dp apart, or one above the other where the sheet is too narrow for two. */
private class PairOrStack(context: Context, private val a: View, private val b: View) : LinearLayout(context) {
    private val gapPx = Tokens.dp(context, 10f)

    init {
        gravity = Gravity.CENTER_VERTICAL
        clipChildren = false
        addView(a, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        addView(b, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = gapPx })
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val stack = MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.UNSPECIFIED &&
            MeasureSpec.getSize(widthMeasureSpec) / resources.displayMetrics.density < NARROWEST
        orientation = if (stack) VERTICAL else HORIZONTAL
        (a.layoutParams as LinearLayout.LayoutParams).apply { width = if (stack) ViewGroup.LayoutParams.MATCH_PARENT else 0; weight = if (stack) 0f else 1f }
        (b.layoutParams as LinearLayout.LayoutParams).apply {
            width = if (stack) ViewGroup.LayoutParams.MATCH_PARENT else 0
            weight = if (stack) 0f else 1f
            leftMargin = if (stack) 0 else gapPx
            topMargin = if (stack) gapPx else 0
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    private companion object {
        /** Below this width, in dp, the two stand one above the other. */
        const val NARROWEST = 340f
    }
}

/** A part in a cell of its own, so a raised part's shadow cannot move what it stands beside. */
private fun cellOf(context: Context, v: View): FrameLayout = FrameLayout(context).apply {
    clipChildren = false
    clipToPadding = false
    addView(v, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER_VERTICAL))
}

/** Aa again, at Page, after a card opened from it closes. Not when another sheet took its place, nor when the book was left. */
internal fun backToAa(host: MainActivity, screen: ReaderScreen) {
    host.window.decorView.post {
        if (host.sheets.open == null && host.screens.all().lastOrNull() === screen) host.sheets.show(ReadingSheet(screen, ReadingSheet.TEXT, ReadingSheet.PAGE))
    }
}

internal fun backKey(context: Context, back: () -> Unit): View =
    Key(context, Icon.Back, Strings.Settings.BACK, Tokens.KEY).apply { onTap(back) }

/** Reads each font's face on the faces thread, then redraws `wheel`; a face that cannot be read leaves its name plain. */
private fun readFaces(app: App, fonts: List<String>, faces: Array<Typeface?>, wheel: Wheel) {
    // A face already made is shown at once: a row waiting for its face is drawn in the interface's font, heavier than a
    // light book face such as Readerly's, so the wheel would show a font as it is not.
    fonts.forEachIndexed { i, f -> faces[i] = if (f in FONT_LABELS) app.fonts.keptShippedFace(f) else customFamily(f)?.let { app.fonts.keptLabelFace(it) } }
    // The rest on the faces thread, the three rows shown first, then the shipped fonts, then the fonts folder's (a file
    // there can be slow to read). The wheel is drawn again twice, once the rows shown have their faces and at the end,
    // not once a font: with E-ink on each draw is a paint. A turn of the wheel meanwhile shows the faces come so far.
    val n = fonts.size
    val shown = { i: Int -> minOf((i - wheel.selected + n) % n, (wheel.selected - i + n) % n) <= 1 }
    val wanted = fonts.indices.filter { faces[it] == null }.sortedWith(compareBy({ !shown(it) }, { fonts[it] !in FONT_LABELS }))
    if (wanted.isEmpty()) return
    val shownLast = wanted.indexOfLast { shown(it) }
    app.threads.faces {
        for ((k, i) in wanted.withIndex()) {
            val f = fonts[i]
            val face = runCatching {
                if (f in FONT_LABELS) app.fonts.shippedFace(f) else customFamily(f)?.let { app.fonts.labelFace(it) }
            }.getOrNull()
            val draw = k == shownLast || k == wanted.size - 1
            app.threads.main {
                if (face != null) faces[i] = face
                if (draw) wheel.invalidate()
            }
        }
    }
}

/**
 * The status lines: what each place shows, under the page or over it, their font and size, and whether the phone's
 * status bar stays while reading. A card over the middle of the page, so the line shows while it is changed.
 */
class StatusSheet(private val screen: ReaderScreen) : Sheet() {
    override val clear: Boolean get() = true
    override val card: Boolean get() = true

    override fun onClose() = backToAa(host, screen)

    override fun create(context: Context): View {
        screen.hideBars()
        val app = host.app
        val s = app.settings
        fun change(next: AppSettings) {
            app.saveSettings(next)
            screen.applySettings()
        }
        val width = Tokens.dp(context, PAGE_CARD_W)
        fun params(top: Float) = LinearLayout.LayoutParams(width, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = Tokens.dp(context, top) }
        val card = PageCard(context)
        card.addView(SheetHead(context, Strings.Reader.STATUS_BAR, backKey(context) { host.sheets.close() }), params(0f))

        // A row each for the left, middle and right, with a dropdown of the choices; the track picks the line under or over.
        val items = STATUS_ITEMS
        val names = items.map { STATUS_LABELS[it] ?: it }
        var over = false
        val lineChoice = Choice(context, listOf(Strings.Reader.UNDER_PAGE, Strings.Reader.OVER_PAGE))
        card.addView(lineChoice, params(8f))
        val places = group(context)
        val refreshers = ArrayList<() -> Unit>()
        fun place(name: String, now: () -> String, write: (String) -> AppSettings) {
            val row = Row(context, name, chevron = false, trailing = names[items.indexOf(now()).coerceAtLeast(0)]).apply { dropdown = true }
            row.onTap {
                val menu = Menu(context, overPage = true)
                items.forEachIndexed { i, item ->
                    menu.item(names[i], checked = item == now()) {
                        change(write(item))
                        row.trailing = names[i]
                    }
                }
                menu.show(row)
            }
            refreshers += { row.trailing = names[items.indexOf(now()).coerceAtLeast(0)] }
            places.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        place(Strings.Reader.STATUS_LEFT, { app.settings.let { if (over) it.statusTopLeft else it.statusLeft } }) { v ->
            app.settings.let { if (over) it.copy(statusTopLeft = v) else it.copy(statusLeft = v) }
        }
        place(Strings.Reader.STATUS_MIDDLE, { app.settings.let { if (over) it.statusTopMiddle else it.statusMiddle } }) { v ->
            app.settings.let { if (over) it.copy(statusTopMiddle = v) else it.copy(statusMiddle = v) }
        }
        place(Strings.Reader.STATUS_RIGHT, { app.settings.let { if (over) it.statusTopRight else it.statusRight } }) { v ->
            app.settings.let { if (over) it.copy(statusTopRight = v) else it.copy(statusRight = v) }
        }
        lineChoice.onPick { i -> over = i == 1; for (r in refreshers) r() }
        card.addView(places, params(8f))
        // The fonts ticked in Settings › Fonts and the phone's own; a stored "system" stands as the phone's font.
        val inFolder = app.fonts.families().map { CUSTOM_PREFIX + it.family }.toSet()
        val now = if (s.statusFont == StatusFont.SYSTEM) BuiltInFont.PHONE else s.statusFont
        val fonts = (s.wheelFonts.filter { it in FONT_LABELS || it in inFolder } + BuiltInFont.PHONE + now).distinct()
        val faces = arrayOfNulls<Typeface>(fonts.size)
        val fontNames = fonts.map { FONT_WHEEL_LABELS[it] ?: customFamily(it) ?: if (it == StatusFont.UI) Strings.Reader.FONT_APP else it }
        val wheel = Wheel(context, fontNames) { i -> faces.getOrNull(i) }
        wheel.peekDp = 23f
        wheel.contentDescription = Strings.Reader.FONT
        wheel.selected = fonts.indexOf(now).coerceAtLeast(0)
        wheel.onPick { i -> if (fonts[i] != app.settings.statusFont) change(app.settings.copy(statusFont = fonts[i])) }
        readFaces(app, fonts, faces, wheel)
        // As the Aa sheet's fonts: the wheel at the left, the size (whole points) and the weight at the right.
        val steppers = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; clipChildren = false }
        steppers.addView(settingStepper(context, app, Strings.Reader.SIZE, RangeKey.STATUS_SIZE, { it.statusSize }, null, ::change) { v ->
            app.settings.copy(statusSize = v)
        }.apply { square() })
        steppers.addView(settingStepper(context, app, Strings.Reader.WEIGHT, RangeKey.STATUS_WEIGHT, { it.statusWeight }, null, ::change) { v ->
            app.settings.copy(statusWeight = v)
        }.apply { square() }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = Tokens.dp(context, 10f)
        })
        val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; clipChildren = false }
        row.addView(cellOf(context, wheel), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(cellOf(context, steppers), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = Tokens.dp(context, 10f) })
        card.addView(row, params(12f))

        // The two switches on one row.
        val progress = Switch(context, Strings.Reader.STATUS_PROGRESS).apply {
            on = s.progressBar
            contentDescription = Strings.Reader.STATUS_PROGRESS_SAID
            onChange { v -> change(app.settings.copy(progressBar = v)) }
        }
        val phoneBar = Switch(context, Strings.Reader.PHONE_STATUS_BAR).apply {
            on = s.statusBarWhileReading
            contentDescription = Strings.Reader.PHONE_STATUS_BAR_SAID
            onChange { v -> change(app.settings.copy(statusBarWhileReading = v)) }
        }
        val switches = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; clipChildren = false }
        switches.addView(cellOf(context, progress), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        switches.addView(cellOf(context, phoneBar), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = Tokens.dp(context, 10f) })
        card.addView(switches, params(12f))
        return card
    }
}
