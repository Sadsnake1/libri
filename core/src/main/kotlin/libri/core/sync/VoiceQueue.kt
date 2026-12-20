package libri.core.sync

/** Raised by [VoiceQueue.read] when the voice has failed three sentences in a row: it has stopped answering. */
class VoiceStopped : RuntimeException("the voice stopped answering")

/**
 * The search's voice (SyncVoice) over any engine that reads one sentence at a time: its own thread reads first any
 * sentence the search waits for, then those told [ahead], so the voice reads while the search decodes and lays.
 *
 * `speak` blocks and gives the samples: empty when there was nothing to read, null when the engine failed or timed out.
 * After three nulls in a row [read] raises [VoiceStopped], so a pairing ends in seconds and says why. A [read] of the
 * sentence being read waits for that reading rather than queuing it again.
 */
class VoiceQueue(private val speak: (String) -> ShortArray?) : SyncVoice {
    private val lock = Object()
    private val queue = ArrayDeque<String>()
    /** Read and not yet taken. */
    private val done = HashMap<String, ShortArray>()
    private var reading: String? = null
    /** The sentence a [read] waits for, if one does. */
    private var wanted: String? = null
    private var failedInARow = 0
    private var stopped = false
    private var closed = false

    /** Sentences the engine was given, and how many of them failed or gave nothing. */
    @Volatile var spoken = 0
        private set
    @Volatile var failed = 0
        private set
    @Volatile var empty = 0
        private set

    private val reader = Thread({ work() }, "libri-sync-voice").apply { isDaemon = true; start() }

    override fun read(sentence: String): ShortArray = synchronized(lock) {
        done.remove(sentence)?.let { return it }
        // Wanted now: before any read ahead. Not queued again when it is the one being read.
        if (reading != sentence) {
            queue.remove(sentence)
            queue.addFirst(sentence)
        }
        lock.notifyAll()
        wanted = sentence
        try {
            while (!closed) {
                if (stopped) throw VoiceStopped()
                done.remove(sentence)?.let { return it }
                lock.wait()
            }
        } finally {
            wanted = null
        }
        ShortArray(0)
    }

    override fun ahead(sentences: List<String>) = synchronized(lock) {
        for (s in sentences) if (s != reading && s !in done && s !in queue) queue.addLast(s)
        lock.notifyAll()
    }

    override fun notAhead() = synchronized(lock) {
        queue.retainAll { it == wanted }
        Unit
    }

    private fun work() {
        while (true) {
            val next = synchronized(lock) {
                while (queue.isEmpty() && !closed) lock.wait()
                if (closed) return
                queue.removeFirst().also { reading = it }
            }
            // Anything the engine throws, errors too, is a failed reading: nothing else on this thread would catch it.
            val made = try { speak(next) } catch (e: Throwable) { null }
            synchronized(lock) {
                reading = null
                spoken++
                if (made == null) { failed++; failedInARow++ } else { failedInARow = 0; if (made.isEmpty()) empty++ }
                if (failedInARow >= STOPPED_AFTER) stopped = true
                if (!closed) done[next] = made ?: ShortArray(0)
                lock.notifyAll()
            }
        }
    }

    /**
     * A cancel: drops the sentences waiting, and a read waiting or after gives nothing. The caller ends the sentence being
     * read; [close] still lets the queue go.
     */
    fun stop() = synchronized(lock) {
        closed = true
        queue.clear()
        lock.notifyAll()
    }

    /** Stops, forgets what was read, and waits up to `ms` for the reader's thread to end. */
    fun close(ms: Long) {
        synchronized(lock) {
            closed = true
            queue.clear()
            done.clear()
            lock.notifyAll()
        }
        reader.join(ms)
    }

    private companion object {
        const val STOPPED_AFTER = 3
    }
}
