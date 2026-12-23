package libri.app.shell

import android.app.Application
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.res.Configuration
import android.os.StrictMode
import android.util.Log
import libri.app.audio.AndroidAudio
import libri.app.audio.AudioFacts
import libri.app.audio.Pairs
import libri.app.audio.PlaybackService
import libri.app.ink.Baker
import libri.app.ink.PaperPainter
import libri.app.kit.Palette
import libri.app.kit.Strings
import libri.app.kit.Style
import libri.app.kit.Tokens
import libri.app.kit.Type
import libri.app.platform.AndroidFiles
import libri.app.platform.AndroidSystem
import libri.app.platform.AndroidText
import libri.app.platform.Device
import libri.app.platform.Hyphens
import libri.app.platform.Pictures
import libri.app.shared.Backups
import libri.app.shared.BookReading
import libri.app.shared.FontsFolder
import libri.app.shared.StoreTimers
import libri.app.store.Made
import libri.app.store.SqlStorage
import libri.core.audio.Audiobooks
import libri.core.audio.NearPictures
import libri.core.library.BookInfo
import libri.core.library.Library
import libri.core.library.LibraryBackup
import libri.core.library.restoreIfEmpty
import libri.core.library.withBackup
import libri.core.platform.Platform
import libri.core.platform.Storage
import libri.core.reader.AppSettings
import libri.core.reader.BuiltInFont
import libri.core.reader.DEFAULT_SETTINGS
import libri.core.reader.firstSettings
import libri.core.reader.isNightHalf
import libri.core.reader.parseSettings
import libri.core.reader.settingsRecord
import libri.core.stats.Heard
import libri.core.stats.Stats
import java.io.File
import java.util.Collections

/**
 * What lives as long as the process: the phone behind its interfaces, the threads, the made-files store and the text
 * shaper. [onCreate] must stay cheap: nothing here reads a book or opens the database before the first frame.
 */
class App : Application() {
    lateinit var platform: Platform private set
    lateinit var threads: Threads private set
    lateinit var made: Made private set
    lateinit var text: AndroidText private set

    /** Where words may be hyphenated, from the phone's own patterns; shared by every book (it keeps its answers). */
    val hyphens = Hyphens()

    lateinit var type: Type private set
    lateinit var crash: CrashLog private set

    lateinit var pictures: Pictures private set

    /** The books and the audiobooks: used on the database thread. */
    lateinit var library: Library private set
    lateinit var audiobooks: Audiobooks private set
    lateinit var audioFacts: AudioFacts private set

    val sync: Pairs by lazy { Pairs(this) }

    /** The reader's own fonts folder (Settings › Fonts); its families are loaded when asked for. */
    lateinit var fonts: FontsFolder private set

    /** The copy of the library in the app's own files: written a little after changes, and as the app leaves. */
    lateinit var backup: LibraryBackup private set

    /**
     * The reading and listening history: counted from the main thread, saved on the database thread 30 s after a change
     * and at once when reading stops. Made on first use.
     */
    val stats: Stats get() = madeStats ?: synchronized(this) { madeStats ?: newStats().also { madeStats = it } }
    @Volatile private var madeStats: Stats? = null

    // The stats are written half a minute after reading or listening: the backup takes them with its next write.
    private fun newStats() = Stats(platform.storage, later = { ms, task -> threads.later(ms) { threads.store { backup.often { task() } } } })

    /**
     * Brings a library file in with the history's saving held (else this session's copy would be written over it), then
     * reads the history afresh. Database thread.
     */
    fun <T> withStatsHeld(work: () -> T): T {
        val before = stats
        before.hold(true)
        try {
            val result = work()
            madeStats = newStats()
            return result
        } catch (e: Throwable) {
            before.hold(false)
            throw e
        }
    }

    /** The time heard as the player counted it, into the history, and saved. Database thread. */
    fun takeHeard() {
        val heard = try { platform.audio.takeHeard() } catch (e: Exception) { emptyList() }
        if (heard.isEmpty()) return
        stats.addHeard(heard.map { Heard(it.day, it.hour, it.id, it.ms) })
        stats.flush()
    }

    /** Null while there is none. */
    var activity: MainActivity? = null

    /** When the folders were last looked through, as the shelf knows it this run; 0 until known. Main thread. */
    var lastLooked = 0L

    /**
     * Told last when a window is made: set by the pairing card, so a window made again can call off a pairing its old
     * window went with. Main thread.
     */
    var windowMade: ((MainActivity) -> Unit)? = null

    /** The app's colors now; screens are told when it changes (Screen.onPalette). */
    var palette: Palette = Palette.DAY
        private set

    /** One record, [SETTINGS_KEY], in the settings store; the defaults until read. */
    var settings: AppSettings = DEFAULT_SETTINGS
        private set(value) {
            field = value
            Tokens.still = value.stillScreen
        }
    private var settingsRead = false
    private val waitingSettings = ArrayList<() -> Unit>()

    /** Main thread. */
    fun whenSettings(action: () -> Unit) {
        if (settingsRead) action() else waitingSettings += action
    }

    /**
     * Keeps new settings in memory at once, in the database on its thread. Before the stored ones are read a change is
     * kept in memory only: written then, it would put the defaults over what is stored.
     */
    fun saveSettings(next: AppSettings) {
        settings = next
        if (!settingsRead) return
        // Over the record as it is stored: what a later version added to it stays (settingsRecord).
        threads.store { platform.storage.put(Storage.SETTINGS, SETTINGS_KEY, settingsRecord(next, platform.storage.get(Storage.SETTINGS, SETTINGS_KEY))) }
    }

    /** Day or Night as chosen (AppSettings.uiNight); until one is chosen, the half read in. Never the clock or the phone's. */
    fun lookOf(s: AppSettings): Look = Look(s.uiNight ?: isNightHalf(s))

    class Look(val night: Boolean)

    /** Libri's version, its name and number: for the logs. */
    val version: String by lazy {
        try { packageManager.getPackageInfo(packageName, 0).let { "${it.versionName} (${it.longVersionCode})" } } catch (e: Exception) { "?" }
    }

    /** Day until the settings are read. */
    var look = Look(false)
        private set

    override fun onCreate() {
        super.onCreate()
        // A new process: the cold start's timeline begins at its start (Timings).
        Timings.startCold()
        crash = CrashLog(File(filesDir, "crash"), version)
        crash.install()
        crash.echo = (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
        // What this device's graphics can do, known once.
        Device.start(this)
        threads = Threads()
        // Debug builds only: watching costs a little.
        if ((applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0) watchMainThread()
        // A failed storage call: noted for the crash log, the reader told once a run, not at every setting.
        threads.storeFailed = { e ->
            crash.note("storage failed: ${e.javaClass.simpleName}")
            Log.w("Libri", "A storage call failed", e)
            if (!toldStorage) {
                toldStorage = true
                say(Strings.Errors.NOT_SAVED)
            }
        }
        made = Made(File(cacheDir, "made"))
        text = AndroidText()
        // The reading fonts the app ships, each named as the settings name it (BuiltInFont). Lexend has no italic: its
        // upright is slanted for one. The interface is made from the same Literata files (Type).
        text.declareAssets(assets, BuiltInFont.LITERATA, listOf("fonts/Literata.ttf"), listOf("fonts/Literata-Italic.ttf"), 200..900)
        text.declareAssets(assets, BuiltInFont.SANS, listOf("fonts/AtkinsonHyperlegibleNext.ttf"), listOf("fonts/AtkinsonHyperlegibleNext-Italic.ttf"), 200..800)
        text.declareAssets(assets, BuiltInFont.BASKERVILLE, listOf("fonts/LibreBaskerville-latin.ttf", "fonts/LibreBaskerville-latin-ext.ttf"),
            listOf("fonts/LibreBaskerville-Italic-latin.ttf", "fonts/LibreBaskerville-Italic-latin-ext.ttf"), 400..700)
        text.declareAssets(assets, BuiltInFont.MERRIWEATHER, listOf("fonts/Merriweather-latin.ttf", "fonts/Merriweather-latin-ext.ttf"),
            listOf("fonts/Merriweather-Italic-latin.ttf", "fonts/Merriweather-Italic-latin-ext.ttf"), 300..900)
        text.declareAssets(assets, BuiltInFont.LEXEND, listOf("fonts/Lexend.ttf"), emptyList(), 100..900)
        text.declareStaticAssets(assets, BuiltInFont.READERLY, listOf(
            Triple("fonts/Readerly-Regular.ttf", 400, false), Triple("fonts/Readerly-Italic.ttf", 400, true),
            Triple("fonts/Readerly-Bold.ttf", 700, false), Triple("fonts/Readerly-BoldItalic.ttf", 700, true)))
        type = Type(assets)
        val files = AndroidFiles(this, threads, { activity }, filesDir)
        val database = SqlStorage(this)
        // Every change to the records tells the backup, which writes them a little after (Backup.kt withBackup).
        backup = LibraryBackup(database, files, StoreTimers(threads), note = { CrashLog.step(it) })
        backup.failed = { e -> backupFailed(e) }
        platform = Platform(
            files = files,
            audio = AndroidAudio(this),
            storage = withBackup(database, backup),
            system = AndroidSystem({ activity }),
        )
        // First of all on the database thread, before anything there reads the library: a wiped database (or a restore
        // cut short) takes the backup's records back.
        threads.store { restoreIfEmpty(database, files) { CrashLog.step(it) } }
        fonts = FontsFolder(this)
        pictures = Pictures(threads, File(filesDir, "covers"))
        val reading = BookReading(this, platform.files)
        library = Library(platform.files, platform.storage, { file, format ->
            val info = reading.read(file, format)
            BookInfo(info.title, info.authors.joinToString(", "), info.language, info.cover?.let { pictures.shrink(it) })
        }, background = { threads.background(it) })
        // A book renamed or moved in its folder gets a new id: its reading time follows it, what was made for it goes.
        library.onRelink = { from, to -> stats.renameItem("book:${from.id}", "book:${to.id}"); made.drop(from.id); sync.store.relinked(from.id, from.fileKey, to.id, to.fileKey) }
        library.onPurge = { id -> made.drop(id); sync.removed(id, null) }
        audioFacts = AudioFacts(this)
        audiobooks = Audiobooks(platform.files, platform.storage, shrink = { pictures.shrink(it) },
            pictureNear = NearPictures(platform.files)::of, pictureIn = { audioFacts.pictureOf(it) })
        audiobooks.folderInUse = { uri -> library.folders().any { it.folder.uri == uri } }
        audiobooks.held = { id -> PlaybackService.instance?.bookId == id }
        audiobooks.onGrown = { id, moved -> PlaybackService.moved(this, id, moved) }
        audiobooks.onRemoved = { id -> sync.removed(null, id) }
        // Preferences and cache files of removed developer tools a phone may still keep.
        threads.background {
            deleteSharedPreferences("libri-style")
            deleteSharedPreferences("libri-dev")
            cacheDir.listFiles { f -> f.name.startsWith("bench-books-") }?.forEach { it.deleteRecursively() }
            File(cacheDir, "voice-check").deleteRecursively()
            File(cacheDir, "voice-export").deleteRecursively()
        }
        threads.background { sync.log.load() }
        // A pairing or a jump cut off by Libri ending leaves its files in the cache; none is under way at start.
        threads.background {
            cacheDir.listFiles { f -> f.name.startsWith("sync-sound-") && f.name.endsWith(".pcm") }?.forEach { it.delete() }
            File(cacheDir, "sync-voice").deleteRecursively()
        }
        threads.background { LastExit.read(this) }
        palette = pick(look)
        // The settings first of all on the database thread, before the shelf's own read. With none stored yet, the
        // phone's own light or dark.
        val phoneDark = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        threads.load({
            val stored = platform.storage.get(Storage.SETTINGS, SETTINGS_KEY)
            if (stored == null) firstSettings(phoneDark) else parseSettings(stored)
        }) { s ->
            settings = s
            settingsRead = true
            val a = activity
            if (a != null) a.repaint(lookOf(s)) else repaint(lookOf(s))
            val waiting = waitingSettings.toList()
            waitingSettings.clear()
            for (w in waiting) w()
        }
        // The fonts folder's record, before any book can ask for one of its fonts (the database thread keeps the order).
        threads.store { fonts.read() }
        // The session's first copy of the library, once the start is long over.
        threads.later(FIRST_COPY_MS) { threads.store { sync.tidy(); backup.writeWhenIdle() } }
    }

    /**
     * Debug builds watch the rule "the main thread only draws": a disk or network call on it is noted as a crash-log step
     * with the line of Libri's code it came from, once per place a run, so one read every frame cannot push the other
     * steps out. Nothing is stopped for it. Sets the main thread's policy: call it there.
     */
    private fun watchMainThread() {
        val noted = Collections.synchronizedSet(HashSet<String>())
        StrictMode.setThreadPolicy(
            StrictMode.ThreadPolicy.Builder()
                .detectDiskReads().detectDiskWrites().detectNetwork()
                .penaltyListener({ task -> threads.background(task) }) { violation ->
                    val ours = violation.stackTrace.firstOrNull { it.className.startsWith("libri.") }
                    val where = if (ours != null) "${ours.className.removePrefix("libri.")}.${ours.methodName} (${ours.fileName}:${ours.lineNumber})"
                        else "not from Libri's own code"
                    val step = "main thread: ${violation.javaClass.simpleName} at $where"
                    if (noted.add(step)) CrashLog.step(step)
                }
                .build()
        )
    }

    /** Words for the reader that came before the activity was there to show them. Main thread. */
    private var pendingToast: String? = null

    /** Whether the reader was told, once a run, that something could not be saved, or the library's copy written. Main thread. */
    private var toldStorage = false
    private var toldBackup = false

    /** The library's copy could not be written: noted for the crash log, the reader told once a run. Any thread. */
    fun backupFailed(e: Exception) {
        crash.note("backup failed: ${e.javaClass.simpleName}")
        Log.w("Libri", "The library's copy could not be written", e)
        threads.main {
            if (toldBackup) return@main
            toldBackup = true
            say(Strings.Errors.BACKUP_NOT_WRITTEN)
        }
    }

    /** A toast, now or as soon as the activity shows. Main thread. */
    fun say(message: String) {
        val a = activity
        if (a != null) a.toast(message) else pendingToast = message
    }

    fun takePendingToast(): String? = pendingToast.also { pendingToast = null }

    /**
     * The app left the screen: the library's copy written now if anything changed, then the copy in the first book folder
     * (at most every six hours). On the database thread, in that order.
     */
    fun wentAway() {
        threads.store {
            // A failed copy is told by the backup itself; the folder's copy is tried all the same.
            try {
                backup.flush()
            } finally {
                Backups.toFolder(this)
            }
        }
    }

    /** Starts Libri again from nothing (a library file was brought in): the launch is asked for, then the process ends. */
    fun restart() {
        val launch = packageManager.getLaunchIntentForPackage(packageName) ?: return
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        (activity ?: this).startActivity(launch)
        Runtime.getRuntime().exit(0)
    }

    /** Chooses the palette again (the settings changed); true when it changed. */
    fun repaint(next: Look = look, page: Palette? = this.page): Boolean {
        look = next
        this.page = page
        val chosen = page ?: pick(next)
        if (chosen.id == palette.id) return false
        palette = chosen
        return true
    }

    /**
     * A book's page colors while its reading screen is in front (its paper the surface, its text the ink), so what stands
     * over the page is of the page. Null, the theme's own. Kept by [repaint] until it is given another.
     */
    private var page: Palette? = null

    fun wouldRepaint(next: Look): Boolean = (page ?: pick(next)).id != palette.id

    /** The theme's own palette for a look, whatever page colors are in force. */
    fun themePalette(l: Look = look): Palette = pick(l)

    private fun pick(l: Look): Palette {
        val p = Palette.styled(Palette.of(l.night), Style.of(l.night))
        // E-ink: a white surface by day, quieter text in ink, no dim.
        return if (Tokens.still) p.still else p
    }

    /** Lets go of what can be made again (page tiles, shaped words, paper bitmaps) when the phone is short of memory. */
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        // Since Android 14 only UI_HIDDEN and BACKGROUND and above come. Hidden, only what is large and cheap to make again
        // goes; the rest waits for BACKGROUND.
        if (level >= TRIM_MEMORY_UI_HIDDEN) {
            // Counted once a leave: a BACKGROUND level after the same leave is not another.
            if (level == TRIM_MEMORY_UI_HIDDEN) timesHidden++
            CrashLog.step("memory, level $level: the ink's text and decoded pictures let go")
            letGoCheap()
        }
        if (level >= TRIM_MEMORY_BACKGROUND) letGo("level $level")
    }

    override fun onLowMemory() {
        super.onLowMemory()
        letGoCheap()
        letGo("low")
    }

    /** What is large and cheap to make again: the ink's text, the decoded pictures, and what [whenHidden] listeners hold. */
    private fun letGoCheap() {
        Baker.dropText(threads)
        pictures.trim()
        for (l in hidden.toList()) l()
    }

    private fun letGo(why: String) {
        CrashLog.step("memory, $why: kept books, shaped words and papers let go")
        threads.background { made.trim(MADE_KEEP_BYTES) }
        for (l in shortOfMemory.toList()) l()
        PaperPainter.forgetRecent()
    }

    /** Told when the screen is hidden (main thread): decoded pictures that are made again cheaply let go. */
    private val hidden = ArrayList<() -> Unit>()

    /** Libri is on the screen now (MainActivity). */
    @Volatile var seen = false

    /** How many times Libri has left the screen since it opened (the Sync log says whether it did during a pairing). */
    @Volatile var timesHidden = 0
        private set

    fun whenHidden(listener: () -> Unit) { hidden += listener }
    fun notHidden(listener: () -> Unit) { hidden -= listener }

    /** Told when the phone is short of memory in the background (main thread): what can be made again lets go. */
    private val shortOfMemory = ArrayList<() -> Unit>()

    fun whenShortOfMemory(listener: () -> Unit) { shortOfMemory += listener }
    fun notShortOfMemory(listener: () -> Unit) { shortOfMemory -= listener }

    companion object {
        const val SETTINGS_KEY = "reader"

        /** What the made-files store keeps when the phone asks for memory back. */
        const val MADE_KEEP_BYTES = 64L * 1024 * 1024

        /** How long after the start the session's first copy of the library is written. */
        const val FIRST_COPY_MS = 60_000L
    }
}
