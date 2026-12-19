package libri.app.page

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.view.animation.DecelerateInterpolator
import libri.app.kit.Tokens
import libri.core.reader.PageMove
import kotlin.math.max
import kotlin.math.min

/* PicturePages' motion after the fingers lift: zoom about a point, fling glide, eased zoom, a find moved into view. */

internal fun PicturePages.zoomAbout(next: Float, focusX: Float, focusY: Float) {
    zoomAt(next, focusX, focusY)
    listener?.onReady(0)
}

/** The zoom set about a point of the screen, which stays where it is; nothing painted. */
internal fun PicturePages.zoomAt(next: Float, focusX: Float, focusY: Float) {
    val fx = focusX - area.left
    val fy = focusY - area.top
    val cx = offX + fx / zoom
    val cy = offY + fy / zoom
    zoom = next
    offX = cx - fx / zoom
    offY = cy - fy / zoom
    clamp()
    if (!zoomed) details.clear()
}

internal fun PicturePages.glide() {
    // Animations off: an animator would end at once after a sliver, so jump to where the fling ends.
    if (Tokens.calm) {
        scroller.abortAnimation()
        if (contentW * zoom > area.width()) offX = scroller.currX / zoom
        if (contentH * zoom > area.height()) offY = scroller.currY / zoom
        clamp()
        listener?.onReady(0)
        rest()
        return
    }
    val a = ValueAnimator.ofFloat(0f, 1f)
    a.duration = 10_000
    a.addUpdateListener {
        // Only the rest is announced as an arrival (onReady, for TalkBack); each frame before only redraws (onPicture).
        if (!scroller.computeScrollOffset()) { stopMoving(); listener?.onReady(0); rest(); return@addUpdateListener }
        val vw = contentW * zoom
        val vh = contentH * zoom
        offX = if (vw <= area.width()) offX else scroller.currX / zoom
        offY = if (vh <= area.height()) offY else scroller.currY / zoom
        clamp()
        listener?.onPicture(0)
        if (move != PageMove.TURN) updatePage()
    }
    animator = a
    a.start()
}

internal fun PicturePages.animate(ms: Long, step: (Float) -> Unit) {
    stopMoving()
    if (Tokens.calm) { step(1f); rest(); return }
    val a = ValueAnimator.ofFloat(0f, 1f)
    a.duration = ms
    a.interpolator = DecelerateInterpolator()
    a.addUpdateListener { step(it.animatedFraction) }
    a.addListener(object : AnimatorListenerAdapter() {
        override fun onAnimationEnd(animation: Animator) { if (animator === a) { animator = null; rest() } }
    })
    animator = a
    a.start()
}

internal fun PicturePages.stopMoving() {
    val a = animator ?: return
    animator = null
    a.removeAllUpdateListeners()
    a.removeAllListeners()
    a.cancel()
    scroller.forceFinished(true)
}

internal fun PicturePages.reveal(i: Int, boxes: FloatArray) {
    if (!laidOut || boxes.size < 4) return
    val box = slots.firstOrNull { it.page == i }?.box ?: return
    var l = 1f; var t = 1f; var r = 0f; var b = 0f
    for (k in 0 until boxes.size / 4) {
        l = min(l, boxes[k * 4]); t = min(t, boxes[k * 4 + 1]); r = max(r, boxes[k * 4 + 2]); b = max(b, boxes[k * 4 + 3])
    }
    val vw = area.width() / zoom
    val vh = area.height() / zoom
    val x0 = box.left + l * box.width()
    val x1 = box.left + r * box.width()
    val y0 = box.top + t * box.height()
    val y1 = box.top + b * box.height()
    if (contentW > vw && (x0 < offX || x1 > offX + vw)) offX = (x0 + x1) / 2 - vw / 2
    if (contentH > vh && (y0 < offY || y1 > offY + vh)) offY = (y0 + y1) / 2 - vh / 2
    clamp()
    plan()
    if (move != PageMove.TURN) updatePage()
}
