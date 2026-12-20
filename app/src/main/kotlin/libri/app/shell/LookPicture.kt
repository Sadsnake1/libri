package libri.app.shell

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.Drawable

/**
 * The window's picture in its old look, over the window while the new look comes in under it (MainActivity.fadeLook):
 * `bands` (the bars, an open sheet; window px, apart) fade by [bandsAlpha], the rest of it by [restAlpha].
 */
internal class LookPicture(private val shot: Bitmap, private val bands: List<Rect>) : Drawable() {
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)

    var bandsAlpha = 255
        set(v) { if (field != v) { field = v; invalidateSelf() } }
    var restAlpha = 255
        set(v) { if (field != v) { field = v; invalidateSelf() } }

    override fun draw(canvas: Canvas) {
        if (restAlpha > 0) {
            val saved = canvas.save()
            for (b in bands) canvas.clipOutRect(b)
            paint.alpha = restAlpha
            canvas.drawBitmap(shot, 0f, 0f, paint)
            canvas.restoreToCount(saved)
        }
        if (bandsAlpha > 0) for (b in bands) {
            val saved = canvas.save()
            canvas.clipRect(b)
            paint.alpha = bandsAlpha
            canvas.drawBitmap(shot, 0f, 0f, paint)
            canvas.restoreToCount(saved)
        }
    }

    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(colorFilter: ColorFilter?) {}
    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
