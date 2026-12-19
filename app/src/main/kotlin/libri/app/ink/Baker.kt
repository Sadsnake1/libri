package libri.app.ink

import android.graphics.Bitmap
import android.graphics.BlendMode
import android.graphics.Color
import android.graphics.ColorSpace
import android.graphics.HardwareBufferRenderer
import android.graphics.HardwareRenderer
import android.graphics.PixelFormat
import android.graphics.RenderNode
import android.hardware.DataSpace
import android.hardware.HardwareBuffer
import android.media.Image
import android.media.ImageReader
import android.os.Build
import androidx.annotation.RequiresApi
import libri.engine.book.Work
import java.time.Duration
import java.util.concurrent.Executor

/**
 * Renders a RenderNode into a picture on the graphics chip, off the main thread: from Android 14 through a
 * HardwareBufferRenderer, on Android 13 through a HardwareRenderer drawing into an ImageReader.
 */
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
        return if (Build.VERSION.SDK_INT >= 34) Api34.renderText(node, width, height) else Api33.renderText(node, width, height)
    }

    /** Frees the kept text buffer on the ink thread, after what is queued there. Any thread. */
    fun dropText(work: Work) = onInkThread(work) {
        if (Build.VERSION.SDK_INT >= 34) Api34.dropText() else Api33.dropText()
    }

    /** On a background thread: draws `node` into a new buffer and waits for the graphics chip to finish it. */
    private fun draw(node: RenderNode, width: Int, height: Int): Bitmap? =
        if (Build.VERSION.SDK_INT >= 34) Api34.draw(node, width, height) else Api33.draw(node, width, height)

    /**
     * Android 13's way: a HardwareRenderer, not opaque, drawing into an ImageReader's sRGB buffers, so the pictures are
     * the same as [Api34]'s.
     */
    private object Api33 {
        private var textReader: ImageReader? = null
        private var textRenderer: HardwareRenderer? = null
        /** The image the text's picture wraps: kept until the next text is drawn, or the buffer is let go. */
        private var textImage: Image? = null
        private var textW = 0
        private var textH = 0
        /** One renderer for every [draw], each into a reader of its own. */
        private var drawRenderer: HardwareRenderer? = null

        fun renderText(node: RenderNode, width: Int, height: Int): Bitmap? = try {
            textImage?.close()
            textImage = null
            if (textReader == null || textW != width || textH != height) {
                textRenderer?.let { it.setSurface(null); it.destroy() }
                textReader?.close()
                // Let go of before the new ones are made: if making them throws (short of memory), the next page makes
                // them again rather than drawing into the closed ones for good.
                textRenderer = null
                textReader = null
                textW = 0
                textH = 0
                val reader = readerOf(width, height, 2)
                val renderer = HardwareRenderer().apply {
                    isOpaque = false
                    setSurface(reader.surface)
                }
                textReader = reader
                textRenderer = renderer
                textW = width
                textH = height
            }
            renderWith(textRenderer!!, textReader!!, node, width, height, keepImage = true)
        } catch (e: Exception) {
            null
        }

        fun dropText() {
            textImage?.close()
            textImage = null
            textRenderer?.let { it.setSurface(null); it.destroy() }
            textRenderer = null
            textReader?.close()
            textReader = null
            textW = 0
            textH = 0
            drawRenderer?.let { it.setSurface(null); it.destroy() }
            drawRenderer = null
        }

        fun draw(node: RenderNode, width: Int, height: Int): Bitmap? {
            val reader = readerOf(width, height, 1)
            val renderer = drawRenderer ?: HardwareRenderer().apply { isOpaque = false }.also { drawRenderer = it }
            try {
                renderer.setSurface(reader.surface)
                return renderWith(renderer, reader, node, width, height, keepImage = false)
            } finally {
                renderer.setSurface(null)
                renderer.clearContent()
                reader.close()
            }
        }

        /** A reader of sRGB buffers the graphics chip draws in; where the phone refuses the builder, one of the older call's. */
        private fun readerOf(width: Int, height: Int, maxImages: Int): ImageReader = try {
            ImageReader.Builder(width, height)
                .setMaxImages(maxImages)
                .setDefaultHardwareBufferFormat(HardwareBuffer.RGBA_8888)
                .setDefaultDataSpace(DataSpace.DATASPACE_SRGB)
                .setUsage(USAGE)
                .build()
        } catch (_: Throwable) {
            ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, maxImages, USAGE)
        }

        /**
         * Draws `node` with `renderer` into `reader` and waits for the picture. With `keepImage` its image is kept in
         * [textImage] (the picture lives on it); else it is closed once the picture is made.
         */
        private fun renderWith(renderer: HardwareRenderer, reader: ImageReader, node: RenderNode, width: Int, height: Int, keepImage: Boolean): Bitmap? {
            val root = rootOf(node, width, height)
            try {
                renderer.setContentRoot(root)
                var status = renderer.createRenderRequest().setVsyncTime(System.nanoTime()).setWaitForPresent(true).syncAndDraw()
                if (status != HardwareRenderer.SYNC_OK && status != HardwareRenderer.SYNC_REDRAW_REQUESTED) return null
                var image = reader.acquireLatestImage()
                // A draw that asked for another may have handed no image over: it is drawn once more.
                if (image == null && status == HardwareRenderer.SYNC_REDRAW_REQUESTED) {
                    status = renderer.createRenderRequest().setVsyncTime(System.nanoTime()).setWaitForPresent(true).syncAndDraw()
                    if (status != HardwareRenderer.SYNC_OK && status != HardwareRenderer.SYNC_REDRAW_REQUESTED) return null
                    image = reader.acquireLatestImage()
                }
                val acquired = image ?: return null
                var handed = false
                try {
                    // An empty (invalid) SyncFence means the buffer is already ready; SyncFence.await returns false on one.
                    val drawn = acquired.fence.use { !it.isValid || it.await(Duration.ofSeconds(5)) }
                    if (!drawn) return null
                    val buffer = acquired.hardwareBuffer ?: return null
                    val bitmap = try {
                        Bitmap.wrapHardwareBuffer(buffer, SRGB)
                    } finally {
                        buffer.close()
                    }
                    if (keepImage && bitmap != null) {
                        textImage = acquired
                        handed = true
                    }
                    return bitmap
                } finally {
                    if (!handed) acquired.close()
                }
            } finally {
                root.discardDisplayList()
            }
        }
    }

    /** Android 14's way and later: a HardwareBufferRenderer drawing into a HardwareBuffer. */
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
                    val b = HardwareBuffer.create(width, height, HardwareBuffer.RGBA_8888, 1, USAGE)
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
            val buffer = HardwareBuffer.create(width, height, HardwareBuffer.RGBA_8888, 1, USAGE)
            val renderer = HardwareBufferRenderer(buffer)
            try {
                return drawWith(renderer, buffer, node, width, height)
            } finally {
                renderer.close()
                buffer.close()
            }
        }

        private fun drawWith(renderer: HardwareBufferRenderer, buffer: HardwareBuffer, node: RenderNode, width: Int, height: Int): Bitmap? {
            renderer.setContentRoot(rootOf(node, width, height))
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

    /** A node that draws `node` on clear pixels, `width` by `height`. */
    private fun rootOf(node: RenderNode, width: Int, height: Int): RenderNode {
        val root = RenderNode("bake").neverDarkened()
        root.setPosition(0, 0, width, height)
        val c = root.beginRecording(width, height)
        try {
            // A buffer's pixels are not promised to be clear: some GPUs leave what they drew last in it.
            c.drawColor(Color.TRANSPARENT, BlendMode.CLEAR)
            c.drawRenderNode(node)
        } finally {
            root.endRecording()
        }
        return root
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
    private const val USAGE = HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE or HardwareBuffer.USAGE_GPU_COLOR_OUTPUT
    private const val WAIT_NS = 5_000_000_000L
    /** Alpha (of 255) above which a pixel counts as drawn. */
    private const val FAINT = 24
    /** How many drawn pixels, of those sampled, make a picture that shows something. */
    private const val SEEN = 4
}

/**
 * Keeps the phone's forced dark theme (Android's own from API 37, some makers' on earlier phones) from recoloring a node
 * drawn off screen: a page of light text on nothing can be taken for a light background (light text came out dark
 * red-brown on night pages). The window itself opts out in styles.xml (forceDarkAllowed).
 */
internal fun RenderNode.neverDarkened(): RenderNode {
    setForceDarkAllowed(false)
    return this
}
