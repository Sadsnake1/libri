package libri.app.kit

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import libri.app.shell.MainActivity
import libri.app.shell.Sheet

/**
 * A question with two answers, for the few things that cannot be undone: a card over the dim, the answer that goes on at
 * the right. Back or a tap outside answers no. A sheet open when it is asked comes back after the answer.
 */
class Confirm(private val context: Context, private val question: String, private val yes: String, private val no: String) {
    companion object {
        /** Words too long for a toast (gone after 3 s whatever its length), on the same card with one key; `done` when closed. */
        fun tell(context: Context, words: String, done: () -> Unit) {
            val host = context as? MainActivity ?: return done()
            host.sheets.show(AskCard(words, null, Strings.Reader.OK, host.sheets.open) { done() })
        }
    }

    /** For two answers that each do something: null by back or a tap outside, which does neither. */
    fun choose(done: (Boolean?) -> Unit) {
        val host = context as? MainActivity ?: return done(null)
        host.sheets.show(AskCard(question, no, yes, host.sheets.open, done))
    }

    fun show(done: (Boolean) -> Unit) {
        val host = context as? MainActivity ?: return done(false)
        host.sheets.show(AskCard(question, no, yes, host.sheets.open) { done(it == true) })
    }
}

/**
 * The card a question or a message stands on. When either key's words would not fit half the row, the keys stack, the
 * answer that goes on first. Closed, it puts back the sheet it replaced (`under`), then answers, once.
 */
private class AskCard(private val words: String, private val no: String?, private val yes: String, private val under: Sheet?, private val answer: (Boolean?) -> Unit) : Sheet() {
    override val card: Boolean get() = true
    private var picked: Boolean? = null

    override fun create(context: Context): View {
        val card = PageCard(context)
        card.addView(Label(context, Tokens.BODY).apply { text = words; lineHeightEm(1.35f) },
            LinearLayout.LayoutParams(Tokens.dp(context, WIDTH), ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = Tokens.dp(context, Tokens.S5) })
        fun key(label: String, said: Boolean) = WideKey(context, label, chevron = false).apply {
            onTap {
                picked = said
                host.sheets.close()
            }
        }
        val keys = listOfNotNull(no?.let { key(it, false) }, key(yes, true))
        val any = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        val half = (Tokens.dp(context, WIDTH) - Tokens.dp(context, Tokens.GAP)) / 2
        val stacked = keys.size == 2 && keys.any { it.measure(any, any); it.measuredWidth > half }
        val row = if (!stacked) equalRow(context, keys) else LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
            keys.reversed().forEachIndexed { i, k ->
                addView(k, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    if (i > 0) topMargin = Tokens.dp(context, Tokens.GAP)
                })
            }
        }
        card.addView(row, LinearLayout.LayoutParams(Tokens.dp(context, WIDTH), ViewGroup.LayoutParams.WRAP_CONTENT))
        return card
    }

    // By a key, its answer; by back or a tap outside, none.
    override fun onClose() {
        under?.let { host.sheets.show(it) }
        answer(picked)
    }

    private companion object {
        /** The card's words' and keys' width, in dp: the margins' card's. */
        const val WIDTH = 284f
    }
}
