package libri.app.shared

import android.graphics.Typeface
import android.graphics.fonts.Font
import android.graphics.fonts.FontFamily
import libri.app.kit.Strings
import libri.app.platform.AndroidText
import libri.app.shell.App
import libri.core.platform.FileRef
import libri.core.platform.FolderRef
import libri.core.platform.Storage
import libri.core.reader.BuiltInFont
import libri.core.reader.FONT_EXTENSIONS
import libri.core.reader.FontFamily as FolderFamily
import libri.core.reader.FontStyle
import libri.core.reader.customFaceName
import libri.core.reader.groupFontFiles
import libri.core.util.Record
import libri.engine.text.Woff
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap

/**
 * The reader's own fonts (Settings › Fonts): the folder picked and its font files, kept in the settings store (so a
 * backup carries them), grouped into families, each declared to the shaper (customFaceName) for the reader and made a
 * Typeface for its name on the Fonts page. The record is read once on the database thread ([read]); after that it is in
 * memory for any thread. Files are read on the thread that asks.
 */
class FontsFolder(private val app: App) {
    private class Stored(val folder: FolderRef, val files: List<FileRef>)

    @Volatile private var stored: Stored? = null
    @Volatile private var known = false
    @Volatile private var grouped: List<FolderFamily>? = null

    /** The families declared to the shaper for this folder, by their names in it. */
    private val declared: MutableSet<String> = ConcurrentHashMap.newKeySet()
    /** The families waiting for the reading thread to declare them. */
    private val declaring: MutableSet<String> = ConcurrentHashMap.newKeySet()
    /** Each family's face for its name on the page, and the shipped fonts' too, by name. */
    private val labels = ConcurrentHashMap<String, Typeface>()
    /** Why a family's face could not be made for its name (Unread), by family. */
    private val unread = ConcurrentHashMap<String, String>()
    /** Why the last file bytesOf passed over was passed over (Unread), on the thread that read it. */
    private val missed = ThreadLocal<String>()

    /** Reads the kept record, once. Database thread. */
    fun read() {
        if (known) return
        stored = parse(app.platform.storage.get(Storage.SETTINGS, KEY))
        grouped = null
        known = true
    }

    /** The fonts folder, or null with none. Any thread once read. */
    fun folder(): FolderRef? = stored?.folder

    /** The folder's families, sorted by name. Any thread once read. */
    fun families(): List<FolderFamily> = grouped ?: groupFontFiles(stored?.files ?: emptyList()).also { grouped = it }

    /** Takes `folder` as the fonts folder (replacing any earlier one) and returns its families. Database thread. */
    fun setFolder(folder: FolderRef, stillUsed: (uri: String) -> Boolean): List<FolderFamily> {
        read()
        val found = app.platform.files.scan(folder, FONT_EXTENSIONS)
        val previous = stored
        stored = Stored(folder, found)
        forgetLoaded()
        app.platform.storage.put(Storage.SETTINGS, KEY, toJson(folder, found))
        // A folder that gives books or audiobooks too keeps its access: without it they could not be read.
        if (previous != null && previous.folder.uri != folder.uri && !stillUsed(previous.folder.uri)) app.platform.files.forget(previous.folder.uri)
        return families()
    }

    /** Looks through the fonts folder again; true when its fonts changed. Import thread. */
    fun rescan(): Boolean {
        read()
        val now = stored ?: return false
        val found = runCatching { app.platform.files.scan(now.folder, FONT_EXTENSIONS) }.getOrNull() ?: return false
        val before = now.files.map { it.uri to it.size }.toSet()
        if (found.map { it.uri to it.size }.toSet() == before) return false
        stored = Stored(now.folder, found)
        forgetLoaded()
        app.platform.storage.put(Storage.SETTINGS, KEY, toJson(now.folder, found))
        return true
    }

    /** Forgets the fonts folder (its files stay on the phone); `keepAccess` when books or audiobooks still come from it. Database thread. */
    fun clearFolder(keepAccess: Boolean) {
        read()
        val previous = stored
        stored = null
        forgetLoaded()
        app.platform.storage.delete(Storage.SETTINGS, KEY)
        if (previous != null && !keepAccess) app.platform.files.forget(previous.folder.uri)
    }

    /** Whether the folder's fonts can be read, told by its first one (true with no fonts). Off the main thread. */
    fun readable(): Boolean {
        val first = families().firstOrNull()?.faces?.firstOrNull()?.file ?: return true
        return app.platform.files.canRead(listOf(first.uri)).firstOrNull() ?: false
    }

    private fun forgetLoaded() {
        grouped = null
        declared.clear()
        unread.clear()
        labels.keys.removeAll { it.startsWith(FOLDER_LABEL) }
    }

    // ---- For the reader ----

    /** Whether a family of the folder is declared to the shaper, under customFaceName(family). Any thread. */
    fun isDeclared(family: String): Boolean = family in declared

    /** Reads the family's files and declares it to the shaper, once; false when it is gone or none of its files reads. Reading thread. */
    fun declare(family: String): Boolean {
        if (family in declared) return true
        val match = families().firstOrNull { it.family == family } ?: return false
        val faces = match.faces.mapNotNull { f ->
            val bytes = bytesOf(f.file) ?: return@mapNotNull null
            AndroidText.FolderFace(direct(bytes), weightOf(f.weight), f.style == FontStyle.ITALIC)
        }
        if (!app.text.declareFolder(customFaceName(family), faces)) return false
        declared += family
        return true
    }

    /** Declares the family on the reading thread, then `done` on the main thread with whether it worked; at once when it is. */
    fun declareSoon(family: String, done: (Boolean) -> Unit) {
        if (family in declared) return done(true)
        if (!declaring.add(family)) return
        app.threads.reading {
            val ok = runCatching { declare(family) }.getOrDefault(false)
            declaring -= family
            app.threads.main { done(ok) }
        }
    }

    // ---- For the Fonts page ----

    /** A folder family's upright face (the one nearest 400) for its name on the page, or null when it cannot be read. Off the main thread. */
    fun labelFace(family: String): Typeface? {
        labels[FOLDER_LABEL + family]?.let { return it }
        unread.remove(family)
        val match = families().firstOrNull { it.family == family } ?: return null.also { unread[family] = Unread.GONE }
        val face = match.faces.filter { it.style == FontStyle.NORMAL }.ifEmpty { match.faces }
            .minByOrNull { Math.abs((weightOf(it.weight) ?: 400) - 400) } ?: return null.also { unread[family] = Unread.GONE }
        val bytes = bytesOf(face.file) ?: return null.also {
            val why = missed.get() ?: Unread.NOT_FONT
            // A file that will not open in a folder no longer readable: its access was taken back, and choosing the folder
            // again is the answer.
            unread[family] = if (why == Unread.CANNOT_OPEN && !folderReadable()) Unread.NO_ACCESS else why
        }
        val typeface = try {
            val builder = Font.Builder(direct(bytes))
            if (weightOf(face.weight) == null) builder.setFontVariationSettings("'wght' 400")
            Typeface.CustomFallbackBuilder(FontFamily.Builder(builder.build()).build()).build()
        } catch (e: Exception) {
            unread[family] = Unread.NOT_FONT
            return null
        }
        labels[FOLDER_LABEL + family] = typeface
        return typeface
    }

    /** Why a folder family's name is not in its own face (Unread), or null; shown on the Fonts page in place of its styles. */
    fun unreadWhy(family: String): String? = unread[family]

    /** Whether Libri still holds the phone's leave to read the fonts folder (true when there is none, or it cannot tell). */
    private fun folderReadable(): Boolean {
        val uri = stored?.folder?.uri ?: return true
        return runCatching { app.platform.files.canRead(listOf(uri)).firstOrNull() }.getOrNull() ?: true
    }

    /** A folder font's label face if [labelFace] has made it already, else null; nothing is read. Any thread. */
    fun keptLabelFace(family: String): Typeface? = labels[FOLDER_LABEL + family]

    /** A shipped font's label face if [shippedFace] has made it already (or needs no file), else null. Any thread. */
    fun keptShippedFace(font: String): Typeface? = if (font == BuiltInFont.PHONE) Typeface.DEFAULT else labels[font]

    /** A shipped font's upright face at 400 for its name on the page (Literata is the app's own). Off the main thread. */
    fun shippedFace(font: String): Typeface? {
        if (font == BuiltInFont.LITERATA) return app.type.serif(400)
        if (font == BuiltInFont.PHONE) return Typeface.DEFAULT
        labels[font]?.let { return it }
        val path = SHIPPED_FILES[font] ?: return null
        val typeface = try {
            val builder = Font.Builder(app.assets, path)
            if (font != BuiltInFont.READERLY) builder.setFontVariationSettings("'wght' 400")
            Typeface.CustomFallbackBuilder(FontFamily.Builder(builder.build()).build()).build()
        } catch (e: Exception) {
            return null
        }
        labels[font] = typeface
        return typeface
    }

    // ---- Files ----

    /** A font file's bytes as a plain font (a WOFF unpacked), or null when it cannot be read or is a WOFF2. */
    private fun bytesOf(file: FileRef): ByteArray? = try {
        missed.set(Unread.CANNOT_OPEN)
        app.platform.files.open(file.uri)?.use { c ->
            missed.set(Unread.NOT_FONT)
            val size = runCatching { c.size() }.getOrDefault(-1L)
            if (size > MAX_FONT) return@use null
            val bytes = if (size > 0) {
                val buffer = ByteBuffer.allocate(size.toInt())
                while (buffer.hasRemaining() && c.read(buffer) >= 0) Unit
                buffer.array()
            } else {
                // A provider that does not say its file's size (a stream): read to its end.
                val out = ByteArrayOutputStream()
                val chunk = ByteBuffer.allocate(64 * 1024)
                while (true) {
                    chunk.clear()
                    val n = c.read(chunk)
                    if (n < 0) break
                    out.write(chunk.array(), 0, n)
                    if (out.size() > MAX_FONT) return@use null
                }
                out.toByteArray()
            }
            if (bytes.isEmpty()) {
                missed.set(Unread.EMPTY)
                null
            } else Woff.sfnt(bytes)
        }
    } catch (e: Exception) {
        missed.set(Unread.CANNOT_OPEN)
        null
    }

    private fun direct(bytes: ByteArray): ByteBuffer = ByteBuffer.allocateDirect(bytes.size).apply { put(bytes); rewind() }

    /** A face's weight as a number, or null for a variable font ("100 900"). */
    private fun weightOf(weight: String): Int? = if (' ' in weight) null else weight.toIntOrNull() ?: 400

    private companion object {
        /** Why a folder family's name could not be shown in its face: the words the Fonts page shows for it. */
        object Unread {
            val CANNOT_OPEN get() = Strings.Settings.FONT_CANNOT_OPEN
            val EMPTY get() = Strings.Settings.FONT_EMPTY
            val NOT_FONT get() = Strings.Settings.FONT_NOT_READ
            val GONE get() = Strings.Settings.FONT_GONE
            val NO_ACCESS get() = Strings.Settings.FONT_NO_ACCESS
        }
        /** The record's key in the settings store. */
        const val KEY = "fonts"
        const val FOLDER_LABEL = "folder:"
        /** A font file is a few megabytes at most; anything far larger is not one. */
        const val MAX_FONT = 64L * 1024 * 1024
        /** Each shipped font's upright file, for its name in its own face. */
        val SHIPPED_FILES = mapOf(
            BuiltInFont.SANS to "fonts/AtkinsonHyperlegibleNext.ttf",
            BuiltInFont.BASKERVILLE to "fonts/LibreBaskerville-latin.ttf",
            BuiltInFont.MERRIWEATHER to "fonts/Merriweather-latin.ttf",
            BuiltInFont.READERLY to "fonts/Readerly-Regular.ttf",
            BuiltInFont.LEXEND to "fonts/Lexend.ttf",
        )

        /** Null when it holds no folder. */
        private fun parse(value: Any?): Stored? {
            val v = Record.of(value) ?: return null
            val f = v.record("folder") ?: return null
            val uri = f.string("uri").ifEmpty { return null }
            val folder = FolderRef(f.string("id"), uri, f.string("name"))
            val files = v.list("files").mapNotNull { item ->
                val r = Record.of(item) ?: return@mapNotNull null
                val fileUri = r.string("uri").ifEmpty { return@mapNotNull null }
                val name = r.string("name").ifEmpty { return@mapNotNull null }
                FileRef(r.string("id"), fileUri, name, r.long("size", -1), r.string("mime"), r.long("modified"), r.string("path").ifEmpty { null })
            }
            return Stored(folder, files)
        }

        private fun toJson(folder: FolderRef, files: List<FileRef>): Map<String, Any?> = linkedMapOf(
            "folder" to linkedMapOf("id" to folder.id, "uri" to folder.uri, "name" to folder.name),
            "files" to files.map { f ->
                linkedMapOf<String, Any?>("id" to f.id, "uri" to f.uri, "name" to f.name, "size" to f.size, "mime" to f.mime, "modified" to f.modified)
                    .apply { f.path?.let { put("path", it) } }
            },
        )
    }
}
