package libri.app.screens.stats

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.RenderNode
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import libri.app.ink.Baker
import libri.app.ink.InkLayer
import libri.app.ink.InkParams
import libri.app.ink.PaperPainter
import libri.app.ink.PaperParams
import libri.app.kit.WideKey
import libri.app.kit.Icon
import libri.app.kit.SheetPanel
import libri.app.kit.Strings
import libri.app.kit.Surface
import libri.app.kit.Tokens
import libri.app.kit.libri
import libri.app.shell.MainActivity
import libri.app.shell.Sheet
import libri.app.shell.Token
import libri.core.reader.ReadingTheme
import libri.core.reader.themeOf

/** Selected words shared as a picture in the book's own font, paper and ink, the words as big as their number allows. */
object QuoteShare {
    /** Main thread. */
    fun open(host: MainActivity, text: String, title: String, author: String) {
        if (text.isBlank()) return
        host.sheets.show(QuoteSheet(text, title, author))
    }

    private const val FILE_NAME = "libri-quote.png"
    /** The ink's seed: its specks fall the same way each time. */
    private const val SEED = 11

    private class QuoteSheet(private val text: String, private val title: String, private val author: String) : Sheet() {
        private lateinit var preview: Preview
        private lateinit var share: WideKey
        private lateinit var prep: SharePrep
        private var shared: Bitmap? = null
        private val token = Token()
        /** The theme's paper, baked at the picture's size and kept for the sheet's life, and its ink. */
        private var paper: PaperPainter? = null
        private var ink: InkLayer? = null
        private var closed = false

        override fun create(context: Context): View {
            val app = context.libri
            prep = SharePrep(app, jpeg = false)
            val panel = SheetPanel(context, Strings.Share.TITLE, host.bottomInset())
            preview = Preview(context)
            panel.body.addView(preview, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            share = WideKey(context, Strings.Share.SHARE, icon = Icon.Share, chevron = false).also { it.strong = true }
            // Off until the picture is made.
            share.isEnabled = false
            share.onTap { send() }
            panel.body.addView(share,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = Tokens.dp(context, Tokens.S4) })
            draw(context)
            return panel
        }

        override fun onClose() {
            closed = true
            token.cancel()
            prep.cancel()
            paper?.release()
            ink?.release()
        }

        private fun draw(context: Context) {
            val app = context.libri
            val s = app.settings
            val page = themeOf(s)
            val t = page.theme
            val bg = parse(t.bg, Color.WHITE)
            val fg = parse(t.fg, Color.BLACK)
            val upright = SharePictures.readingFace(app, s.font, 400, false)
            val bold = SharePictures.readingFace(app, s.font, 600, false)
            val italic = SharePictures.readingFace(app, s.font, 400, true)
            val input = SharePictures.QuoteInput(text, title, author, bg, fg, upright, bold, italic)
            preview.contentDescription = Strings.Share.QUOTE_SHOWN
            val run = token.next()
            app.threads.background {
                val letters = try { SharePictures.drawQuote(input, lettersOnly = true) } catch (e: Exception) { null } catch (e: OutOfMemoryError) { null }
                app.threads.main {
                    if (!token.isCurrent(run)) return@main
                    if (letters == null) { host.toast(Strings.Stats.NOT_MADE); return@main }
                    compose(context, t, page.dark, letters) { picture ->
                        if (!token.isCurrent(run)) return@compose
                        if (picture == null) { host.toast(Strings.Stats.NOT_MADE); return@compose }
                        preview.show(picture)
                        shared = picture
                        share.isEnabled = true
                        prep.prepare(picture, FILE_NAME)
                    }
                }
            }
        }

        /**
         * Paper, letters inked at the reader's font size and the screen's density (so the grain is the page's), and veil,
         * drawn into one picture on the ink thread; with Clean ink, the plain letters. Main thread; `done` there.
         */
        private fun compose(context: Context, t: ReadingTheme, dark: Boolean, letters: Bitmap, done: (Bitmap?) -> Unit) {
            val app = context.libri
            val w = letters.width
            val h = letters.height
            val d = context.resources.displayMetrics.density
            val paper = paper ?: PaperPainter(app.threads).also { paper = it }
            val ink = ink ?: InkLayer(app.threads).also { ink = it }
            val bg = parse(t.bg, Color.WHITE)
            paper.set(PaperParams.of(t, dark, bg))
            val params = InkParams.of(t, dark, app.settings.fontSize, d)
            // Clean ink is the text color whole, as on the page (no opacity).
            val clean = Paint(Paint.FILTER_BITMAP_FLAG)
            paper.bake(w, h, d) {
                if (closed) return@bake
                ink.set(params, if (params != null) paper.sheet else null)
                fun finish(inked: Bitmap?) {
                    if (closed) return
                    val node = RenderNode("quote")
                    node.setPosition(0, 0, w, h)
                    val c = node.beginRecording(w, h)
                    try {
                        paper.draw(c)
                        if (inked != null) c.drawBitmap(inked, 0f, 0f, null) else c.drawBitmap(letters, 0f, 0f, clean)
                        paper.drawVeil(c)
                    } finally { node.endRecording() }
                    Baker.onInkThread(app.threads) {
                        val picture = Baker.render(node, w, h)
                        app.threads.main { done(picture) }
                    }
                }
                if (params == null) { finish(null); return@bake }
                val text = RenderNode("quote letters")
                text.setPosition(0, 0, w, h)
                val c = text.beginRecording(w, h)
                try { c.drawBitmap(letters, 0f, 0f, null) } finally { text.endRecording() }
                ink.bake(text, w, h, SEED) { inked -> finish(inked) }
            }
        }

        private fun send() {
            val picture = shared ?: return
            share.isEnabled = false
            val h = host
            prep.get(picture, FILE_NAME) { made ->
                share.isEnabled = true
                if (made == null) { h.toast(Strings.Share.NOT_SHARED); return@get }
                Sharing.send(h, made.uri, prep.type)
                if (h.sheets.open === this) h.sheets.close()
            }
        }

        private fun parse(hex: String, fallback: Int): Int = try { Color.parseColor(hex) } catch (e: Exception) { fallback }
    }

    /** The picture in the sheet, outlined because paper on paper would not show its edges. */
    private class Preview(context: Context) : View(context) {
        private var picture: Bitmap? = null
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val box = RectF()
        private val src = Rect()
        private val shadow = LoneShadow(context, Tokens.dpf(context, Tokens.LIFT_KEY))

        override fun onDetachedFromWindow() {
            super.onDetachedFromWindow()
            shadow.forget()
        }

        fun show(bitmap: Bitmap) {
            picture = bitmap
            requestLayout()
            invalidate()
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val w = MeasureSpec.getSize(widthMeasureSpec)
            val most = (resources.displayMetrics.heightPixels * 0.46f).toInt()
            val p = picture
            val h = if (p == null) Tokens.dp(context, 200f) else minOf(most, (w * p.height.toFloat() / p.width).toInt())
            setMeasuredDimension(w, h)
        }

        override fun onDraw(canvas: Canvas) {
            val p = picture ?: return
            val scale = minOf(width.toFloat() / p.width, height.toFloat() / p.height)
            val w = p.width * scale
            val h = p.height * scale
            box.set((width - w) / 2, (height - h) / 2, (width + w) / 2, (height + h) / 2)
            shadow.draw(canvas, box)
            src.set(0, 0, p.width, p.height)
            canvas.drawBitmap(p, src, box, paint)
            Surface.shared.outlineBox(canvas, box.left, box.top, box.width(), box.height(), 0f, context.libri.palette, resources.displayMetrics.density)
        }
    }
}
