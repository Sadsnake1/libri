package libri.app.audio

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import libri.core.platform.FileRef

/**
 * What an audio file says of itself through the phone's MediaMetadataRetriever, for what core's readers (Id3, Mp4) do
 * not give: each file's length, and the picture inside a FLAC or Ogg file. Every call blocks: never on the main thread.
 */
class AudioFacts(private val context: Context) {
    /** A file's length in ms, or -1 when the phone cannot say. */
    fun durationOf(uri: String): Long = retrieve(uri) { r ->
        r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()?.takeIf { it > 0 }
    } ?: -1L

    /** The picture inside a file, or null. */
    fun pictureOf(file: FileRef): ByteArray? = retrieve(file.uri) { it.embeddedPicture }

    private fun <T> retrieve(uri: String, read: (MediaMetadataRetriever) -> T?): T? {
        val r = MediaMetadataRetriever()
        return try {
            val parsed = Uri.parse(uri)
            if (parsed.scheme == "file") r.setDataSource(parsed.path) else r.setDataSource(context, parsed)
            read(r)
        } catch (e: Exception) {
            null
        } finally {
            // A release that throws (it is declared to) must not turn the answer into a failure.
            runCatching { r.release() }
        }
    }
}
