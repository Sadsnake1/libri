package libri.app.screens.reader

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import java.util.Locale
import libri.app.kit.ActionRow
import libri.app.kit.Icon
import libri.app.kit.Key
import libri.app.kit.Label
import libri.app.kit.ScrollBox
import libri.app.kit.SmallBox
import libri.app.kit.Strings
import libri.app.kit.TextAction
import libri.app.kit.Tokens
import libri.app.kit.WideKey
import libri.app.kit.lineHeightEm
import libri.app.kit.sheetLead
import libri.app.platform.Translation
import libri.app.shell.App
import libri.core.dict.DetectedLanguage
import libri.core.dict.TRANSLATE_MAX
import libri.core.dict.languageChoices
import libri.core.dict.languageName
import libri.core.dict.missingLanguages
import libri.core.dict.sourceLanguage
import libri.core.dict.translationLanguageName
import libri.core.platform.Storage

/** Where a translation is shown: the selection popup's card, which takes the views given and places itself again. */
interface CardBox {
    val cardContext: Context
    fun set(vararg parts: CardPart)
}

/**
 * One view of the card, `top` px under the one before it; `narrow` keeps it at its own width at the line's start;
 * `outdent` starts it that many px left of the card's padding (for ScrollBox.barInMargin).
 */
class CardPart(val view: View, val top: Int = 0, val narrow: Boolean = false, val outdent: Int = 0)

fun View.part(): CardPart = CardPart(this)

/**
 * Translate in the selection popup, in the definition's place. It asks what it must in the card itself: the language to
 * translate into (once, then kept), the book's language when it cannot be told, and before a language's file is
 * downloaded. "Translated by Google" is ML Kit's attribution rule.
 *
 * The language translated from is the book's own by core's rules; a selection of DETECT_FROM letters or more is asked of
 * ML Kit's language-id first. Main thread.
 */
class TranslatePanel(private val app: App, private val translation: () -> Translation, private val bookId: String, private val bookLanguage: () -> String) {
    private var run = 0
    /** A language picked for this book while the app runs, over the one told. */
    private var chosenFrom: String? = null

    fun show(text: String, where: CardBox) {
        val id = ++run
        translate(text, where, id)
    }

    /** Drops a translation under way: its answer is not shown. */
    fun cancel() {
        run++
    }

    private fun translate(text: String, where: CardBox, id: Int) {
        val c = where.cardContext
        if (text.length > TRANSLATE_MAX) {
            where.set(line(c, Strings.Translate.tooLong(TRANSLATE_MAX)).part())
            return
        }
        where.set(line(c, Strings.Translate.TRANSLATING).part())
        // Inside the try: ML Kit does not start on a phone without Google's services.
        val t = try { translation() } catch (e: Exception) { cannot(where, Strings.Translate.CANNOT_START, text, e.message ?: ""); return }
        val languages = try { t.languages() } catch (e: Exception) { cannot(where, Strings.Translate.CANNOT_START, text, e.message ?: ""); return }
        // Read afresh each time: a language's file may have been deleted in the settings since.
        t.downloaded({ downloaded ->
            if (id != run) return@downloaded
            withTarget(text, where, id, languages, downloaded)
        }) { why -> if (id == run) cannot(where, Strings.Translate.CANNOT_START, text, why) }
    }

    /** The language into: asked once, then kept in the settings. */
    private fun withTarget(text: String, where: CardBox, id: Int, languages: List<String>, downloaded: List<String>) {
        val to = app.settings.translateTo.takeIf { it in languages }
        if (to == null) {
            askLanguage(where, Strings.Translate.TO, languages) { code -> saveTo(code); show(text, where) }
            return
        }
        withSource(text, where, id, languages, downloaded, to)
    }

    /** The language from: the words' own when enough to tell, else the book's, else the one given for this book. */
    private fun withSource(text: String, where: CardBox, id: Int, languages: List<String>, downloaded: List<String>, to: String) {
        chosenFrom?.let { ready(text, where, id, downloaded, it, to); return }
        // A failed read counts as none given: the translation must go on either way.
        app.threads.load({ runCatching { app.platform.storage.get(Storage.SETTINGS, fromKey()) as? String }.getOrNull() }) { remembered ->
            if (id != run) return@load
            val decide = { detected: DetectedLanguage? ->
                val from = sourceLanguage(detected, bookLanguage(), remembered, languages)
                if (from == null) {
                    askLanguage(where, Strings.Translate.BOOK_LANGUAGE, languages) { code -> rememberFrom(code); show(text, where) }
                } else ready(text, where, id, downloaded, from, to)
            }
            if (text.length < DETECT_FROM) { decide(null); return@load }
            translation().detect(text, { language, confidence ->
                if (id == run) decide(DetectedLanguage(language, confidence.toDouble()))
            }) { if (id == run) decide(null) }
        }
    }

    private fun ready(text: String, where: CardBox, id: Int, downloaded: List<String>, from: String, to: String) {
        val c = where.cardContext
        if (from == to) {
            where.set(line(c, Strings.Translate.already(nameOf(to))).part(), TextAction(c, Strings.Translate.ANOTHER, atStart = true).apply {
                onTap { change(where, false, text) }
            }.left())
            return
        }
        val missing = missingLanguages(from, to, downloaded)
        if (missing.isEmpty()) { translateNow(text, where, id, from, to); return }
        // Already coming: waited for, not asked again.
        if (missing.all { it in downloading }) download(missing, text, where, id, from, to)
        else askDownload(where, missing) { download(missing, text, where, id, from, to) }
    }

    private fun translateNow(text: String, where: CardBox, id: Int, from: String, to: String) {
        translation().translate(text, from, to, { translated ->
            if (id == run) showResult(where, translated, from, to, text)
        }) { if (id == run) cannot(where, Strings.Translate.failed(nameOf(from), nameOf(to)), text) }
    }

    /** Each missing file downloaded in turn, then the words translated. One already downloading is waited for. */
    private fun download(missing: List<String>, text: String, where: CardBox, id: Int, from: String, to: String) {
        val language = missing.firstOrNull() ?: run {
            if (id == run) translateNow(text, where, id, from, to)
            return
        }
        if (id != run) return
        where.set(line(where.cardContext, Strings.Translate.downloading(nameOf(language))).part())
        val waiter = { ok: Boolean ->
            if (id == run) {
                if (ok) download(missing.drop(1), text, where, id, from, to)
                else cannot(where, Strings.Translate.notDownloaded(nameOf(language)), text)
            }
        }
        val waiting = downloading[language]
        if (waiting != null) { waiting += waiter; return }
        val list = mutableListOf(waiter)
        downloading[language] = list
        translation().download(language, {
            downloading.remove(language)
            for (w in list) w(true)
        }) {
            downloading.remove(language)
            for (w in list) w(false)
        }
    }

    // ---- what the card shows ----

    private fun askDownload(where: CardBox, missing: List<String>, yes: () -> Unit) {
        val c = where.cardContext
        val names = missing.joinToString(" and ") { nameOf(it) }
        val buttons = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            addView(WideKey(c, Strings.Translate.NOT_NOW, chevron = false).apply { onTap { where.set(line(c, Strings.Translate.needs(names)).part()) } })
            addView(WideKey(c, Strings.Translate.DOWNLOAD, chevron = false).also { it.strong = true }.apply { onTap(yes) },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    leftMargin = Tokens.dp(c, Tokens.S3)
                })
        }
        where.set(
            sheetLead(c, Strings.Translate.downloadQuestion(names)).part(),
            line(c, Strings.Translate.downloadSize(FILE_MB * missing.size)).spaced(c, 6f),
            buttons.spaced(c, 12f),
        )
    }

    /** A list of languages to pick one from, under a heading; the phone's language first. */
    private fun askLanguage(where: CardBox, heading: String, languages: List<String>, pick: (String) -> Unit) {
        val c = where.cardContext
        val list = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
        for (code in languageChoices(languages, Locale.getDefault().toLanguageTag(), ::nameOf)) {
            list.addView(ActionRow(c, nameOf(code), null) { pick(code) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Tokens.dp(c, 44f)))
        }
        val room = Tokens.dp(c, BAR_ROOM)
        val scroll = ScrollBox(c) { (c.resources.displayMetrics.heightPixels * 0.33f).toInt() }.apply { addView(list); barInMargin(room) }
        where.set(Label(c, Tokens.SMALL, 600).apply { text = heading }.part(), CardPart(scroll, Tokens.dp(c, 6f), outdent = room))
    }

    /** The translation, its two languages (each a key to change it), Copy, and the attribution. */
    private fun showResult(where: CardBox, translated: String, from: String, to: String, text: String) {
        val c = where.cardContext
        val words = Label(c, Tokens.BODY).apply {
            this.text = translated
            lineHeightEm(1.45f)
            textLocale = Locale.forLanguageTag(to)
        }
        val room = Tokens.dp(c, BAR_ROOM)
        val scroll = ScrollBox(c) { (c.resources.displayMetrics.heightPixels * 0.33f).toInt() }.apply { addView(words); barInMargin(room) }
        val copy = Key(c, Icon.Copy, Strings.Translate.COPY)
        copy.onTap {
            if (copyText(c, translated)) {
                copy.icon = Icon.Check
                copy.contentDescription = Strings.Marks.COPIED
            }
        }
        val foot = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(SmallBox(c, nameOf(from), weight = 600).apply {
                contentDescription = Strings.Translate.changeFrom(nameOf(from))
                onTap { change(where, true, text) }
            })
            addView(Label(c, Tokens.SMALL, muted = true).apply { this.text = "→"; importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    leftMargin = Tokens.dp(c, 6f); rightMargin = Tokens.dp(c, 6f)
                })
            addView(SmallBox(c, nameOf(to), weight = 600).apply {
                contentDescription = Strings.Translate.changeTo(nameOf(to))
                onTap { change(where, false, text) }
            })
            addView(View(c), LinearLayout.LayoutParams(0, 1, 1f))
            addView(copy, LinearLayout.LayoutParams(Tokens.dp(c, Tokens.TOUCH + 6f), Tokens.dp(c, Tokens.TOUCH + 6f)))
        }
        where.set(CardPart(scroll, outdent = room), foot.spaced(c, 8f), Label(c, Tokens.SMALL, muted = true).apply { this.text = Strings.Translate.BY_GOOGLE }.spaced(c, 6f))
    }

    /** One line saying why, the phone's own words under it, and "Open in translator" when there is an app for it. */
    private fun cannot(where: CardBox, why: String, text: String, reason: String = "") {
        val c = where.cardContext
        val parts = ArrayList<CardPart>()
        parts += line(c, why).part()
        if (reason.isNotBlank()) parts += Label(c, Tokens.SMALL, muted = true).apply { this.text = reason.trim().take(160) }.spaced(c, 4f)
        // None when ML Kit does not start (the reason said above): the line is said without the key.
        val t = try { translation() } catch (e: Exception) { null }
        if (t != null && t.hasTranslatorApp()) parts += TextAction(c, Strings.Translate.OPEN_TRANSLATOR, atStart = true).apply { onTap { t.openTranslatorApp(text) } }.left()
        where.set(*parts.toTypedArray())
    }

    /** A language changed: From is kept for this book, To in the settings. */
    private fun change(where: CardBox, fromSide: Boolean, text: String) {
        run++
        val languages = try { translation().languages() } catch (e: Exception) { return }
        askLanguage(where, if (fromSide) Strings.Translate.FROM else Strings.Translate.TO, languages) { code ->
            if (fromSide) rememberFrom(code) else saveTo(code)
            show(text, where)
        }
    }

    private fun saveTo(code: String) = app.saveSettings(app.settings.copy(translateTo = code))

    private fun rememberFrom(code: String) {
        chosenFrom = code
        val key = fromKey()
        app.threads.store { app.platform.storage.put(Storage.SETTINGS, key, code) }
    }

    private fun fromKey() = "translate-from:$bookId"

    private fun line(c: Context, words: String): Label = Label(c, Tokens.SMALL, muted = true).apply {
        text = words
        lineHeightEm(1.45f)
    }

    private fun View.spaced(c: Context, topDp: Float): CardPart = CardPart(this, Tokens.dp(c, topDp))

    /** A text action at the line's start, not stretched across the card. */
    private fun TextAction.left(): CardPart = CardPart(this, 0, narrow = true)

    companion object {
        /** Where a scroll box's bar stands beside its words, in dp. */
        const val BAR_ROOM = 10f
        /** A language's file, about this big. */
        const val FILE_MB = 30
        /** Fewer letters than this are too few for the language-id. */
        private const val DETECT_FROM = 20

        /**
         * The language files downloading now, with who waits for each, for as long as the app runs: a popup opened again
         * while one comes waits for it instead of asking again.
         */
        private val downloading = HashMap<String, MutableList<(Boolean) -> Unit>>()

        /** A language's name in English. */
        fun nameOf(code: String): String = translationLanguageName(code) { languageName(it, "en") }

        /** Puts words on the clipboard; false when the phone would not take them. */
        fun copyText(c: Context, words: String): Boolean = try {
            (c.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText(Strings.APP, words))
            true
        } catch (e: Exception) {
            false
        }
    }
}
