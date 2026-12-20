package libri.app.shell

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable

/** The window's picture in its old look, over the window while the new look comes in under it (MainActivity.fadeLook). */
internal class LookPicture(private val shot: Bitmap) : Drawable() {
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)

    var shotAlpha = 255
        set(v) { if (field != v) { field = v; invalidateSelf() } }

    override fun draw(canvas: Canvas) {
        if (shotAlpha <= 0) return
        paint.alpha = shotAlpha
        canvas.drawBitmap(shot, 0f, 0f, paint)
    }

    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(colorFilter: ColorFilter?) {}
    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
