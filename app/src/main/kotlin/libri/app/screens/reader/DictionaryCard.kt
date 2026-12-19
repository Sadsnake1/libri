package libri.app.screens.reader

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextPaint
import android.text.method.LinkMovementMethod
import android.text.style.ClickableSpan
import android.text.style.ForegroundColorSpan
import android.text.style.LineBackgroundSpan
import android.text.style.MetricAffectingSpan
import android.text.style.LeadingMarginSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StrikethroughSpan
import android.text.style.StyleSpan
import android.text.style.SubscriptSpan
import android.text.style.SuperscriptSpan
import android.text.style.UnderlineSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import libri.app.kit.Icon
import libri.app.kit.PageCard
import libri.app.kit.ScrollBox
import libri.app.kit.libri
import libri.app.kit.lineHeightEm
import libri.app.kit.Label
import libri.app.kit.Strings
import libri.app.kit.Tokens
import libri.app.kit.WideKey
import libri.app.shared.Lookup
import libri.app.shell.Sheet
import libri.core.dict.Html
import libri.core.dict.HtmlElement
import libri.core.dict.HtmlNode
import libri.core.dict.HtmlText
import libri.core.dict.entryLinkWord
import java.util.Locale

/**
 * A dictionary entry's markup as styled text: plain text marks and lists are kept; nothing that loads, runs or leads out
 * of the app. A link to another entry ([entryLinkWord]) is tappable when `onWord` is given. Parsed with core's HTML
 * reader, as Android's Html neither numbers lists nor knows definition lists.
 */
object EntryText {
    /** `onWord` gets the word of a tapped link to another entry. */
    fun of(context: Context, markup: String, onWord: ((String) -> Unit)? = null): CharSequence = render(context, Html.parse(markup), onWord)

    /** The first part of speech and the first sense, without its examples and sub-lists; null when the entry has no text. */
    fun firstSense(context: Context, markup: String, onWord: ((String) -> Unit)? = null): Pair<String, CharSequence>? {
        val root = Html.parse(markup)
        val all = root.descendants()
        val partOfSpeech = all.firstOrNull { it.tag == "dt" }?.textContent?.trim() ?: ""
        val sense = (all.firstOrNull { it.tag == "li" && it.parent?.tag == "ol" } ?: all.firstOrNull { it.tag == "dd" } ?: root).copy()
        for (extra in sense.descendants().filter { it.tag in EXTRAS }) extra.remove()
        val text = render(context, sense, onWord)
        return if (text.isBlank()) null else partOfSpeech to text
    }

    private val EXTRAS = setOf("ul", "ol", "div", "dl")
    private val DROPPED = setOf(
        "script", "style", "iframe", "frame", "frameset", "noframes", "img", "image", "picture", "source", "video", "audio",
        "track", "object", "embed", "applet", "param", "link", "meta", "base", "form", "input", "button", "select", "option",
        "optgroup", "textarea", "template", "noscript", "noembed", "svg", "math", "canvas", "title", "head", "map", "area",
        "dialog", "portal", "slot", "xmp", "plaintext", "datalist", "output", "progress", "meter", "rt", "rp",
    )
    private val BLOCKS = setOf(
        "p", "div", "dl", "dd", "blockquote", "section", "article", "table", "thead", "tbody", "tfoot", "tr", "caption",
        "center", "h1", "h2", "h3", "h4", "h5", "h6", "pre", "figure", "figcaption", "header", "footer", "aside",
    )
    private val SPACE = Regex("[ \\t\\n\\r\\u000C]+")

    private class Out(
        val text: SpannableStringBuilder, val indent: Int, val hang: Int, val onWord: ((String) -> Unit)?,
        val muted: Int, val accent: Int, val hair: Float,
    ) {
        /** Section names written so far: every one after the first has its rule. */
        var headings = 0
    }

    private fun render(context: Context, root: HtmlElement, onWord: ((String) -> Unit)?): CharSequence {
        val d = context.resources.displayMetrics.density
        val p = context.libri.palette
        val out = Out(SpannableStringBuilder(), (18 * d).toInt(), (16 * d).toInt(), onWord, p.muted, p.accent, maxOf(1f, 0.5f * d))
        children(root, out, 0)
        // Trim the ends, and spaces before a line break.
        val t = out.text
        var i = t.length
        while (i > 0 && t[i - 1].isWhitespace()) i--
        t.delete(i, t.length)
        var j = 0
        while (j < t.length && t[j].isWhitespace()) j++
        t.delete(0, j)
        var k = t.length - 1
        while (k > 0) {
            if (t[k] == '\n' && t[k - 1] == ' ') { t.delete(k - 1, k) }
            k--
        }
        return t
    }

    private fun children(e: HtmlElement, out: Out, depth: Int) {
        for (n in e.childNodes) node(n, out, depth)
    }

    private fun node(n: HtmlNode, out: Out, depth: Int) {
        when (n) {
            is HtmlText -> text(n.data, out)
            is HtmlElement -> element(n, out, depth)
            else -> {}
        }
    }

    private fun text(data: String, out: Out) {
        val words = data.replace(SPACE, " ")
        if (words.isEmpty()) return
        val t = out.text
        // HTML white space: none at a line's start or after another space.
        val lead = t.isEmpty() || t[t.length - 1] == '\n' || t[t.length - 1] == ' '
        t.append(if (lead) words.trimStart() else words)
    }

    private fun breakLine(out: Out) {
        val t = out.text
        if (t.isNotEmpty() && t[t.length - 1] != '\n') t.append('\n')
    }

    private fun element(e: HtmlElement, out: Out, depth: Int) {
        val tag = e.tag
        if (tag in DROPPED) return
        val t = out.text
        when (tag) {
            "br" -> { t.append('\n'); return }
            "hr" -> { breakLine(out); return }
            "ol", "ul" -> {
                breakLine(out)
                // A sense's examples (a list inside its item): no bullet, muted.
                val examples = tag == "ul" && e.parent?.tag == "li"
                val start = t.length
                var number = 0
                for (child in e.childNodes) {
                    if (child is HtmlElement && child.tag == "li") {
                        number++
                        item(child, out, depth + 1, if (tag == "ol") "$number. " else if (examples) "" else "• ")
                    } else node(child, out, depth + 1)
                }
                breakLine(out)
                if (examples && t.length > start) {
                    t.setSpan(ForegroundColorSpan(out.muted), start, t.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    t.setSpan(RelativeSizeSpan(0.92f), start, t.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                return
            }
            "li" -> { item(e, out, depth + 1, "• "); return }
            "dt" -> {
                // A section's name (Noun, Origin): small spaced capitals on a line of its own, a rule above all but the first.
                breakLine(out)
                if (t.isNotEmpty()) {
                    val gap = t.length
                    t.append('\n')
                    if (out.headings > 0) t.setSpan(Rule(out.muted, out.hair), gap, t.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                out.headings++
                val start = t.length
                children(e, out, depth)
                t.replace(start, t.length, t.substring(start).uppercase(Locale.ROOT))
                t.setSpan(StyleSpan(Typeface.BOLD), start, t.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                t.setSpan(RelativeSizeSpan(0.8f), start, t.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                t.setSpan(ForegroundColorSpan(out.muted), start, t.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                t.setSpan(Spaced(0.08f), start, t.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                breakLine(out)
                return
            }
            "td", "th" -> {
                children(e, out, depth)
                if (t.isNotEmpty() && t[t.length - 1] != ' ' && t[t.length - 1] != '\n') t.append(' ')
                return
            }
        }
        if (tag in BLOCKS) {
            breakLine(out)
            children(e, out, depth)
            breakLine(out)
            return
        }
        val start = t.length
        children(e, out, depth)
        val end = t.length
        if (end <= start) return
        val span: Any? = when (tag) {
            "b", "strong" -> StyleSpan(Typeface.BOLD)
            "i", "em", "cite", "var", "dfn" -> StyleSpan(Typeface.ITALIC)
            "small" -> RelativeSizeSpan(0.85f).also {
                t.setSpan(ForegroundColorSpan(out.muted), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            "big" -> RelativeSizeSpan(1.15f)
            "s", "del", "strike" -> StrikethroughSpan()
            "u", "ins" -> UnderlineSpan()
            "sup" -> SuperscriptSpan()
            "sub" -> SubscriptSpan()
            else -> null
        }
        span?.let { t.setSpan(it, start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }
        if (tag == "a") {
            val tap = out.onWord
            val word = e.attribute("href")?.let { entryLinkWord(it) }
            if (tap != null && word != null) t.setSpan(object : ClickableSpan() {
                override fun onClick(widget: View) = tap(word)
                override fun updateDrawState(ds: TextPaint) { ds.isUnderlineText = true; ds.color = out.accent }
            }, start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        if (tag == "sup" || tag == "sub") t.setSpan(RelativeSizeSpan(0.75f), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }

    /** A thin rule halfway down the empty line it marks. */
    private class Rule(color: Int, thickness: Float) : LineBackgroundSpan {
        private val paint = Paint().apply { this.color = color; strokeWidth = thickness }
        override fun drawBackground(
            canvas: Canvas, p: Paint, left: Int, right: Int, top: Int, baseline: Int, bottom: Int,
            text: CharSequence, start: Int, end: Int, lineNumber: Int,
        ) {
            val y = (top + bottom) / 2f
            canvas.drawLine(left.toFloat(), y, right.toFloat(), y, paint)
        }
    }

    /** Letters spaced by `em`. */
    private class Spaced(private val em: Float) : MetricAffectingSpan() {
        override fun updateMeasureState(textPaint: TextPaint) { textPaint.letterSpacing = em }
        override fun updateDrawState(tp: TextPaint) { tp.letterSpacing = em }
    }

    /** A list item with a hanging indent after its number or bullet. */
    private fun item(li: HtmlElement, out: Out, depth: Int, mark: String) {
        val t = out.text
        breakLine(out)
        val start = t.length
        t.append(mark)
        if (mark.isNotEmpty() && mark[0].isDigit()) t.setSpan(ForegroundColorSpan(out.muted), start, t.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        children(li, out, depth)
        breakLine(out)
        val first = out.indent * (depth - 1)
        t.setSpan(LeadingMarginSpan.Standard(first, first + out.hang), start, t.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }
}

/**
 * A word's whole dictionary entry in a card over the page. A link to another entry opens it in the same card, with a back
 * key at the head. [Lookup] keeps its last answers, so a word just shown in the popup opens at once.
 */
class DictionarySheet(private val lookup: Lookup, private val word: String, private val language: String) : Sheet() {
    override val card: Boolean get() = true
    private var closed = false
    /** The words gone through, the one shown last. */
    private val words = ArrayList<String>()
    /** Counts the words shown, so an answer for a word left meanwhile is dropped. */
    private var shown = 0

    private lateinit var title: Label
    private lateinit var back: WideKey
    private lateinit var phonetic: Label
    private lateinit var entry: Label
    private lateinit var source: Label
    private lateinit var scroll: ScrollBox

    override fun create(context: Context): View {
        val metrics = context.resources.displayMetrics
        val width = textWidth(context)
        fun params(top: Float) = LinearLayout.LayoutParams(width, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = Tokens.dp(context, top) }
        val card = PageCard(context)
        // No room under the entry: the scroll runs to the card's foot, the room after the entry's last line.
        val foot = Tokens.dp(context, PageCard.SIDE)
        card.setPadding(foot, Tokens.dp(context, PageCard.TOP), foot, 0)
        back = WideKey(context, "", icon = Icon.Back, chevron = false).apply {
            visibility = View.GONE
            onTap { goBack() }
        }
        card.addView(back, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = Tokens.dp(context, 8f) })
        // The head: the word with its pronunciation faint under it, the dictionary's name small at the top right.
        title = Label(context, Tokens.TITLE, 600)
        phonetic = Label(context, Tokens.BODY, muted = true).apply { visibility = View.GONE }
        val wordRow = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        wordRow.addView(title, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        wordRow.addView(phonetic, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = Tokens.dp(context, 2f)
        })
        source = Label(context, Tokens.MICRO, muted = true).apply { visibility = View.GONE; maxLines = 1 }
        val head = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; isBaselineAligned = false }
        head.addView(wordRow, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        head.addView(source, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            leftMargin = Tokens.dp(context, 8f)
            topMargin = Tokens.dp(context, 4f)
            gravity = Gravity.TOP
        })
        card.addView(head, params(0f))
        entry = Label(context, Tokens.BODY).apply {
            lineHeightEm(1.4f)
            setTextIsSelectable(false)
            movementMethod = LinkMovementMethod.getInstance()
            highlightColor = 0
        }
        // The box reaches [BAR_ROOM] into the card's margin and pads its text back, so the scroll bar sits beside the text.
        val barRoom = Tokens.dp(context, BAR_ROOM)
        scroll = ScrollBox(context) { (metrics.heightPixels * TALLEST).toInt() }.apply {
            addView(entry)
            setPadding(barRoom, 0, 0, foot)
            clipToPadding = false
            scrollBarStyle = View.SCROLLBARS_OUTSIDE_OVERLAY
        }
        card.addView(scroll, LinearLayout.LayoutParams(width + barRoom, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = Tokens.dp(context, 10f)
            leftMargin = -barRoom
        })
        show(word)
        return card
    }

    private fun show(next: String) {
        val context = entry.context
        if (words.lastOrNull() != next) words.add(next)
        val at = ++shown
        title.text = next
        back.visibility = if (words.size > 1) View.VISIBLE else View.GONE
        if (words.size > 1) back.text = Strings.Dictionary.backTo(words[words.size - 2])
        phonetic.visibility = View.GONE
        source.visibility = View.GONE
        entry.tone(true)
        entry.setTextSize(TypedValue.COMPLEX_UNIT_SP, Tokens.BODY)
        entry.text = Strings.Dictionary.LOOKING_UP
        scroll.scrollTo(0, 0)
        fun showFound(found: Lookup.Result.Found) {
            phonetic.text = found.phonetic
            phonetic.visibility = if (found.phonetic.isEmpty()) View.GONE else View.VISIBLE
            entry.tone(false)
            entry.text = EntryText.of(context, found.markup) { other -> if (!closed) show(other) }
            source.text = found.source
            source.visibility = if (found.source.isEmpty()) View.GONE else View.VISIBLE
        }
        lookup.look(next, language, { result ->
            if (closed || at != shown) return@look
            when (result) {
                is Lookup.Result.Found -> showFound(result)
                is Lookup.Result.NotFound -> {
                    entry.tone(true)
                    entry.setTextSize(TypedValue.COMPLEX_UNIT_SP, Tokens.KEY_TEXT)
                    entry.lineHeightEm(1.45f)
                    entry.text = listOfNotNull(Strings.Dictionary.noDefinition(result.query), result.note).joinToString("\n")
                }
            }
        }, { better -> if (!closed && at == shown && better is Lookup.Result.Found) showFound(better) })
    }

    private fun goBack() {
        if (words.size < 2) return
        words.removeAt(words.size - 1)
        show(words.removeAt(words.size - 1))
    }

    override fun onClose() {
        closed = true
    }

    internal companion object {
        private const val BAR_ROOM = 12f // dp
        /** The most of the screen's height the entry (or a footnote, in the same card) scrolls in. */
        const val TALLEST = 0.55f

        /** The card's text width, in px: the screen less 88 dp, 400 dp at most; a footnote's card is as wide. */
        fun textWidth(context: Context): Int = minOf(context.resources.displayMetrics.widthPixels - Tokens.dp(context, 88f), Tokens.dp(context, 400f))
    }
}
