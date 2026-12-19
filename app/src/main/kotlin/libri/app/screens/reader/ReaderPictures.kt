package libri.app.screens.reader

import android.graphics.Bitmap
import android.view.ViewGroup
import android.widget.FrameLayout
import libri.engine.book.BookPicture
import libri.engine.place.Place

/** A book's pictures, tapped on the page or from Contents, decoded off the main thread and shown full screen. */
internal class ReaderPictures(private val screen: ReaderScreen) {
    var viewer: PictureViewer? = null
        private set

    /** The picture of the shown page under (x, y), opened full screen; false when there is none there. */
    fun openPictureAt(x: Float, y: Float): Boolean {
        if (screen.bars.shown) return false
        val r = screen.reader ?: return false
        val (chapter, node) = screen.pages?.pictureAt(x, y) ?: return false
        showPictures(1, 0, { _, done -> r.pictureOf(chapter, node) { bytes -> decodePicture(bytes, done) } }, { "" }, null)
        return true
    }

    /** `count` pictures full screen, `start` first, each made by `load`; `goTo` goes to one's place in the book. */
    fun showPictures(count: Int, start: Int, load: (Int, (Bitmap?) -> Unit) -> Unit, caption: (Int) -> String, goTo: ((Int) -> Unit)?) {
        viewer?.close()
        screen.hideBars()
        val v = PictureViewer(screen.root.context, count, start, load, caption, goTo) { viewer = null }
        viewer = v
        screen.root.addView(v, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }

    /** Decodes off the main thread, by default at most twice the screen's size (room to zoom); `done` on the main thread. */
    private fun decodePicture(bytes: ByteArray?, done: (Bitmap?) -> Unit, width: Int = 0, height: Int = 0) {
        if (bytes == null) { done(null); return }
        val w = if (width > 0) width else minOf(4096, screen.viewW * 2)
        val h = if (height > 0) height else minOf(4096, screen.viewH * 2)
        screen.app.threads.background {
            val b = try { screen.app.pictures.decode(bytes, w, h) } catch (e: Exception) { null } catch (e: OutOfMemoryError) { null }
            screen.app.threads.main { if (!screen.closed) done(b) }
        }
    }

    fun bookPictures(done: (List<BookPicture>) -> Unit) {
        val r = screen.reader ?: return done(emptyList())
        r.pictures(done)
    }

    /** A picture of the book made at most `w` x `h` (0 for the screen's size), handed back on the main thread. */
    fun pictureBitmap(p: BookPicture, w: Int, h: Int, done: (Bitmap?) -> Unit) {
        val r = screen.reader ?: return done(null)
        r.pictureFile(p.path) { bytes -> decodePicture(bytes, done, w, h) }
    }

    fun goToPicture(p: BookPicture) {
        val r = screen.reader ?: return
        screen.jumps.noteJump()
        r.goTo(Place(p.chapter, p.node, 0))
    }
}
