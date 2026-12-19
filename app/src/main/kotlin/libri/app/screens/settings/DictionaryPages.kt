package libri.app.screens.settings

import android.content.Context
import libri.app.kit.Segments
import libri.app.kit.ShowRow
import libri.app.kit.Confirm
import libri.app.kit.Icon
import libri.app.kit.JoinedRows
import libri.app.kit.Key
import libri.app.kit.Label
import libri.app.kit.Menu
import libri.app.kit.Row
import libri.app.kit.Strings
import libri.app.kit.TickRow
import libri.app.kit.Tokens
import libri.app.platform.Translation
import libri.core.dict.BUILT_IN_LANGUAGE
import libri.core.dict.DEFINITION_LANGUAGES
import libri.core.dict.baseLanguage
import libri.core.dict.definitionSites
import libri.core.dict.languageChoices
import libri.app.screens.reader.TranslatePanel
import libri.core.dict.languageName
import libri.core.dict.tickedLanguages
import libri.core.dict.toggleLanguage
import java.util.Locale

/**
 * Two choices as one toggle bar, as every one-of-several choice is. `secondOn` is read at each tap, so it
 * stays right when the page is not drawn again after a pick.
 */
private fun twoChoices(context: Context, first: String, second: String, secondOn: () -> Boolean, pick: (second: Boolean) -> Unit): Segments =
    Segments(context, listOf(first, second)).apply {
        selected = if (secondOn()) 1 else 0
        onPick { i -> if ((i == 1) != secondOn()) pick(i == 1) }
    }

/**
 * Dictionary, the online lookup (Dexonline and Wiktionary), as one list: on or off, the language definitions are shown
 * in, the languages read as a grid of tick cells, and the sites each ticked language asks.
 */
class DictionaryPage : SettingsPage(Strings.Settings.DICTIONARY) {
    /** The languages of the library's books, for the first ticks. */
    private var libraryLanguages: List<String> = emptyList()
    private var more = false

    override fun start() {
        // Only which languages are ticked at first: a library that cannot be read ticks none, and the page still shows.
        app.threads.load({ runCatching { app.library.books().map { baseLanguage(it.language) }.filter { it.isNotEmpty() }.distinct() }.getOrDefault(emptyList()) }) {
            libraryLanguages = it
            render()
        }
    }

    override fun fill(context: Context) {
        val s = app.settings
        val w = Strings.Settings
        val ticked = tickedLanguages(s.dictLanguages, libraryLanguages, s.dictLanguage)
        val oneLanguage = s.dictLanguage != "auto"

        // Off, no selection is sent to the dictionary sites.
        heading(w.LOOK_UP)
        add(twoChoices(context, w.ON, w.OFF, { !app.settings.lookUpWords }) { off -> update(app.settings.copy(lookUpWords = !off), inPlace = true) })

        heading(w.DEFINITIONS_IN)
        add(twoChoices(context, w.BOOK_LANGUAGE, w.ONE_LANGUAGE, { app.settings.dictLanguage != "auto" }) { one ->
            update(app.settings.copy(dictLanguage = if (one) ticked.firstOrNull() ?: "en" else "auto"))
        })
        if (oneLanguage) {
            // One row in a joined box: "Language" at its left, the language and a down chevron at its right.
            val row = Row(context, w.LANGUAGE, trailing = nameOf(s.dictLanguage), chevron = false, dish = false).apply { dropdown = true }
            row.contentDescription = w.definitionsIn(nameOf(s.dictLanguage))
            row.onTap {
                val menu = Menu(context)
                for (code in ticked) menu.item(nameOf(code), checked = code == app.settings.dictLanguage) {
                    if (code != app.settings.dictLanguage) update(app.settings.copy(dictLanguage = code))
                }
                menu.show(row)
            }
            add(JoinedRows(context).apply { row(row) }, Tokens.S3)
        }

        heading(w.LANGUAGES_READ)
        // The ticked first, then the most read, a few unless the full list is shown; More last when it is cut.
        val order = MOST_READ + DEFINITION_LANGUAGES.filter { it !in MOST_READ }
        val unticked = order.filter { it !in ticked && it in DEFINITION_LANGUAGES }
        val shown = if (more) ticked + unticked else ticked + unticked.take(maxOf(0, CELLS_BEFORE_MORE - ticked.size))
        val cells = ArrayList<Row>()
        for (code in shown) {
            cells += TickRow(context, nameOf(code)).apply {
                on = code in ticked
                onTap { tick(ticked, code, code !in ticked) }
            }
        }
        val cut = shown.size < DEFINITION_LANGUAGES.size
        if (cut) {
            cells += Row(context, w.MORE, dish = false).apply {
                contentDescription = w.MORE_LANGUAGES
                onTap { more = true; render() }
            }
        }
        // Three to a row while every cell's words fit a third of the box, else two: a name is never cut or shrunk.
        val third = boxWidth(context) / 3
        val across = if (cells.all { it.oneLineWidth() <= third }) 3 else 2
        val grid = JoinedRows(context)
        for (line in cells.chunked(across)) {
            val row = grid.cells(*line.map { it to 1f }.toTypedArray())
            repeat(across - line.size) { row.gap() }
        }
        add(grid)

        heading(w.SOURCES)
        val sources = JoinedRows(context)
        for (code in ticked) {
            val name = nameOf(code)
            val sites = definitionSites(code).joinToString(", ")
            // Its sites at its right, gray, or on a second line when they and the name do not fit side by side.
            val beside = ShowRow(context, name, trailing = sites)
            sources.row(if (beside.oneLineWidth() <= boxWidth(context)) beside else ShowRow(context, name, sites))
        }
        if (ticked.isNotEmpty()) add(sources)
    }

    /**
     * The width a joined box has on this page, in px: the page's column (the screen less the window's side insets, at
     * most Tokens.WIDEST, as SettingsPage lays it) less the page's sides.
     */
    private fun boxWidth(context: Context): Float {
        val room = context.resources.displayMetrics.widthPixels - host.leftInset() - host.rightInset()
        return minOf(room, Tokens.dp(context, Tokens.WIDEST)) - 2 * Tokens.dpf(context, Tokens.SIDE)
    }

    /** A language ticked or not; unticking the one language in use moves to the first still ticked. */
    private fun tick(ticked: List<String>, code: String, on: Boolean) {
        val s = app.settings
        val next = toggleLanguage(ticked, code, on)
        val language = if (!on && s.dictLanguage == code) next.firstOrNull() ?: "en" else s.dictLanguage
        update(s.copy(dictLanguages = next, dictLanguage = if (language in next || language == "auto") language else "auto"))
    }

    private fun nameOf(code: String): String = languageName(code, "en")

    private companion object {
        /** The cells' order after the ticked ones: the languages most read first. */
        val MOST_READ = listOf("en", "fr", "de", "it", "es", "nl", "el", "pt", "ro", "ru", "pl", "sv", "fi", "cs", "uk", "tr", "zh", "ja", "ko")
        const val CELLS_BEFORE_MORE = 8
    }
}

/**
 * Translation (ML Kit, on the phone): the language selections are translated into, the languages on the phone with a
 * way to delete each, and the credit ML Kit's guidelines ask for.
 */
class TranslationPage : SettingsPage(Strings.Settings.TRANSLATION) {
    private var translation: Translation? = null
    /** The languages ML Kit translates and those on the phone, once it has said; null while it is asked. */
    private var languages: List<String>? = null
    private var downloaded: List<String>? = null
    private var failed = false

    override fun start() = ask()

    private fun ask() {
        val t = translation ?: runCatching { Translation(app) }.getOrNull().also { translation = it }
        if (t == null) { failed = true; return }
        try {
            languages = t.languages()
            t.downloaded({ list -> downloaded = list; render() }, { failed = true; render() })
        } catch (e: Exception) {
            failed = true
        }
    }

    override fun fill(context: Context) {
        val w = Strings.Settings
        val all = languages
        val onPhone = downloaded
        if (failed) {
            heading(w.TRANSLATION)
            add(Label(context, Tokens.BODY, muted = true).apply { text = w.TRANSLATION_CANNOT })
            quiet(w.TRANSLATION_CREDIT)
            return
        }
        heading(w.TRANSLATE_TO)
        if (all == null || onPhone == null) {
            add(Label(context, Tokens.BODY, muted = true).apply { text = w.LOOKING })
            return
        }
        val to = app.settings.translateTo.takeIf { it in all } ?: ""
        // One row in a joined box: "Selections into" at its left, the language (or a word to pick one) and a down chevron.
        val into = Row(context, w.SELECTIONS_INTO, trailing = if (to.isEmpty()) w.PICK_LANGUAGE else TranslatePanel.nameOf(to), chevron = false, dish = false).apply { dropdown = true }
        into.contentDescription = if (to.isEmpty()) "${w.TRANSLATE_TO}: ${w.PICK_LANGUAGE}" else w.translateTo(TranslatePanel.nameOf(to))
        into.onTap {
            val menu = Menu(context)
            for (code in languageChoices(all, Locale.getDefault().toLanguageTag(), TranslatePanel::nameOf)) {
                menu.item(TranslatePanel.nameOf(code), checked = code == to) { if (code != to) update(app.settings.copy(translateTo = code)) }
            }
            menu.show(into)
        }
        add(JoinedRows(context).apply { row(into) })

        heading(w.ON_THIS_PHONE)
        // The built-in language only shows; each downloaded one has its trash cell, which asks first.
        val phone = JoinedRows(context)
        for (code in listOf(BUILT_IN_LANGUAGE) + onPhone.filter { it != BUILT_IN_LANGUAGE }) {
            if (code == BUILT_IN_LANGUAGE) phone.row(ShowRow(context, TranslatePanel.nameOf(code), trailing = w.INSIDE_APP))
            else phone.cells(ShowRow(context, TranslatePanel.nameOf(code)) to 1f, Key(context, Icon.Trash, w.deleteNamed(TranslatePanel.nameOf(code))).also { it.quiet = true; it.onTap { remove(code) } } to 0f)
        }
        add(phone)
        quiet(w.TRANSLATION_CREDIT)
    }

    private fun remove(language: String) {
        val w = Strings.Settings
        val name = TranslatePanel.nameOf(language)
        Confirm(host, "${w.deleteLanguage(name)}\n\n${w.deleteLanguageText(name)}", w.DELETE, w.CANCEL).show { yes ->
            if (!yes) return@show
            val t = translation ?: return@show
            t.remove(language, { downloaded = null; ask(); render() }, { message -> toast(message) })
        }
    }

    override fun onDestroy() {
        translation?.close()
        translation = null
    }

}
