package libri.app.platform

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Rect
import android.util.LruCache
import libri.app.shell.CrashLog
import libri.app.shell.Threads
import libri.core.reader.NightPicture
import libri.core.reader.PictureKind
import libri.core.reader.nightPicture
import libri.core.reader.pictureKind
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Decodes pictures with the phone's own decoders, straight to the size they are shown at, as hardware bitmaps where the
 * format allows, so drawing one costs no upload. `covers` is the covers folder, where core's Library writes each cover.
 * [size] and [decode] block: off the main thread.
 */
class Pictures(private val threads: Threads, private val covers: File) {
    /**
     * The picture's pixel size from its header alone; null when it is not a picture. Read by the same decoder as
     * [decode], so the two agree (an EXIF turn too).
     */
    fun size(bytes: ByteArray): IntArray? {
        var size: IntArray? = null
        try {
            // Only the header is read: the listener has the size, then stops the decode.
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { _, info, _ ->
                size = intArrayOf(info.size.width, info.size.height)
                throw HeaderRead
            }
        } catch (e: HeaderRead) {
            // the size is known
        } catch (e: Exception) {
            return null
        }
        return size
    }

    /**
     * Decodes to fit inside `width` x `height` px, keeping the shape, never larger than the picture; a side of 0 or less
     * does not limit. Null when the bytes are not a picture the phone reads, or too big to decode.
     */
    fun decode(bytes: ByteArray, width: Int, height: Int): Bitmap? =
        decode({ ImageDecoder.createSource(ByteBuffer.wrap(bytes)) }, width, height, hardware = true)

    /**
     * A picture's parts, for a zoomed-in comic or scanned PDF page: one decoder kept while the page is zoomed, as each new
     * one reads the whole picture again. Null when the region decoder does not read these bytes. Blocks.
     */
    fun region(bytes: ByteArray): Region? = try {
        Region(BitmapRegionDecoder.newInstance(bytes, 0, bytes.size))
    } catch (e: IOException) {
        null
    } catch (e: OutOfMemoryError) {
        null
    }

    /**
     * One picture's region decoder: [decode] gives a rectangle (in the picture's pixels) reduced by `sample`, moved to the
     * GPU so its first draw uploads nothing. The size is as stored: no EXIF turn is applied.
     */
    class Region(private val decoder: BitmapRegionDecoder) {
        val width: Int get() = decoder.width
        val height: Int get() = decoder.height

        @Synchronized
        fun decode(left: Int, top: Int, right: Int, bottom: Int, sample: Int): Bitmap? {
            if (decoder.isRecycled) return null
            val rect = Rect(left.coerceAtLeast(0), top.coerceAtLeast(0), right.coerceAtMost(width), bottom.coerceAtMost(height))
            if (rect.isEmpty) return null
            return try {
                val options = BitmapFactory.Options().apply { inSampleSize = sample.coerceAtLeast(1) }
                val part = decoder.decodeRegion(rect, options) ?: return null
                val shown = part.copy(Bitmap.Config.HARDWARE, false)
                if (shown != null) { part.recycle(); shown } else part
            } catch (e: IllegalArgumentException) {
                null
            } catch (e: OutOfMemoryError) {
                null
            }
        }

        @Synchronized
        fun close() = decoder.recycle()
    }

    /** The open book's pictures, decoded at the size a page shows them, by chapter and node. Main thread only. */
    private val bookPictures = object : LruCache<Long, Bitmap>(BOOK_PICTURES_BYTES) {
        override fun sizeOf(key: Long, value: Bitmap): Int = value.allocationByteCount
    }
    /** Pictures asked for and not back yet, so a page drawn twice asks once. */
    private val asked = HashSet<Long>()
    /** Changes with every book opened, so a picture of the last book arriving late is dropped. */
    private var bookRun = 0

    /** A book picture already decoded for the page being drawn, by its chapter and node; null while it is still decoding. */
    fun ready(chapter: Int, node: Int): Bitmap? = bookPictures.get(key(chapter, node))

    /** Each decoded book picture's kind by day and on a dark page. Main thread only. */
    private val kinds = HashMap<Long, String>()
    private val nightKinds = HashMap<Long, String>()

    /** A decoded book picture's kind: line art is drawn in the text color, its paper see-through (AndroidPen). */
    fun kind(chapter: Int, node: Int): String = kinds[key(chapter, node)] ?: PictureKind.PHOTO

    /** How a decoded book picture is drawn on a dark page (core NightPicture): in the ink, turned round, or dimmed. */
    fun nightKind(chapter: Int, node: Int): String = nightKinds[key(chapter, node)] ?: NightPicture.DIM

    /**
     * Asks for a book picture at `width` x `height` px: `bytes` runs on the reading thread (the engine's session lives
     * there), the decode in the background, `done` on the main thread once [ready] has it. Main thread.
     */
    fun want(chapter: Int, node: Int, width: Int, height: Int, bytes: () -> ByteArray?, done: () -> Unit) {
        val k = key(chapter, node)
        if (bookPictures.get(k) != null || !asked.add(k)) return
        val run = bookRun
        threads.reading {
            val data = try { bytes() } catch (e: Exception) { null }
            if (data == null) { threads.main { if (run == bookRun) asked.remove(k) }; return@reading }
            threads.pictures {
                val bitmap = decode(data, width, height)
                val sample = if (bitmap != null) sampleOf(data) else null
                val kind = sample?.let { pictureKind(it) } ?: PictureKind.PHOTO
                val night = sample?.let { nightPicture(it) } ?: NightPicture.DIM
                threads.main {
                    if (run != bookRun) return@main
                    asked.remove(k)
                    if (bitmap != null) { kinds[k] = kind; nightKinds[k] = night; bookPictures.put(k, bitmap); done() }
                }
            }
        }
    }

    /** Set when [trim] let the book's pictures go, until a page drawn next asks for its own again ([takeLost]). */
    private var lost = false

    /**
     * Lets go of the open book's decoded pictures, the phone short of memory or the app hidden; the page drawn next asks for
     * them again, so a page shown again after the app comes back has its pictures. Main thread.
     */
    fun trim() {
        bookPictures.evictAll()
        lost = true
    }

    /** Whether the book's pictures were let go since this was last asked: the pages then ask for theirs again. Main thread. */
    fun takeLost(): Boolean {
        if (!lost) return false
        lost = false
        return true
    }

    /** Lets go of the book's pictures (the book closed). Main thread. */
    fun forgetBook() {
        bookRun++
        asked.clear()
        bookPictures.evictAll()
        lost = false
        kinds.clear()
        nightKinds.clear()
    }

    /**
     * A small sample of a picture's pixels, rows and columns skipped rather than blended, so a thin line stays black and
     * does not turn gray; null when unreadable. Background thread.
     */
    private fun sampleOf(bytes: ByteArray): IntArray? = try {
        val sample = ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            // Every row and column read of a thin picture (a rule 8 px high): skipping some would miss its lines altogether.
            decoder.setTargetSampleSize(max(1, minOf(max(info.size.width, info.size.height) / KIND_SAMPLE, minOf(info.size.width, info.size.height) / 16)))
        }
        val pixels = IntArray(sample.width * sample.height)
        sample.getPixels(pixels, 0, sample.width, 0, 0, sample.width, sample.height)
        sample.recycle()
        pixels
    } catch (e: Exception) {
        null
    } catch (e: OutOfMemoryError) {
        null
    }

    private fun key(chapter: Int, node: Int): Long = (chapter.toLong() shl 32) or (node.toLong() and 0xFFFFFFFFL)

    /**
     * A cover from the covers folder, decoded in the background to `width` px wide (never wider than the file), handed to
     * `done` on the main thread; null when there is none. Answers arrive in any order.
     */
    fun cover(id: String, width: Int, done: (Bitmap?) -> Unit) {
        threads.background {
            val file = coverFile(id)
            val bitmap = if (file != null && file.isFile) decode({ ImageDecoder.createSource(file) }, width, 0, hardware = true) else null
            // Its foot's color, for the line of how far along drawn on it (CoverFrame.drawLine), read from a tiny copy.
            if (bitmap != null && file != null) footOf(file)?.let { tints[id] = it } else tints.remove(id)
            threads.main { done(bitmap) }
        }
    }

    /** The colors of the covers' feet, by cover id, as their pictures were last decoded. Any thread. */
    private val tints = ConcurrentHashMap<String, Int>()

    /** A cover's foot color, once its picture is decoded (cover); null before or when it has none. */
    fun coverTint(id: String): Int? = tints[id]

    /** The average color of the bottom eighth of a picture file, from a copy some 16 pixels wide. */
    private fun footOf(file: File): Int? = try {
        val small = ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val w = 16
            decoder.setTargetSize(w, max(8, info.size.height * w / max(1, info.size.width)))
        }
        val rows = max(1, small.height / 8)
        var r = 0L; var g = 0L; var b = 0L; var n = 0
        for (y in small.height - rows until small.height) for (x in 0 until small.width) {
            val c = small.getPixel(x, y)
            r += (c shr 16) and 0xFF; g += (c shr 8) and 0xFF; b += c and 0xFF; n++
        }
        small.recycle()
        if (n == 0) null else (0xFF shl 24) or ((r / n).toInt() shl 16) or ((g / n).toInt() shl 8) or (b / n).toInt()
    } catch (e: Exception) {
        null
    } catch (e: OutOfMemoryError) {
        null
    }

    /**
     * A cover in ordinary memory, at most `width` px wide, for a software canvas (the share pictures: a hardware bitmap
     * cannot be drawn there). Null when there is none. Blocks.
     */
    fun coverNow(id: String, width: Int): Bitmap? {
        val file = coverFile(id) ?: return null
        if (!file.isFile) return null
        return decode({ ImageDecoder.createSource(file) }, width, 0, hardware = false)
    }

    /**
     * A cover picture as the JPEG kept for it (at most [COVER_SIDE] px on its long side, see-through parts on white). Null
     * for bytes that are no picture. Blocks.
     */
    fun shrink(bytes: ByteArray): ByteArray? {
        var picture = decode({ ImageDecoder.createSource(ByteBuffer.wrap(bytes)) }, COVER_SIDE, COVER_SIDE, hardware = false) ?: return null
        return try {
            if (picture.hasAlpha()) picture = onWhite(picture)
            val out = ByteArrayOutputStream()
            if (picture.compress(Bitmap.CompressFormat.JPEG, COVER_QUALITY, out)) out.toByteArray() else null
        } catch (e: OutOfMemoryError) {
            null
        } finally {
            picture.recycle()
        }
    }

    /**
     * The one way pictures are decoded. A hardware bitmap the phone cannot make (a format, the GPU's memory) is tried once
     * more in ordinary memory; a picture the decoder refuses is not.
     */
    private fun decode(source: () -> ImageDecoder.Source, width: Int, height: Int, hardware: Boolean): Bitmap? {
        if (hardware) {
            try {
                return decodeWith(source(), width, height, ImageDecoder.ALLOCATOR_HARDWARE)
            } catch (e: IOException) {
                return null // not a picture (DecodeException), or the file cannot be read
            } catch (e: Exception) {
                // the hardware bitmap could not be made: once more below
            } catch (e: OutOfMemoryError) {
                // the same
            }
        }
        return try {
            decodeWith(source(), width, height, ImageDecoder.ALLOCATOR_SOFTWARE)
        } catch (e: Exception) {
            CrashLog.step("picture not decoded")
            null
        } catch (e: OutOfMemoryError) {
            CrashLog.step("picture not decoded (memory)")
            shortOfMemory.incrementAndGet()
            null
        }
    }

    private fun decodeWith(source: ImageDecoder.Source, width: Int, height: Int, allocator: Int): Bitmap =
        ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            val w = info.size.width
            val h = info.size.height
            var scale = 1.0
            if (width > 0) scale = min(scale, width.toDouble() / w)
            if (height > 0) scale = min(scale, height.toDouble() / h)
            if (scale < 1.0) decoder.setTargetSize(max(1, (w * scale).roundToInt()), max(1, (h * scale).roundToInt()))
            decoder.allocator = allocator
        }

    /** A see-through picture on white, in a new bitmap; the old one is let go. */
    private fun onWhite(picture: Bitmap): Bitmap {
        val flat = Bitmap.createBitmap(picture.width, picture.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(flat)
        canvas.drawColor(Color.WHITE)
        canvas.drawBitmap(picture, 0f, 0f, null)
        picture.recycle()
        return flat
    }

    /** `covers/<id>.jpg`; null for an id that could lead out of the folder. */
    private fun coverFile(id: String): File? {
        if (id.isEmpty() || id.startsWith(".") || '/' in id || '\\' in id) return null
        return File(covers, "$id.jpg")
    }

    /** Stops a decode once the header is read ([size]). Made once, without a stack trace. */
    private object HeaderRead : RuntimeException("header read", null, false, false)

    companion object {
        /** Pictures not made for want of memory, counted: a picture missing then is not a broken one (PicturePages). */
        @JvmField val shortOfMemory = AtomicInteger()

        /** The long side of a made cover, in pixels: sharp on the shelf's largest tiles. */
        private const val COVER_SIDE = 600
        private const val COVER_QUALITY = 85
        /** The open book's decoded pictures kept at most: a few pages' worth at screen size. */
        private const val BOOK_PICTURES_BYTES = 64 * 1024 * 1024
        /** About how many px across a picture is sampled at to tell its kind. */
        private const val KIND_SAMPLE = 128
    }
}
