package libri.app.screens.reader

import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.graphics.Typeface
import android.os.BatteryManager
import android.os.SystemClock
import libri.core.reader.BuiltInFont
import libri.core.reader.FONT_LABELS
import libri.core.reader.StatusContext
import libri.core.reader.StatusItem
import libri.core.reader.customFamily
import libri.core.reader.shownFraction
import libri.core.reader.statusItemText

/** What the status lines of a book of text say, in their color, and the face they are set in. */
internal class ReaderStatus(private val screen: ReaderScreen) {
    var statusColor = Color.GRAY

    /** The status lines' face: one read before, or null while it is read (then they are set again with it). */
    private var statusFaceOf = ""
    private var statusFaceRead: Typeface? = null
    fun statusFace(font: String): Typeface? {
        val shipped = font in FONT_LABELS && font != BuiltInFont.LITERATA && font != BuiltInFont.PHONE
        val folder = customFamily(font)
        if (!shipped && folder == null) return null
        if (statusFaceOf == font) return statusFaceRead
        statusFaceOf = font
        statusFaceRead = null
        screen.app.threads.faces {
            val face = runCatching { if (folder != null) screen.app.fonts.labelFace(folder) else screen.app.fonts.shippedFace(font) }.getOrNull()
            screen.app.threads.main {
                if (screen.closed || statusFaceOf != font || face == null) return@main
                statusFaceRead = face
                val s = screen.app.settings
                for (line in listOf(screen.status, screen.statusAbove)) line.font(s.statusFont, s.statusSize, s.statusWeight, face)
            }
        }
        return null
    }

    fun refreshStatus() {
        val s = screen.app.settings
        if (!screen.statusShown() && !screen.statusAboveShown()) return
        val p = screen.shownPage
        val chapterPages = p?.chapterPages?.takeIf { it > 0 }
        // Scrolled to a chapter's end: its last page is counted, not the one at the top of the screen.
        val index = (p?.index ?: 0) + screen.numbersToEnd
        val number = p?.number?.takeIf { it >= 0 }?.plus(screen.numbersToEnd)
        val c = StatusContext(
            chapter = p?.let { screen.titleOf(it) } ?: "",
            page = if (p != null && chapterPages != null) index + 1 else null,
            pages = chapterPages,
            fraction = p?.let { shownFraction(it.fraction, number?.plus(1), it.of.takeIf { n -> n > 0 }) } ?: 0.0,
            msChapter = if (p != null && chapterPages != null) screen.pace.pagesTime(chapterPages - index - 1) else null,
            msBook = p?.let { screen.pace.bookTime(it.fraction) },
            now = System.currentTimeMillis(),
            battery = battery(),
        )
        val items = listOf(s.statusLeft, s.statusMiddle, s.statusRight)
        screen.status.set(items.map { statusItemText(it, c) }, statusColor)
        screen.status.progress = if (s.progressBar) c.fraction.toFloat() else -1f
        val over = listOf(s.statusTopLeft, s.statusTopMiddle, s.statusTopRight)
        screen.statusAbove.set(over.map { statusItemText(it, c) }, statusColor)
        placeBookmark()
    }

    /** The page shown has a bookmark: a small one stands in a status line. */
    var bookmarked = false
        set(value) { if (field != value) { field = value; placeBookmark() } }

    /** The bookmark stands beside the percent, foot line first; with no percent, at the right of the foot or top line. */
    private fun placeBookmark() {
        val s = screen.app.settings
        val below = listOf(s.statusLeft, s.statusMiddle, s.statusRight)
        val over = listOf(s.statusTopLeft, s.statusTopMiddle, s.statusTopRight)
        val foot = screen.statusShown()
        val top = screen.statusAboveShown()
        val inFoot = below.indexOf(StatusItem.PERCENT)
        val inTop = over.indexOf(StatusItem.PERCENT)
        var footAt = -1
        var topAt = -1
        if (bookmarked) when {
            foot && inFoot >= 0 -> footAt = inFoot
            top && inTop >= 0 -> topAt = inTop
            foot -> footAt = 2
            top -> topAt = 2
        }
        screen.status.bookmarkAt = footAt
        screen.statusAbove.bookmarkAt = topAt
    }

    /** The battery's level, asked of Android at most once a minute (a system call, and every page turn asks for it). */
    private var batteryAt = 0L
    private var batteryLevel: Double? = null

    private fun battery(): Double? {
        val now = SystemClock.elapsedRealtime()
        if (batteryAt != 0L && now - batteryAt < 60_000L) return batteryLevel
        batteryAt = now
        val sticky = screen.root.context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return null
        val level = sticky.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = sticky.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
        batteryLevel = if (level >= 0 && scale > 0) level.toDouble() / scale else null
        return batteryLevel
    }
}
