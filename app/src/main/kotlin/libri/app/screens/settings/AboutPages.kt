package libri.app.screens.settings

import android.view.MotionEvent
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Typeface
import android.graphics.text.LineBreaker
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import libri.app.kit.HeadLine
import libri.app.kit.Icon
import libri.app.kit.IconMark
import libri.app.kit.JoinedRows
import libri.app.kit.Label
import libri.app.kit.LibriFace
import libri.app.kit.Palette
import libri.app.kit.Panel
import libri.app.kit.Part
import libri.app.kit.Row
import libri.app.kit.Strings
import libri.app.kit.Tokens
import libri.app.kit.WideKey
import libri.app.kit.libri
import libri.app.kit.lineHeightEm
import libri.app.kit.textPaint
import libri.app.platform.HttpFetch
import libri.core.Updates

/** Libri, the bookmark, with one of LibriFace's moods: the body in the text color, the face in the page's. */
class HappyLibri(context: Context, private val widthDp: Float, private val mood: String = LibriFace.HAPPY) : View(context) {
    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = Tokens.dp(context, widthDp)
        setMeasuredDimension(w, Math.round(w * LibriFace.HEIGHT / LibriFace.WIDTH))
    }

    override fun onDraw(canvas: Canvas) {
        val p = context.libri.palette
        LibriFace.draw(canvas, mood, 0f, 0f, width.toFloat(), p.ink, p.surface)
    }
}

/**
 * Support: one card with Libri cheering, what Libri is, and two keys side by side, to the coffee page and to star Libri
 * on GitHub, each opened in the phone's browser only when pressed.
 */
class SupportPage : SettingsPage(Strings.Settings.SUPPORT) {
    override fun fill(context: Context) {
        val w = Strings.Settings
        val card = Panel(context)
        card.gravity = Gravity.CENTER_HORIZONTAL
        val pad = Tokens.dp(context, Tokens.S6)
        card.setPadding(pad, 0, pad, pad)
        card.addView(HappyLibri(context, 72f, LibriFace.PARTY))
        card.addView(centered(Label(context, Tokens.FIGURE, 700), w.SUPPORT_TITLE), wide(context, Tokens.S6))
        // On one row, a little smaller where the card is too narrow for it.
        card.addView(centered(Label(context, Tokens.KEY_TEXT, muted = true), w.SUPPORT_FACTS).fitOneLine(0.6f), wide(context, Tokens.S3))
        card.addView(centered(Label(context, Tokens.BODY), w.SUPPORT_ASK), wide(context, Tokens.S7))
        val coffee = WideKey(context, w.COFFEE, icon = Icon.Support, chevron = false).also { it.strong = true }
        coffee.onTap { if (!app.platform.system.openLink(SUPPORT_URL)) toast(w.NO_BROWSER) }
        val star = WideKey(context, w.STAR, icon = Icon.Star, chevron = false)
        star.onTap { if (!app.platform.system.openLink(Updates.PAGE)) toast(w.NO_BROWSER) }
        // Two keys as wide as each other, where each goes under it.
        val keys = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; clipChildren = false; clipToPadding = false }
        for ((i, pair) in listOf(coffee to w.COFFEE_OPENS, star to w.STAR_OPENS).withIndex()) {
            val column = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; clipChildren = false; clipToPadding = false }
            column.addView(pair.first, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            column.addView(centered(Label(context, Tokens.SMALL, muted = true), pair.second).fitOneLine(0.6f), wide(context, Tokens.S3))
            keys.addView(column, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { if (i > 0) leftMargin = Tokens.dp(context, Tokens.GAP) })
        }
        card.addView(keys, wide(context, Tokens.S4))
        add(card)
    }

    private companion object {
        /** Where the button goes: the browser opens it, Libri itself sends nothing. */
        const val SUPPORT_URL = "https://buymeacoffee.com/sadsnake1"
    }
}

private fun centered(label: Label, words: String): Label = label.apply {
    text = words
    gravity = Gravity.CENTER_HORIZONTAL
    // Rows of even length when it wraps on a narrow phone or in large type, not one word left alone on the last.
    breakStrategy = LineBreaker.BREAK_STRATEGY_BALANCED
}

private fun wide(context: Context, topDp: Float) =
    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = Tokens.dp(context, topDp) }

/** About's first row: the app's name, and its version at the row's end in gray. It opens nothing. */
private class NameRow(context: Context, private val name: String, private val version: String) : Part(context, Tokens.LIFT_KEY_WIDE) {
    private val words = textPaint(context, Tokens.KEY_TEXT, 600)
    private val quiet = textPaint(context, Tokens.KEY_TEXT, 500)

    init {
        contentDescription = "$name, $version"
    }

    /** It opens nothing, so a touch does nothing: no press, no tick. */
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean = false

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val h = Tokens.dp(context, Tokens.TOUCH)
        measureShape(h, h, widthMeasureSpec, heightMeasureSpec)
    }

    override fun drawContent(canvas: Canvas, p: Palette) {
        val pad = Tokens.dpf(context, 14f)
        val fm = words.fontMetrics
        val base = shape.centerY() - (fm.ascent + fm.descent) / 2f
        // Libri in the icons' place, hanging from the row's top line, a little narrower than the icons under it.
        val icon = Tokens.dpf(context, 20f)
        val width = icon * MASCOT * LibriFace.WIDTH / BODY
        LibriFace.draw(canvas, LibriFace.HAPPY, shape.left + pad + icon / 2 - width / 2, shape.top, width, p.ink, p.surface)
        // The words after an icon's place, as the wide keys under it have theirs.
        words.color = p.ink
        canvas.drawText(name, shape.left + pad + Tokens.dpf(context, 20f + Tokens.S3), base, words)
        quiet.color = p.muted
        canvas.drawText(version, shape.right - pad - quiet.measureText(version), base, quiet)
    }

    private companion object {
        /** Libri's body (the bookmark, without its arms) across, in its own units; and its share of an icon's width. */
        const val BODY = 212f
        const val MASCOT = 0.85f
    }
}

/** About: one box of rows, as Settings' groups are, then Check for updates. */
class AboutPage : SettingsPage(Strings.Settings.ABOUT) {
    /** Check for updates: under way, what it last said, and the newer release it found. */
    private var checking = false
    private var said = ""
    private var out: Updates.Answer.Out? = null

    override fun fill(context: Context) {
        val w = Strings.Settings
        val box = JoinedRows(context)
        box.row(NameRow(context, Strings.APP, w.version(versionName(context))))
        box.row(WideKey(context, w.WHATS_NEW, icon = Icon.Lines).apply { onTap { host.screens.push(WhatsNewPage()) } })
        box.row(WideKey(context, w.SUPPORT, icon = Icon.Support).apply { onTap { host.screens.push(SupportPage()) } })
        box.row(WideKey(context, w.LICENSES, icon = Icon.PageText).apply { onTap { host.screens.push(LicensesPage()) } })
        box.row(WideKey(context, w.PRIVACY, icon = Icon.Private).apply { onTap { host.screens.push(PrivacyPage()) } })
        box.row(WideKey(context, w.REPORT_PROBLEM, icon = Icon.Copy).apply { onTap { host.screens.push(ReportPage()) } })
        add(box)
        add(WideKey(context, w.CHECK_UPDATES, icon = Icon.Refresh, chevron = false).apply { onTap { check(versionName(context)) } }, Tokens.S5)
        if (said.isNotEmpty()) add(centered(Label(context, Tokens.KEY_TEXT, muted = true), said), Tokens.S3)
        out?.let { release ->
            add(WideKey(context, w.OPEN_RELEASE, icon = Icon.Web, chevron = false).apply {
                strong = true
                onTap { if (!app.platform.system.openLink(release.page)) toast(w.NO_BROWSER) }
            }, Tokens.S4)
        }
    }

    /** One request to GitHub for the newest release, made only by this tap; nothing is downloaded. */
    private fun check(current: String) {
        if (checking) return
        val w = Strings.Settings
        checking = true; said = w.CHECKING; out = null
        render()
        app.threads.background {
            val answer = try {
                val reply = HttpFetch.get(Updates.LATEST, mapOf("Accept" to "application/vnd.github+json"), CHECK_TIMEOUT_MS)
                Updates.answer(current, reply.status, reply.body)
            } catch (e: Exception) {
                Updates.Answer.Unreached
            }
            app.threads.main {
                checking = false
                out = answer as? Updates.Answer.Out
                said = when (answer) {
                    is Updates.Answer.Out -> w.updateOut(answer.version)
                    Updates.Answer.Newest -> w.NEWEST
                    Updates.Answer.Unread -> w.UPDATE_UNREAD
                    Updates.Answer.Unreached -> w.UPDATE_UNREACHED
                }
                render()
            }
        }
    }

    private fun versionName(context: Context): String = try {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: ""
    } catch (e: Exception) {
        ""
    }

    private companion object {
        const val CHECK_TIMEOUT_MS = 10_000L
    }
}

/** What's new: each release's changes, the latest first (Strings.WhatsNew). */
class WhatsNewPage : SettingsPage(Strings.Settings.WHATS_NEW) {
    override fun fill(context: Context) {
        for ((release, changes) in Strings.WhatsNew.RELEASES) {
            heading(release)
            changes.forEachIndexed { i, change ->
                add(Label(context, Tokens.KEY_TEXT).apply { text = Strings.Settings.change(change); lineHeightEm(1.4f) }, if (i == 0) 0f else Tokens.S3)
            }
        }
    }
}

/** Open-source licenses: each license text the app carries (assets/licenses), then what the app carries under which. */
class LicensesPage : SettingsPage(Strings.Settings.LICENSES) {
    override fun fill(context: Context) {
        val w = Strings.Settings
        heading(w.LICENSE_TEXTS)
        // A list that cannot be read leaves this heading empty and the rest of the page as it is.
        val files = runCatching { context.assets.list(FOLDER)?.filter { it.endsWith(".txt") }?.sorted() }.getOrNull() ?: emptyList()
        // In NAMES' order; one not named there comes after, by its file name.
        val ordered = NAMES.keys.filter { it in files } + files.filter { it !in NAMES }
        ordered.forEachIndexed { i, file ->
            val name = NAMES[file] ?: file.removeSuffix(".txt")
            add(Row(context, name).apply { onTap { host.screens.push(LicenseTextPage(name, "$FOLDER/$file")) } }, if (i > 0) Tokens.S3 else 0f)
        }
        heading(w.NOTICES)
        add(Label(context, Tokens.KEY_TEXT).apply { text = w.NOTICES_TEXT; lineHeightEm(1.45f) })
    }

    private companion object {
        const val FOLDER = "licenses"
        val NAMES = linkedMapOf(
            "lucide.txt" to "Lucide and Lucide Lab, the icons (ISC; some from Feather, MIT)",
            "OFL-Literata.txt" to "Literata (SIL Open Font License)",
            "OFL-AtkinsonHyperlegibleNext.txt" to "Atkinson Hyperlegible Next (SIL Open Font License)",
            "OFL-LibreBaskerville.txt" to "Libre Baskerville (SIL Open Font License)",
            "OFL-Merriweather.txt" to "Merriweather (SIL Open Font License)",
            "OFL-Readerly.txt" to "Readerly (SIL Open Font License)",
            "OFL-Lexend.txt" to "Lexend (SIL Open Font License)",
            "Apache-2.0.txt" to "Apache License 2.0 (Kotlin, Media3 and the libraries in the notices below)",
        )
    }
}

/** One license text, whole, read from the app's files in the background. */
class LicenseTextPage(title: String, private val path: String) : SettingsPage(title) {
    private var text: String? = null

    override fun start() {
        app.threads.background {
            val read = runCatching { app.assets.open(path).use { String(it.readBytes(), Charsets.UTF_8) } }.getOrNull() ?: Strings.Settings.NOT_READ
            app.threads.main { text = read; render() }
        }
    }

    override fun fill(context: Context) {
        val words = text ?: return
        add(Label(context, Tokens.SMALL).apply {
            text = words
            setTextIsSelectable(false)
            lineHeightEm(1.4f)
            typeface = Typeface.MONOSPACE
        }, Tokens.S3)
    }
}

/** Privacy: short points, an icon each, and a line on the Support page's button. */
class PrivacyPage : SettingsPage(Strings.Settings.PRIVACY) {
    override fun fill(context: Context) {
        val w = Strings.Settings
        point(context, Icon.Screen, w.PRIVACY_STAYS, w.PRIVACY_STAYS_TEXT)
        point(context, Icon.Search, w.PRIVACY_WORDS, w.PRIVACY_WORDS_TEXT)
        point(context, Icon.Translate, w.PRIVACY_TRANSLATE, w.PRIVACY_TRANSLATE_TEXT)
        point(context, Icon.Listen, w.PRIVACY_LISTEN, w.PRIVACY_LISTEN_TEXT)
        point(context, Icon.Share, w.PRIVACY_FILES, w.PRIVACY_FILES_TEXT)
        add(Label(context, Tokens.SMALL, muted = true).apply { text = w.PRIVACY_SMALL }, Tokens.S6)
    }

    private fun point(context: Context, icon: Icon, title: String, words: String) {
        val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(FrameLayout(context).apply { addView(IconMark(context, icon, 22f)) },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = Tokens.dp(context, 2f) })
        val text = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        text.addView(Label(context, Tokens.BODY, HeadLine.TITLE_WEIGHT).apply { this.text = title; lineHeightEm(1.35f) })
        text.addView(Label(context, Tokens.KEY_TEXT, muted = true).apply { this.text = words; lineHeightEm(1.45f); breakStrategy = LineBreaker.BREAK_STRATEGY_BALANCED },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = Tokens.dp(context, 2f) })
        row.addView(text, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = Tokens.dp(context, Tokens.S5) })
        add(row, Tokens.S6)
    }
}
