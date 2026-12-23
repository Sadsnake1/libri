package libri.app.shell

import android.util.Log
import libri.core.Unnamed
import java.io.File
import java.io.IOException
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * What went wrong, kept on the phone (there is no crash reporting service): when the app fails, the error and the last
 * steps are written to a small file that the reader can share by hand (About › Report a problem). It never holds a
 * book's text, a file name or a search. Installed first in App.onCreate as the default uncaught-exception handler, which
 * it then hands on to.
 */
class CrashLog(private val folder: File, private val version: String = "?") {
    private val steps = ArrayDeque<String>()
    private val file get() = File(folder, "crash.txt")

    fun install() {
        installed = this
        val before = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            try {
                val trace = StringWriter().also { error.printStackTrace(PrintWriter(it)) }.toString()
                val recent = synchronized(steps) { steps.joinToString("\n") }
                folder.mkdirs()
                file.writeText(scrub(head(System.currentTimeMillis(), version) + "Thread: ${thread.name}\n\nLast steps:\n$recent\n\n$trace"))
            } catch (_: Throwable) {
                // Nothing more can be done while the app is falling over.
            }
            before?.uncaughtException(thread, error)
        }
    }

    private fun head(at: Long, version: String) = "$WHEN${SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(at))}\nLibri: $version\n\n"

    private val clock = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)

    /**
     * Notes one step ("open epub", "player: seek") with its time; the last [KEPT] are kept in memory for the next crash
     * and for Copy report. Ordinary steps too, so the log shows what led up to a problem.
     */
    fun note(step: String) {
        if (echo) Log.d("LibriSteps", step)
        synchronized(steps) {
            steps.addLast(clock.format(Date()) + "  " + step)
            while (steps.size > KEPT) steps.removeFirst()
        }
    }

    /** In a debug build each step goes to logcat too. */
    var echo = false

    companion object {
        const val KEPT = 200
        private const val WHEN = "When: "
        @Volatile private var installed: CrashLog? = null

        /** Notes a step in the installed log, from anywhere (nothing before App.onCreate installs it). */
        fun step(step: String) { installed?.note(step) }
    }

    /** The last steps noted, oldest first, one a line. */
    fun recent(): String = scrub(synchronized(steps) { steps.joinToString("\n") })

    /** Null when Libri has not crashed. */
    fun last(): String? = file.takeIf { it.isFile }?.let { f ->
        val text = scrub(f.readText())
        // One written before the date and the version were kept: the file knows when.
        if (text.startsWith(WHEN)) text else head(f.lastModified(), "not kept") + text
    }

    /** An exception's message can carry a content:// address or a path naming the reader's books: taken out (Unnamed). */
    private fun scrub(text: String): String = Unnamed.of(text)

    /** When the last crash was written, or 0 for none. */
    fun lastAt(): Long = file.takeIf { it.isFile }?.lastModified() ?: 0L

    private val told get() = File(folder, "crash-told.txt")

    /**
     * When Libri last ended on its own (its crash file, or `exitAt` from Android's record), if the reader was not told
     * yet, else 0. Blocks: off the main thread.
     */
    fun untold(exitAt: Long): Long {
        val at = maxOf(lastAt(), exitAt)
        val before = try { told.takeIf { it.isFile }?.readText()?.trim()?.toLongOrNull() ?: 0L } catch (e: IOException) { 0L }
        return if (at > before) at else 0L
    }

    /** Notes that the end at `at` was told, so the next start says nothing of it. Blocks: off the main thread. */
    fun toldOf(at: Long) {
        try { folder.mkdirs(); told.writeText(at.toString()) } catch (_: IOException) {
            // Not noted: the line comes once more at the next start, which costs nothing but its words.
        }
    }
}
