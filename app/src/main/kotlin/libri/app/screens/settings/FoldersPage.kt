package libri.app.screens.settings

import android.content.Context
import android.view.Gravity
import libri.app.kit.WideKey
import libri.app.kit.Confirm
import libri.app.kit.Icon
import libri.app.kit.JoinedRows
import libri.app.kit.Key
import libri.app.kit.Label
import libri.app.kit.Row
import libri.app.kit.ShowRow
import libri.app.kit.Strings
import libri.app.kit.TickRow
import libri.app.kit.Tokens
import libri.app.screens.library.LibraryScreen
import libri.app.shell.CrashLog
import libri.core.library.agoWords
import libri.core.library.folderPath
import libri.core.model.AudiobookRecord
import libri.core.model.BookRecord
import libri.core.model.FolderRecord
import libri.core.platform.FolderRef

/**
 * Folders, as one list: the book and audiobook folders joined in one box, each with its close cell;
 * Add a folder and Add files; which shelves the library shows; when it last looked, and Rescan. The fonts folder has its
 * own page.
 */
class FoldersPage : SettingsPage(Strings.Settings.FOLDERS) {
    /** What the page shows, read on the database thread; null until read. */
    private class Known(
        val folders: List<FolderRecord>,
        val books: List<BookRecord>,
        val audiobooks: List<AudiobookRecord>,
        /** Audio folders added with nothing in them yet. */
        val keptAudio: List<FolderRef>,
        val fontsUri: String?,
    )

    private var known: Known? = null

    override fun start() = read()

    private fun read() {
        app.threads.load({
            app.fonts.read()
            // Not read: the page shows with no folders listed, and the failure is noted.
            runCatching { Known(app.library.folders(), app.library.books(), app.audiobooks.list(), app.audiobooks.keptFolders(), app.fonts.folder()?.uri) }
                .onFailure { e -> CrashLog.step("settings: the library's folders not read (${e.javaClass.simpleName})") }
                .getOrNull()
        }) { k ->
            known = k
            render()
        }
    }

    private val shelfScreen: LibraryScreen? get() = host.screens.all().firstOrNull() as? LibraryScreen

    override fun fill(context: Context) {
        val s = app.settings
        val w = Strings.Settings
        val k = known
        if (k != null) {
            heading(w.YOUR_FOLDERS)
            val box = JoinedRows(context)
            // A folder can give books, audiobooks and fonts at once: removing one kind keeps access for the others.
            val audioUris = k.audiobooks.mapNotNull { it.source.folder?.uri }.toSet() + k.keptAudio.map { it.uri }
            val bookUris = k.folders.map { it.folder.uri }.toSet()
            if (s.books) {
                for (f in k.folders) {
                    val contents = Strings.Library.books(k.books.count { it.folderId == f.id })
                    val keep = f.folder.uri in audioUris || f.folder.uri == k.fontsUri
                    folderRow(box, f.folder.name, countAndPlace(contents, f.folder)) {
                        confirmRemove(f.folder.name, contents) { app.library.removeFolder(f.id, keep) }
                    }
                }
                val singles = k.books.count { it.folderId == null }
                if (singles > 0) folderRow(box, w.ONE_BY_ONE, Strings.Library.books(singles), null)
            }
            if (s.audiobooks) {
                for ((folder, count) in audioFolders(k.audiobooks, k.keptAudio)) {
                    val contents = Strings.Listen.audiobooks(count)
                    val keep = folder.uri in bookUris || folder.uri == k.fontsUri
                    folderRow(box, folder.name, countAndPlace(contents, folder)) {
                        confirmRemove(folder.name, contents) { app.audiobooks.removeFolder(folder.uri, keep) }
                    }
                }
                val singles = k.audiobooks.count { it.source.folder == null }
                if (singles > 0) folderRow(box, w.ONE_BY_ONE, Strings.Listen.audiobooks(singles), null)
            }
            if (box.childCount == 0) add(Label(context, Tokens.BODY, muted = true).apply { text = w.NO_FOLDERS }) else add(box)
        }
        val adds = JoinedRows(context)
        adds.cells(
            WideKey(context, w.ADD_FOLDER, icon = Icon.FolderAdd, chevron = false).apply { onTap { adding(true) } } to 1f,
            WideKey(context, w.ADD_FILES, icon = Icon.FileAdd, chevron = false).apply { onTap { adding(false) } } to 1f,
        )
        add(adds, Tokens.S4)

        heading(w.SHOW_ON_SHELF)
        // Books or audiobooks on or off; at least one stays on (turning off the last turns the other on).
        fun show(byBooks: Boolean, on: Boolean) {
            var books = if (byBooks) on else app.settings.books
            var audiobooks = if (byBooks) app.settings.audiobooks else on
            if (!books && !audiobooks) if (byBooks) audiobooks = true else books = true
            update(app.settings.copy(books = books, audiobooks = audiobooks))
        }
        val shelves = JoinedRows(context)
        shelves.row(TickRow(context, w.SHELF_BOOKS).apply { on = s.books; onTap { show(true, !s.books) } })
        shelves.row(TickRow(context, w.SHELF_AUDIOBOOKS).apply { on = s.audiobooks; onTap { show(false, !s.audiobooks) } })
        add(shelves)

        if (k != null && (k.folders.isNotEmpty() || k.keptAudio.isNotEmpty() || k.audiobooks.any { it.source.folder != null })) {
            heading(w.LOOKING_FOR_FILES)
            val at = app.lastLooked
            // When it last looked only shows; Rescan, the mark before the word as on the Add sheet, is the key.
            val last = Label(context, Tokens.SMALL, muted = true).apply {
                text = if (at == 0L) w.NOT_LOOKED else w.lastLooked(agoWords(at, System.currentTimeMillis()))
                gravity = Gravity.CENTER_VERTICAL
                // In line with the rows' words above it.
                setPadding(Tokens.dp(context, Row.PAD), 0, Tokens.dp(context, Tokens.S3), 0)
            }
            val rescan = WideKey(context, w.RESCAN, icon = Icon.Refresh, chevron = false).apply { onTap { shelfScreen?.rescanAll { read() } } }
            val looking = JoinedRows(context)
            looking.cells(last to 1f, rescan to 0f)
            add(looking)
        }
    }

    /** A folder (or the files picked one by one) in the box: its mark, name, what it holds and where; its close cell. */
    private fun folderRow(box: JoinedRows, name: String, under: String, remove: (() -> Unit)?) {
        val row = ShowRow(box.context, name, under, icon = Icon.Folder)
        if (remove == null) { box.row(row); return }
        val x = Key(box.context, Icon.Close, Strings.Settings.removeNamed(name)).also { it.quiet = true }
        x.onTap(remove)
        box.cells(row to 1f, x to 0f)
    }

    /** Where a folder is, its own name left out of its path: "54 books · Internal storage". */
    private fun countAndPlace(count: String, folder: FolderRef): String {
        val path = folderPath(folder.uri).split(" › ").toMutableList()
        if (path.size > 1 && path.last() == folder.name) path.removeAt(path.size - 1)
        return "$count · ${path.joinToString(" › ")}"
    }

    /** The folders audiobooks came from, each with how many, in the order first met; then those with none in them yet. */
    private fun audioFolders(audiobooks: List<AudiobookRecord>, kept: List<FolderRef>): List<Pair<FolderRef, Int>> {
        val folders = LinkedHashMap<String, Pair<FolderRef, Int>>()
        for (a in audiobooks) {
            val f = a.source.folder ?: continue
            folders[f.uri] = Pair(folders[f.uri]?.first ?: f, (folders[f.uri]?.second ?: 0) + 1)
        }
        for (f in kept) folders.getOrPut(f.uri) { Pair(f, 0) }
        return folders.values.toList()
    }

    /** Removes a folder once confirmed; `contents` is what leaves with it ("54 books"). */
    private fun confirmRemove(name: String, contents: String, remove: () -> Unit) {
        val w = Strings.Settings
        Confirm(host, "${w.REMOVE_FOLDER}\n\n${w.removeFolder(name, contents)}", w.REMOVE, w.CANCEL).show { yes ->
            if (!yes) return@show
            app.threads.load({ runCatching { remove() } }) { result ->
                toast(if (result.isSuccess) w.FOLDER_REMOVED else Strings.Errors.MISSING)
                read()
            }
        }
    }

    /**
     * Adds a folder or files through the shelf, then reads the page again: to the audiobooks when they alone are shown,
     * since a book folder added then would show up nowhere.
     */
    private fun adding(folder: Boolean) {
        val screen = shelfScreen ?: return
        val s = app.settings
        if (!s.books && s.audiobooks) {
            if (folder) screen.audio.addFolder { read() } else screen.audio.addFiles { read() }
            return
        }
        if (folder) screen.shelf.addFolder { read() } else screen.shelf.addFiles { read() }
    }
}
