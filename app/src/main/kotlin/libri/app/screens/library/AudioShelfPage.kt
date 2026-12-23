package libri.app.screens.library

import android.content.Context
import android.view.View
import libri.app.kit.Icon
import libri.app.kit.SheetPanel
import libri.app.kit.Strings
import libri.app.kit.WideKey
import libri.app.kit.libri
import libri.app.shared.CoverCache
import libri.app.shell.CrashLog
import libri.app.shell.Sheet
import libri.app.shell.Token
import libri.app.shell.said
import libri.core.audio.audioCoverName
import libri.core.audio.isAudioName
import libri.core.library.ShelfDiffers
import libri.core.library.Sortable
import libri.core.library.audioType
import libri.core.library.shelfDiffers
import libri.core.library.sortable
import libri.core.model.AudiobookRecord

/**
 * The Listen tab (Shelf): the audiobooks as square covers or a list, old folders split, lengths learned, and adding
 * audiobooks and folders of them.
 */
class AudioShelfPage(context: Context, screen: LibraryScreen) : Shelf<AudiobookRecord, AudioCell>(context, screen,
    CoverCache({ id, width, done -> context.libri.pictures.cover(audioCoverName(id), width, done) }) { id -> context.libri.pictures.coverTint(audioCoverName(id)) },
    Strings.Listen::audiobooks, Strings.Listen.ADD_ONE, Strings.Listen.ADD_FOLDER, Strings.Listen.NONE) {
    override val audio: Boolean get() = true
    private val token = Token()

    /** The audiobooks paired with a book, read with the shelf. */
    private var paired: Set<String> = emptySet()

    override fun idOf(item: AudiobookRecord): String = item.id
    override fun sorted(item: AudiobookRecord): Sortable = sortable(item)
    /** An audiobook's type: its file's, or its first track's for a folder. */
    override fun typeOf(item: AudiobookRecord): String =
        audioType(if (item.source.kind == "file") item.source.file?.name ?: item.tracks.firstOrNull()?.name ?: "" else item.tracks.firstOrNull()?.name ?: "")
    /** The most first. */
    override fun kinds(counts: Map<String, Int>): List<String> =
        (counts.keys + hiddenTypes).distinct().sortedWith(compareByDescending<String> { counts[it] ?: 0 }.thenBy { it })
    override fun bareCell(): AudioCell = AudioCell(context, covers, painter)
    override fun bind(cell: AudioCell, item: AudiobookRecord, list: Boolean, picking: Boolean, picked: Boolean) {
        cell.list = list
        cell.picking = picking
        cell.picked = picked
        cell.bind(item, sort, item.id in paired)
    }
    override fun listHeight(): Int = ShelfRow.height(context, AudioCell.LIST_COVER)
    override fun cardHeight(w: Int): Int = BookCell.cardHeight(context, w, 1f)
    override fun open(item: AudiobookRecord) = screen.open(item)
    // File types left out are told in the sheet only.
    override fun differs(): ShelfDiffers = shelfDiffers(sort, reversed, filter)
    override fun keep(sort: String, reversed: Boolean, view: String, hidden: Set<String>) {
        val s = app.settings
        if (s.audioSort != sort || s.audioSortReverse != reversed || s.audioView != view || s.audioHiddenTypes.toSet() != hidden) {
            app.saveSettings(s.copy(audioSort = sort, audioSortReverse = reversed, audioView = view, audioHiddenTypes = hidden.toList()))
        }
    }

    fun isPaired(id: String): Boolean = id in paired

    /** Whether the old one-folder audiobooks were split this session (once, when the shelf is first read). */
    private var splitChecked = false

    override fun reload() {
        val ticket = token.next()
        app.threads.load({ app.audiobooks.list() to app.sync.pairedAudio() }) { (books, pairs) ->
            if (!token.isCurrent(ticket)) return@load
            paired = pairs
            val s = app.settings
            took(books, s.audioSort, s.audioSortReverse, s.audioView, s.audioHiddenTypes)
            learnLengths(books)
            if (!splitChecked) {
                splitChecked = true
                splitOld()
            }
        }
    }

    /** Old one-folder audiobooks split into the books they hold, once a session. */
    private fun splitOld() {
        app.threads.load({
            // A folder that cannot be read is not a save that failed: noted and taken as nothing split, so the reader is not
            // told the storage is full.
            runCatching { app.audiobooks.splitOldFolders { id -> app.platform.audio.savedPosition(id)?.let { it.index to it.positionMs } } }
                .onFailure { e -> CrashLog.step("listen: old folders not split (${e.javaClass.simpleName})") }
                .getOrDefault(0)
        }) { split ->
            if (split > 0) {
                screen.host.toast(Strings.Listen.SPLIT)
                reload()
            }
        }
    }

    /** The lengths of the files of folder audiobooks, learned in the background where they are not known yet. */
    private val learning = HashSet<String>()
    private fun learnLengths(books: List<AudiobookRecord>) {
        for (b in books) {
            if (b.tracks.all { it.durationMs > 0 } || !learning.add(b.id)) continue
            app.threads.background {
                val lengths = b.tracks.associate { t -> t.uri to (if (t.durationMs > 0) t.durationMs else app.audioFacts.durationOf(t.uri)) }
                app.threads.store { app.audiobooks.learnDurations(b.id) { lengths[it] ?: -1L } }
            }
        }
    }

    // ---------- Adding ----------

    /** Audio files picked one by one; `then` runs once they are in. */
    override fun addFiles(then: (() -> Unit)?) = filesOrFolder({ pickFiles(then) }, { pickFolder(then) })

    private fun pickFiles(then: (() -> Unit)?) {
        app.platform.files.pickFiles(true, listOf("audio/*", "video/mp4", "application/octet-stream")) { refs ->
            if (refs.isEmpty()) return@pickFiles
            // Reading the files' tags is not the database thread's work.
            app.threads.importing({
                runCatching {
                    var added = 0
                    for (ref in refs) {
                        if (!isAudioName(ref.name)) continue
                        app.audiobooks.addFile(ref)
                        added++
                    }
                    added
                }
            }) { result ->
                result.onSuccess { added -> screen.host.toast(if (added > 0) Strings.Listen.added(added) else Strings.Listen.PICK_AUDIO) }
                    .onFailure { screen.host.toast(said(it, Strings.Errors.NOT_ADDED)) }
                reload()
                then?.invoke()
            }
        }
    }

    /** A folder of audiobooks picked; `then` runs once it is read. */
    override fun addFolder(then: (() -> Unit)?) {
        screen.host.sheets.show(FolderNoteSheet({ pickFolder(then) }, { addFiles(then) }))
    }

    private fun pickFolder(then: (() -> Unit)?) {
        app.platform.files.pickFolder { folder ->
            folder ?: return@pickFolder
            screen.host.toast(Strings.Listen.READING_FOLDER)
            app.threads.importing({ runCatching { app.audiobooks.addFolder(folder) } }) { result ->
                result.onSuccess { records ->
                    val first = records.firstOrNull()
                    screen.host.toast(when {
                        first == null -> Strings.Listen.FOLDER_EMPTY
                        records.size == 1 -> Strings.Listen.addedOne(first.title)
                        else -> Strings.Listen.added(records.size)
                    })
                }.onFailure { screen.host.toast(said(it, Strings.Errors.NOT_ADDED)) }
                reload()
                then?.invoke()
            }
        }
    }
}

/** Plus while Listen shows: audiobooks one by one, a folder of them, or Rescan folders. */
class AudioAddSheet(private val screen: LibraryScreen) : Sheet() {
    override fun create(context: Context): View = SheetPanel(context, null, host.bottomInset()).apply {
        fun key(words: String, icon: Icon, act: () -> Unit) = WideKey(context, words, icon = icon, chevron = false).apply {
            onTap { host.sheets.close(); act() }
        }
        keys(key(Strings.Listen.ADD, Icon.FileAdd) { screen.audio.addFiles() },
            key(Strings.Listen.ADD_FOLDER, Icon.FolderAdd) { screen.audio.addFolder() })
        keys(key(Strings.Listen.RESCAN, Icon.Refresh) { screen.rescanAll() })
    }
}
