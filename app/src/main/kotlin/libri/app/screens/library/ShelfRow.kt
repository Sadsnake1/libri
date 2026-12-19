package libri.app.screens.library

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.drawable.Drawable
import android.text.TextPaint
import android.text.TextUtils
import kotlin.math.floor
import kotlin.math.max
import libri.app.kit.BookRow
import libri.app.kit.Icon
import libri.app.kit.Strings
import libri.app.kit.Tokens
import libri.app.kit.libri
import libri.core.library.FINISHED
import libri.core.library.Sortable
import libri.core.library.dayWords
import libri.core.library.doneProgress
import libri.core.library.finishedMark
import libri.core.library.shelfState
import libri.core.library.sizeLabel
import libri.core.library.whenWords

/**
 * The words of a row in the shelf's list, books and audiobooks alike: the title (two lines when they fit, else one), a
 * gray line of author, kind and size, and where the reader is. The row is as tall as the cover or as the words with a
 * one-line title ([height]): a fixed height would let a two-line title run into the next row at a larger text size.
 */
class ShelfRow(private val context: Context) {
    private val density = context.resources.displayMetrics.density
    private fun dp(v: Float) = v * density
    private val title = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG)
    private val small = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply { fontFeatureSettings = "'tnum'" }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private var check: Drawable? = null

    /** Draws the row's words from `x`, `room` wide, centered in a row `height` tall; `audio` says "Listened". */
    fun draw(canvas: Canvas, x: Float, room: Float, height: Float, name: String, author: String, kind: String, bytes: Long?,
             item: Sortable, opened: Long?, added: Long, audio: Boolean, byAdded: Boolean) {
        val p = context.libri.palette
        setUp()
        title.color = p.ink
        val th = title.textSize * TITLE_LINE
        val sh = small.textSize * SMALL_LINE
        val twoFit = 2 * th + 2 * sh + dp(GAP) <= height - 2 * dp(PAD)
        val titleLines = if (twoFit) twoLines(name, title, room) else listOf(TextUtils.ellipsize(name, title, room, TextUtils.TruncateAt.END).toString())
        val blockH = titleLines.size * th + sh + dp(GAP) + sh
        var y = (height - blockH) / 2
        val tfm = title.fontMetrics
        for (l in titleLines) {
            canvas.drawText(l, x, y + (th - (tfm.descent - tfm.ascent)) / 2 - tfm.ascent, title)
            y += th
        }
        // The author, then the kind and the size: the author gives way when the line is short.
        val sfm = small.fontMetrics
        val base = { top: Float -> top + (sh - (sfm.descent - sfm.ascent)) / 2 - sfm.ascent }
        small.typeface = context.libri.type.ui(400)
        small.color = p.muted
        val meta = Strings.Common.apart(listOfNotNull(kind, bytes?.let { sizeLabel(it) }))
        val tail = if (author.isEmpty()) meta else Strings.Common.andThen(meta)
        val tailW = small.measureText(tail)
        var cx = x
        if (author.isNotEmpty()) {
            val a = TextUtils.ellipsize(author, small, (room - tailW).coerceAtLeast(dp(24f)), TextUtils.TruncateAt.END)
            canvas.drawText(a, 0, a.length, cx, base(y), small)
            cx += small.measureText(a, 0, a.length)
        }
        canvas.drawText(tail, cx, base(y), small)
        y += sh + dp(GAP)
        drawState(canvas, x, y, sh, room, item, opened, added, audio, byAdded)
    }

    /** Where the reader is, on one line `h` tall from `y`. */
    private fun drawState(canvas: Canvas, x: Float, y: Float, h: Float, room: Float, item: Sortable, opened: Long?, added: Long, audio: Boolean, byAdded: Boolean) {
        val p = context.libri.palette
        val state = shelfState(item)
        val now = System.currentTimeMillis()
        val fm = small.fontMetrics
        val base = y + h / 2 - (fm.ascent + fm.descent) / 2
        small.typeface = context.libri.type.ui(500)
        small.color = p.muted
        var cx = x
        if (state == "finished") {
            val size = dp(15f).toInt()
            val d = check ?: Icon.Check.drawable(context, p.ink, 15f).also { check = it }
            d.setTint(p.ink)
            d.setBounds(cx.toInt(), (y + (h - size) / 2).toInt(), cx.toInt() + size, (y + (h - size) / 2).toInt() + size)
            d.draw(canvas)
            cx += size + dp(6f)
            canvas.drawText(Strings.Library.rowFinished(dayWords(finishedMark(item) ?: added)), cx, base, small)
            return
        }
        if (state == "not") {
            canvas.drawText(Strings.Library.ROW_NOT_STARTED, cx, base, small)
            cx += small.measureText(Strings.Library.ROW_NOT_STARTED)
        } else {
            val progress = doneProgress(item)
            val barW = dp(BAR_W)
            val barH = dp(BAR_H)
            val mid = y + h / 2
            line.strokeWidth = dp(1f)
            line.color = p.ink
            val half = line.strokeWidth / 2
            canvas.drawRect(cx + half, mid - barH / 2 + half, cx + barW - half, mid + barH / 2 - half, line)
            fill.color = p.ink
            val done = barW * minOf(1.0, progress / FINISHED).toFloat()
            if (done > 0f) canvas.drawRect(cx, mid - barH / 2, cx + max(done, dp(2f)), mid + barH / 2, fill)
            cx += barW + dp(8f)
            // Opened shows 1% at least, as the covers' pills.
            val pct = "${max(1, floor(progress * 100).toInt())}%"
            small.typeface = context.libri.type.ui(700)
            small.color = p.ink
            canvas.drawText(pct, cx, base, small)
            cx += small.measureText(pct)
            small.typeface = context.libri.type.ui(500)
            small.color = p.muted
        }
        val words = whenWords(opened, added, audio, byAdded, now)
        val rest = TextUtils.ellipsize(Strings.Common.andThen(words), small, x + room - cx, TextUtils.TruncateAt.END)
        canvas.drawText(rest, 0, rest.length, cx, base, small)
    }

    private fun setUp() {
        title.typeface = context.libri.type.ui(BookRow.TITLE_WEIGHT)
        title.textSize = Tokens.sp(context, TITLE_SP)
        small.textSize = Tokens.sp(context, SMALL_SP)
    }

    /** A title on two lines at most, the second cut with an ellipsis. */
    private fun twoLines(text: String, paint: TextPaint, room: Float): List<String> {
        if (paint.measureText(text) <= room) return listOf(text)
        val cut = paint.breakText(text, true, room, null)
        val space = text.lastIndexOf(' ', cut).takeIf { it > 0 } ?: cut
        val first = text.substring(0, space).trimEnd()
        val second = TextUtils.ellipsize(text.substring(space).trimStart(), paint, room, TextUtils.TruncateAt.END).toString()
        return listOf(first, second)
    }

    companion object {
        private const val TITLE_SP = BookRow.TITLE
        private const val SMALL_SP = Tokens.SMALL
        private const val TITLE_LINE = 1.22f
        private const val SMALL_LINE = 1.35f
        /** Between the gray line and the state's, in dp. */
        private const val GAP = 4f
        private const val BAR_W = 56f
        private const val BAR_H = 8f
        private const val PAD = BookRow.PAD_Y

        /** A list row's height in px: the cover `coverDp` tall, or the words with a one-line title, whichever is taller. */
        fun height(context: Context, coverDp: Float): Int {
            val words = Tokens.sp(context, TITLE_SP) * TITLE_LINE + Tokens.sp(context, SMALL_SP) * SMALL_LINE * 2 + Tokens.dpf(context, GAP)
            return Math.round(max(Tokens.dpf(context, coverDp), words) + 2 * Tokens.dpf(context, PAD))
        }
    }
}
