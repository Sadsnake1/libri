package libri.app.screens.library

import android.content.Context
import android.view.View
import libri.app.kit.Icon
import libri.app.kit.SheetPanel
import libri.app.kit.Strings
import libri.app.kit.WideKey
import libri.app.shell.Sheet

/** Plus: add books one by one or a folder of them, or look through the folders again for new books and audiobooks. */
class AddSheet(private val screen: LibraryScreen) : Sheet() {
    override fun create(context: Context): View = SheetPanel(context, null, host.bottomInset()).apply {
        fun key(words: String, icon: Icon, act: () -> Unit) = WideKey(context, words, icon = icon, chevron = false).apply {
            onTap { host.sheets.close(); act() }
        }
        keys(key(Strings.Library.ADD_BOOKS, Icon.FileAdd) { screen.shelf.addFiles() },
            key(Strings.Library.ADD_FOLDER, Icon.FolderAdd) { screen.shelf.addFolder() })
        val rescan = key(Strings.Listen.RESCAN, Icon.Refresh) { screen.rescanAll() }
        // The files left out of a list, back unticked: the only way back to them.
        val n = screen.leftOutCount
        if (n > 0) keys(rescan, key(Strings.Library.leftOut(n), Icon.Folder) { screen.showLeftOut() }.apply { contentDescription = Strings.Library.leftOutSaid(n) })
        else keys(rescan)
    }
}
