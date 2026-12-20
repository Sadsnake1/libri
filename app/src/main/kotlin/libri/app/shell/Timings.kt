package libri.app.shell

import android.animation.ValueAnimator
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.os.SystemClock
import android.os.Trace
import android.view.FrameMetrics
import android.view.Window
import libri.app.kit.Strings
import libri.core.util.StepAt
import libri.core.util.stepTimes

/**
 * How long Libri keeps the reader waiting: each opening's steps from the tap, the cold start's from the process's start,
 * and the frames each screen drew past their time, by the window's own frame metrics. Numbers only, never a title or a
 * word of a book; kept in memory and shown in Report a problem. Each run is a trace section too, for a system trace.
 */
object Timings {
    /** One timeline: steps marked as they come, from any thread; ended once, when it is kept. */
    class Run internal constructor(private val what: String, private val zero: Long, private val section: String) {
        /** Words to add at the line's end when it is kept (an opening's hyphenation), read then; none when null. */
        var also: (() -> String)? = null

        /** How long since it began, at `at` (the uptime clock). */
        fun since(at: Long): Long = at - zero

        private val steps = ArrayList<StepAt>(STEPS)
        private val cookie = nextCookie()
        private var ended = false

        init { Trace.beginAsyncSection(section, cookie) }

        /** `step` at `at` (the uptime clock), unless it was marked already or the run is over. */
        @Synchronized
        fun mark(step: String, at: Long = SystemClock.uptimeMillis()) {
            if (ended || marked(step)) return
            steps += StepAt(step, at)
        }

        /** Whether `step` was marked. */
        @Synchronized
        fun has(step: String): Boolean = marked(step)

        /** One of the two last steps, either first: `step` now, and the run ends with it when `other` came already. */
        fun markLast(step: String, other: String) = if (has(other)) end(step) else mark(step)

        /** The last step: the run is kept for the report and its trace section ends. */
        fun end(step: String, at: Long = SystemClock.uptimeMillis()) {
            val line = synchronized(this) {
                if (ended) return
                if (!marked(step)) steps += StepAt(step, at)
                ended = true
                Strings.Settings.timeline(what, stepTimes(zero, steps), ValueAnimator.getDurationScale()) + (also?.invoke() ?: "")
            }
            Trace.endAsyncSection(section, cookie)
            keep(line)
        }

        /** Left before its end (the book closed while it opened): nothing kept, the section closed. */
        fun drop() {
            synchronized(this) {
                if (ended) return
                ended = true
            }
            Trace.endAsyncSection(section, cookie)
        }

        private fun marked(step: String): Boolean = steps.any { it.name == step }
    }

    private var cookies = 0
    @Synchronized private fun nextCookie(): Int = ++cookies

    private val kept = ArrayDeque<String>()
    private var openings = 0

    private fun keep(line: String) {
        synchronized(kept) {
            kept.addLast(line)
            while (kept.size > KEPT) kept.removeFirst()
        }
        // In the step log too: a crash right after a slow opening says so.
        CrashLog.step(line)
    }

    /** A line of its own among the timelines (an opening's first bakes, FirstBakes). */
    fun note(line: String) = keep(line)

    /** The timelines kept, oldest first. */
    fun lines(): List<String> = synchronized(kept) { kept.toList() }

    /** The cold start, from the request for the process (as `am start -W` counts) to the first frame; null once it is over. */
    @Volatile var cold: Run? = null
        private set

    /** Called first in App.onCreate: a new process, so a cold start begins at its start. */
    fun startCold() {
        cold = Run(Strings.Settings.COLD_START, Process.getStartRequestedUptimeMillis(), "Libri cold start").also { it.mark(Strings.Settings.STEP_APP) }
    }

    /** A book's opening, from `tappedAt`; `fromFile` false for one kept open from its last reading. */
    fun opening(tappedAt: Long, fromFile: Boolean): Run {
        val first = synchronized(kept) { openings++ == 0 }
        return Run(Strings.Settings.opening(fromFile, first), tappedAt, "Libri opening")
    }

    // ---- frames past their time ----

    /** One screen's frames: all of them, and those that missed their deadline. Written on the frames thread only. */
    private class Frames {
        @Volatile var all = 0
        @Volatile var late = 0
    }

    private val frames = LinkedHashMap<String, Frames>()
    @Volatile private var current = Frames()

    /** The screen now on top: its frames are counted under its name. Main thread. */
    fun onScreen(screen: Screen) {
        val name = screen.javaClass.simpleName
        current = synchronized(frames) { frames.getOrPut(name) { Frames() } }
    }

    private val listener = Window.OnFrameMetricsAvailableListener { _, metrics, _ ->
        val c = current
        c.all++
        if (metrics.getMetric(FrameMetrics.TOTAL_DURATION) > metrics.getMetric(FrameMetrics.DEADLINE)) c.late++
        // The cold start ends when its first frame is shown: the frame's vsync and its time, on the uptime clock. A process
        // started with no window (a headset's play key waking the player) shows its first frame much later: no start, dropped.
        val start = cold
        if (start != null && metrics.getMetric(FrameMetrics.FIRST_DRAW_FRAME) == 1L) {
            cold = null
            val at = (metrics.getMetric(FrameMetrics.INTENDED_VSYNC_TIMESTAMP) + metrics.getMetric(FrameMetrics.TOTAL_DURATION)) / NANOS_IN_MS
            if (start.since(at) > COLD_MOST_MS) start.drop() else start.end(Strings.Settings.STEP_FIRST_FRAME, at)
        }
    }

    private val framesThread by lazy { HandlerThread("libri-frames").apply { start() } }

    /** Counts `window`'s frames from now on, on a thread of their own. */
    fun watch(window: Window) = window.addOnFrameMetricsAvailableListener(listener, Handler(framesThread.looper))

    /** Each screen's frames that missed their deadline, of all it drew. */
    fun frameLines(): List<String> = synchronized(frames) {
        frames.entries.filter { it.value.all > 0 }.map { (name, f) -> Strings.Settings.framesLate(name, f.late, f.all) }
    }

    private const val STEPS = 6
    private const val KEPT = 8
    private const val NANOS_IN_MS = 1_000_000L
    /** A cold start longer than this had no window to show: not a start the reader waited for. */
    private const val COLD_MOST_MS = 60_000L
}
