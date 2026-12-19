package libri.app.screens.player

import android.content.Context
import android.view.View
import libri.app.kit.SheetPanel
import libri.app.kit.Strings
import libri.app.shell.Sheet
import libri.core.audio.progressAt
import libri.core.audio.titleOnce
import libri.core.library.dayWords
import libri.core.model.AudioTrack
import libri.core.model.AudiobookRecord
import libri.core.platform.PlayerState
import libri.core.stats.formatDuration
import kotlin.math.floor

/**
 * Audiobook details from the player's three dots: title, author, reader, files, length, how far heard, when added, and where
 * its files are. `state` is the player's, for how far heard now.
 */
internal class AudiobookFacts(private val book: AudiobookRecord, private val state: PlayerState?) : Sheet() {
    override fun create(context: Context): View {
        val panel = SheetPanel(context, titleOnce(book.title), host.bottomInset())
        val who = listOfNotNull(book.author.ifEmpty { null }, book.narrator.ifEmpty { null }?.let { Strings.Player.readBy(it) }).let(Strings.Common::apart)
        val s = state?.takeIf { it.id == book.id }
        val tracks = book.tracks.mapIndexed { i, t -> if (s != null && i == s.index && s.durationMs > 0) AudioTrack(t.uri, t.name, t.title, s.durationMs) else t }
        val total = if (tracks.all { it.durationMs > 0 }) tracks.sumOf { it.durationMs } else -1L
        val fraction = if (s != null) progressAt(tracks, s.index, s.positionMs) else book.progress
        val where = book.source.file?.name ?: listOfNotNull(book.source.folder?.name, book.source.dir).joinToString("/")
        panel.facts(who, listOfNotNull(
            Strings.Player.files(tracks.size),
            if (total > 0) Strings.Player.length(formatDuration(total)) else null,
            Strings.Player.heardPercent(floor(fraction.coerceIn(0.0, 1.0) * 100).toInt()),
            Strings.Common.added(dayWords(book.added)),
        ), listOfNotNull(where.ifEmpty { null }))
        return panel
    }
}
