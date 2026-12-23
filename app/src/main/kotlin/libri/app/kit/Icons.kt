package libri.app.kit

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.Drawable
import libri.app.R

/**
 * The app's icons: Lucide's, unchanged, each a vector drawable in `res/drawable` made from the SVG in
 * `design/icons/lucide/` by `tools/lucide.py`, named here by what it does. To add one: take the SVG from Lucide by name,
 * run the script, add a line. Libri's own are drawn in `design/icons/libri`.
 */
enum class Icon(val res: Int) {
    Back(R.drawable.ic_chevron_left), Close(R.drawable.ic_x), More(R.drawable.ic_ellipsis_vertical),
    Search(R.drawable.ic_search), Plus(R.drawable.ic_plus), Minus(R.drawable.ic_minus), Check(R.drawable.ic_check),
    SortFilter(R.drawable.ic_list_filter), Settings(R.drawable.ic_settings), Grid(R.drawable.ic_layout_grid),
    /** Three lines: the shelf as a list, a book's contents, justified text. */
    Lines(R.drawable.ic_menu),
    /** "Aa" in Literata, the interface's face; Lucide's as a stand-in only. */
    Text(R.drawable.ic_a_large_small),
    /** Libri's own: a page, its lower right half dark. */
    DayNight(R.drawable.ic_libri_day_night),
    Bookmark(R.drawable.ic_bookmark), Highlighter(R.drawable.ic_highlighter), Copy(R.drawable.ic_copy),
    /** Something no longer works as it should (a fonts folder Libri can no longer read). */
    Warning(R.drawable.ic_triangle_alert),
    Share(R.drawable.ic_share_2), Web(R.drawable.ic_globe), Translate(R.drawable.ic_languages),
    Listen(R.drawable.ic_headphones),
    /** A paired audiobook's cover pill, and the menus' Pair with… */
    Link(R.drawable.ic_link),
    /** Libri's own: an open link, for Unpair. */
    Unlink(R.drawable.ic_unlink_2),
    Play(R.drawable.ic_play), Pause(R.drawable.ic_pause),
    Sleep(R.drawable.ic_moon),
    /** The player's sleep timer: Lucide's moon with three z's in its hollow, Libri's own. */
    SleepTimer(R.drawable.ic_libri_sleep),
    /** The sleep timer's key while a timer runs. */
    Hourglass(R.drawable.ic_hourglass), Speed(R.drawable.ic_gauge), Star(R.drawable.ic_star),
    /** Lucide's star-off: a review taken away. */
    Unrate(R.drawable.ic_star_off), Trash(R.drawable.ic_trash_2),
    Folder(R.drawable.ic_folder), FolderAdd(R.drawable.ic_folder_plus), FileAdd(R.drawable.ic_file_plus), Export(R.drawable.ic_file_up),
    Backup(R.drawable.ic_save), Refresh(R.drawable.ic_rotate_cw), Undo(R.drawable.ic_undo_2),
    /** The mini player's: a sentence back, and on. */
    CornerLeft(R.drawable.ic_corner_up_left), CornerRight(R.drawable.ic_corner_up_right),
    Image(R.drawable.ic_image), Calendar(R.drawable.ic_calendar), Download(R.drawable.ic_download),
    Info(R.drawable.ic_info), Done(R.drawable.ic_circle_check), Support(R.drawable.ic_coffee),
    /** Lucide's eye-closed, for About's Privacy. */
    Private(R.drawable.ic_eye_closed),
    Screen(R.drawable.ic_smartphone), Fonts(R.drawable.ic_type), Navigation(R.drawable.ic_sliders_vertical),
    Turning(R.drawable.ic_chevrons_left_right),
    ArrowUp(R.drawable.ic_arrow_up), ArrowDown(R.drawable.ic_arrow_down),
    ChevronRight(R.drawable.ic_chevron_right), ChevronDown(R.drawable.ic_chevron_down), ChevronUp(R.drawable.ic_chevron_up),
    Wheel(R.drawable.ic_chevrons_up_down), Margins(R.drawable.ic_square_dashed),
    StatusBar(R.drawable.ic_panel_bottom),
    /** Lucide Lab's list-chevrons-up-down, for Spacing. */
    Spacing(R.drawable.ic_list_chevrons_up_down),
    /** Lucide's square-text, for the reading sheet's Page and About's Licenses. */
    PageText(R.drawable.ic_square_text),
    /** Lucide's droplet, in outline, for Ink & Paper. */
    InkPaper(R.drawable.ic_droplet),
    Hyphens(R.drawable.ic_wrap_text), DropCap(R.drawable.ic_letter_text),
    /** Libri's own: the light key's sun. */
    Sun(R.drawable.ic_libri_sun);

    /** The same shape painted solid, for the four that have one. */
    val filled: Int? get() = when (this) {
        Play -> R.drawable.ic_libri_play
        Pause -> R.drawable.ic_libri_pause
        Star -> R.drawable.ic_star_filled
        Bookmark -> R.drawable.ic_bookmark_filled
        else -> null
    }

    /** A tinted copy (drawables are shared, so `mutate()`), `sizeDp` square with its bounds set; callers keep it. */
    fun drawable(context: Context, color: Int, sizeDp: Float = 24f, solid: Boolean = false): Drawable {
        val d = when (this) {
            Text -> Letters(context, "Aa")
            else -> context.getDrawable(if (solid) filled ?: res else res)!!.mutate()
        }
        d.setTint(color)
        val px = Tokens.dp(context, sizeDp)
        d.setBounds(0, 0, px, px)
        return d
    }
}

/** Words drawn as an icon in the interface's face, semi-bold, centered, as tall as an icon's shapes; tinted as an icon is. */
private class Letters(context: Context, private val text: String) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        typeface = context.libri.type.ui(600)
        fontFeatureSettings = "'lnum'"
    }
    private val capBox = Rect()

    override fun draw(canvas: Canvas) {
        val b = bounds
        // The size whose capital stands two thirds of the bounds high.
        paint.textSize = 100f
        paint.getTextBounds("A", 0, 1, capBox)
        val cap = capBox.height().coerceAtLeast(1)
        paint.textSize = 100f * (b.height() * 0.68f) / cap
        // No wider than a little past the bounds: a word fits a small dish too.
        val most = b.width() * 1.2f
        if (paint.measureText(text) > most) paint.textSize *= most / paint.measureText(text)
        val w = paint.measureText(text)
        val capH = cap * paint.textSize / 100f
        canvas.drawText(text, b.exactCenterX() - w / 2f, b.exactCenterY() + capH / 2f, paint)
    }
    override fun setTintList(tint: ColorStateList?) { paint.color = tint?.defaultColor ?: paint.color; invalidateSelf() }
    override fun setAlpha(alpha: Int) { paint.alpha = alpha }
    override fun setColorFilter(colorFilter: ColorFilter?) { paint.colorFilter = colorFilter }
    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
