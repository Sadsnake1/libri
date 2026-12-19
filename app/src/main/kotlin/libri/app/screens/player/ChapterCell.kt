package libri.app.screens.player

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.text.TextUtils
import android.view.View
import libri.app.kit.Tokens
import libri.app.kit.libri
import libri.app.kit.textPaint

/**
 * The middle of the player's chapter line: the chapter's name over how far through and the time left ("12% · 13h 29
 * left", the share bold), each shrunk to fit across (a long name a little, then cut with dots), and both to fit the
 * height. Drawn, not laid out, so the time changing asks for no layout.
 */
internal class ChapterCell(context: Context) : View(context) {
    private var chapter = ""
    /** The line under the chapter, whole, and cut round its bold part. */
    private var line = ""
    private var before = ""
    private var strong = ""
    private var rest = ""
    private val big = textPaint(context, CHAPTER_SP, 700).apply { fontFeatureSettings = "'tnum'" }
    private val bold = textPaint(context, THROUGH_SP, 700).apply { fontFeatureSettings = "'tnum'" }
    private val words = textPaint(context, THROUGH_SP, 500).apply { fontFeatureSettings = "'tnum'" }
    private val bigSize = big.textSize
    private val smallSize = bold.textSize
    private val metrics = Paint.FontMetrics()
    private val density = resources.displayMetrics.density

    init {
        isClickable = true
        isFocusable = true
    }

    /** Whether the line under the chapter is drawn here: not while the cover shows it in its pill. */
    var drawsThrough = true
        set(value) { if (field != value) { field = value; invalidate() } }

    val throughWords: String get() = line

    fun chapter(text: String) {
        if (text == chapter) return
        chapter = text
        invalidate()
    }

    /** The line under the chapter, and the part of it set bold ("12%"). */
    fun through(line: String, strong: String) {
        val at = if (strong.isEmpty()) -1 else line.indexOf(strong)
        val bold = if (at < 0) "" else strong
        if (line == this.line && bold == this.strong) return
        this.line = line
        before = if (at < 0) "" else line.substring(0, at)
        this.strong = bold
        rest = if (at < 0) line else line.substring(at + strong.length)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val p = context.libri.palette
        val room = width - 2 * PAD * density
        if (room <= 0f) return
        big.textSize = bigSize
        var shown = chapter
        val chapterW = big.measureText(chapter)
        if (chapterW > room) {
            big.textSize = bigSize * maxOf(LEAST, room / chapterW)
            shown = TextUtils.ellipsize(chapter, big, room, TextUtils.TruncateAt.END).toString()
        }
        bold.textSize = smallSize
        words.textSize = smallSize
        var throughW = words.measureText(before) + bold.measureText(strong) + words.measureText(rest)
        if (throughW > room) {
            bold.textSize = smallSize * room / throughW
            words.textSize = bold.textSize
        }
        big.getFontMetrics(metrics)
        var bigAscent = metrics.ascent
        var bigH = if (chapter.isEmpty()) 0f else metrics.descent - metrics.ascent
        bold.getFontMetrics(metrics)
        var smallAscent = metrics.ascent
        var smallH = if (line.isEmpty() || !drawsThrough) 0f else metrics.descent - metrics.ascent
        val gap = if (bigH > 0f && smallH > 0f) GAP * density else 0f
        // Both lines shrunk alike to fit the height (the largest font sizes).
        val tall = height - 2 * AIR * density - gap
        if (bigH + smallH > tall && tall > 0f) {
            val k = tall / (bigH + smallH)
            big.textSize *= k
            bold.textSize *= k
            words.textSize = bold.textSize
            bigAscent *= k
            bigH *= k
            smallAscent *= k
            smallH *= k
            throughW = words.measureText(before) + bold.measureText(strong) + words.measureText(rest)
        }
        val top = (height - bigH - gap - smallH) / 2f
        if (bigH > 0f) {
            big.color = p.ink
            canvas.drawText(shown, (width - big.measureText(shown)) / 2f, top - bigAscent, big)
        }
        if (smallH > 0f) {
            bold.color = p.ink
            words.color = p.muted
            var x = (width - throughW.coerceAtMost(room)) / 2f
            val y = top + bigH + gap - smallAscent
            canvas.drawText(before, x, y, words)
            x += words.measureText(before)
            canvas.drawText(strong, x, y, bold)
            x += bold.measureText(strong)
            canvas.drawText(rest, x, y, words)
        }
    }

    private companion object {
        /** The two lines' sizes in sp; the room at each side, between the lines, and at least above and under them, in dp. */
        const val CHAPTER_SP = Tokens.KEY_TEXT
        /** The least a long name is drawn at, of its size, before it is cut. */
        const val LEAST = 0.85f
        const val THROUGH_SP = Tokens.SMALL
        const val PAD = 8f
        const val GAP = 3f
        const val AIR = 4f
    }
}
