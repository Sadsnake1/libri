package libri.app.ink

import android.graphics.Bitmap
import android.graphics.BlendMode
import android.graphics.Color
import android.graphics.ColorSpace
import android.graphics.HardwareBufferRenderer
import android.graphics.HardwareRenderer
import android.graphics.PixelFormat
import android.graphics.RenderNode
import android.hardware.HardwareBuffer
import android.media.ImageReader
import android.os.Build
import androidx.annotation.RequiresApi
import libri.engine.book.Work
import java.time.Duration
import java.util.concurrent.Executor

/** Renders a RenderNode into a picture on the graphics chip, off the main thread (HardwareBufferRenderer on API 34+, HardwareRenderer on API 33). */
internal object Baker {
    /**
     * Renders `node` on the ink thread (not the pool the page index fills) and hands the picture to `done` on the main
     * thread; nothing is drawn when `wanted` has turned false meanwhile.
     */
    fun bake(work: Work, node: RenderNode, width: Int, height: Int, wanted: () -> Boolean, done: (Bitmap?) -> Unit) {
        if (width <= 0 || height <= 0) { work.main { done(null) }; return }
        work.ink {
            if (!wanted()) { work.main { done(null) }; return@ink }
            val picture = render(node, width, height)
            work.main { done(picture) }
        }
    }

    /** Runs `job` on the ink thread, where [render] may be called. */
    fun onInkThread(work: Work, job: () -> Unit) = work.ink { job() }

    /** [draw] on the ink thread; null when it could not be made. */
    fun render(node: RenderNode, width: Int, height: Int): Bitmap? =
        if (width <= 0 || height <= 0) null else try { draw(node, width, height) } catch (e: Exception) { null }

    /**
     * A page's text drawn again at 1/`step`, on the ink thread, for the ink's "anything near" test: each pixel holds how
     * much of a `step` × `step` square the letters cover. The glyphs are drawn small rather than the picture shrunk, which
     * would skip thin strokes.
     */
    fun coverage(text: RenderNode, width: Int, height: Int, step: Int): Bitmap? {
        val w = (width + step - 1) / step
        val h = (height + step - 1) / step
        if (w <= 0 || h <= 0) return null
        val node = RenderNode("coverage").neverDarkened()
        node.setPosition(0, 0, w, h)
        val c = node.beginRecording(w, h)
        try {
            c.scale(1f / step, 1f / step)
            c.drawRenderNode(text)
        } finally {
            node.endRecording()
        }
        return render(node, w, h)
    }

    /**
     * A page's text drawn on the ink thread into a buffer kept per page size (a new buffer and renderer per page cost as
     * much as the ink). The picture is good until the next page's text is drawn.
     */
    fun renderText(node: RenderNode, width: Int, height: Int): Bitmap? {
        if (width <= 0 || height <= 0) return null
        return if (Build.VERSION.SDK_INT >= 34) Api34.renderText(node, width, height) else render(node, width, height)
    }

    /** Frees the kept text buffer on the ink thread, after what is queued there. Any thread. */
    fun dropText(work: Work) {
        if (Build.VERSION.SDK_INT >= 34) onInkThread(work) { Api34.dropText() }
    }

    /** On a background thread: draws `node` into a new buffer and waits for the graphics chip to finish it. */
    private fun draw(node: RenderNode, width: Int, height: Int): Bitmap? =
        if (Build.VERSION.SDK_INT >= 34) Api34.draw(node, width, height) else drawLegacy(node, width, height)

    /** API 29–33 GPU-accelerated offscreen rendering via HardwareRenderer + ImageReader. */
    private fun drawLegacy(node: RenderNode, width: Int, height: Int): Bitmap? {
        val root = RenderNode("bake").neverDarkened()
        root.setPosition(0, 0, width, height)
        val c = root.beginRecording(width, height)
        try {
            c.drawColor(Color.TRANSPARENT, BlendMode.CLEAR)
            c.drawRenderNode(node)
        } finally { root.endRecording() }
        val reader = ImageReader.newInstance(
            width, height, PixelFormat.RGBA_8888, 1,
            HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE or HardwareBuffer.USAGE_GPU_COLOR_OUTPUT,
        )
        val renderer = HardwareRenderer()
        try {
            renderer.setContentRoot(root)
            renderer.setSurface(reader.surface)
            val status = renderer.createRenderRequest().setWaitForPresent(true).syncAndDraw()
            if (status != HardwareRenderer.SYNC_OK && status != HardwareRenderer.SYNC_REDRAW_REQUESTED) return null
            val image = reader.acquireNextImage() ?: return null
            try {
                val drawn = image.fence.use { it.await(Duration.ofSeconds(5)) }
                if (!drawn) return null
                val buffer = image.hardwareBuffer ?: return null
                return try {
                    Bitmap.wrapHardwareBuffer(buffer, SRGB)
                } finally {
                    buffer.close()
                }
            } finally {
                image.close()
            }
        } finally {
            renderer.setSurface(null)
            renderer.destroy()
            reader.close()
            root.discardDisplayList()
        }
    }

    @RequiresApi(34)
    private object Api34 {
        private var textBuffer: HardwareBuffer? = null
        private var textRenderer: HardwareBufferRenderer? = null
        private var textW = 0
        private var textH = 0

        fun renderText(node: RenderNode, width: Int, height: Int): Bitmap? {
            return try {
                if (textBuffer == null || textW != width || textH != height) {
                    textRenderer?.close(); textBuffer?.close()
                    val b = HardwareBuffer.create(width, height, HardwareBuffer.RGBA_8888, 1, HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE or HardwareBuffer.USAGE_GPU_COLOR_OUTPUT)
                    textBuffer = b
                    textRenderer = HardwareBufferRenderer(b)
                    textW = width; textH = height
                }
                drawWith(textRenderer!!, textBuffer!!, node, width, height)
            } catch (e: Exception) { null }
        }

        fun dropText() {
            textRenderer?.close(); textBuffer?.close()
            textRenderer = null; textBuffer = null
            textW = 0; textH = 0
        }

        fun draw(node: RenderNode, width: Int, height: Int): Bitmap? {
            val buffer = HardwareBuffer.create(width, height, HardwareBuffer.RGBA_8888, 1, HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE or HardwareBuffer.USAGE_GPU_COLOR_OUTPUT)
            val renderer = HardwareBufferRenderer(buffer)
            try {
                return drawWith(renderer, buffer, node, width, height)
            } finally {
                renderer.close()
                buffer.close()
            }
        }

        private fun drawWith(renderer: HardwareBufferRenderer, buffer: HardwareBuffer, node: RenderNode, width: Int, height: Int): Bitmap? {
            val root = RenderNode("bake").neverDarkened()
            root.setPosition(0, 0, width, height)
            val c = root.beginRecording(width, height)
            try {
                // A buffer's pixels are not promised to be clear: some GPUs leave what they drew last in it.
                c.drawColor(Color.TRANSPARENT, BlendMode.CLEAR)
                c.drawRenderNode(node)
            } finally { root.endRecording() }
            renderer.setContentRoot(root)
            val lock = Object()
            var result: HardwareBufferRenderer.RenderResult? = null
            val here = Executor { it.run() }
            renderer.obtainRenderRequest().setColorSpace(SRGB).draw(here) { r ->
                synchronized(lock) { result = r; lock.notifyAll() }
            }
            val r = synchronized(lock) {
                val until = System.nanoTime() + WAIT_NS
                while (result == null && System.nanoTime() < until) lock.wait(50)
                result
            } ?: return null
            if (r.status != HardwareBufferRenderer.RenderResult.SUCCESS) return null
            // A fence not signaled in time: the buffer may be half drawn or blank, so no picture (the page shows clean text).
            val drawn = r.fence.use { it.await(Duration.ofSeconds(5)) }
            if (!drawn) return null
            return Bitmap.wrapHardwareBuffer(buffer, SRGB)
        }
    }

    /**
     * Whether a picture shows (next to) nothing: fewer than [SEEN] of every fourth pixel of every fourth row stand above
     * [FAINT]. Software graphics can hand back such pictures; the page then shows its text clean.
     */
    fun blank(picture: Bitmap): Boolean {
        val copy = try { picture.copy(Bitmap.Config.ARGB_8888, false) } catch (e: Throwable) { null } ?: return false
        try {
            val w = copy.width
            val row = IntArray(w)
            var seen = 0
            var y = 0
            while (y < copy.height) {
                copy.getPixels(row, 0, w, 0, y, w, 1)
                var x = 0
                while (x < w) { if (row[x] ushr 24 > FAINT && ++seen >= SEEN) return false; x += 4 }
                y += 4
            }
            return true
        } finally {
            copy.recycle()
        }
    }

    private val SRGB: ColorSpace = ColorSpace.get(ColorSpace.Named.SRGB)
    private const val WAIT_NS = 5_000_000_000L
    /** Alpha (of 255) above which a pixel counts as drawn. */
    private const val FAINT = 24
    /** How many drawn pixels, of those sampled, make a picture that shows something. */
    private const val SEEN = 4
}

/**
 * Keeps Android's forced dark theme from recoloring a node drawn off screen. From API 37 the system darkens light-themed
 * apps while the phone is dark, and a page of light text on nothing was taken for a light background (light text came
 * out dark red-brown on night pages). The window itself opts out in styles.xml (forceDarkAllowed).
 */
internal fun RenderNode.neverDarkened(): RenderNode {
    if (Build.VERSION.SDK_INT >= 37) setForceDarkAllowed(false)
    return this
}
