package libri.app.kit

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.text.TextPaint
import android.text.TextUtils
import android.util.TypedValue
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.TextView
import libri.app.shell.App
import kotlin.math.ceil
import kotlin.math.max

/** The app, from any view's context. */
val Context.libri: App get() = applicationContext as App

/** Text in one of the app's type sizes, in the interface's face; `serif` for names set in the book's face. */
class Label(context: Context, size: Float = Tokens.BODY, weight: Int = 400, var muted: Boolean = false, private val serif: Boolean = false) : TextView(context) {
    init {
        typeface = if (serif) context.libri.type.serif(weight) else context.libri.type.ui(weight)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, if (Tokens.still) maxOf(size, 12f) else size)
        includeFontPadding = false
        paint()
    }

    fun tone(muted: Boolean) {
        this.muted = muted
        paint()
    }

    fun weight(weight: Int) {
        typeface = if (serif) context.libri.type.serif(weight) else context.libri.type.ui(weight)
    }

    /** Takes the palette's colors again (a theme change). */
    fun paint() {
        val p = context.libri.palette
        setTextColor(if (muted) p.muted else p.ink)
    }

    companion object {
        /** After Day turns to Night or back: every label under `view`, shown or hidden, takes the new colors. */
        fun repaintTree(view: View) {
            if (view is Label) view.paint()
            view.invalidate()
            if (view is ViewGroup) for (i in 0 until view.childCount) repaintTree(view.getChildAt(i))
        }
    }

    /** One line, cut with an ellipsis at its end. */
    fun oneLine(): Label {
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        return this
    }

    /** One line drawn a little smaller (to `least` of its size) where it would not fit, before it is cut with an ellipsis. */
    fun fitOneLine(least: Float = 0.7f): Label {
        oneLine()
        fitLeast = least
        fitSize = textSize
        return this
    }

    private var fitLeast = 0f
    private var fitSize = 0f

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        if (fitLeast > 0f && MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.UNSPECIFIED) {
            val room = MeasureSpec.getSize(widthMeasureSpec) - compoundPaddingLeft - compoundPaddingRight
            val words = text?.toString() ?: ""
            paint.textSize = fitSize
            val wide = paint.measureText(words)
            // A hair under the room: measured to its very edge, the ellipsis would still be put on.
            val want = if (wide > room && wide > 0f) fitSize * maxOf(fitLeast, room / wide * 0.96f) else fitSize
            if (want != textSize) setTextSize(TypedValue.COMPLEX_UNIT_PX, want) else paint.textSize = want
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }
}

/**
 * A raised round key with one icon; `sizeDp` is Tokens.KEY, KEY_PILL, KEY_SKIP or KEY_PLAY. `solid` paints the icon's
 * filled shape where it has one; [onRepeat] makes it a stepper's key. `said` is what TalkBack says of it: a key with only
 * an icon is never silent.
 */
open class Key(context: Context, icon: Icon, said: String, private val sizeDp: Float = Tokens.KEY, private var iconDp: Float = defaultIcon(icon, sizeDp)) :
    Part(context, if (sizeDp >= Tokens.KEY_SKIP) Tokens.LIFT_CARD_OVER - 1f else Tokens.LIFT_KEY) {
    init {
        contentDescription = said
    }

    var icon: Icon = icon
        set(value) { if (field == value) return; field = value; drawable = null; iconDp = defaultIcon(value, sizeDp); invalidate() }
    var accent: Boolean = false
        set(value) { field = value; invalidate() }
    var solid: Boolean = false
        set(value) { if (field == value) return; field = value; drawable = null; invalidate() }
    /** A gray icon, for a key that matters less (a card's close). */
    var quiet: Boolean = false
        set(value) { field = value; invalidate() }
    /** Its corners in dp, a rounded square; below 0, round (the default). */
    var cornerDp: Float = -1f
        set(value) { field = value; invalidate() }
    override val corner: Float get() = if (cornerDp >= 0f) Tokens.dpf(context, cornerDp) else super.corner
    private var drawable: Drawable? = null
    private var repeat: (() -> Unit)? = null
    private var repeated = 0
    private val ticker = object : Runnable {
        override fun run() {
            if (!isPressedNow) return
            repeated++
            repeat?.invoke()
            // 3 a second at first, faster the longer it is held, up to 12.
            postDelayed(this, max(83L, 333L - repeated * 25L))
        }
    }

    /** One step on a tap; held, steps again and again. */
    fun onRepeat(action: () -> Unit) {
        repeat = action
        isClickable = true
    }

    override fun pressStarted() {
        if (repeat == null) return
        repeated = 0
        postDelayed(ticker, Tokens.LONG_PRESS)
    }

    override fun pressEnded(tapped: Boolean) {
        if (repeat == null) return
        removeCallbacks(ticker)
        if (tapped && repeated == 0) repeat?.invoke()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val s = Tokens.dp(context, sizeDp)
        measureShape(s, s, widthMeasureSpec, heightMeasureSpec)
    }

    override fun drawContent(canvas: Canvas, p: Palette) {
        val color = when {
            !isEnabled -> p.second
            accent -> p.accent
            quiet -> p.muted
            else -> p.ink
        }
        val d = drawable ?: icon.drawable(context, color, iconDp, solid).also { drawable = it }
        d.setTint(color)
        val s = d.bounds.width()
        val left = (shape.centerX() - s / 2f).toInt()
        val top = (shape.centerY() - s / 2f).toInt()
        canvas.save()
        canvas.translate(left.toFloat(), top.toFloat())
        d.draw(canvas)
        canvas.restore()
    }

    companion object {
        /** The icon's size in a key: 22 in most, play 46 in the player's big key. */
        fun defaultIcon(icon: Icon, sizeDp: Float): Float = when {
            sizeDp >= Tokens.KEY_PLAY -> 46f
            // The sleep timer's moon and its z's: its square is wider than the moon's, so the moon stays a key's size.
            icon == Icon.SleepTimer -> 28f
            sizeDp >= Tokens.KEY_SKIP -> 30f
            // The sun's rays are thin and short: at 22 it reads smaller than the keys beside it.
            icon == Icon.Sun -> 22f * 1.15f
            else -> 22f
        }
    }
}

/** A bare icon with a full touch target and no shape of its own (the X in the search field, a card's close). */
class IconTap(context: Context, icon: Icon, said: String, private val sizeDp: Float = 20f, private val muted: Boolean = false) : Part(context, Tokens.LIFT_WELL, raisable = false) {
    init {
        contentDescription = said
    }

    var icon: Icon = icon
        set(value) { field = value; drawable = null; invalidate() }
    private var drawable: Drawable? = null
    override val paintsShape: Boolean get() = false

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val s = Tokens.dp(context, Tokens.TOUCH)
        measureShape(s, s, widthMeasureSpec, heightMeasureSpec)
    }

    override fun drawContent(canvas: Canvas, p: Palette) {
        val color = if (!isEnabled) p.second else if (muted) p.muted else p.ink
        val d = drawable ?: icon.drawable(context, color, sizeDp).also { drawable = it }
        d.setTint(color)
        val s = d.bounds.width()
        canvas.save()
        canvas.translate(shape.centerX() - s / 2f, shape.centerY() - s / 2f)
        d.draw(canvas)
        canvas.restore()
    }
}

/**
 * A raised pill with words. With `chevron` it opens something: the words at its left after an optional `icon`, a chevron
 * at its right. Without, the words sit in the middle after the icon. `strong` sets the words in the accent; [centered]
 * sets the words and the chevron together in the middle.
 */
class WideKey(context: Context, text: String, private val icon: Icon? = null, private val chevron: Boolean = true) :
    Part(context, Tokens.LIFT_KEY_WIDE) {
    var text: String = text
        set(value) { field = value; contentDescription = value; requestLayout(); invalidate() }
    var strong: Boolean = false
        set(value) { field = value; invalidate() }
    var centered: Boolean = false
        set(value) { field = value; invalidate() }
    private val words = textPaint(context, Tokens.KEY_TEXT, 500)
    private var lead: Drawable? = null
    private var arrow: Drawable? = null

    init {
        contentDescription = text
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val pad = Tokens.dpf(context, 14f)
        var w = words.measureText(text) + pad * 2
        if (icon != null) w += Tokens.dpf(context, 20f + Tokens.S3)
        if (chevron) w += Tokens.dpf(context, 18f + Tokens.S3)
        val h = Tokens.dp(context, Tokens.TOUCH)
        // Rounded up: rounded down, a key as wide as its words had them a hair too wide, and they ended in dots ("Take…").
        measureShape(max(ceil(w).toInt(), h), h, widthMeasureSpec, heightMeasureSpec)
    }

    override fun drawContent(canvas: Canvas, p: Palette) {
        val fg = if (!isEnabled) p.second else if (strong) p.accent else p.ink
        words.color = fg
        val fm = words.fontMetrics
        val base = shape.centerY() - (fm.ascent + fm.descent) / 2f
        val pad = Tokens.dpf(context, 14f)
        if (chevron && centered) {
            val s = Tokens.dpf(context, Tokens.CHEVRON_SMALL)
            val tw = words.measureText(text)
            val x = shape.centerX() - (tw + Tokens.dpf(context, 4f) + s) / 2f
            canvas.drawText(text, x, base, words)
            val a = arrow ?: Icon.ChevronRight.drawable(context, p.muted, Tokens.CHEVRON_SMALL).also { arrow = it }
            a.setTint(p.muted)
            canvas.save()
            canvas.translate(x + tw + Tokens.dpf(context, 4f), shape.centerY() - a.bounds.height() / 2f)
            a.draw(canvas)
            canvas.restore()
            return
        }
        if (chevron) {
            var x = shape.left + pad
            val s = Tokens.dp(context, 18f)
            val ax = shape.right - pad + Tokens.dpf(context, 2f) - s
            // Up to the chevron's box: the chevron itself stands well inside it.
            var room = ax - Tokens.dpf(context, Tokens.S2) - x
            val fit = keyFit(words.measureText(text), if (icon != null) Tokens.dpf(context, 20f + Tokens.S3) else 0f, room)
            if (fit.withIcon) icon?.let { ic ->
                val s = Tokens.dp(context, 20f)
                val d = lead ?: ic.drawable(context, fg, 20f).also { lead = it }
                d.setTint(fg)
                canvas.save()
                canvas.translate(x, shape.centerY() - s / 2f)
                d.draw(canvas)
                canvas.restore()
                x += s + Tokens.dpf(context, Tokens.S3)
                room -= s + Tokens.dpf(context, Tokens.S3)
            }
            val size = words.textSize
            words.textSize = size * fit.share
            val sfm = words.fontMetrics
            canvas.drawText(TextUtils.ellipsize(text, words, room, TextUtils.TruncateAt.END).toString(),
                x, shape.centerY() - (sfm.ascent + sfm.descent) / 2f, words)
            words.textSize = size
            val a = arrow ?: Icon.ChevronRight.drawable(context, p.muted, Tokens.CHEVRON).also { arrow = it }
            a.setTint(p.muted)
            canvas.save()
            canvas.translate(ax, shape.centerY() - s / 2f)
            a.draw(canvas)
            canvas.restore()
            return
        }
        // Inside the frame by the pad.
        val room = shape.width() - pad * 2
        val iconPx = if (icon != null) Tokens.dpf(context, 20f + Tokens.S3) else 0f
        val size = words.textSize
        val fit = keyFit(words.measureText(text), iconPx, room)
        words.textSize = size * fit.share
        val withIcon = fit.withIcon
        val shown = TextUtils.ellipsize(text, words, room - if (withIcon) iconPx else 0f, TextUtils.TruncateAt.END).toString()
        var x = shape.centerX() - ((if (withIcon) iconPx else 0f) + words.measureText(shown)) / 2f
        if (withIcon) icon?.let { ic ->
            val d = lead ?: ic.drawable(context, fg, 20f).also { lead = it }
            d.setTint(fg)
            canvas.save()
            canvas.translate(x, shape.centerY() - d.bounds.height() / 2f)
            d.draw(canvas)
            canvas.restore()
            x += iconPx
        }
        val sfm = words.fontMetrics
        canvas.drawText(shown, x, shape.centerY() - (sfm.ascent + sfm.descent) / 2f, words)
        words.textSize = size
    }
}

/** A switch: a wide key with a tick box (Lamp) at its left; a firmer haptic tick when it latches. */
class Switch(context: Context, text: String) : Part(context, Tokens.LIFT_KEY_WIDE) {
    var text: String = text
        set(value) { field = value; contentDescription = value; invalidate() }
    /** An icon between its lamp and its words, or none. */
    var icon: Icon? = null
        set(value) { field = value; drawn = null; requestLayout(); invalidate() }
    private var drawn: Drawable? = null
    /** It stays raised either way, its lamp saying which: pressed in, it would show an inset frame at night. */
    var on: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }
    private var change: ((Boolean) -> Unit)? = null
    private val words = textPaint(context, Tokens.KEY_TEXT, 500)
    /** Its words' own size, before they are drawn smaller to fit. */
    private val size = words.textSize
    private val box = Lamp(context)

    init {
        contentDescription = text
        onTap {
            on = !on
            performHapticFeedback(HapticFeedbackConstants.CONFIRM)
            change?.invoke(on)
        }
    }

    fun onChange(action: (Boolean) -> Unit) { change = action }

    override val role: String get() = ROLE_SWITCH

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.isCheckable = true
        info.isChecked = on
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val h = Tokens.dp(context, Tokens.TOUCH)
        val w = (words.measureText(text) + box.radius * 2 + Tokens.dpf(context, 14f + 10f + 14f) + (if (icon != null) Tokens.dpf(context, ICON + 8f) else 0f)).toInt()
        measureShape(w, h, widthMeasureSpec, heightMeasureSpec)
    }

    override fun drawContent(canvas: Canvas, p: Palette) {
        val r = box.radius
        val cx = shape.left + Tokens.dpf(context, 14f) + r
        val cy = shape.centerY()
        box.draw(canvas, p, cx, cy, on)
        words.color = if (isEnabled) p.ink else p.second
        var x = cx + r + Tokens.dpf(context, 10f)
        // Words that would not fit lose the icon first, then are drawn smaller (to SMALLEST_WORDS), then cut.
        words.textSize = size
        val room = shape.right - Tokens.dpf(context, 14f) - x
        val wide = words.measureText(text)
        val iconRoom = Tokens.dpf(context, ICON + 8f)
        val withIcon = icon != null && wide + iconRoom <= room
        val left = room - if (withIcon) iconRoom else 0f
        if (wide > left && wide > 0f) words.textSize = size * maxOf(SMALLEST_WORDS, left / wide * 0.98f)
        val shown = if (words.measureText(text) > left) TextUtils.ellipsize(text, words, left, TextUtils.TruncateAt.END).toString() else text
        if (withIcon) icon?.let { ic ->
            val s = Tokens.dp(context, ICON)
            val d = drawn ?: ic.drawable(context, words.color, ICON).also { drawn = it }
            d.setTint(words.color)
            canvas.save()
            canvas.translate(x, cy - s / 2f)
            d.draw(canvas)
            canvas.restore()
            x += s + Tokens.dpf(context, 8f)
        }
        val fm = words.fontMetrics
        canvas.drawText(shown, x, cy - (fm.ascent + fm.descent) / 2f, words)
    }

    private companion object {
        /** Its icon's size, in dp. */
        const val ICON = 18f
    }
}

/** The least share of its size a wide key's words are drawn at to fit, before they would end in dots. */
private const val SMALLEST_WORDS = 0.8f

/** How a wide key's words stand: at which share of their size, and whether its icon stands before them. */
internal class KeyFit(val share: Float, val withIcon: Boolean)

/**
 * `words` wide in `room`, after an icon `icon` wide with its gap (0: none). Too wide, they are a little smaller, then go
 * without the icon, before they end in dots: a key among others with icons keeps its own as long as it can.
 */
internal fun keyFit(words: Float, icon: Float, room: Float): KeyFit {
    // A little under the room's share: a size scaled to fit exactly can still measure a hair over it, and end in dots.
    fun share(left: Float) = if (words <= left) 1f else maxOf(SMALLEST_WORDS, left / words * 0.98f)
    val beside = share(room - icon)
    if (icon > 0f && words * beside <= room - icon) return KeyFit(beside, true)
    return KeyFit(share(room), false)
}

/** A typeface's paint at a size, for views that draw their own words. */
fun textPaint(context: Context, size: Float, weight: Int = 400, italic: Boolean = false): TextPaint =
    TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        typeface = context.libri.type.ui(weight, italic)
        // With E-ink no words under 12 sp (an e-ink panel's grays eat small type).
        textSize = Tokens.sp(context, if (Tokens.still) maxOf(size, 12f) else size)
    }

/** Plain typeface access for views that are not kit views. */
fun Context.uiFace(): Typeface = libri.type.ui()
