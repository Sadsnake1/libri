package libri.app.shell

import android.os.Handler
import android.os.Looper
import libri.engine.book.Work
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * The app's threads, and nothing else makes one: the main thread, the reading thread (the open book lives on it), a
 * background pool that leaves two cores to the screen and the reading thread, the database thread, and single threads
 * for work that must not wait behind the page index (which holds a pool thread for a whole chapter). No coroutines: a
 * task is a Runnable and a result comes back by [main]. `net` runs the dictionary's network calls; tests give their own.
 */
class Threads(private val net: ExecutorService = networkThreads()) : Work {
    /** Lazy, so tests can make Threads on a computer with no main looper. */
    private val mainThread by lazy { Handler(Looper.getMainLooper()) }
    private val readingThread = single("libri-reading", Thread.NORM_PRIORITY + 1)
    private val storeThread = single("libri-store", Thread.NORM_PRIORITY)
    private val importThread = single("libri-import", Thread.NORM_PRIORITY - 1)
    private val inkThread = single("libri-ink", Thread.NORM_PRIORITY)
    private val faceThread = single("libri-faces", Thread.NORM_PRIORITY)
    private val pictureThread = single("libri-pictures", Thread.NORM_PRIORITY)
    private val syncThread = single("libri-sync", Thread.NORM_PRIORITY)
    private val pool: ExecutorService = Executors.newFixedThreadPool(maxOf(2, Runtime.getRuntime().availableProcessors() - 2)) { task ->
        Thread(task, "libri-background").apply { priority = Thread.NORM_PRIORITY - 1 }
    }

    /** A page inked on the graphics chip (InkLayer's bakes); on the pool, pages would turn inked late while a book indexes. */
    override fun ink(task: Runnable) { inkThread.execute(task) }

    /** A font's name read in its own face; on the pool, names would wait for a whole book's indexing. */
    fun faces(task: Runnable) { faceThread.execute(task) }

    /** A book's picture decoded for its page; on the pool, a page would show its pictures a moment after its text. */
    fun pictures(task: Runnable) { pictureThread.execute(task) }

    /** A pairing or a jump, one at a time; each keeps the thread for many seconds. */
    fun sync(task: Runnable) { syncThread.execute(task) }

    /** A task that waits on the network (a word looked up), on a thread of its own. */
    fun network(task: Runnable) { net.execute(task) }

    private fun single(name: String, priority: Int): ExecutorService =
        Executors.newSingleThreadExecutor { task -> Thread(task, name).apply { this.priority = priority } }

    override fun reading(task: Runnable) { readingThread.execute(task) }
    override fun background(task: Runnable) { pool.execute(task) }

    /** Always posted, never run in place, so results arrive in the order they were sent. */
    override fun main(task: Runnable) { mainThread.post(task) }

    /** Told on the main thread when a database task failed: such a failure must not end the app. Set by App. */
    @Volatile var storeFailed: ((Exception) -> Unit)? = null

    /** The database thread: every Storage call goes through it, in order. A task that throws is told to [storeFailed]. */
    fun store(task: Runnable) {
        storeThread.execute {
            try { task.run() } catch (e: Exception) { tell(e) }
        }
    }

    /**
     * `work` on the database thread, waited for: null when it threw, or when that thread was too busy to begin it within
     * `waitMs`; it is then not done later either, so a null always means nothing was done. Never from that thread.
     */
    fun <T> stored(waitMs: Long = STORE_WAIT_MS, work: () -> T): T? {
        val got = AtomicReference<T?>(null)
        val taken = AtomicBoolean()
        val done = CountDownLatch(1)
        store { if (taken.compareAndSet(false, true)) try { got.set(work()) } finally { done.countDown() } }
        if (!done.await(waitMs, TimeUnit.MILLISECONDS) && !taken.compareAndSet(false, true)) done.await()
        return got.get()
    }

    /** `work` on the database thread, `done` on the main; when `work` throws, [storeFailed] and `failed` hear instead. */
    fun <T> load(work: () -> T, failed: (() -> Unit)? = null, done: (T) -> Unit) {
        storeThread.execute {
            val result = try { work() } catch (e: Exception) { tell(e); if (failed != null) mainThread.post(failed); return@execute }
            mainThread.post { done(result) }
        }
    }

    /** Imports, which can take minutes: as [load], on a thread of their own so the database thread stays free. */
    fun <T> importing(work: () -> T, done: (T) -> Unit) {
        importThread.execute {
            val result = try { work() } catch (e: Exception) { tell(e); return@execute }
            mainThread.post { done(result) }
        }
    }

    private fun tell(e: Exception) {
        val told = storeFailed
        mainThread.post { told?.invoke(e) }
    }

    /** Runs a task on the main thread after `ms`; the returned function cancels it. */
    fun later(ms: Long, task: Runnable): () -> Unit {
        mainThread.postDelayed(task, ms)
        return { mainThread.removeCallbacks(task) }
    }

    private companion object {
        /** How long the database thread is waited for: a folder being looked through may keep it many seconds. */
        const val STORE_WAIT_MS = 60_000L
    }
}

/** Drops stale results: each request carries [next]'s number, and its result is used only if [isCurrent]. */
class Token {
    @Volatile private var n = 0
    fun next(): Int = ++n
    fun isCurrent(value: Int): Boolean = value == n
    fun cancel() { n++ }
}

/**
 * The dictionary's network calls: threads made as asked and let go after a minute idle. A look-up blocks on the network
 * and its second fetch; on the small background pool two could fill it and wait on each other's queued fetch.
 */
private fun networkThreads(): ExecutorService = ThreadPoolExecutor(0, Int.MAX_VALUE, 60L, TimeUnit.SECONDS, SynchronousQueue()) { task ->
    Thread(task, "libri-network").apply { priority = Thread.NORM_PRIORITY - 1 }
}
