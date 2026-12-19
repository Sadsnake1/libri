package libri.app.screens.settings

import android.content.Context
import android.graphics.Typeface
import libri.app.kit.Confirm
import libri.app.kit.Icon
import libri.app.kit.JoinedRows
import libri.app.kit.Label
import libri.app.kit.Row
import libri.app.kit.ShowRow
import libri.app.kit.Strings
import libri.app.kit.TickRow
import libri.app.kit.Tokens
import libri.app.kit.WideKey
import libri.app.shell.App
import libri.core.library.folderPath
import libri.core.reader.BuiltInFont
import libri.core.reader.CUSTOM_PREFIX
import libri.core.reader.FONT_LABELS
import libri.core.reader.StatusFont
import libri.core.reader.customFamily
import libri.core.reader.withWheelFont

/** Whether books or audiobooks come from a folder: then Libri keeps its access when it stops being the fonts folder. Database thread. */
internal fun folderGivesBooks(app: App, uri: String): Boolean =
    app.library.folders().any { it.folder.uri == uri } || app.audiobooks.list().any { it.source.folder?.uri == uri }

/**
 * Fonts: the folder, the fonts that come with Libri, then the folder's (a few families, then "and … more"), each name in
 * its own face and ticked while on the list Aa › Text offers (settings.wheelFonts).
 */
class FontsPage : SettingsPage(Strings.Settings.FONTS) {
    private var allShown = false
    private var readable = true

    override fun start() {
        app.threads.load({ app.fonts.read() }) {
            render()
            checkReadable()
            // Fonts added to the folder since it was picked show. What rescan throws is a record not read or saved, which
            // the import thread's own catch tells the reader.
            app.threads.importing({ app.fonts.rescan() }) { changed -> if (changed) render() }
        }
    }

    /** Whether the folder's fonts can still be read (Android may take the access back). */
    private fun checkReadable() {
        if (app.fonts.folder() == null) return
        app.threads.background {
            // When the phone cannot say, the folder counts as readable: the line that asks for it again shows only on a no.
            val ok = runCatching { app.fonts.readable() }.getOrDefault(true)
            app.threads.main { if (ok != readable) { readable = ok; render() } }
        }
    }

    override fun fill(context: Context) {
        val w = Strings.Settings
        val folder = app.fonts.folder()
        heading(w.FONTS_FOLDER)
        if (folder == null) {
            add(Label(context, Tokens.BODY, muted = true).apply { text = w.FONTS_NONE })
            add(JoinedRows(context).apply { row(Row(context, w.CHOOSE_FOLDER, icon = Icon.FolderAdd).apply { onTap { choose() } }) }, Tokens.S4)
        } else {
            // The folder, the warning when Libri can no longer read it (in the text's color, with its mark), its two keys.
            val box = JoinedRows(context)
            box.row(ShowRow(context, folder.name, folderPath(folder.uri), icon = Icon.Folder))
            if (!readable) box.row(ShowRow(context, w.FONTS_LOST, icon = Icon.Warning))
            box.cells(
                WideKey(context, if (readable) w.CHANGE else w.CHOOSE_AGAIN, chevron = false).apply { onTap { choose() } } to 1f,
                WideKey(context, w.REMOVE, chevron = false).apply { onTap { remove(folder.name, folder.uri) } } to 1f,
            )
            add(box)
        }

        heading(w.WITH_LIBRI)
        add(JoinedRows(context).apply {
            for (font in SHIPPED_ORDER) row(fontRow(context, font, FONT_LABELS.getValue(font), null, null) { app.fonts.shippedFace(font) })
        })

        if (folder != null) {
            val families = app.fonts.families()
            if (families.isEmpty()) {
                heading(w.NO_FONTS_FOUND)
            } else {
                heading(w.fontsFound(families.size))
                val shown = if (allShown) families else families.take(FIRST_FAMILIES)
                val box = JoinedRows(context)
                for (f in shown) box.row(fontRow(context, CUSTOM_PREFIX + f.family, f.family, w.styles(f.faces.size), f.family) { app.fonts.labelFace(f.family) })
                val more = families.size - shown.size
                if (more > 0) {
                    box.row(Row(context, w.andMore(more), dish = false).apply {
                        contentDescription = w.showOthers(more)
                        onTap { allShown = true; render() }
                    })
                }
                add(box)
            }
        }
    }

    /** A font's tick row: ticked while it is on the reading list, its name in its own face once that is read. */
    private fun fontRow(context: Context, value: String, label: String, styles: String?, folderFamily: String?, face: () -> Typeface?): TickRow {
        val row = TickRow(context, label, trailing = styles)
        row.on = value in app.settings.wheelFonts
        row.onTap {
            val list = app.settings.wheelFonts
            val next = withWheelFont(list, value)
            if (next === list) {
                toast(Strings.Settings.ONE_STAYS)
                return@onTap
            }
            // An unticked font is never still in use: the book goes to the first font left, the status line to the phone's.
            val s = app.settings
            var changed = s.copy(wheelFonts = next)
            if (s.font == value && value !in next) {
                changed = changed.copy(font = next.first())
                toast(Strings.Settings.readingIn(FONT_LABELS[next.first()] ?: customFamily(next.first()) ?: next.first()))
            }
            if (s.statusFont == value && value !in next) changed = changed.copy(statusFont = StatusFont.SYSTEM)
            app.saveSettings(changed)
            row.on = value in next
        }
        app.threads.faces {
            val typeface = runCatching { face() }.getOrNull()
            // A folder font that could not be read says why in place of its styles.
            val why = if (typeface == null && folderFamily != null) app.fonts.unreadWhy(folderFamily) ?: Strings.Settings.FONT_NOT_READ else null
            app.threads.main {
                if (typeface != null) row.face = typeface
                if (why != null) row.trailing = why
            }
        }
        return row
    }

    private fun choose() {
        app.platform.files.pickFolder { folder ->
            folder ?: return@pickFolder
            app.threads.load({ runCatching { app.fonts.setFolder(folder) { uri -> folderGivesBooks(app, uri) } } }) { result ->
                val families = result.getOrNull()
                // A folder that could not be read is said so, not "No fonts in that folder".
                toast(if (result.isFailure) Strings.Settings.FONTS_NOT_READ else if (families.isNullOrEmpty()) Strings.Settings.NO_FONTS_IN
                    else Strings.Settings.fontsFound(families.size))
                readable = true
                allShown = false
                render()
                checkReadable()
            }
        }
    }

    /** The folder let go of; a book set in one of its fonts goes back to Literata, the status line to the phone's font. */
    private fun remove(name: String, uri: String) {
        val w = Strings.Settings
        Confirm(host, "${w.FONTS_REMOVE}\n\n${w.fontsRemove(name)}", w.REMOVE, w.CANCEL).show { yes ->
            if (!yes) return@show
            app.threads.load({ runCatching { app.fonts.clearFolder(folderGivesBooks(app, uri)) } }) { cleared ->
                // A folder that could not be let go of is said so, not "Folder removed".
                if (cleared.isFailure) { toast(w.FOLDER_NOT_REMOVED); return@load }
                val s = app.settings
                if (s.font.startsWith(CUSTOM_PREFIX) || s.statusFont.startsWith(CUSTOM_PREFIX)) {
                    app.saveSettings(s.copy(
                        font = if (s.font.startsWith(CUSTOM_PREFIX)) BuiltInFont.LITERATA else s.font,
                        statusFont = if (s.statusFont.startsWith(CUSTOM_PREFIX)) StatusFont.SYSTEM else s.statusFont,
                    ))
                }
                toast(w.FOLDER_REMOVED)
                readable = true
                render()
            }
        }
    }

    private companion object {
        /** The families shown before "and … more". */
        const val FIRST_FAMILIES = 4

        /** The shipped fonts in the order every list shows them. */
        val SHIPPED_ORDER = listOf(BuiltInFont.LITERATA, BuiltInFont.READERLY, BuiltInFont.BASKERVILLE, BuiltInFont.MERRIWEATHER, BuiltInFont.SANS,
            BuiltInFont.LEXEND, BuiltInFont.PHONE)
    }
}
